package com.bridgenotibank.app.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.bridgenotibank.app.AppConfigStore
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.pos.PosCoordinator
import com.bridgenotibank.app.pos.PosOverlayController
import com.bridgenotibank.app.receiver.QuietHoursScheduler
import com.bridgenotibank.app.receiver.ReceiverCoordinator
import com.bridgenotibank.app.receiver.ReceiverTtsPlayer
import com.bridgenotibank.app.sender.BankNotificationListenerService
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class NtfyReceiverService : Service() {

    private lateinit var configStore: AppConfigStore
    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var inboxRepo: InboxRepository
    private lateinit var quietHoursScheduler: QuietHoursScheduler
    private lateinit var audioPlayer: TingTingAudioPlayer
    private var ttsPlayer: ReceiverTtsPlayer? = null
    private var overlayController: PosOverlayController? = null
    private var receiverCoordinator: ReceiverCoordinator? = null
    private var posCoordinator: PosCoordinator? = null

    private val isRunning = AtomicBoolean(false)
    private var listenerThread: Thread? = null
    private val streamHandle = NtfyStreamHandle()
    @Volatile
    private var streamGeneration = 0
    private var activeTopic: String = ""
    private var activeKey: String = ""
    private var activeServerUrl: String = ""
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    // Đợt 17: renew chạy trên listener thread, release trên main
    // thread khi stop. Không khóa thì renew lọt sau release sẽ tạo
    // WakeLock mới giữ CPU thêm 3 phút dù service đã dừng.
    private val wakeLockGuard = Any()
    @Volatile private var wakeLockLastRenewMs: Long = 0L
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    // Đợt 15 (mục 5): lệch đồng hồ máy nhận so với server ntfy, ước
    // lượng từ open/keepalive; null = chưa có mẫu, giữ hành vi cũ.
    @Volatile private var serverClockOffsetMs: Long? = null
    // Đợt 15 (mục 6): ngắt stream chủ động vì đổi mạng -> nối lại ngay,
    // không chờ backoff như lỗi thật.
    private val intentionalReconnect = AtomicBoolean(false)
    @Volatile private var lastNetworkKey: String? = null
    // Đợt 24: throttle cảnh báo decrypt fail (đồng hồ tường chỉ để
    // giãn cách thông báo, lệch giờ không gây hại tiền).
    @Volatile private var lastDecryptWarnMs: Long = 0L
    // Đợt 26: throttle sweep dòng chưa alerted.
    @Volatile private var lastUnalertedSweepMs: Long = 0L
    private val notifHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val refreshNotifRunnable = object : Runnable {
        override fun run() {
            if (isRunning.get()) {
                updateRecentSummaryNotification()
                // Đợt 26: quét dòng chưa alerted mỗi phút (throttle
                // trong sweep) — kênh alert lỗi lúc tin tới thì thử
                // lại kể cả stream không reconnect.
                Thread { sweepUnalertedIfDue() }.start()
                notifHandler.postDelayed(this, 60_000L)
            }
        }
    }

    /**
     * Đợt 26: alert lại các dòng alerted_at IS NULL gần đây qua
     * coordinator đúng mode. Chạy lúc service start, mỗi vòng
     * reconnect và mỗi phút qua refresh runnable, throttle 60s.
     * Coordinator tự quyết chuông/im lặng theo tuổi + giờ yên và
     * đánh dấu alerted khi thành công nên không chuông đôi.
     */
    private fun sweepUnalertedIfDue() {
        val nowMs = System.currentTimeMillis()
        if (!com.bridgenotibank.app.inbox.UnalertedSweepPolicy.shouldSweep(
                lastUnalertedSweepMs, nowMs
            )
        ) {
            return
        }
        lastUnalertedSweepMs = nowMs
        val mode = configStore.activeMode
        if (mode != AppMode.RECEIVER && mode != AppMode.POS) return
        // Đang giờ yên thì để dòng chờ: quét lúc này chỉ lặp thông
        // báo im lặng mỗi phút, chuông vẫn phải chờ hết giờ yên.
        if (runCatching { quietHoursScheduler.isQuietNow(mode, nowMs) }
                .getOrDefault(false)
        ) {
            return
        }
        val lateCheckNowMs = ServerClockPolicy.correctedNowMs(
            nowMs, serverClockOffsetMs
        )
        val processed = com.bridgenotibank.app.inbox.UnalertedSweepPolicy.sweep(
            inboxRepo, nowMs
        ) { stored ->
            if (mode == AppMode.POS) {
                posCoordinator?.processEvent(
                    stored, nowMs = nowMs, lateCheckNowMs = lateCheckNowMs
                )
            } else {
                receiverCoordinator?.processEvent(
                    stored, nowMs = nowMs, lateCheckNowMs = lateCheckNowMs
                )
            }
        }
        if (processed > 0) {
            Log.i(TAG, "Unalerted sweep re-processed $processed row(s)")
            runCatching { updateRecentSummaryNotification() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        configStore = AppConfigStore(this)
        dbHelper = BridgeDatabaseHelper(this)
        // Đợt 24: DB lỗi thoáng qua lúc tạo service không được giết
        // service nhận tiền; cấu hình sẽ đồng bộ lại ở tin đầu tiên.
        runCatching { configStore.syncRuntimeConfigToDb(dbHelper) }
            .onFailure { Log.w(TAG, "syncRuntimeConfigToDb onCreate failed: ${it.message}") }
        inboxRepo = InboxRepository(dbHelper)
        quietHoursScheduler = QuietHoursScheduler(dbHelper)
        audioPlayer = TingTingAudioPlayer()

        if (configStore.activeMode == AppMode.RECEIVER) {
            ttsPlayer = ReceiverTtsPlayer(this)
        }
        overlayController = PosOverlayController(this, inboxRepo)

        receiverCoordinator = ReceiverCoordinator(
            inboxRepo = inboxRepo,
            quietHoursScheduler = quietHoursScheduler,
            dbHelper = dbHelper,
            audioPlayer = audioPlayer,
            // Đợt 24: provider lấy player hiện tại — tạo service ở POS
            // (ttsPlayer null) rồi đổi sang Receiver vẫn đọc TTS.
            ttsPlayerProvider = { ensureTtsPlayer() },
            modeProvider = { configStore.activeMode },
            notificationPoster = { event ->
                overlayController?.postFallbackNotification(event, silent = false) ?: false
            },
            silentNotificationPoster = { event ->
                overlayController?.postFallbackNotification(event, silent = true) ?: false
            },
            headsUpSilentNotificationPoster = { event ->
                overlayController?.postFallbackNotification(event, headsUpSilent = true) ?: false
            }
        )

        posCoordinator = PosCoordinator(
            inboxRepo = inboxRepo,
            quietHoursScheduler = quietHoursScheduler,
            dbHelper = dbHelper,
            audioPlayer = audioPlayer,
            overlayController = overlayController,
            notificationFallback = { event ->
                overlayController?.postFallbackNotification(event, silent = false) ?: false
            },
            silentNotificationFallback = { event ->
                overlayController?.postFallbackNotification(event, silent = true) ?: false
            },
            headsUpSilentNotificationFallback = { event ->
                overlayController?.postFallbackNotification(event, headsUpSilent = true) ?: false
            },
            // Đợt 26: TTS POS đọc từ dòng đã lưu trong coordinator,
            // tính vào alerted_at; không đọc payload replay nữa.
            ttsSpeaker = { event ->
                ensureTtsPlayer().speakDirect(
                    bankLabel = event.bankLabel,
                    amountMinor = event.amountMinor,
                    memo = event.memo,
                    timeMs = event.observedAt,
                    useAlarmStream = configStore.useAlarmAudio
                )
            },
            // Đợt 24: tắt Cửa Sổ Nổi thì banner POS cũng tắt.
            overlayEnabledProvider = { configStore.overlayEnabled }
        )

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildRecentSummaryNotification())
    }

    /** Tạo TTS player lười khi cần, dùng chung POS + Receiver. */
    private fun ensureTtsPlayer(): ReceiverTtsPlayer {
        var player = ttsPlayer
        if (player == null) {
            player = ReceiverTtsPlayer(this)
            ttsPlayer = player
        }
        return player
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopListening()
            // Đợt 24: stopSelf(startId) — lệnh start mới hơn đã xếp
            // hàng (đổi mode nhanh) không bị lệnh dừng cũ giết.
            stopSelf(startId)
            return START_NOT_STICKY
        }

        // Mode độc quyền (đợt 1): service nhận chỉ chạy ở RECEIVER/POS.
        if (configStore.activeMode != AppMode.RECEIVER && configStore.activeMode != AppMode.POS) {
            Log.i(TAG, "Refusing to start ntfy receiver in mode ${configStore.activeMode}")
            stopListening()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val currentTopic = configStore.ntfyChannelTopic.trim()
        val currentKey = configStore.ntfyAesKey.trim()
        // Đợt 14: đổi server URL cũng phải restart stream, trước đây chỉ
        // so topic/key nên lưu server mới xong stream cũ vẫn chạy server cũ.
        val currentServerUrl = normalizedServerUrl(configStore.ntfyServerUrl)
        if (isRunning.get() && (currentTopic != activeTopic || currentKey != activeKey ||
                currentServerUrl != activeServerUrl)
        ) {
            stopListening()
        }

        if (!isRunning.get()) {
            startListening()
        }
        return START_STICKY
    }

    private fun startListening() {
        if (isRunning.compareAndSet(false, true)) {
            val serverUrl = normalizedServerUrl(configStore.ntfyServerUrl)
            val channelTopic = configStore.ntfyChannelTopic.trim()
            val aesKeyBase64 = configStore.ntfyAesKey.trim()

            if (channelTopic.isBlank() || aesKeyBase64.isBlank()) {
                Log.w(TAG, "ntfyChannelTopic or ntfyAesKey is blank. Pairing required before starting listener.")
                isRunning.set(false)
                updateNotification("Chưa ghép nối máy chính")
                return
            }

            // Đợt 24: validate khóa AES-256 đúng 32 byte NGAY lúc start.
            // Base64Compat.decode không ném lỗi với chuỗi rác, khóa hỏng
            // trước đây lọt vào stream rồi mọi tin decrypt fail bị tiến
            // cursor im lặng — mất tiền không dấu vết. Nay dừng rõ ràng
            // + thông báo nhìn thấy để ghép lại.
            val keyBytes = Base64Compat.decode(aesKeyBase64)
            if (!DecryptFailurePolicy.isValidKey(keyBytes)) {
                Log.e(TAG, "Stored AES key invalid (${keyBytes.size} bytes), refusing to listen")
                isRunning.set(false)
                updateNotification("Khóa ghép đôi không hợp lệ — cần ghép lại")
                postDecryptFailureNotification(invalidKey = true)
                return
            }

            activeTopic = channelTopic
            activeKey = aesKeyBase64
            activeServerUrl = serverUrl
            // Đợt 26: service start là lúc alert lại dòng chưa
            // alerted sót từ lần chạy trước (crash/kênh lỗi).
            Thread { sweepUnalertedIfDue() }.start()
            acquireWakeLockAndNetworkCallback()
            updateRecentSummaryNotification()
            notifHandler.removeCallbacks(refreshNotifRunnable)
            notifHandler.postDelayed(refreshNotifRunnable, 60_000L)

            val generation = ++streamGeneration
            listenerThread = Thread({
                try {
                    var backoffMs = NetworkReconnectPolicy.INITIAL_BACKOFF_MS

                    while (isRunning.get() && generation == streamGeneration) {
                        // Mode đổi giữa chừng sang SENDER/STOPPED thì dừng nhận.
                        val mode = configStore.activeMode
                        if (mode != AppMode.RECEIVER && mode != AppMode.POS) {
                            Log.i(TAG, "Mode changed to $mode, stopping ntfy receiver")
                            // Đợt 24: chỉ dừng nếu generation này còn là
                            // stream hiện tại. Đổi mode đi-về nhanh: thread
                            // cũ thức dậy sau khi stream mới đã chạy mà
                            // stopListening/stopSelf vô điều kiện sẽ giết
                            // stream mới.
                            if (generation == streamGeneration) {
                                stopListening()
                                stopSelf()
                            }
                            break
                        }
                        // Đợt 8: gia hạn WakeLock mỗi vòng reconnect — mất
                        // mạng dài không có keepalive/message để gia hạn,
                        // WakeLock hết hạn 3 phút sẽ đóng băng vòng nối lại.
                        renewWakeLockIfDue()
                        // Đợt 26: mỗi vòng reconnect quét dòng chưa
                        // alerted (throttle 60s trong sweep).
                        sweepUnalertedIfDue()
                        try {
                            // Đợt 14: cursor chỉ dùng khi thuộc topic này;
                            // cursor kênh cũ sau ghép lại không được lọt vào.
                            val lastSyncId = ReceiverStreamPolicy.cursorForTopic(
                                storedTopic = configStore.ntfyLastSyncTopic,
                                storedCursor = configStore.ntfyLastSyncId,
                                currentTopic = channelTopic
                            )
                            Log.d(TAG, "Subscribing to ntfy stream (hasSince=${lastSyncId != null})...")

                            NtfyClient.subscribeJsonStream(
                                baseUrl = serverUrl,
                                topic = channelTopic,
                                since = lastSyncId,
                                isCancelled = { !isRunning.get() || generation != streamGeneration },
                                handle = streamHandle
                            ) { msg ->
                                // Đợt 14: callback của stream cũ (đã đổi
                                // topic/key/server/mode) không xử lý tin,
                                // không ghi cursor đè kênh mới.
                                val modeNow = configStore.activeMode
                                if (!ReceiverStreamPolicy.isStreamCurrent(
                                        capturedGeneration = generation,
                                        currentGeneration = streamGeneration,
                                        isRunning = isRunning.get(),
                                        modeAcceptsMessages = modeNow == AppMode.RECEIVER ||
                                            modeNow == AppMode.POS
                                    )
                                ) {
                                    return@subscribeJsonStream false
                                }

                                // Reset backoff on successful receipt
                                backoffMs = NetworkReconnectPolicy.INITIAL_BACKOFF_MS
                                // Đợt 15: open/keepalive mang giờ server
                                // hiện tại -> cập nhật offset lệch đồng
                                // hồ. Không lấy mẫu từ tin giao dịch
                                // (replay cũ sẽ thành tin mới).
                                if (ServerClockPolicy.isClockSampleEvent(msg.event)) {
                                    ServerClockPolicy.offsetFromServerEvent(
                                        serverTimeMs = msg.time * 1000L,
                                        localNowMs = System.currentTimeMillis()
                                    )?.let { serverClockOffsetMs = it }
                                }
                                // Keepalive/message = stream còn sống: gia hạn WakeLock có timeout.
                                renewWakeLockIfDue()

                                if (msg.event == "message" && !msg.message.isNullOrBlank()) {
                                    // Đợt 8: xử lý lỗi tạm thời trả false để
                                    // đóng stream, reconnect replay tin đó
                                    // từ cursor cũ (xem handleEncryptedMessage).
                                    return@subscribeJsonStream handleEncryptedMessage(
                                        msg, keyBytes, generation, channelTopic
                                    )
                                }
                                true
                            }
                            // Stream kết thúc êm (server đóng/đổi mạng disconnect).
                            // Đợt 15: đổi mạng chủ động thì nối lại ngay;
                            // lỗi thật mới chờ backoff tránh vòng lặp nóng.
                            if (isRunning.get() && generation == streamGeneration) {
                                val (delayMs, nextBackoffMs) =
                                    NetworkReconnectPolicy.reconnectDelay(
                                        intentionalReconnect.getAndSet(false), backoffMs
                                    )
                                backoffMs = nextBackoffMs
                                if (delayMs > 0L) sleepBackoff(delayMs)
                            }
                        } catch (e: Exception) {
                            if (isRunning.get() && generation == streamGeneration) {
                                // Đợt 15: socket bị ngắt chủ động vì đổi
                                // mạng cũng ném exception ở đây; trường
                                // hợp đó nối lại ngay, không backoff.
                                val intentional = intentionalReconnect.getAndSet(false)
                                val (delayMs, nextBackoffMs) =
                                    NetworkReconnectPolicy.reconnectDelay(intentional, backoffMs)
                                Log.w(TAG, "ntfy subscription disconnected: ${e.message}. Reconnecting in ${delayMs}ms (intentional=$intentional)...")
                                backoffMs = nextBackoffMs
                                if (delayMs > 0L) sleepBackoff(delayMs)
                            }
                        }
                    }
                } finally {
                    // Thread chết thì cờ phải thật: không báo đang chạy nữa,
                    // trừ khi đã có generation mới thay thế.
                    if (generation == streamGeneration && isRunning.compareAndSet(true, false)) {
                        Log.w(TAG, "ntfy listener thread exited; service no longer listening")
                        runCatching { updateNotification("Mất kết nối nhận giao dịch") }
                    }
                }
            }, "NtfyReceiverStreamThread")
            listenerThread?.isDaemon = true
            listenerThread?.start()
        }
    }

    /**
     * Xử lý một tin ntfy đã mã hóa. Trả true để tiếp tục stream, false
     * để callback đóng stream (đợt 8):
     * - Lỗi vĩnh viễn (giải mã/JSON hỏng, số tiền không hợp lệ): tiến
     *   cursor qua tin rồi return true — replay bao nhiêu lần cũng hỏng
     *   như nhau, giữ cursor chỉ tạo poison replay mỗi lần reconnect.
     * - Exception trong lúc xử lý sau giải mã (lỗi tạm thời): KHÔNG
     *   tiến cursor, return false; vòng reconnect dùng since cũ nên
     *   server phát lại tin này, dedupe inbox bảo vệ tin đã lưu.
     *   Exception xảy ra sau khi đã persist (overlay/broadcast) cũng
     *   đi đường này: replay thành Duplicate rồi tiến cursor, chấp
     *   nhận được.
     * - Đợt 14: lỗi tạm thời mà cứ lặp lại (tin lỗi vĩnh viễn sau giải
     *   mã) thì đếm lần thử theo msg.id trong prefs; quá
     *   [ReceiverStreamPolicy.MAX_PROCESSING_ATTEMPTS] lần thì dead-letter:
     *   tiến cursor, hiện thông báo im lặng cho biết có tin không xử lý
     *   được, stream đi tiếp với tin sau thay vì chặn đầu hàng đợi mãi.
     *   Các bước phụ sau persist (quiet hours, prune, overlay, TTS POS,
     *   broadcast) đã bọc runCatching/fail-open nên tin tốt không mất
     *   chuông vì lỗi phụ.
     */
    private fun handleEncryptedMessage(
        msg: NtfyMessage,
        keyBytes: ByteArray,
        generation: Int,
        topic: String
    ): Boolean {
        val cipherText = msg.message
        if (cipherText.isNullOrBlank()) {
            advanceCursor(msg, generation, topic)
            return true
        }
        val obj = try {
            val plainText = CryptoHelper.decrypt(cipherText, keyBytes)
            JSONObject(plainText)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decrypt incoming transaction: ${e.message}")
            // Đợt 24: không im lặng nữa — khóa lệch/hỏng làm mọi giao
            // dịch mất chuông, người dùng phải thấy cảnh báo (throttle
            // 10 phút) để kiểm tra ghép đôi/Telegram. Cursor vẫn tiến
            // qua tin hỏng để không poison replay.
            val nowMs = System.currentTimeMillis()
            if (DecryptFailurePolicy.shouldWarn(lastDecryptWarnMs, nowMs)) {
                lastDecryptWarnMs = nowMs
                postDecryptFailureNotification(invalidKey = false)
            }
            advanceCursor(msg, generation, topic)
            return true
        }

        try {
            val eventId = obj.optString("eventId", "NTFY-${msg.id.ifBlank { UUID.randomUUID().toString().take(8) }}")
            val bank = obj.optString("bank", "Ngân Hàng")
            val amountMinor = obj.optLong("amountMinor", 0L)
            if (amountMinor <= 0L) {
                Log.w(TAG, "Ignoring non-positive amountMinor ($amountMinor) for eventId=$eventId")
                // Lỗi vĩnh viễn: tiến cursor, không replay tin hỏng này.
                advanceCursor(msg, generation, topic)
                return true
            }
            // Đợt 27: tin mẫu TEST- (ghép nối) cách ly khỏi dữ liệu
            // thật — chỉ báo tại máy này trong phiên giả lập, KHÔNG
            // persist vào inbox thật, không vào lịch sử/tổng/prune,
            // không broadcast nạp lại danh sách thật. Cursor replay
            // cũng KHÔNG tiến vì tin mẫu (gửi noCache nên không
            // replay từ cache; chống trùng trong phiên chặn báo lại).
            if (com.bridgenotibank.app.sim.TestChannelMessage.isTestPayload(
                    eventId, obj.optBoolean("test", false)
                )
            ) {
                handleTestSampleMessage(
                    eventId = eventId,
                    bankLabel = bank,
                    amountMinor = amountMinor,
                    memo = obj.optString("memo", "")
                )
                return true
            }
            val memo = obj.optString("memo", "").takeIf { it.isNotBlank() }
            val txId = obj.optString("txId", "")
            val rawTimestamp = obj.optLong("timestamp", msg.time * 1000)
            val serverTimeMs = if (msg.time > 0L) msg.time * 1000L else rawTimestamp
            // Guard against Sender device clock skew (>2m difference from ntfy server time)
            val timestamp = if (kotlin.math.abs(rawTimestamp - serverTimeMs) > 120_000L) serverTimeMs else rawTimestamp
            val sourcePkg = obj.optString("sourcePackage", "com.bridgenotibank.app")

            val inboxEvent = InboxEvent(
                recipientId = configStore.deviceId.ifBlank { "RECEIVER-DEVICE" },
                eventId = eventId,
                serverSequence = msg.time * 1000,
                // Đợt 18: tin mẫu TEST- vẫn chuông/TTS để test, nhưng ghi
                // DEMO-STATION để không cộng vào tổng tiền thật.
                senderId = com.bridgenotibank.app.inbox.TestEventPolicy.senderIdFor(eventId),
                sourcePackage = sourcePkg,
                bankLabel = bank,
                amountMinor = amountMinor,
                accountMasked = "***",
                memo = memo,
                observedAt = timestamp,
                acceptedAt = System.currentTimeMillis(),
                persistedAt = System.currentTimeMillis()
            )

            // Đợt 24: đồng bộ cấu hình là bước phụ — DB lỗi thoáng qua
            // không được ném ra làm tin tốt thành dead-letter/replay
            // Duplicate mất chuông.
            runCatching { configStore.syncRuntimeConfigToDb(dbHelper) }
                .onFailure { Log.w(TAG, "syncRuntimeConfigToDb failed: ${it.message}") }
            var isDuplicate = false
            // Đợt 15: phân loại tin muộn theo giờ server đã sửa lệch
            // đồng hồ máy nhận (offset từ open/keepalive). Tin replay
            // cũ vẫn muộn theo giờ server nên không chuông lại.
            val lateCheckNowMs = ServerClockPolicy.correctedNowMs(
                System.currentTimeMillis(), serverClockOffsetMs
            )
            val isAlerted = if (configStore.activeMode == AppMode.POS) {
                val res = posCoordinator?.processEvent(inboxEvent, lateCheckNowMs = lateCheckNowMs)
                isDuplicate = res is com.bridgenotibank.app.pos.PosEventResult.Duplicate
                Log.i(TAG, "POS processEvent(eventId=$eventId) -> $res")
                // Đợt 26: TTS POS đã đọc trong coordinator từ dòng
                // đã lưu; service không đọc lại từ payload nữa.
                res is com.bridgenotibank.app.pos.PosEventResult.Alerted
            } else {
                // Đợt 24: coordinator lấy TTS qua provider nên không cần
                // tạo lại khi player mới xuất hiện sau POS.
                val res = receiverCoordinator?.processEvent(inboxEvent, lateCheckNowMs = lateCheckNowMs)
                isDuplicate = res is com.bridgenotibank.app.receiver.ReceiverEventResult.Duplicate
                Log.i(TAG, "RECEIVER processEvent(eventId=$eventId) -> $res")
                res is com.bridgenotibank.app.receiver.ReceiverEventResult.Alerted
            }

            // When app is in background & overlay enabled, pop up floating window and auto-collapse after 5s
            if (isAlerted &&
                configStore.overlayEnabled &&
                !AppConfigStore.isAppInForeground &&
                runCatching { overlayController?.canDrawOverlays() }.getOrNull() == true
            ) {
                runCatching {
                    // Đợt 26: popup hiện dữ liệu dòng đã lưu, không
                    // phải payload replay có thể khác bản đã persist.
                    val storedEvent = runCatching {
                        inboxRepo.getEventById(inboxEvent.recipientId, inboxEvent.eventId)
                    }.getOrNull() ?: inboxEvent
                    overlayController?.showNewTransactionPopup(storedEvent) {
                        audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio)
                    }
                }.onFailure { Log.w(TAG, "Overlay popup failed: ${it.message}") }
            }

            // Chỉ tiến cursor sau khi coordinator đã persist (kể cả trùng đã
            // persist từ trước). Đợt 8: tin hỏng vĩnh viễn (giải mã/JSON/
            // số tiền) cũng tiến cursor ở các nhánh trên để không poison
            // replay; exception tạm thời ở catch dưới thì không tiến.
            advanceCursor(msg, generation, topic)
            // Xử lý xong (kể cả Duplicate đã persist từ trước): xóa bộ đếm
            // dead-letter của tin này.
            runCatching {
                configStore.ntfyProcessingFailures = ReceiverStreamPolicy.clearFailure(
                    configStore.ntfyProcessingFailures, msg.id
                )
            }

            runCatching { updateRecentSummaryNotification() }
            // Đợt 24: prune inbox ngay trong service (tối đa 1 lần/ngày
            // theo InboxPrunePolicy). Trước đây chỉ prune khi mở UI:
            // máy POS chạy nền nhiều tháng không mở app thì inbox phình
            // vô hạn.
            runCatching { pruneInboxIfDue() }
                .onFailure { Log.w(TAG, "Inbox prune in service failed: ${it.message}") }

            if (!isDuplicate) {
                // Broadcast so MainActivity UI reflects transaction instantly
                val broadcastIntent = Intent(BankNotificationListenerService.ACTION_NEW_TRANSACTION).apply {
                    putExtra(BankNotificationListenerService.EXTRA_AMOUNT, amountMinor)
                    putExtra(BankNotificationListenerService.EXTRA_BANK, bank)
                    putExtra(BankNotificationListenerService.EXTRA_MEMO, memo)
                    putExtra(BankNotificationListenerService.EXTRA_TX_ID, txId)
                    setPackage(packageName)
                }
                runCatching { sendBroadcast(broadcastIntent) }
            }

            Log.d(TAG, "Processed incoming transaction (eventId=$eventId)")
            return true
        } catch (e: Exception) {
            // Đợt 8: lỗi tạm thời sau giải mã — không tiến cursor, đóng
            // stream để reconnect replay tin này từ since cũ. Nếu đã
            // persist trước khi lỗi, replay thành Duplicate rồi tiến
            // cursor ở lượt sau.
            // Đợt 14: nhưng nếu cùng một tin cứ lỗi mãi (lỗi vĩnh viễn
            // sau giải mã) thì không chặn đầu hàng đợi vô hạn: đếm lần
            // thử theo msg.id, quá ngưỡng thì dead-letter + tiến cursor.
            Log.e(TAG, "Failed to process decrypted transaction: ${e.message}", e)
            if (msg.id.isBlank()) {
                // Không có id thì không tiến cursor được và cũng không
                // replay theo since được; giữ stream chạy cho tin sau.
                return true
            }
            val attempts = runCatching {
                val (stored, count) = ReceiverStreamPolicy.recordFailure(
                    configStore.ntfyProcessingFailures, msg.id
                )
                configStore.ntfyProcessingFailures = stored
                count
            }.getOrDefault(0)
            if (ReceiverStreamPolicy.shouldDeadLetter(attempts)) {
                Log.e(TAG, "Dead-lettering message after $attempts failures")
                runCatching {
                    configStore.ntfyProcessingFailures = ReceiverStreamPolicy.clearFailure(
                        configStore.ntfyProcessingFailures, msg.id
                    )
                }
                advanceCursor(msg, generation, topic)
                postDeadLetterNotification(obj)
                return true
            }
            return false
        }
    }

    /**
     * Đợt 27: báo tin mẫu kết nối tại máy nhận mà không chạm dữ liệu
     * thật. Chống trùng trong phiên giả lập theo eventId (tin mẫu
     * gửi noCache, trùng chỉ khi gửi lại); tôn trọng giờ yên lặng
     * của mode hiện tại như coordinator thật; nhãn [GIẢ LẬP] trên
     * thông báo, TTS đọc kèm "tin mẫu" để không nhầm tiền thật.
     */
    private fun handleTestSampleMessage(
        eventId: String,
        bankLabel: String,
        amountMinor: Long,
        memo: String
    ) {
        val nowMs = System.currentTimeMillis()
        val mode = configStore.activeMode
        val quiet = mode != AppMode.STOPPED &&
            runCatching { quietHoursScheduler.isQuietNow(mode, nowMs) }
                .getOrDefault(false)
        val simEvent = com.bridgenotibank.app.sim.SimulationEvent(
            simId = eventId,
            simKey = eventId,
            scenario = com.bridgenotibank.app.sim.SimulationScenario.LOCAL_RECEIVER_SAMPLE,
            bankLabel = bankLabel,
            amountMinor = amountMinor,
            memo = memo,
            createdAtMs = nowMs,
            alerted = !quiet,
            note = if (quiet) {
                "Tin mẫu kết nối — giờ yên lặng đang chặn tiếng."
            } else {
                "Tin mẫu kết nối — chỉ báo tại máy này, không vào lịch sử/tổng thật."
            }
        )
        val outcome = com.bridgenotibank.app.sim.SimulationSessionStore.shared
            .record(simEvent)
        if (outcome is com.bridgenotibank.app.sim.SimulationOutcome.DuplicateBlocked) {
            Log.i(TAG, "Tin mẫu trùng $eventId: không báo lại")
            return
        }
        if (quiet) {
            runCatching {
                overlayController?.postFallbackNotification(
                    simEvent.toDisplayEvent(), silent = true
                )
            }
            return
        }
        val tingEnabled = runCatching {
            dbHelper.isTingTingEnabled(mode)
        }.getOrDefault(true)
        val ttsEnabled = runCatching { dbHelper.isReceiverTtsEnabled() }
            .getOrDefault(false)
        runCatching {
            if (tingEnabled || ttsEnabled) {
                overlayController?.postFallbackNotification(
                    simEvent.toDisplayEvent(), headsUpSilent = true
                )
            } else {
                overlayController?.postFallbackNotification(simEvent.toDisplayEvent())
            }
        }
        if (tingEnabled) {
            runCatching {
                audioPlayer.playForMode(
                    mode = mode,
                    enabledForMode = true,
                    useAlarmStream = configStore.useAlarmAudio
                )
            }
        }
        if (ttsEnabled) {
            runCatching {
                ensureTtsPlayer().speakDirect(
                    bankLabel = "Tin mẫu $bankLabel",
                    amountMinor = amountMinor,
                    memo = memo.ifBlank { null },
                    timeMs = nowMs,
                    useAlarmStream = configStore.useAlarmAudio
                )
            }
        }
    }

    /**
     * Tiến cursor ntfy qua tin [msg], gắn kèm [topic]. Đợt 14: chỉ ghi khi
     * stream [generation] còn là stream hiện tại và topic còn là topic đang
     * hoạt động — callback stream cũ không ghi đè cursor kênh mới.
     */
    private fun advanceCursor(msg: NtfyMessage, generation: Int, topic: String) {
        if (msg.id.isBlank()) return
        if (generation != streamGeneration || topic != activeTopic) {
            Log.w(TAG, "Skipping cursor advance from stale stream generation")
            return
        }
        configStore.setNtfyCursor(msg.id, topic)
    }

    private fun normalizedServerUrl(raw: String): String =
        raw.trim().trimEnd('/').ifBlank { NtfyClient.DEFAULT_SERVER_URL }

    /** Prune lịch sử inbox 30 ngày, cùng policy/guard nhảy giờ với UI. */
    private fun pruneInboxIfDue() {
        val nowMs = configStore.trustedNowMs()
        if (!com.bridgenotibank.app.inbox.InboxPrunePolicy.isDue(
                configStore.lastInboxPruneMs, nowMs
            )
        ) {
            return
        }
        val deleted = inboxRepo.pruneOlderThan(
            com.bridgenotibank.app.inbox.InboxPrunePolicy.cutoffMs(
                configStore.lastInboxPruneMs, nowMs
            ),
            // Đợt 26: mốc tombstone theo giờ tin được, không giờ
            // tường thô có thể nhảy.
            nowMs = nowMs
        )
        configStore.lastInboxPruneMs =
            com.bridgenotibank.app.inbox.InboxPrunePolicy.trustedNowMs(
                configStore.lastInboxPruneMs, nowMs
            )
        if (deleted > 0) {
            Log.i(TAG, "Pruned $deleted inbox events older than 30 days (service)")
        }
    }

    /**
     * Đợt 24: cảnh báo hiển thị được nhưng im lặng khi không giải mã
     * được giao dịch/khóa lưu hỏng — dấu hiệu khóa lệch sau ghép lại
     * hoặc thu hồi. Không có cảnh báo này, tiền về mất chuông lặng lẽ.
     */
    private fun postDecryptFailureNotification(invalidKey: Boolean) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    DEAD_LETTER_CHANNEL_ID,
                    "Lỗi nhận giao dịch",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Báo khi có giao dịch không xử lý được trên máy nhận"
                    setSound(null, null)
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(channel)
            }
            val detail = if (invalidKey) {
                "Khóa ghép đôi lưu trên máy này không hợp lệ nên app đã " +
                    "dừng nhận giao dịch. Hãy ghép lại với máy chính."
            } else {
                "Có giao dịch không giải mã được trên máy này — khóa có " +
                    "thể đã lệch sau khi ghép lại/thu hồi. Hãy kiểm tra " +
                    "ghép đôi và Telegram, ghép lại nếu cần."
            }
            val notif = NotificationCompat.Builder(this, DEAD_LETTER_CHANNEL_ID)
                .setSmallIcon(com.bridgenotibank.app.R.drawable.ic_bell)
                .setContentTitle("BridgeNotiBank: không giải mã được giao dịch")
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setSilent(true)
                .setAutoCancel(true)
                .build()
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(DECRYPT_FAILURE_NOTIFICATION_ID, notif)
        }.onFailure { Log.w(TAG, "Decrypt-failure notification failed: ${it.message}") }
    }

    /**
     * Đợt 14: thông báo dead-letter hiển thị được nhưng im lặng (không
     * chuông) khi một tin lỗi vĩnh viễn bị bỏ qua để không chặn hàng đợi.
     * Không nuốt lỗi im lặng hoàn toàn: người dùng thấy có tin cần kiểm
     * tra lại qua Telegram/lịch sử.
     */
    private fun postDeadLetterNotification(obj: JSONObject) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    DEAD_LETTER_CHANNEL_ID,
                    "Lỗi nhận giao dịch",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Báo khi có giao dịch không xử lý được trên máy nhận"
                    setSound(null, null)
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(channel)
            }
            val bank = obj.optString("bank", "").takeIf { it.isNotBlank() }
            val amountMinor = obj.optLong("amountMinor", 0L)
            val detail = when {
                bank != null && amountMinor > 0L ->
                    "Giao dịch từ $bank (${com.bridgenotibank.app.util.CurrencyUtils.formatVnd(amountMinor)}) " +
                        "không xử lý được trên máy này sau nhiều lần thử. Hãy kiểm tra Telegram/lịch sử."
                else ->
                    "Có một giao dịch không xử lý được trên máy này sau nhiều lần thử. " +
                        "Hãy kiểm tra Telegram/lịch sử."
            }
            val notif = NotificationCompat.Builder(this, DEAD_LETTER_CHANNEL_ID)
                .setSmallIcon(com.bridgenotibank.app.R.drawable.ic_bell)
                .setContentTitle("BridgeNotiBank: giao dịch chưa xử lý được")
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setSilent(true)
                .setAutoCancel(true)
                .build()
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(DEAD_LETTER_NOTIFICATION_ID, notif)
        }.onFailure { Log.w(TAG, "Dead-letter notification failed: ${it.message}") }
    }

    private fun acquireWakeLockAndNetworkCallback() {
        renewWakeLock(force = true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && networkCallback == null) {
            runCatching {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        // Đợt 15: callback đầu tiên sau khi đăng ký chỉ
                        // báo mạng hiện tại — không ngắt stream vừa nối.
                        // Chỉ khi mạng mặc định thật sự đổi (Wi-Fi <->
                        // 4G) mới ngắt kết nối cũ và đánh dấu chủ động để
                        // vòng lặp nối lại ngay, không chờ backoff.
                        // Không interrupt(): không ngắt được socket read
                        // và cờ interrupt giết Thread.sleep ở vòng sau.
                        val networkKey = network.toString()
                        val shouldDisconnect =
                            NetworkReconnectPolicy.shouldDisconnectOnAvailable(
                                lastNetworkKey, networkKey
                            )
                        lastNetworkKey = networkKey
                        if (shouldDisconnect && isRunning.get()) {
                            Log.i(TAG, "Network changed, reconnecting ntfy stream immediately")
                            intentionalReconnect.set(true)
                            streamHandle.disconnect()
                        }
                    }
                }
                cm.registerDefaultNetworkCallback(cb)
                networkCallback = cb
            }
        }
    }

    /** Acquire/gia hạn WakeLock luôn kèm timeout, không giữ vô hạn. */
    private fun renewWakeLock(force: Boolean = false) {
        synchronized(wakeLockGuard) {
            // Đợt 17: đã stop thì không hồi sinh WakeLock nữa.
            if (!isRunning.get()) return
            // Đợt 24: đồng hồ đơn điệu — chỉnh giờ tường lùi không làm
            // gia hạn bị coi là chưa tới hạn rồi WakeLock hết hạn thật.
            val now = android.os.SystemClock.elapsedRealtime()
            if (!force && !WakeLockPolicy.shouldRenew(wakeLockLastRenewMs, now)) return
            runCatching {
                val lock = wakeLock ?: run {
                    val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                    pm.newWakeLock(
                        android.os.PowerManager.PARTIAL_WAKE_LOCK, "$TAG:StreamWakeLock"
                    ).apply {
                        setReferenceCounted(false)
                    }.also { wakeLock = it }
                }
                if (lock.isHeld) lock.release()
                lock.acquire(WakeLockPolicy.TIMEOUT_MS)
                wakeLockLastRenewMs = now
            }.onFailure { Log.w(TAG, "WakeLock renew failed: ${it.message}") }
        }
    }

    private fun renewWakeLockIfDue() = renewWakeLock(force = false)

    private fun releaseWakeLockAndNetworkCallback() {
        synchronized(wakeLockGuard) {
            runCatching {
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
            }
            wakeLock = null
            wakeLockLastRenewMs = 0L
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            networkCallback?.let { cb ->
                runCatching {
                    val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                    cm.unregisterNetworkCallback(cb)
                }
            }
        }
        networkCallback = null
        // Đăng ký lại callback lần sau: onAvailable đầu tiên lại là báo
        // mạng hiện tại, không phải đổi mạng.
        lastNetworkKey = null
    }

    /**
     * Ngủ backoff giữa hai lần nối lại. InterruptedException không giết vòng lặp
     * khi service vẫn đang chạy (cờ interrupt tự xóa khi exception ném ra).
     */
    private fun sleepBackoff(ms: Long) {
        // Đợt 15: ngủ theo khúc ngắn để đổi mạng giữa lúc backoff đánh
        // thức vòng lặp nối lại ngay thay vì chờ hết 2-30s. Cờ chủ động
        // được tiêu thụ ở đây vì lần nối lại sắp tới chính là lần đó.
        var remainingMs = ms
        while (remainingMs > 0L && isRunning.get()) {
            if (intentionalReconnect.getAndSet(false)) {
                Log.i(TAG, "Network changed during backoff, reconnecting immediately")
                return
            }
            val chunkMs = minOf(remainingMs, 100L)
            try {
                Thread.sleep(chunkMs)
            } catch (_: InterruptedException) {
                Log.d(TAG, "Backoff sleep interrupted; isRunning=${isRunning.get()}")
                return
            }
            remainingMs -= chunkMs
        }
    }

    private fun stopListening() {
        isRunning.set(false)
        streamGeneration++
        notifHandler.removeCallbacks(refreshNotifRunnable)
        releaseWakeLockAndNetworkCallback()
        // Ngắt socket để read đang block thoát ngay; interrupt chỉ là phụ trợ.
        streamHandle.disconnect()
        try {
            listenerThread?.interrupt()
        } catch (_: Exception) {}
        listenerThread = null
    }

    override fun onDestroy() {
        super.onDestroy()
        stopListening()
        try {
            audioPlayer.shutdown()
            ttsPlayer?.shutdown()
            overlayController?.removeTier1Banner()
            overlayController?.removeTier2DetailCard()
            overlayController?.removeMessengerOverlay()
        } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Dịch vụ chạy ngầm",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Giữ kết nối nhận giao dịch trong nền"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildRecentSummaryNotification(): Notification {
        val nowMs = System.currentTimeMillis()
        val oneHourMs = 60L * 60L * 1000L
        val recent = runCatching {
            inboxRepo.getRecentEvents(10, realOnly = true)
                .filter { ev -> (nowMs - ev.observedAt) in 0L..oneHourMs }
                .take(2)
        }.getOrDefault(emptyList())

        val lines = recent.map { ev ->
            val amountStr = com.bridgenotibank.app.util.CurrencyUtils.formatVnd(ev.amountMinor)
            val minsAgo = ((nowMs - ev.observedAt).coerceAtLeast(0L)) / 60_000L
            val timeStr = if (minsAgo < 1L) "vừa xong" else "$minsAgo phút trước"
            "Đã nhận +$amountStr từ ${ev.bankLabel} • $timeStr"
        }

        val summaryText = lines.firstOrNull() ?: "Chưa có giao dịch mới nào được update"
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.bridgenotibank.app.R.drawable.ic_bell)
            .setContentTitle("BridgeNotiBank")
            .setContentText(summaryText)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setOngoing(true)

        if (lines.size >= 2) {
            val style = NotificationCompat.InboxStyle()
            lines.forEach { style.addLine(it) }
            builder.setStyle(style)
        }
        return builder.build()
    }

    private fun updateRecentSummaryNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildRecentSummaryNotification())
    }

    private fun buildForegroundNotification(status: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.bridgenotibank.app.R.drawable.ic_bell)
            .setContentTitle("BridgeNotiBank")
            .setContentText(status)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(status: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildForegroundNotification(status))
    }

    companion object {
        private const val TAG = "NtfyReceiverService"
        private const val CHANNEL_ID = "bridgenotibank_ntfy_bg_v2"
        private const val NOTIFICATION_ID = 7771
        private const val DEAD_LETTER_CHANNEL_ID = "bridgenotibank_dead_letter_v1"
        private const val DEAD_LETTER_NOTIFICATION_ID = 7772
        private const val DECRYPT_FAILURE_NOTIFICATION_ID = 7773

        const val ACTION_START = "com.bridgenotibank.app.sync.START_NTFY_RECEIVER"
        const val ACTION_STOP = "com.bridgenotibank.app.sync.STOP_NTFY_RECEIVER"

        fun startService(context: Context) {
            val intent = Intent(context, NtfyReceiverService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, NtfyReceiverService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
