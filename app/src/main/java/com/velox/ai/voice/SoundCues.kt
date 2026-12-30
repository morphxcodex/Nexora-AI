package com.velox.ai.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.velox.ai.data.prefs.UserPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Short earcons generated on the fly (no audio assets):
 *  * [connected] – two quick ascending notes ("we're back online")
 *  * [disconnected] – a low falling "tuuum" (no reply / API problem)
 *
 * Tones are soft sines with a fast attack and an exponential release so they feel like a
 * system sound rather than a beep. Playback never blocks the caller.
 */
@Singleton
class SoundCues @Inject constructor(private val prefs: UserPreferences) {

    private class Note(val freq: Float, val seconds: Float, val level: Float = 0.55f)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var lastCueAt = 0L

    fun connected() = play(listOf(Note(659.25f, 0.10f), Note(987.77f, 0.20f)))

    fun disconnected() = play(listOf(Note(392.00f, 0.12f, 0.5f), Note(196.00f, 0.42f, 0.6f)))

    /**
 * the disconnect cue, but never twice within [windowMs] – a drop + the fallback that
 * follows it must sound like ONE "tuuum", not a burst.
 */
    fun disconnectedThrottled(windowMs: Long = 2_500L) {
        val now = System.currentTimeMillis()
        if (now - lastCueAt < windowMs) return
        disconnected()
    }

    private fun play(notes: List<Note>) {
        lastCueAt = System.currentTimeMillis()
        if (!prefs.current.soundCues) return          // Settings → Sounds: user switched the cues off
        scope.launch { runCatching { render(notes).let(::playPcm) } }
    }

    private fun render(notes: List<Note>): ByteArray {
        val rate = 22050
        val samples = ArrayList<Int>(rate / 2)
        for (n in notes) {
            val len = (n.seconds * rate).toInt()
            val attack = (0.006f * rate).toInt().coerceAtLeast(1)
            for (i in 0 until len) {
                val t = i.toFloat() / rate
                val env = if (i < attack) i.toFloat() / attack else exp(-3.2f * (i - attack) / (len - attack).toFloat())
                samples += (sin(2.0 * PI * n.freq * t).toFloat() * n.level * env * Short.MAX_VALUE).toInt()
            }
            // short gap between notes
            repeat((0.035f * rate).toInt()) { samples += 0 }
        }
        val pcm = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, v ->
            val s = v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            pcm[i * 2] = (s.toInt() and 0xFF).toByte()
            pcm[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }
        return pcm
    }

    private fun playPcm(pcm: ByteArray) {
        val rate = 22050
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, pcm.size))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            // block this IO coroutine until the cue has been heard, then release
            val ms = (pcm.size / 2L) * 1000L / rate
            Thread.sleep(min(ms + 60L, 1500L))
        } finally {
            runCatching { track.release() }
        }
    }
}
