package dev.shellkit.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

enum class SoundCue {
    STEP_DONE,
    BUILD_COMPLETE,
    BUILD_ERROR,
    CACHE_CLEARED,
}

class SoundEngine(private val context: Context) {
    @Volatile
    var isMuted: Boolean = false

    fun play(cue: SoundCue) {
        if (isMuted) return
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager != null && audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            return
        }
        thread(isDaemon = true, name = "shellkit-sound") {
            runCatching {
                when (cue) {
                    SoundCue.STEP_DONE -> playTone(freqHz = 660.0, durationMs = 65, volume = 0.22)
                    SoundCue.BUILD_COMPLETE -> {
                        playTone(freqHz = 587.3, durationMs = 90, volume = 0.25)
                        Thread.sleep(25)
                        playTone(freqHz = 880.0, durationMs = 150, volume = 0.28)
                    }
                    SoundCue.BUILD_ERROR -> {
                        playTone(freqHz = 240.0, durationMs = 130, volume = 0.28)
                        Thread.sleep(30)
                        playTone(freqHz = 185.0, durationMs = 170, volume = 0.26)
                    }
                    SoundCue.CACHE_CLEARED -> playTone(freqHz = 520.0, durationMs = 80, volume = 0.20)
                }
            }
        }
    }

    private fun playTone(freqHz: Double, durationMs: Int, volume: Double) {
        val sampleRate = 22050
        val count = (sampleRate * durationMs) / 1000
        val samples = ShortArray(count)
        val fadeSamples = (count * 0.18).toInt().coerceAtLeast(1)

        for (i in 0 until count) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > count - fadeSamples -> (count - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val wave = sin(2.0 * PI * freqHz * i / sampleRate)
            samples[i] = (wave * env * volume * Short.MAX_VALUE).toInt().toShort()
        }

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build()

        try {
            track.write(samples, 0, samples.size)
            track.play()
            Thread.sleep(durationMs.toLong() + 20L)
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }
}
