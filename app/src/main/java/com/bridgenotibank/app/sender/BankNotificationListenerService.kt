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
        Thread {
            runCatching {
                val deleted = dbHelper.pruneRawNotificationsOlderThan(
                    System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
                )
                if (deleted > 0) Log.i(TAG, "Pruned $deleted raw notifications older than 7 days")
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

            // 1. Verify if package is in allowed list (strict fail-closed)
            if (!dbHelper.isPackageAllowed(packageName)) {
                return
            }

            val notification = sbn.notification ?: return
            val extras = notification.extras ?: return

            val title = extras.getString(Notification.EXTRA_TITLE).orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()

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

            val now = System.currentTimeMillis()

            // Chống trùng 3 lớp ở nguồn, claim trước khi persist/forward.
            val claim = dedupeStore.claim(
                sbnKey = sbn.key ?: "$packageName|${sbn.id}|${sbn.postTime}",
                postTime = sbn.postTime,
                packageName = packageName,
                amountMinor = parsed.amountMinor,
                memo = parsed.memo,
                txId = parsed.txId,
                nowMs = now,
                // Đợt 8: vân tay nội dung khi memo mặc định, để hai giao
                // dịch thật cùng tiền không bị dedupe lớp (c) nuốt.
                contentFingerprint = parsed.contentFingerprint
            )
            if (claim is DedupeClaim.Duplicate) {
                Log.i(TAG, "Duplicate suppressed (${claim.reason}) eventId=${claim.eventId}")
                return
            }
            claim as DedupeClaim.New
            val eventId = claim.eventId
            // 3. Persist inbox, rồi enqueue giao hàng cho kênh đang bật +
            // đã cấu hình tại thời điểm giao dịch. DeliveryWorker gửi và
            // retry trong cửa sổ 30 phút; listener không bắn trực tiếp nữa.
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
                persistedAt = now
            )
            val persisted = inboxRepository.persistEvent(inboxEvent)
            if (!persisted) {
                Log.w(TAG, "Failed or duplicate persistEvent for eventId=$eventId")
            }

            // Đợt 5: fan-out ntfy theo từng máy đang ghép (topic/khóa
            // riêng), Telegram một dòng. Kênh dùng chung cũ không còn
            // được gửi: máy chưa ghép lại v4 sẽ không có dòng nào.
            val ntfyDeviceIds = if (configStore.ntfyEnabled) {
                runCatching {
                    PairedDeviceStore(dbHelper, configStore).activeDevices().map { it.deviceId }
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val telegramReady = configStore.telegramEnabled &&
                configStore.telegramBotToken.isNotBlank() &&
                configStore.telegramTargetUserId.isNotBlank()
            var enqueued = 0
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
                telegramEnabled = telegramReady
            )) {
                if (deliveryQueue.enqueue(item)) enqueued++
            }
            if (enqueued > 0) {
                DeliveryWorker.scheduleNext(applicationContext)
            }

            // 4. Play TingTing & Vietnamese TTS announcement
            mainHandler.post {
                announceTransaction(parsed.amountMinor, parsed.bankLabel)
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

    private fun announceTransaction(amount: Long, bankLabel: String) {
        // Đợt 4: giờ im lặng Sender chỉ tắt chuông/TTS tại máy này;
        // enqueue ntfy/Telegram ở trên vẫn chạy như thường.
        val quiet = runCatching {
            com.bridgenotibank.app.receiver.QuietHoursScheduler(dbHelper)
                .isQuietNow(AppMode.SENDER, System.currentTimeMillis())
        }.getOrDefault(false)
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
                    ttsPlayer?.speakCreditPayment(amount, bankLabel, useAlarmStream = useAlarm)
                }, 450L)
            } else {
                ttsPlayer?.speakCreditPayment(amount, bankLabel, useAlarmStream = useAlarm)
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
