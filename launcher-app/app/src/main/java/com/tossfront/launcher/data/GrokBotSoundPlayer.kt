package com.tossfront.launcher.data

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

data class SynthNote(
    val freqHz: Double,
    val durationMs: Int,
    val gapAfterMs: Int = 0,
    val gain: Double = 1.0
)

@OptIn(ExperimentalCoroutinesApi::class)
class GrokBotSoundPlayer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val sampleRate = 44_100
    @Volatile
    private var lastPlayedKey: String = ""
    @Volatile
    private var lastPlayedMs: Long = 0L

    private val mediaLock = Any()
    private var activePlayer: MediaPlayer? = null

    fun playStateSfx(state: String, volumePct: Int, bypassDebounce: Boolean = false): String {
        val key = state.trim().lowercase()
        val now = System.currentTimeMillis()
        if (!bypassDebounce && key == lastPlayedKey && (now - lastPlayedMs) < 2200L) {
            return "debounced"
        }
        val notes = presetNotes(key) ?: return "unknown_preset"
        lastPlayedKey = key
        lastPlayedMs = now
        playMelody(notes, volumePct)
        return "played"
    }

    fun playMelody(notes: List<SynthNote>, volumePct: Int) {
        if (notes.isEmpty()) return
        val safeNotes = notes.take(16).map { n ->
            SynthNote(
                freqHz = n.freqHz.coerceIn(110.0, 4400.0),
                durationMs = n.durationMs.coerceIn(20, 1200),
                gapAfterMs = n.gapAfterMs.coerceIn(0, 800),
                gain = n.gain.coerceIn(0.05, 1.0)
            )
        }
        val masterVol = (volumePct.coerceIn(5, 100) / 100.0) * 0.44
        scope.launch {
            runCatching { playNotesBlocking(safeNotes, masterVol) }
        }
    }

    fun playAudioUrl(url: String, volumePct: Int) {
        val trimmed = url.trim()
        if (!(trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true))) {
            return
        }
        val vol = (volumePct.coerceIn(5, 100) / 100f)
        scope.launch {
            runCatching {
                stopAudioInternal()
                val player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    setDataSource(trimmed)
                    setVolume(vol, vol)
                    setOnCompletionListener { mp ->
                        synchronized(mediaLock) {
                            if (activePlayer === mp) activePlayer = null
                        }
                        runCatching { mp.release() }
                    }
                    setOnErrorListener { mp, _, _ ->
                        synchronized(mediaLock) {
                            if (activePlayer === mp) activePlayer = null
                        }
                        runCatching { mp.release() }
                        true
                    }
                    prepare()
                    start()
                }
                synchronized(mediaLock) {
                    activePlayer = player
                }
            }
        }
    }

    fun stopAudio() {
        scope.launch { stopAudioInternal() }
    }

    private fun stopAudioInternal() {
        synchronized(mediaLock) {
            activePlayer?.let { mp ->
                runCatching {
                    if (mp.isPlaying) mp.stop()
                }
                runCatching { mp.release() }
            }
            activePlayer = null
        }
    }

    private fun presetNotes(key: String): List<SynthNote>? = when (key) {
        // Grok Bot states
        "working" -> listOf(
            SynthNote(523.25, 75, 25, 0.72),
            SynthNote(783.99, 125, 0, 0.85)
        )
        "thinking" -> listOf(
            SynthNote(587.33, 65, 30, 0.55),
            SynthNote(880.00, 95, 0, 0.62)
        )
        "needs_you", "alert" -> listOf(
            SynthNote(880.00, 85, 20, 0.88),
            SynthNote(1046.50, 120, 95, 0.95),
            SynthNote(880.00, 85, 20, 0.88),
            SynthNote(1046.50, 165, 0, 1.0)
        )
        "done", "success" -> listOf(
            SynthNote(523.25, 75, 15, 0.72),
            SynthNote(659.25, 75, 15, 0.78),
            SynthNote(783.99, 85, 15, 0.86),
            SynthNote(1046.50, 210, 0, 0.95)
        )
        "sleeping" -> listOf(
            SynthNote(783.99, 110, 35, 0.50),
            SynthNote(587.33, 175, 0, 0.45)
        )
        "read", "pop" -> listOf(
            SynthNote(698.46, 38, 12, 0.50),
            SynthNote(932.33, 55, 0, 0.55)
        )
        // Extra card pack presets
        "chime" -> listOf(
            SynthNote(659.25, 95, 20, 0.75),
            SynthNote(987.77, 190, 0, 0.82)
        )
        "timer" -> listOf(
            SynthNote(1046.50, 90, 60, 0.90),
            SynthNote(1046.50, 90, 60, 0.90),
            SynthNote(1318.51, 220, 0, 0.98)
        )
        "error" -> listOf(
            SynthNote(392.00, 95, 30, 0.75),
            SynthNote(293.66, 170, 0, 0.80)
        )
        else -> null
    }

    private fun playNotesBlocking(notes: List<SynthNote>, masterVol: Double) {
        val totalSamples = notes.sumOf {
            ((it.durationMs + it.gapAfterMs) * sampleRate) / 1000
        } + (sampleRate / 25)
        if (totalSamples <= 0) return

        val pcm = ShortArray(totalSamples)
        var cursor = 0
        for (note in notes) {
            val durSamples = (note.durationMs * sampleRate) / 1000
            val gapSamples = (note.gapAfterMs * sampleRate) / 1000
            val attackSamples = (0.008 * sampleRate).toInt().coerceAtLeast(1)

            for (i in 0 until durSamples) {
                val t = i.toDouble() / sampleRate
                val attack = if (i < attackSamples) i.toDouble() / attackSamples else 1.0
                val decay = exp(-4.8 * (i.toDouble() / durSamples.coerceAtLeast(1)))
                val env = attack * decay
                val wave = 0.78 * sin(2.0 * PI * note.freqHz * t) +
                    0.16 * sin(2.0 * PI * (note.freqHz * 2.0) * t) * exp(-7.0 * (i.toDouble() / durSamples)) +
                    0.06 * sin(2.0 * PI * (note.freqHz * 3.0) * t) * exp(-10.0 * (i.toDouble() / durSamples))
                val sample = (wave * env * note.gain * masterVol * Short.MAX_VALUE)
                    .toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                if (cursor + i < pcm.size) {
                    pcm[cursor + i] = sample.toShort()
                }
            }
            cursor += durSamples + gapSamples
        }

        val bufferBytes = pcm.size * 2
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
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
            .setBufferSizeInBytes(bufferBytes)
            .build()

        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            val playDurationMs = ((pcm.size.toLong() * 1000L) / sampleRate) + 40L
            Thread.sleep(playDurationMs.coerceIn(80L, 2400L))
        } finally {
            runCatching {
                track.stop()
                track.release()
            }
        }
    }

    fun release() {
        stopAudioInternal()
        scope.cancel()
    }
}
