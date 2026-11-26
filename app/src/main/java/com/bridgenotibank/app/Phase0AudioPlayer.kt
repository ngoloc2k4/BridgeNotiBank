package com.bridgenotibank.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class Phase0AudioPlayer {
    private val audioExecutor = Executors.newSingleThreadExecutor()
    private val pcmSamples: ShortArray by lazy { synthesizeTingTingChime() }
    private var activeTrack: AudioTrack? = null

    fun playTingTing(useAlarmStream: Boolean) {
        audioExecutor.execute {
            runCatching {
                activeTrack?.let { prev ->
                    runCatching { prev.stop() }
                    runCatching { prev.release() }
                }
                val usage = if (useAlarmStream) {
                    AudioAttributes.USAGE_ALARM
                } else {
                    AudioAttributes.USAGE_NOTIFICATION
                }
                val attrs = AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()

                val track = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(pcmSamples.size * 2)
                    .build()
                track.write(pcmSamples, 0, pcmSamples.size)
                track.play()
                activeTrack = track
            }
        }
    }

    private fun synthesizeTingTingChime(): ShortArray {
        val totalSamples = (SAMPLE_RATE * 0.42).toInt()
        val samples = ShortArray(totalSamples)
        val split = (SAMPLE_RATE * 0.16).toInt()
        for (i in 0 until totalSamples) {
            val isSecondNote = i >= split
            val t = (if (isSecondNote) i - split else i).toDouble() / SAMPLE_RATE
            val freq = if (isSecondNote) 1174.66 else 880.0 // A5 -> D6 chime
            val env = exp(-t * 14.0)
            val value = sin(2.0 * PI * freq * t) * env * 0.65
            samples[i] = (value * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return samples
    }

    companion object {
        private const val SAMPLE_RATE = 22050
    }
}
