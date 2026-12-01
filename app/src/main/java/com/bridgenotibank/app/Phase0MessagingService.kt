package com.bridgenotibank.app

import android.content.Intent
import android.util.Log
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.pos.PosCoordinator
import com.bridgenotibank.app.pos.PosOverlayController
import com.bridgenotibank.app.receiver.QuietHoursScheduler
import com.bridgenotibank.app.receiver.ReceiverCoordinator
import com.bridgenotibank.app.receiver.ReceiverTtsPlayer
import com.bridgenotibank.app.sender.BankNotificationListenerService
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import com.bridgenotibank.app.sync.WorkerSyncClient
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class Phase0MessagingService : FirebaseMessagingService() {

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        try {
            val fcmReceivedAt = System.currentTimeMillis()
            val config = Phase0ConfigStore(applicationContext).load()
            if (config.workerUrl.isNotBlank() && config.testToken.isBlank().not()) {
                val db = Phase0DatabaseHelper(applicationContext)
                val transport = Phase0WorkerClient(config.workerUrl, config.testToken)
                val audio = Phase0AudioPlayer()
                val overlay = Phase0OverlayController(applicationContext, audio) {
                    Phase0ConfigStore(applicationContext).load().useAlarmAudio
                }
                val coordinator = Phase0SyncCoordinator(
                    deviceId = config.deviceId,
                    store = db,
                    transport = transport,
                    alertSink = overlay
                )
                coordinator.handleFcmMessage(remoteMessage.data, fcmReceivedAt = fcmReceivedAt)
                return
            }

            // Production Worker /api/v1/sync + /api/v1/ack fallback path
            val appConfig = AppConfigStore(applicationContext)
            if (appConfig.workerUrl.isBlank() || appConfig.workerToken.isBlank()) return
            if (appConfig.activeMode != AppMode.RECEIVER && appConfig.activeMode != AppMode.POS) return

            val dbHelper = BridgeDatabaseHelper(applicationContext)
            appConfig.syncRuntimeConfigToDb(dbHelper)
            val inboxRepo = InboxRepository(dbHelper)
            val recipientId = appConfig.deviceId.ifBlank { "RECEIVER-DEVICE" }
            val cursor = inboxRepo.getCursor(recipientId)
            val (nextCursor, events) = WorkerSyncClient.syncSince(
                workerUrl = appConfig.workerUrl,
                bearerToken = appConfig.workerToken,
                cursor = cursor,
                recipientId = recipientId
            )

            val quietHours = QuietHoursScheduler(dbHelper)
            val audioPlayer = TingTingAudioPlayer()
            val ttsPlayer = if (appConfig.activeMode == AppMode.RECEIVER) ReceiverTtsPlayer(applicationContext) else null
            val overlay = PosOverlayController(applicationContext, inboxRepo)
            val posCoord = PosCoordinator(inboxRepo, quietHours, dbHelper, audioPlayer, overlay)
            val recCoord = ReceiverCoordinator(inboxRepo, quietHours, dbHelper, audioPlayer, ttsPlayer) { appConfig.activeMode }

            for (event in events) {
                if (appConfig.activeMode == AppMode.POS) {
                    posCoord.processEvent(event)
                } else {
                    recCoord.processEvent(event)
                }
                val ackAt = System.currentTimeMillis()
                if (WorkerSyncClient.sendAck(
                        workerUrl = appConfig.workerUrl,
                        bearerToken = appConfig.workerToken,
                        eventId = event.eventId,
                        serverSequence = event.serverSequence,
                        fcmReceivedAt = fcmReceivedAt,
                        dbPersistedAt = event.persistedAt,
                        ackSentAt = ackAt
                    )
                ) {
                    inboxRepo.markAckSent(recipientId, event.eventId, ackAt)
                }

                val broadcastIntent = Intent(BankNotificationListenerService.ACTION_NEW_TRANSACTION).apply {
                    putExtra(BankNotificationListenerService.EXTRA_AMOUNT, event.amountMinor)
                    putExtra(BankNotificationListenerService.EXTRA_BANK, event.bankLabel)
                    putExtra(BankNotificationListenerService.EXTRA_MEMO, event.memo)
                    putExtra(BankNotificationListenerService.EXTRA_TX_ID, event.eventId)
                    setPackage(packageName)
                }
                sendBroadcast(broadcastIntent)
            }
            if (nextCursor > cursor) {
                inboxRepo.advanceCursor(recipientId, nextCursor)
            }
        } catch (e: Exception) {
            Log.e("Phase0MessagingService", "Unhandled error in onMessageReceived", e)
        }
    }

    override fun onNewToken(token: String) {
        applicationContext
            .getSharedPreferences("bridgenotibank_phase0", MODE_PRIVATE)
            .edit()
            .putString("fcm_token", token)
            .apply()

        val appConfig = AppConfigStore(applicationContext)
        if (appConfig.workerUrl.isNotBlank() && appConfig.workerToken.isNotBlank()) {
            Thread {
                WorkerSyncClient.registerFcmToken(appConfig.workerUrl, appConfig.workerToken, token)
            }.start()
        }
    }
}
