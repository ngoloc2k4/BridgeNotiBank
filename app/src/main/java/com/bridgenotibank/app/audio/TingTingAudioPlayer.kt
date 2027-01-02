package com.bridgenotibank.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.bridgenotibank.app.mode.AppMode
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class TingTingAudioPlayer {
    private val audioExecutor = Executors.newSingleThreadExecutor()
    private val pcmSamples: ShortArray by lazy { synthesizeTingTingChime() }
    private var activeTrack: AudioTrack? = null

    fun playForMode(mode: AppMode, enabledForMode: Boolean, useAlarmStream: Boolean): Boolean {
        if (mode == AppMode.STOPPED || !enabledForMode || audioExecutor.isShutdown) {
            return false
        }
        playRaw(useAlarmStream)
        return true
    }

    fun playRaw(useAlarmStream: Boolean) {
        audioExecutor.execute {
            runCatching {
                releaseActiveTrackLocked()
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
            }.onFailure { err ->
                Log.w("TingTingAudioPlayer", "AudioTrack playback failed: ${err.message}", err)
            }
        }
    }

    /** Đợt 27: chuông có đang kêu không — giả lập không cắt chuông thật. */
    fun isPlaying(): Boolean = runCatching {
        activeTrack?.playbackState == AudioTrack.PLAYSTATE_PLAYING
    }.getOrDefault(false)

    fun stopAll() {
        if (!audioExecutor.isShutdown) {
            audioExecutor.execute {
                releaseActiveTrackLocked()
            }
        }
    }

    fun shutdown() {
        if (!audioExecutor.isShutdown) {
            audioExecutor.execute {
                releaseActiveTrackLocked()
            }
            audioExecutor.shutdown()
        }
    }

    private fun releaseActiveTrackLocked() {
        activeTrack?.let { prev ->
            runCatching { prev.stop() }
            runCatching { prev.release() }
        }
        activeTrack = null
    }

    private fun synthesizeTingTingChime(): ShortArray {
        val totalSamples = (SAMPLE_RATE * 0.42).toInt()
        val samples = ShortArray(totalSamples)
        val split = (SAMPLE_RATE * 0.16).toInt()
        for (i in 0 until totalSamples) {
            val isSecondNote = i >= split
            val t = (if (isSecondNote) i - split else i).toDouble() / SAMPLE_RATE
            val freq = if (isSecondNote) 1174.66 else 880.0
            val env = exp(-t * 14.0)
            val value = sin(2.0 * PI * freq * t) * env * 0.65
            samples[i] = (value * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return samples
    }

    companion object {
        private const val SAMPLE_RATE = 22050
    }
}
