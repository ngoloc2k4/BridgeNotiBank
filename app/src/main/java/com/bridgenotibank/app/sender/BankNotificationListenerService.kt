package com.bridgenotibank.app.sender

import android.app.Notification
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.bridgenotibank.app.AppConfigStore
import com.bridgenotibank.app.audio.AppTtsPlayer
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import com.bridgenotibank.app.sync.PairedDeviceStore

/**
 * Android NotificationListenerService for intercepting bank notifications,
 * extracting transactions, playing TingTing chime / TTS, and enqueueing
 * delivery to ntfy + Telegram (đợt 2: không bắn trực tiếp, không Worker).
 */
class BankNotificationListenerService : NotificationListenerService() {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var inboxRepository: InboxRepository
    private lateinit var deliveryQueue: DeliveryQueueRepository
    private lateinit var dedupeStore: SenderDedupeStore
    private lateinit var configStore: AppConfigStore
    private val mainHandler = Handler(Looper.getMainLooper())
    private var audioPlayer: TingTingAudioPlayer? = null
    private var ttsPlayer: AppTtsPlayer? = null
    private val reminderRateLimiter = ReminderRateLimiter()
    // Đợt 13: nhớ (key, nội dung) đã thấy để nhận diện app đăng lại y hệt.
    private val seenNotifications = ReminderNotificationGate.SeenNotifications()

    override fun onCreate() {
        super.onCreate()
        dbHelper = BridgeDatabaseHelper(applicationContext)
        inboxRepository = InboxRepository(dbHelper)
        deliveryQueue = DeliveryQueueRepository(dbHelper)
        dedupeStore = SenderDedupeStore(dbHelper)
        configStore = AppConfigStore(applicationContext)
        audioPlayer = TingTingAudioPlayer()
        ttsPlayer = AppTtsPlayer(applicationContext)
        Log.i(TAG, "BankNotificationListenerService created")
    }

    override fun onDestroy() {
        super.onDestroy()
        audioPlayer?.shutdown()
        ttsPlayer?.shutdown()
        audioPlayer = null
        ttsPlayer = null
        Log.i(TAG, "BankNotificationListenerService destroyed")
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "BankNotificationListenerService connected to NotificationManager")
        // Đợt 3: prune raw thông báo quá 7 ngày ở nền, không chặn luồng chính.
        // Đợt 9: prune thêm khóa dedupe lớp (a) quá 30 ngày (tx:/content:
        // giữ nguyên, xem SenderDedupeStore.pruneNotificationKeys).
        Thread {
            // Đợt 20: cutoff theo giờ đã qua guard nhảy đồng hồ.
            val trustedNowMs = configStore.trustedNowMs()
            runCatching {
                val deleted = dbHelper.pruneRawNotificationsOlderThan(
                    trustedNowMs - 7L * 24 * 60 * 60 * 1000
                )
                if (deleted > 0) Log.i(TAG, "Pruned $deleted raw notifications older than 7 days")
            }
            runCatching {
                val pruned = dedupeStore.pruneNotificationKeys(
                    trustedNowMs - 30L * 24 * 60 * 60 * 1000
                )
                if (pruned > 0) Log.i(TAG, "Pruned $pruned sender_dedupe notif keys older than 30 days")
            }
        }.apply { isDaemon = true }.start()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return

        try {
            // Mode độc quyền (đợt 1): chỉ máy SENDER mới đọc thông báo ngân hàng.
            // POS/Receiver/STOPPED không persist raw, không TTS, không forward.
            if (configStore.activeMode != AppMode.SENDER) return

            val packageName = sbn.packageName ?: return

            // Đợt 11: thông báo Telegram trên máy Sender là tin nhắc lại
            // của chính bot (Telegram đăng lại tin chưa đọc, hoặc tin
            // trùng do gửi lại), KHÔNG phải giao dịch mới. Xử lý trước
            // danh sách package ngân hàng: Telegram không bao giờ được
            // parse thành giao dịch, kể cả khi lỡ thêm vào danh sách
            // cho phép. Khớp duy nhất một giao dịch cũ thì chỉ đọc lại
            // chuông/TTS; không cộng thêm, không ghi inbox, không
            // forward ntfy/Telegram lần nữa.
            if (TelegramReminder.isTelegramPackage(packageName)) {
                handleTelegramReminder(sbn)
                return
            }

            // 1. Verify if package is in allowed list (strict fail-closed)
            if (!dbHelper.isPackageAllowed(packageName)) {
                return
            }

            val notification = sbn.notification ?: return
            val extras = notification.extras ?: return

            val title = extras.getString(Notification.EXTRA_TITLE).orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            // Đợt 9: thông báo InboxStyle không có BIG_TEXT thì nội dung
            // thật nằm ở TEXT_LINES; chỉ dùng làm fallback khi bigText
            // trống nên không đổi parse của thông báo đã đọc được.
            val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.map { it?.toString().orEmpty() }
                .orEmpty()
            val bigText = NotificationTextFallback.resolveBigText(
                extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty(),
                textLines
            )

            // Đợt 13: thông báo nhắc lại của MỌI app trên Sender thì im
            // lặng hoàn toàn: không gửi đi, không chuông/TTS, không ghi
            // giao dịch mới. (Telegram khớp mã nhắc đã xử lý ở trên và
            // vẫn đọc lại giao dịch cũ theo đợt 11.)
            val sbnKey = sbn.key ?: "$packageName|${sbn.id}|${sbn.postTime}"
            val contentFingerprint = "$title\n$text\n$bigText".hashCode().toString()
            val reminderSignals = ReminderNotificationGate.Signals(
                category = notification.category,
                isGroupSummary =
                    notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
                onlyAlertOnce =
                    notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0,
                title = title,
                text = text.ifBlank { bigText },
                whenMs = notification.`when`,
                postTimeMs = sbn.postTime,
                // Đợt 22: chỉ kiểm tra, CHƯA ghi nhớ — ghi nhớ sau khi
                // claim xong (xem dưới) để lỗi trước claim còn đường
                // hồi phục bằng re-post, không bị cổng nhắc lại chặn.
                sameKeySameContentSeen =
                    seenNotifications.hasSeen(sbnKey, contentFingerprint)
            )
            val selfDeclared = ReminderNotificationGate.selfDeclaredReminder(reminderSignals)
            if (selfDeclared is ReminderNotificationGate.Verdict.Block) {
                Log.i(TAG, "Bỏ qua thông báo nhắc lại từ $packageName: ${selfDeclared.reason}")
                return
            }

            // 2. Fail-Closed Zero-OTP Gate: reject authentication/OTP notifications without persistence or raw logging
            val fullContent = "$title\n$text\n$bigText".trim()
            val verdict = OtpGate.evaluate(fullContent)
            if (verdict is OtpGate.Verdict.Rejected) {
                Log.w(TAG, "Notification from $packageName rejected by OtpGate: ${verdict.reason}")
                return
            }

            // Save into raw_notifications table (only non-OTP notifications)
            runCatching {
                dbHelper.insertRawNotification(
                    packageName = packageName,
                    bankLabel = BankNotificationParser.resolveBankLabel(packageName, title),
                    title = title,
                    text = text,
                    bigText = bigText,
                    postTime = sbn.postTime
                )
            }

            // 3. Parse banking notification with custom regex if configured
            val customRegex = runCatching { dbHelper.getCustomRegex(packageName) }.getOrNull()
            val parsed = BankNotificationParser.parseNotification(packageName, title, text, bigText, customRegex) ?: return

            Log.d(TAG, "Matched credit event from ${parsed.bankLabel}")

            // Đợt 13: bằng chứng nhắc lại cần khớp giao dịch đã xử lý
            // (cùng ngân hàng + số tiền + memo/mã GD) kèm dấu hiệu đăng
            // lại. Giao dịch thật mới cùng tiền vẫn qua như thường.
            val matchesProcessed = runCatching {
                inboxRepository.getRecentEvents(200).any { event ->
                    event.direction == "credit" &&
                        event.senderId != "DEMO-STATION" &&
                        event.sourcePackage != "com.bank.demo" &&
                        event.amountMinor == parsed.amountMinor &&
                        event.bankLabel.equals(parsed.bankLabel, ignoreCase = true) &&
                        (event.memo.orEmpty().equals(parsed.memo, ignoreCase = true) ||
                            (parsed.txId.isNotBlank() &&
                                event.memo.orEmpty().contains(parsed.txId, ignoreCase = true)))
                }
            }.getOrDefault(false)
            val evidence = ReminderNotificationGate.evidenceReminder(
                reminderSignals, matchesProcessed
            )
            if (evidence is ReminderNotificationGate.Verdict.Block) {
                Log.i(TAG, "Bỏ qua thông báo nhắc lại từ $packageName: ${evidence.reason}")
                return
            }

            // Đợt 22: một hệ giờ duy nhất cho dedupe/hàng đợi — giờ đã
            // qua guard nhảy đồng hồ như flush/expire đợt 20. Trước đây
            // claim/createdAt/next_attempt_at đóng dấu giờ tường: đồng
            // hồ nhảy tiến làm dòng retry nằm ở tương lai theo giờ tin
            // được (worker quay vòng), nhảy lùi treo retry đúng bằng độ
            // lệch và kéo dài cửa sổ dedupe nuốt giao dịch thật.
            val now = configStore.trustedNowMs()

            // Đợt 9 [Cao]: đọc danh sách máy ghép TRƯỚC claim. Trước đây
            // activeDevices() lỗi bị runCatching thành rỗng sau khi claim
            // đã commit -> giao dịch không có dòng ntfy nào mà re-post bị
            // dedupe chặn, mất hẳn. Nay lỗi đọc thì KHÔNG claim, không
            // persist/forward: thông báo còn xử lý lại được khi ngân hàng
            // re-post/update (cùng DB nên lỗi đọc thường cũng là lỗi ghi).
            // Đợt 5: fan-out ntfy theo từng máy đang ghép (topic/khóa
            // riêng), Telegram một dòng. Kênh dùng chung cũ không còn
            // được gửi: máy chưa ghép lại v4 sẽ không có dòng nào.
            val ntfyDeviceIds: List<String> = if (configStore.ntfyEnabled) {
                try {
                    PairedDeviceStore(dbHelper, configStore).activeDevices().map { it.deviceId }
                } catch (e: Exception) {
                    Log.e(TAG, "Không đọc được máy ghép, bỏ qua không claim để còn xử lý lại", e)
                    return
                }
            } else {
                emptyList()
            }
            val telegramReady = configStore.telegramEnabled &&
                configStore.telegramBotToken.isNotBlank() &&
                configStore.telegramTargetUserId.isNotBlank()

            // Chống trùng 3 lớp ở nguồn. Đợt 9: claim + persist inbox +
            // enqueue giao hàng trong MỘT transaction (claimAndPersist):
            // process chết/enqueue lỗi thì rollback cả claim, không mất
            // giao dịch. DeliveryWorker gửi và retry trong cửa sổ 30
            // phút; listener không bắn trực tiếp.
            var enqueued = 0
            val claim = dedupeStore.claimAndPersist(
                sbnKey = sbnKey,
                postTime = sbn.postTime,
                packageName = packageName,
                amountMinor = parsed.amountMinor,
                memo = parsed.memo,
                txId = parsed.txId,
                nowMs = now,
                // Đợt 8: vân tay nội dung khi memo mặc định, để hai giao
                // dịch thật cùng tiền không bị dedupe lớp (c) nuốt.
                contentFingerprint = parsed.contentFingerprint
            ) { eventId ->
                val inboxEvent = InboxEvent(
                    recipientId = configStore.deviceId.ifBlank { "LOCAL-DEVICE" },
                    eventId = eventId,
                    serverSequence = now,
                    senderId = configStore.deviceId.ifBlank { "SENDER-STATION" },
                    sourcePackage = packageName,
                    bankLabel = parsed.bankLabel,
                    amountMinor = parsed.amountMinor,
                    accountMasked = "***",
                    memo = parsed.memo,
                    observedAt = now,
                    acceptedAt = now,
                    persistedAt = now,
                    // Đợt 25: dòng local phía Sender đã xử lý tại chỗ,
                    // không phải chờ alert phía nhận; đánh dấu đã alert
                    // để đổi mode/replay không chuông lại giao dịch này.
                    alertedAt = now
                )
                val persisted = inboxRepository.persistEvent(inboxEvent)
                if (!persisted) {
                    Log.w(TAG, "Failed or duplicate persistEvent for eventId=$eventId")
                }
                for (item in DeliveryFanOut.itemsFor(
                    eventId = eventId,
                    createdAt = now,
                    bankLabel = parsed.bankLabel,
                    amountMinor = parsed.amountMinor,
                    memo = parsed.memo,
                    txId = parsed.txId,
                    timestampMs = now,
                    sourcePackage = packageName,
                    ntfyDeviceIds = ntfyDeviceIds,
                    telegramEnabled = telegramReady,
                    // Đợt 15: kênh bật mà không đích -> dòng FAILED hiển
                    // lý do trong cùng transaction, không mất im lặng.
                    ntfyChannelEnabled = configStore.ntfyEnabled,
                    telegramChannelEnabled = configStore.telegramEnabled
                )) {
                    // Chỉ dòng PENDING mới cần hẹn worker; dòng FAILED
                    // "không đích" đã là trạng thái cuối hiển thị được.
                    if (deliveryQueue.enqueue(item) &&
                        item.status == DeliveryStatus.PENDING
                    ) {
                        enqueued++
                    }
                }
            }
            // Đợt 22: claim đã xong (New hoặc Duplicate đều là đã xử
            // lý) mới ghi nhớ cho cổng nhắc lại; mọi đường return/throw
            // trước đây không ghi nhớ nên re-post còn xử lý lại được.
            seenNotifications.remember(sbnKey, contentFingerprint)
            if (claim is DedupeClaim.Duplicate) {
                Log.i(TAG, "Duplicate suppressed (${claim.reason}) eventId=${claim.eventId}")
                return
            }
            if (enqueued > 0) {
                // Đợt 22: lỗi hẹn worker không được nuốt chuông/TTS +
                // broadcast của giao dịch vừa enqueue thành công.
                runCatching { DeliveryWorker.scheduleNext(applicationContext) }
                    .onFailure { Log.w(TAG, "Hẹn DeliveryWorker lỗi: ${it.message}") }
            }

            // 4. Play TingTing & Vietnamese TTS announcement
            mainHandler.post {
                announceTransaction(parsed.amountMinor, parsed.bankLabel, parsed.memo, now)
            }

            // 5. Broadcast local event so MainActivity UI updates in real time
            val broadcastIntent = Intent(ACTION_NEW_TRANSACTION).apply {
                putExtra(EXTRA_AMOUNT, parsed.amountMinor)
                putExtra(EXTRA_BANK, parsed.bankLabel)
                putExtra(EXTRA_MEMO, parsed.memo)
                putExtra(EXTRA_TX_ID, parsed.txId.ifBlank { "—" })
                setPackage(applicationContext.packageName)
            }
            sendBroadcast(broadcastIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Unhandled error in onNotificationPosted", e)
        }
    }

    /**
     * Đợt 11: tin Telegram trùng/nhắc lại trên máy Sender. Chỉ đọc lại
     * giao dịch cũ khi khớp duy nhất; mọi trường hợp còn lại bỏ qua
     * lặng lẽ. Không insert/count/forward ở đây — giao dịch thật mới
     * (kể cả cùng số tiền) vẫn đi đường ngân hàng như thường.
     */
    private fun handleTelegramReminder(sbn: StatusBarNotification) {
        if (!configStore.telegramEnabled) return
        val extras = sbn.notification?.extras ?: return
        val title = extras.getString(Notification.EXTRA_TITLE).orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.map { it?.toString().orEmpty() }
            .orEmpty()
        val bigText = NotificationTextFallback.resolveBigText(
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty(),
            textLines
        )
        val fullContent = "$title\n$text\n$bigText".trim()
        if (fullContent.isBlank()) return

        val candidates = runCatching {
            inboxRepository.getRecentEvents(200)
                .filter {
                    it.direction == "credit" &&
                        it.senderId != "DEMO-STATION" &&
                        it.sourcePackage != "com.bank.demo"
                }
                .map {
                    TelegramReminder.Candidate(
                        eventId = it.eventId,
                        amountMinor = it.amountMinor,
                        memo = it.memo,
                        bankLabel = it.bankLabel,
                        observedAt = it.observedAt
                    )
                }
        }.getOrElse {
            Log.w(TAG, "Không đọc được inbox để khớp tin Telegram nhắc lại", it)
            return
        }

        when (val decision = TelegramReminder.decide(
            text = fullContent,
            candidates = candidates,
            // Đợt 22: observedAt nay theo giờ tin được nên mốc so cũng vậy.
            nowMs = configStore.trustedNowMs(),
            quietHours = isSenderQuiet(),
            rateLimiter = reminderRateLimiter
        )) {
            is TelegramReminder.Decision.Replay -> {
                Log.i(
                    TAG,
                    "Telegram nhắc lại giao dịch cũ ${decision.candidate.eventId}: " +
                        "chỉ đọc lại, không cộng thêm"
                )
                mainHandler.post {
                    announceTransaction(
                        decision.candidate.amountMinor,
                        decision.candidate.bankLabel,
                        decision.candidate.memo,
                        decision.candidate.observedAt
                    )
                }
            }
            is TelegramReminder.Decision.Suppress ->
                Log.i(TAG, "Bỏ qua thông báo Telegram: ${decision.reason}")
        }
    }

    private fun isSenderQuiet(): Boolean = runCatching {
        com.bridgenotibank.app.receiver.QuietHoursScheduler(dbHelper)
            .isQuietNow(AppMode.SENDER, System.currentTimeMillis())
    }.getOrDefault(false)

    private fun announceTransaction(
        amount: Long,
        bankLabel: String,
        memo: String? = null,
        timeMs: Long = System.currentTimeMillis()
    ) {
        // Đợt 4: giờ im lặng Sender chỉ tắt chuông/TTS tại máy này;
        // enqueue ntfy/Telegram ở trên vẫn chạy như thường.
        val quiet = isSenderQuiet()
        if (quiet) {
            Log.i(TAG, "Quiet hours (SENDER): bỏ chuông/TTS tại máy, vẫn forward")
            return
        }
        val playChime = configStore.tingtingEnabled
        val playTts = configStore.ttsEnabled

        val useAlarm = configStore.useAlarmAudio
        if (playChime) {
            audioPlayer?.playRaw(useAlarmStream = useAlarm)
        }
        if (playTts) {
            if (playChime) {
                mainHandler.postDelayed({
                    ttsPlayer?.speakCreditPayment(amount, bankLabel, useAlarmStream = useAlarm, memo = memo, timeMs = timeMs)
                }, 450L)
            } else {
                ttsPlayer?.speakCreditPayment(amount, bankLabel, useAlarmStream = useAlarm, memo = memo, timeMs = timeMs)
            }
        }
    }

    companion object {
        private const val TAG = "BankNotiListener"
        const val ACTION_NEW_TRANSACTION = "com.bridgenotibank.app.NEW_TRANSACTION"
        const val EXTRA_AMOUNT = "extra_amount"
        const val EXTRA_BANK = "extra_bank"
        const val EXTRA_MEMO = "extra_memo"
        const val EXTRA_TX_ID = "extra_tx_id"
    }
}
