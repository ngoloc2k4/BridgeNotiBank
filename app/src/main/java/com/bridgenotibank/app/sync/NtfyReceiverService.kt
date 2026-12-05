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
    private var activeTopic: String = ""
    private var activeKey: String = ""
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private val notifHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val refreshNotifRunnable = object : Runnable {
        override fun run() {
            if (isRunning.get()) {
                updateRecentSummaryNotification()
                notifHandler.postDelayed(this, 60_000L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        configStore = AppConfigStore(this)
        dbHelper = BridgeDatabaseHelper(this)
        configStore.syncRuntimeConfigToDb(dbHelper)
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
            ttsPlayer = ttsPlayer,
            modeProvider = { configStore.activeMode },
            notificationPoster = { event -> overlayController?.postFallbackNotification(event, silent = false) },
            silentNotificationPoster = { event -> overlayController?.postFallbackNotification(event, silent = true) }
        )

        posCoordinator = PosCoordinator(
            inboxRepo = inboxRepo,
            quietHoursScheduler = quietHoursScheduler,
            dbHelper = dbHelper,
            audioPlayer = audioPlayer,
            overlayController = overlayController,
            notificationFallback = { event -> overlayController?.postFallbackNotification(event, silent = false) },
            silentNotificationFallback = { event -> overlayController?.postFallbackNotification(event, silent = true) }
        )

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildRecentSummaryNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopListening()
            stopSelf()
            return START_NOT_STICKY
        }

        val currentTopic = configStore.ntfyChannelTopic.trim()
        val currentKey = configStore.ntfyAesKey.trim()
        if (isRunning.get() && (currentTopic != activeTopic || currentKey != activeKey)) {
            stopListening()
        }

        if (!isRunning.get()) {
            startListening()
        }
        return START_STICKY
    }

    private fun startListening() {
        if (isRunning.compareAndSet(false, true)) {
            val serverUrl = configStore.ntfyServerUrl.ifBlank { NtfyClient.DEFAULT_SERVER_URL }
            val channelTopic = configStore.ntfyChannelTopic.trim()
            val aesKeyBase64 = configStore.ntfyAesKey.trim()

            if (channelTopic.isBlank() || aesKeyBase64.isBlank()) {
                Log.w(TAG, "ntfyChannelTopic or ntfyAesKey is blank. Pairing required before starting listener.")
                isRunning.set(false)
                updateNotification("Chưa ghép nối máy chính")
                return
            }

            activeTopic = channelTopic
            activeKey = aesKeyBase64
            acquireWakeLockAndNetworkCallback()
            updateRecentSummaryNotification()
            notifHandler.removeCallbacks(refreshNotifRunnable)
            notifHandler.postDelayed(refreshNotifRunnable, 60_000L)

            listenerThread = Thread({
                var backoffMs = 2000L
                val keyBytes = try {
                    Base64Compat.decode(aesKeyBase64)
                } catch (e: Exception) {
                    Log.e(TAG, "Invalid AES key in storage", e)
                    isRunning.set(false)
                    return@Thread
                }

                while (isRunning.get()) {
                    try {
                        val lastSyncId = configStore.ntfyLastSyncId.takeIf { it.isNotBlank() }
                        Log.d(TAG, "Subscribing to ntfy stream (hasSince=${lastSyncId != null})...")

                        NtfyClient.subscribeJsonStream(
                            baseUrl = serverUrl,
                            topic = channelTopic,
                            since = lastSyncId,
                            isCancelled = { !isRunning.get() }
                        ) { msg ->
                            if (!isRunning.get()) return@subscribeJsonStream false

                            // Reset backoff on successful receipt
                            backoffMs = 2000L

                            if (msg.event == "message" && !msg.message.isNullOrBlank()) {
                                handleEncryptedMessage(msg, keyBytes)
                            }
                            true
                        }
                    } catch (e: Exception) {
                        if (isRunning.get()) {
                            Log.w(TAG, "ntfy subscription disconnected: ${e.message}. Reconnecting in ${backoffMs}ms...")
                            try {
                                Thread.sleep(backoffMs)
                                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                    }
                }
            }, "NtfyReceiverStreamThread")
            listenerThread?.isDaemon = true
            listenerThread?.start()
        }
    }

    private fun handleEncryptedMessage(msg: NtfyMessage, keyBytes: ByteArray) {
        val obj = try {
            val cipherText = msg.message ?: return
            val plainText = CryptoHelper.decrypt(cipherText, keyBytes)
            JSONObject(plainText)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decrypt incoming transaction: ${e.message}")
            return
        }

        try {
            val eventId = obj.optString("eventId", "NTFY-${msg.id.ifBlank { UUID.randomUUID().toString().take(8) }}")
            val bank = obj.optString("bank", "Ngân Hàng")
            val amountMinor = obj.optLong("amountMinor", 0L)
            if (amountMinor <= 0L) {
                Log.w(TAG, "Ignoring non-positive amountMinor ($amountMinor) for eventId=$eventId")
                return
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
                senderId = "SENDER-NTFY",
                sourcePackage = sourcePkg,
                bankLabel = bank,
                amountMinor = amountMinor,
                accountMasked = "***",
                memo = memo,
                observedAt = timestamp,
                acceptedAt = System.currentTimeMillis(),
                persistedAt = System.currentTimeMillis()
            )

            configStore.syncRuntimeConfigToDb(dbHelper)
            val isAlerted = if (configStore.activeMode == AppMode.POS) {
                val res = posCoordinator?.processEvent(inboxEvent)
                Log.i(TAG, "POS processEvent(eventId=$eventId) -> $res")
                val alerted = res is com.bridgenotibank.app.pos.PosEventResult.Alerted
                if (alerted && configStore.ttsEnabled) {
                    if (ttsPlayer == null) {
                        ttsPlayer = ReceiverTtsPlayer(this)
                    }
                    val spoken = com.bridgenotibank.app.audio.VietnameseCurrencySpeller.toSpokenWords(amountMinor)
                    ttsPlayer?.speakDirect(bank, spoken, configStore.useAlarmAudio)
                }
                alerted
            } else {
                if (ttsPlayer == null) {
                    ttsPlayer = ReceiverTtsPlayer(this)
                    receiverCoordinator = ReceiverCoordinator(
                        inboxRepo = inboxRepo,
                        quietHoursScheduler = quietHoursScheduler,
                        dbHelper = dbHelper,
                        audioPlayer = audioPlayer,
                        ttsPlayer = ttsPlayer,
                        modeProvider = { configStore.activeMode },
                        notificationPoster = { event -> overlayController?.postFallbackNotification(event, silent = false) },
                        silentNotificationPoster = { event -> overlayController?.postFallbackNotification(event, silent = true) }
                    )
                }
                val res = receiverCoordinator?.processEvent(inboxEvent)
                Log.i(TAG, "RECEIVER processEvent(eventId=$eventId) -> $res")
                res is com.bridgenotibank.app.receiver.ReceiverEventResult.Alerted
            }

            // When app is in background & overlay enabled, pop up floating window and auto-collapse after 5s
            if (isAlerted &&
                configStore.overlayEnabled &&
                !AppConfigStore.isAppInForeground &&
                overlayController?.canDrawOverlays() == true
            ) {
                overlayController?.showNewTransactionPopup(inboxEvent) {
                    audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio)
                }
            }

            // Save last msg id to avoid duplicate catch-up
            if (msg.id.isNotBlank()) {
                configStore.ntfyLastSyncId = msg.id
            }

            updateRecentSummaryNotification()

            // Broadcast so MainActivity UI reflects transaction instantly
            val broadcastIntent = Intent(BankNotificationListenerService.ACTION_NEW_TRANSACTION).apply {
                putExtra(BankNotificationListenerService.EXTRA_AMOUNT, amountMinor)
                putExtra(BankNotificationListenerService.EXTRA_BANK, bank)
                putExtra(BankNotificationListenerService.EXTRA_MEMO, memo)
                putExtra(BankNotificationListenerService.EXTRA_TX_ID, txId)
                setPackage(packageName)
            }
            sendBroadcast(broadcastIntent)

            Log.d(TAG, "Processed incoming transaction (eventId=$eventId)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process decrypted transaction: ${e.message}", e)
        }
    }

    private fun acquireWakeLockAndNetworkCallback() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "$TAG:StreamWakeLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } else if (wakeLock?.isHeld == false) {
                wakeLock?.acquire()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && networkCallback == null) {
            runCatching {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        // Wake stream thread immediately when switching Wi-Fi <-> 4G
                        if (isRunning.get()) {
                            runCatching { listenerThread?.interrupt() }
                        }
                    }
                }
                cm.registerDefaultNetworkCallback(cb)
                networkCallback = cb
            }
        }
    }

    private fun releaseWakeLockAndNetworkCallback() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            networkCallback?.let { cb ->
                runCatching {
                    val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                    cm.unregisterNetworkCallback(cb)
                }
            }
        }
        networkCallback = null
    }

    private fun stopListening() {
        isRunning.set(false)
        notifHandler.removeCallbacks(refreshNotifRunnable)
        releaseWakeLockAndNetworkCallback()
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
            inboxRepo.getRecentEvents(10)
                .filter { ev ->
                    ev.senderId != "DEMO-STATION" &&
                        ev.sourcePackage != "com.bank.demo" &&
                        (nowMs - ev.observedAt) in 0L..oneHourMs
                }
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
