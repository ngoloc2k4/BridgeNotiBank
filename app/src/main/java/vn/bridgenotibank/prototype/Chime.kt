package vn.bridgenotibank.prototype

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/** Short local tone; never initializes a TTS engine. Burst calls coalesce. */
object Chime {
    private val handler = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null
    fun play() {
        handler.post {
            if (tone != null) return@post
            try {
                tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70).also { it.startTone(ToneGenerator.TONE_PROP_ACK, 180) }
                handler.postDelayed({ stop() }, 300)
            } catch (_: RuntimeException) { stop() }
        }
    }
    fun stop() { tone?.release(); tone = null }
}
