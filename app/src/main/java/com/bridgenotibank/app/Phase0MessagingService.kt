package com.bridgenotibank.app

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class Phase0MessagingService : FirebaseMessagingService() {

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        try {
            val fcmReceivedAt = System.currentTimeMillis()
            val config = Phase0ConfigStore(applicationContext).load()
            if (config.workerUrl.isBlank() || config.testToken.isBlank()) {
                return
            }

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
    }
}
