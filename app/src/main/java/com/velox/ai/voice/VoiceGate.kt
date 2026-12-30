package com.velox.ai.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Blocking (non-coroutine) microphone analysis used by the Live voice gate:
 *
 *  * [PitchDetector] – loudness (dBFS) and fundamental frequency (autocorrelation, 60–400 Hz).
 *  * [VoiceGate] – per-chunk gate for the live microphone: an adaptive noise floor drops
 *    background noise, and (once a voice print exists) an utterance is only forwarded when its
 *    pitch matches the enrolled speaker – other people's speech is replaced by silence before it
 *    reaches the model, so it is never transcribed, never executed and never interrupts.
 *  * [VoiceEnroller] – records ~3 s of the owner's voice and stores its median pitch.
 */
object PitchDetector {
    private const val MIN_HZ = 60f
    private const val MAX_HZ = 400f

    /** RMS loudness of 16-bit little-endian PCM in dBFS (−100 … 0). */
    fun rmsDb(pcm: ByteArray, offset: Int, length: Int): Float {
        val n = length / 2
        if (n < 2) return -100f
        var sum = 0.0
        var i = offset
        val end = offset + n * 2 - 1
        while (i < end) {
            val s = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort().toDouble()
            sum += s * s
            i += 2
        }
        val rms = sqrt(sum / n) / 32768.0
        return (20 * log10(max(rms, 1e-6))).toFloat()
    }

    /**
     * Fundamental frequency of one frame of 16-bit mono PCM, or 0 when the frame is silent or not
     * clearly periodic (noise, hiss). Normalised autocorrelation over a fixed window with
     * parabolic peak interpolation; ~0.7 M multiply-adds for a 100 ms frame at 24 kHz.
     */
    fun detect(pcm: ByteArray, offset: Int, length: Int, sampleRate: Int): Float {
        val n = length / 2
        val minLag = max(2, sampleRate / MAX_HZ.toInt())
        val maxLag = sampleRate / MIN_HZ.toInt()
        if (n < maxLag * 2) return 0f
        val x = FloatArray(n)
        for (i in 0 until n) {
            x[i] = ((pcm[offset + 2 * i].toInt() and 0xFF) or (pcm[offset + 2 * i + 1].toInt() shl 8)).toShort() / 32768f
        }
        val m = n - maxLag
        var e0 = 0.0
        for (i in 0 until m) e0 += x[i] * x[i]
        if (e0 < 1e-5) return 0f                                   // ≈ −50 dBFS: silence
        fun acf(lag: Int): Double {
            var v = 0.0
            var i = 0
            while (i < m) { v += x[i] * x[i + lag]; i++ }
            return v / e0
        }
        var bestLag = -1
        var best = 0.0
        for (lag in minLag..maxLag) {
            val v = acf(lag)
            if (v > best) { best = v; bestLag = lag }
        }
        if (bestLag < minLag + 1 || bestLag >= maxLag - 1 || best < 0.5f) return 0f
        val ym = acf(bestLag - 1)
        val yp = acf(bestLag + 1)
        val denom = ym - 2 * best + yp
        val shift = if (denom != 0.0) 0.5 * (ym - yp) / denom else 0.0
        return sampleRate / (bestLag + shift).toFloat()
    }

    fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val s = values.sorted()
        val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2f
    }

    /** Rough spoken-gender label of a pitch – display only. */
    fun genderLabel(hz: Float): String = when {
        hz <= 0f -> ""
        hz < 165f -> "male"
        else -> "female"
    }
}

/**
 * Filters the live microphone before anything is sent to the model.
 *
 * State machine per utterance:
 *  * **IDLE** – chunks below the speech threshold (adaptive noise floor + 10 dB, at least −45 dBFS)
 *    are replaced by silence, so the server's activity detection never sees noise.
 *  * **ARMING** – the first [ARM_CHUNKS] chunks (≈300 ms) are held back and pitch-analysed.
 *  * **ACCEPT** – the held chunks are flushed and everything passes until [HANG_CHUNKS] of
 *    silence; **REJECT** – another voice: the whole utterance is silenced and [onRejected] fires.
 *
 * Without a voice print ([targetHz] ≤ 0) only the noise floor is applied; with both off the gate
 * is transparent.
 */
class VoiceGate(
    private val sampleRate: Int,
    private val targetHz: Float,
    private val noiseGate: Boolean,
    private val onRejected: (() -> Unit)? = null,
) {
    private enum class S { IDLE, ARMING, ACCEPT, REJECT }

    private var state = S.IDLE
    private var floorDb = -60f
    private var below = 0
    private var armChunks = 0
    private val held = ArrayList<ByteArray>(ARM_CHUNKS)
    private val pitches = ArrayList<Float>(ARM_CHUNKS)
    private var consecutiveRejects = 0
    private var zeroBuf = ByteArray(0)

    val transparent: Boolean get() = targetHz <= 0f && !noiseGate

    fun reset() { state = S.IDLE; below = 0; armChunks = 0; held.clear(); pitches.clear() }

    fun process(buf: ByteArray, n: Int): ByteArray {
        if (transparent) return buf
        val db = PitchDetector.rmsDb(buf, 0, n)
        // adaptive floor: follows the quietest level seen, slowly climbs back when it gets louder
        if (db < floorDb) floorDb = db else floorDb += (db - floorDb) * 0.02f
        val speechDb = if (noiseGate) max(floorDb + 10f, -45f) else -50f
        val loud = db >= speechDb
        return when (state) {
            S.IDLE -> if (loud) { beginUtterance(); arm(buf, n) } else zeros(n)
            S.ARMING -> if (loud) arm(buf, n) else { below++; if (below > 1) reset(); zeros(n) }
            S.ACCEPT -> {
                if (loud) below = 0 else { below++; if (below >= HANG_CHUNKS) reset() }
                buf
            }
            S.REJECT -> {
                if (loud) below = 0 else { below++; if (below >= HANG_CHUNKS) reset() }
                zeros(n)
            }
        }
    }

    private fun beginUtterance() {
        state = S.ARMING; below = 0; armChunks = 0; held.clear(); pitches.clear()
    }

    private fun arm(buf: ByteArray, n: Int): ByteArray {
        val copy = buf.copyOf(n)
        held += copy
        if (targetHz > 0f) PitchDetector.detect(buf, 0, n, sampleRate).takeIf { it > 0f }?.let { pitches += it }
        armChunks++
        if (armChunks < ARM_CHUNKS) return zeros(n)
        val ok = if (targetHz <= 0f) true else {
            val hz = PitchDetector.median(pitches)
            // Three rejections in a row loosen the band (a bad enrolment must not lock the owner out).
            val slack = if (consecutiveRejects >= 3) 1.3f else 1f
            hz > 0f && hz >= targetHz * LOW / slack && hz <= targetHz * HIGH * slack
        }
        if (ok) {
            consecutiveRejects = 0
            state = S.ACCEPT
            val all = ByteArray(held.sumOf { it.size })
            var o = 0
            for (h in held) { h.copyInto(all, o); o += h.size }
            held.clear()
            return all                                                 // flush the held audio to the model
        }
        return run {
            consecutiveRejects++
            state = S.REJECT
            onRejected?.invoke()
            zeros(n)
        }
    }

    private fun zeros(n: Int): ByteArray {
        if (zeroBuf.size < n) zeroBuf = ByteArray(n)
        return zeroBuf
    }

    companion object {
        /** 100 ms chunks at 24 kHz → ~300 ms of audio is analysed before an utterance is accepted. */
        const val ARM_CHUNKS = 3
        /** Silence (ms) that ends an accepted / rejected utterance. */
        const val HANG_CHUNKS = 8
        const val LOW = 0.7f
        const val HIGH = 1.45f
    }
}

/** Result of [VoiceEnroller.enroll]: the owner's median pitch and how many frames backed it. */
data class VoicePrint(val hz: Float, val voicedFrames: Int, val seconds: Float)

object VoiceEnroller {
    class EnrollException(message: String) : Exception(message)

    /**
     * Records [seconds] of speech with the noise-suppressed microphone and returns the median pitch
     * of the clearly voiced frames. Blocking – call from a background thread.
     */
    //noinspection MissingPermission (checked below)
    fun enroll(context: Context, seconds: Float = 3.5f, onProgress: (Float) -> Unit = {}): VoicePrint {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw EnrollException("Microphone permission is needed to learn your voice.")
        }
        val sr = 24000
        val chunk = sr * 2 / 10                                    // 100 ms
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferBytes = max(minBuf, chunk * 4)
        var rec = build(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sr, bufferBytes)
            ?: build(MediaRecorder.AudioSource.MIC, sr, bufferBytes)
            ?: throw EnrollException("The microphone could not be opened.")
        var ns: NoiseSuppressor? = null
        var aec: AcousticEchoCanceler? = null
        try {
            runCatching { if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(rec.audioSessionId)?.also { it.enabled = true } }
            runCatching { if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(rec.audioSessionId)?.also { it.enabled = true } }
            rec.startRecording()
            val buf = ByteArray(chunk)
            val frames = (seconds * 10).toInt()
            val pitches = ArrayList<Float>(frames)
            for (f in 0 until frames) {
                val n = rec.read(buf, 0, chunk)
                if (n <= 0) break
                if (PitchDetector.rmsDb(buf, 0, n) > -42f) {
                    PitchDetector.detect(buf, 0, n, sr).takeIf { it > 0f }?.let { pitches += it }
                }
                onProgress((f + 1) / frames.toFloat())
            }
            if (pitches.size < 12) throw EnrollException("No clear speech was heard – hold the phone close and read a full sentence aloud.")
            val hz = PitchDetector.median(pitches)
            if (hz < 60f) throw EnrollException("Your voice could not be measured – try again in a quieter place.")
            return VoicePrint(hz, pitches.size, seconds)
        } finally {
            runCatching { ns?.release(); aec?.release() }
            runCatching { rec.stop() }
            rec.release()
        }
    }

    private fun build(source: Int, sr: Int, bufferBytes: Int): AudioRecord? = runCatching {
        AudioRecord(source, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
            .takeIf { it.state == AudioRecord.STATE_INITIALIZED }
    }.getOrNull()
}
