package com.bridgenotibank.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Đợt 4: AudioFocus dùng chung cho TTS Sender/Receiver/POS.
 * Request có listener thật, kiểm tra kết quả, abandon khi đọc xong/lỗi/dừng.
 * API 26+ dùng AudioFocusRequest, máy cũ dùng API legacy với cùng listener.
 */
class AudioFocusController(context: Context) {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var legacyStreamType: Int = AudioManager.STREAM_MUSIC
    @Volatile private var held: Boolean = false

    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        Log.d(TAG, "Audio focus change: $change")
        if (change == AudioManager.AUDIOFOCUS_LOSS) held = false
    }

    /** Trả true nếu được cấp focus; false thì vẫn đọc nhưng có log rõ. */
    fun request(useAlarmStream: Boolean): Boolean {
        val am = audioManager ?: return false
        val streamType = if (useAlarmStream) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        val usage = if (useAlarmStream) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        val result = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(usage)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(listener)
                    .setWillPauseWhenDucked(false)
                    .build()
                focusRequest = req
                am.requestAudioFocus(req)
            } else {
                legacyStreamType = streamType
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    listener, streamType,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        }.getOrElse {
            Log.w(TAG, "requestAudioFocus failed: ${it.message}")
            AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }
        held = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!held) Log.w(TAG, "Audio focus not granted (result=$result), speaking anyway")
        return held
    }

    fun abandon() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(listener)
            }
        }.onFailure { Log.w(TAG, "abandonAudioFocus failed: ${it.message}") }
        focusRequest = null
        held = false
    }

    fun isHeld(): Boolean = held

    companion object { private const val TAG = "AudioFocusController" }
}
