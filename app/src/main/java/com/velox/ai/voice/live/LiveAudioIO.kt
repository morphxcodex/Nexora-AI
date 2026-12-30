package com.velox.ai.voice.live

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Microphone → PCM16 24 kHz chunks for the Live API, and model audio ← PCM16 24 kHz to the
 * speaker. Echo cancellation is switched on so the model's own voice (loudspeaker) does not
 * register as the user interrupting; playback stops instantly on [interrupt] (barge-in).
 *
 * All callbacks fire on the capture / playback threads – never on the main thread.
 */
class LiveAudioIO(
    private val context: Context,
    private val onMicChunk: (ByteArray) -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onSpeakingChange: (Boolean) -> Unit,
    /** Optional microphone gate (noise floor + voice print); null = every chunk passes unchanged. */
    private val gate: com.velox.ai.voice.VoiceGate? = null,
) {
    private val am: AudioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /* ── capture ── */
    private var record: AudioRecord? = null
    private var captureThread: Thread? = null
    private val capturing = AtomicBoolean(false)
    /**
 * half-duplex: while the speaker plays (plus a short tail) the microphone chunks are NOT
 * sent to the model, so it can never hear – and never react to – its own voice.
 */
    @Volatile private var micMutedUntil: Long = 0L
    /** Settings → Voice → "Microphone off while talking" (default on). */
    @Volatile var halfDuplex: Boolean = true
    /** barge-in: after an interrupt the rest of this turn's audio is dropped (the user said "stop"). */
    @Volatile private var suppress = false
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null

    /* ── playback ── */
    private var track: AudioTrack? = null
    private var playThread: Thread? = null
    private val queue = LinkedBlockingQueue<ByteArray>()
    private val endOfStream = ByteArray(0)
    private val draining = AtomicBoolean(true)        // true = no more audio expected for this turn
    @Volatile private var speaking = false
    private var focusRequest: AudioFocusRequest? = null

    val hasMicPermission: Boolean
        get() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Opens the microphone with echo + noise suppression; false if the device refuses. */
    @SuppressLint("MissingPermission")
    fun startCapture(): Boolean {
        if (!hasMicPermission) return false
        if (capturing.get()) return true
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferBytes = maxOf(minBuf, CHUNK_BYTES * 4)
        var rec = newRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, bufferBytes)
        if (rec == null) rec = newRecord(MediaRecorder.AudioSource.MIC, bufferBytes)
        if (rec == null) { Log.w(TAG, "AudioRecord init failed"); return false }
        record = rec
        runCatching { if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(rec.audioSessionId)?.also { it.enabled = true } }
        runCatching { if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(rec.audioSessionId)?.also { it.enabled = true } }
        capturing.set(true)
        rec.startRecording()
        captureThread = Thread({
            val buf = ByteArray(CHUNK_BYTES)
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            while (capturing.get()) {
                val n = runCatching { rec.read(buf, 0, CHUNK_BYTES) }.getOrDefault(-1)
                if (n > 0) {
                    // Background noise and other people's speech are silenced here, before the model can hear them.
                    val out = gate?.process(buf, n) ?: buf
                    val len = if (gate == null) n else out.size
                    onLevel(rms(out, len))
                    if (System.currentTimeMillis() >= micMutedUntil) onMicChunk(out.copyOf(len))
                } else if (n < 0) {
                    Log.w(TAG, "AudioRecord read error $n"); break
                }
            }
        }, "velox-live-mic").also { it.start() }
        return true
    }

    private fun newRecord(source: Int, bufferBytes: Int): AudioRecord? = runCatching {
        AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
            .takeIf { it.state == AudioRecord.STATE_INITIALIZED }
    }.getOrNull()

    fun stopCapture() {
        capturing.set(false)
        captureThread?.join(400)
        captureThread = null
        runCatching { aec?.release(); ns?.release() }
        aec = null; ns = null
        record?.let { r -> runCatching { r.stop() }; r.release() }
        record = null
    }

    /** Starts the streaming player and takes audio focus (music apps pause while we talk). */
    fun startPlayback(): Boolean {
        if (track != null) return true
        val attrs = AudioAttributes.Builder()
            .setUsage(if (Build.VERSION.SDK_INT >= 26) AudioAttributes.USAGE_ASSISTANT else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val fmt = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val t = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(SAMPLE_RATE * 2 /* 1 s */)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull()?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }
        if (t == null) { Log.w(TAG, "AudioTrack init failed"); return false }
        track = t
        t.play()
        requestFocus(attrs)
        playThread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            while (true) {
                val chunk = queue.poll(1, TimeUnit.DAYS) ?: continue
                if (chunk === endOfStream) break
                if (chunk.isEmpty()) continue
                runCatching { t.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING) }
                onLevel(rms(chunk, chunk.size) * 1.4f)
                if (queue.isEmpty()) {
                    // The server sends audio faster than real time – a short gap is normal while
                    // it is still generating; only an empty queue after the turn ends means "done".
                    val next = if (draining.get()) queue.poll(900, TimeUnit.MILLISECONDS) else null
                    if (next != null) { queue.offer(next); continue }
                    setSpeaking(false)
                }
            }
        }, "velox-live-speaker").also { it.start() }
        return true
    }

    /** Queues model audio; marks the current turn as still producing audio. */
    fun enqueue(pcm: ByteArray) {
        if (track == null || pcm.isEmpty() || suppress) return
        draining.set(true)
        if (halfDuplex) micMutedUntil = Long.MAX_VALUE   // speaker on → microphone off
        setSpeaking(true)
        queue.offer(pcm)
    }

    /** The model finished its turn – once the queue drains we are silent. */
    fun turnComplete() { draining.set(false) }

    /** Barge-in / interruption: drop everything queued and silence the speaker immediately; the rest of the turn is discarded. */
    fun interrupt() {
        suppress = true
        queue.clear()
        draining.set(false)
        track?.let { t -> runCatching { t.pause(); t.flush(); t.play() } }
        micMutedUntil = System.currentTimeMillis() + MIC_TAIL_MS
        setSpeaking(false)
    }

    /** The user started a new turn – audio of the next answer is played again. */
    fun releaseSuppress() { suppress = false }

    fun release() {
        stopCapture()
        queue.offer(endOfStream)
        playThread?.join(600)
        playThread = null
        track?.let { t -> runCatching { t.stop(); t.release() } }
        track = null
        queue.clear()
        abandonFocus()
        setSpeaking(false)
    }

    private fun setSpeaking(v: Boolean) {
        if (speaking == v) return
        speaking = v
        if (!v) micMutedUntil = System.currentTimeMillis() + MIC_TAIL_MS   // reopen the mic after the speaker tail
        onSpeakingChange(v)
    }

    private fun requestFocus(attrs: AudioAttributes) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(true)
                    .build()
                focusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        }
    }

    private fun abandonFocus() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) focusRequest?.let { am.abandonAudioFocusRequest(it) }
            else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        }
        focusRequest = null
    }

    private fun rms(buf: ByteArray, n: Int): Float {
        if (n < 2) return 0f
        var sum = 0.0
        var i = 0
        while (i + 1 < n) {
            val s = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
            sum += s * s
            i += 2
        }
        val r = kotlin.math.sqrt(sum / (n / 2)).toDouble() / 32768.0
        // −40 dB … −10 dB → 0..1 (speech at arm's length sits around −25 dB)
        return ((20 * kotlin.math.log10(r.coerceAtLeast(1e-5)) + 40.0) / 30.0).coerceIn(0.0, 1.0).toFloat()
    }

    companion object {
        private const val TAG = "VeloxLiveAudio"
        const val SAMPLE_RATE = LiveModels.SAMPLE_RATE
        /** 100 ms of PCM16 mono at 24 kHz. */
        const val CHUNK_BYTES = SAMPLE_RATE * 2 / 10
        /** Speaker tail (reverb / last phoneme) before the microphone opens again. */
        const val MIC_TAIL_MS = 400L
    }
}
