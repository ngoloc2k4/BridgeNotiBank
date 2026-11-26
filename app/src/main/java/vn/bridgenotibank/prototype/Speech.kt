package vn.bridgenotibank.prototype
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.util.ArrayDeque
import java.util.Locale

/** TTS is never created for POS. Queue is finite and independent of event storage/delivery. */
object Speech {
    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var ready = false
    private var serial = 0L
    private var outstanding = 0
    private val queue = ArrayDeque<String>()
    fun present(app: BridgeApp, event: BridgeEvent, epoch: Long) {
        main.post { app.modes.runIf(epoch) {
            val mode = app.modes.mode()
            if (System.currentTimeMillis() - event.acceptedAt > 120_000) return@runIf
            if (app.settings.getBoolean("sound_${mode.name}", true)) Chime.play()
            if (mode == Mode.POS || !app.settings.getBoolean("tts_${mode.name}", false)) return@runIf
            if (queue.size + outstanding < 5) queue.add("${event.bankLabel}. ${if (event.direction == "credit") "Nhận" else "Chi"} ${event.displayAmount()}")
            if (engine == null) {
                val expected = serial
                engine = TextToSpeech(app) { status -> main.post {
                    if (serial != expected || !app.modes.active(epoch)) return@post
                    ready = status == TextToSpeech.SUCCESS
                    if (ready) { engine?.language = Locale.forLanguageTag("vi-VN")
                        engine?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                            override fun onStart(id: String?) {}
                            override fun onDone(id: String?) { main.post { if (serial == expected) outstanding = (outstanding - 1).coerceAtLeast(0) } }
                            @Deprecated("Legacy TTS callback") override fun onError(id: String?) { onDone(id) }
                        }); drain() } else stop()
                } }
            } else drain()
        } }
    }
    private fun drain() {
        if (!ready) return
        while (queue.isNotEmpty()) { outstanding++; engine?.speak(queue.poll(), TextToSpeech.QUEUE_ADD, null, "bridge-$serial-$outstanding") }
        // No idle resident speech engine; finite session avoids a background TTS resource leak.
        main.removeCallbacks(shutdown); main.postDelayed(shutdown, 45_000)
    }
    private val shutdown = Runnable { stop() }
    fun stop() { serial++; main.removeCallbacks(shutdown); queue.clear(); outstanding = 0; ready = false; engine?.stop(); engine?.shutdown(); engine = null }
}
