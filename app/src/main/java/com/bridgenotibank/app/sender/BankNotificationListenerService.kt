package com.bridgenotibank.app.sender

import android.app.Notification
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.bridgenotibank.app.AppConfigStore
import com.bridgenotibank.app.WorkerTelegramClient
import com.bridgenotibank.app.audio.AppTtsPlayer
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import com.bridgenotibank.app.sync.NtfyClient
import com.bridgenotibank.app.webhook.AppWebhookClient
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Android NotificationListenerService for intercepting bank notifications,
 * extracting transactions, playing TingTing chime / TTS, and forwarding to Telegram & Cloudflare Worker.
 */
class BankNotificationListenerService : NotificationListenerService() {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var inboxRepository: InboxRepository
    private lateinit var outboxRepository: OutboxRepository
    private lateinit var dedupeStore: SenderDedupeStore
    private lateinit var configStore: AppConfigStore
    private val mainHandler = Handler(Looper.getMainLooper())
    private var audioPlayer: TingTingAudioPlayer? = null
    private var ttsPlayer: AppTtsPlayer? = null
    private val ntfyExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate() {
        super.onCreate()
        dbHelper = BridgeDatabaseHelper(applicationContext)
        inboxRepository = InboxRepository(dbHelper)
        outboxRepository = OutboxRepository(dbHelper)
        dedupeStore = SenderDedupeStore(dbHelper)
        configStore = AppConfigStore(applicationContext)
        audioPlayer = TingTingAudioPlayer()
        ttsPlayer = AppTtsPlayer(applicationContext)
        Log.i(TAG, "BankNotificationListenerService created")
    }

    override fun onDestroy() {
        super.onDestroy()
        ntfyExecutor.shutdownNow()
        audioPlayer?.shutdown()
        ttsPlayer?.shutdown()
        audioPlayer = null
        ttsPlayer = null
        Log.i(TAG, "BankNotificationListenerService destroyed")
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "BankNotificationListenerService connected to NotificationManager")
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
                nowMs = now
            )
            if (claim is DedupeClaim.Duplicate) {
                Log.i(TAG, "Duplicate suppressed (${claim.reason}) eventId=${claim.eventId}")
                return
            }
            claim as DedupeClaim.New
            val eventId = claim.eventId
            // Outbox dedupe_key phải duy nhất theo occurrence, nếu không giao dịch
            // giống hệt sau cửa sổ 5 phút sẽ bị UNIQUE chặn ở outbox.
            val outboxDedupeKey =
                if (claim.occurrence <= 1) claim.dedupeKey else "${claim.dedupeKey}#${claim.occurrence}"

            // 3. Persist to Inbox / Outbox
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

            val senderId = configStore.deviceId.ifBlank { "SENDER-STATION" }
            val outboxEvent = OutboxEvent(
                eventId = eventId,
                senderId = senderId,
                sourcePackage = packageName,
                bankLabel = parsed.bankLabel,
                direction = "credit",
                amountMinor = parsed.amountMinor,
                currency = "VND",
                scale = 0,
                accountMasked = "***",
                memo = parsed.memo,
                observedAt = now,
                occurredAt = sbn.postTime,
                ruleVersion = 1,
                dedupeKey = outboxDedupeKey,
                createdAt = now
            )
            outboxRepository.enqueue(outboxEvent)
            if (configStore.workerUrl.isNotBlank() && configStore.workerToken.isNotBlank()) {
                OutboxWorker.enqueue(
                    context = applicationContext,
                    workerUrl = configStore.workerUrl,
                    bearerToken = configStore.workerToken,
                    senderId = senderId
                )
            }

            // 4. Play TingTing & Vietnamese TTS announcement
            mainHandler.post {
                announceTransaction(parsed.amountMinor, parsed.bankLabel)
            }

            // 5. Send to Telegram with custom formatted template
            forwardToTelegramIfEnabled(parsed, now)

            // 6. Forward to Custom Webhook if configured
            forwardToWebhookIfEnabled(parsed, now, eventId)

            // 7. Forward encrypted transaction to ntfy P2P channel using the same eventId
            forwardToNtfyIfEnabled(parsed, packageName, now, eventId)

            // 8. Broadcast local event so MainActivity UI updates in real time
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

    private fun forwardToTelegramIfEnabled(parsed: ParsedNotification, timestampMs: Long) {
        if (!configStore.telegramEnabled) return

        val botToken = configStore.telegramBotToken.trim()
        val chatId = configStore.telegramTargetUserId.trim()
        val topicId = configStore.telegramTopicId.trim().takeIf { it.isNotBlank() }

        if (botToken.isBlank() || chatId.isBlank()) {
            Log.d(TAG, "Telegram forwarding skipped: missing bot token or target chat ID")
            return
        }

        val timeFormatter = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault())
        val formattedTime = timeFormatter.format(Date(timestampMs))
        val formattedAmount = BankNotificationParser.formatVnd(parsed.amountMinor)

        val formattedMessage = configStore.formatTelegramMessage(
            amount = formattedAmount,
            bank = parsed.bankLabel,
            memo = parsed.memo,
            txId = parsed.txId.ifBlank { "—" },
            time = formattedTime
        )

        WorkerTelegramClient.sendDirectTelegramTest(
            botToken = botToken,
            targetChatId = chatId,
            topicId = topicId,
            text = formattedMessage
        ) { success, msg ->
            if (success) {
                Log.i(TAG, "Telegram notification sent successfully for ${parsed.txId}")
            } else {
                Log.w(TAG, "Telegram notification failed: $msg")
            }
        }
    }

    private fun forwardToWebhookIfEnabled(parsed: ParsedNotification, timestampMs: Long, eventId: String) {
        if (!configStore.webhookEnabled || configStore.webhookUrl.isBlank()) return
        val payload = AppWebhookClient.WebhookPayload(
            bank = parsed.bankLabel,
            amount = parsed.amountMinor,
            memo = parsed.memo,
            txId = parsed.txId.ifBlank { eventId },
            timestamp = timestampMs
        )
        AppWebhookClient.sendWebhookAsync(
            webhookUrl = configStore.webhookUrl,
            secret = configStore.webhookSecret,
            payload = payload
        ) { success, code, msg ->
            if (success) {
                Log.i(TAG, "Webhook dispatched successfully (HTTP $code) for ${parsed.txId}")
            } else {
                Log.w(TAG, "Webhook dispatch failed: $msg")
            }
        }
    }

    private fun forwardToNtfyIfEnabled(
        parsed: ParsedNotification,
        packageName: String,
        timestampMs: Long,
        eventId: String
    ) {
        if (!configStore.ntfyEnabled) return
        val channelTopic = configStore.ntfyChannelTopic.trim()
        val aesKeyBase64 = configStore.ntfyAesKey.trim()
        val serverUrl = configStore.ntfyServerUrl.ifBlank { NtfyClient.DEFAULT_SERVER_URL }

        if (channelTopic.isBlank() || aesKeyBase64.isBlank()) return

        ntfyExecutor.submit {
            try {
                val keyBytes = Base64Compat.decode(aesKeyBase64)
                val payload = JSONObject().apply {
                    put("eventId", eventId)
                    put("bank", parsed.bankLabel)
                    put("amountMinor", parsed.amountMinor)
                    put("memo", parsed.memo ?: "")
                    put("txId", parsed.txId)
                    put("timestamp", timestampMs)
                    put("sourcePackage", packageName)
                }.toString()

                val cipherText = CryptoHelper.encrypt(payload, keyBytes)

                // Giao dịch thật: bật cache để máy nhận rớt kết nối ngắn vẫn
                // lấy bù bằng since=lastSyncId (payload đã mã hóa AES-GCM).
                val result = NtfyClient.publish(
                    baseUrl = serverUrl,
                    topic = channelTopic,
                    message = cipherText,
                    noCache = false,
                    firebase = false,
                    title = null,
                    priority = 4
                )
                if (result.isSuccess) {
                    Log.d(TAG, "ntfy transaction dispatched successfully (eventId=$eventId)")
                } else {
                    Log.w(TAG, "ntfy transaction dispatch failed: ${result.exceptionOrNull()?.message}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error encrypting or forwarding to ntfy", e)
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
