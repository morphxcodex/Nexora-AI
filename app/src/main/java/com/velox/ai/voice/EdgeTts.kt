package com.velox.ai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellableContinuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Neural voices of the "Velox voice" – Microsoft Edge's read-aloud neural voices, spoken through the
 * public read-aloud endpoint (no account, no key). One male Bangla voice and one male English voice
 * make the assistant's own voice; both are far from the phone's local voices and from Gemini.
 */
object EdgeVoices {
    data class Spec(val id: String, val label: String, val male: Boolean)

    const val DEFAULT_BN = "bn-BD-TaharNeural"
    const val DEFAULT_EN = "en-US-ChristopherNeural"

    val bangla: List<Spec> = listOf(
        Spec(DEFAULT_BN, "Tahar · warm, clear (default)", true),
        Spec("bn-BD-PradeepNeural", "Pradeep · calm, mature", true),
        Spec("bn-IN-BashkarNeural", "Bashkar · bright, news-style (India)", true),
        Spec("bn-BD-NabanitaNeural", "Nabanita · soft (female)", false),
        Spec("bn-BD-TanishaaNeural", "Tanishaa · lively (female)", false),
    )
    val english: List<Spec> = listOf(
        Spec(DEFAULT_EN, "Christopher · deep, confident (default)", true),
        Spec("en-US-GuyNeural", "Guy · natural, friendly", true),
        Spec("en-US-AndrewNeural", "Andrew · warm, modern", true),
        Spec("en-US-EricNeural", "Eric · clear, upbeat", true),
        Spec("en-GB-RyanNeural", "Ryan · British, composed", true),
        Spec("en-IN-PrabhatNeural", "Prabhat · Indian English", true),
        Spec("en-US-AriaNeural", "Aria · bright (female)", false),
        Spec("en-US-JennyNeural", "Jenny · calm (female)", false),
    )

    fun label(id: String): String = (bangla + english).firstOrNull { it.id == id }?.label ?: id
    fun isMale(id: String): Boolean = (bangla + english).firstOrNull { it.id == id }?.male ?: true

}

/**
 * The built-in "Velox voice": neural text-to-speech through Microsoft Edge's public read-aloud
 * websocket. Returns MP3 (24 kHz mono); no API key. Experimental: the endpoint is unofficial and
 * may be unreachable from some networks – every call fails fast so the next engine can take over.
 */
@Singleton
class EdgeTts @Inject constructor(@ApplicationContext private val context: Context) {
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** True when the voice answered a short test – shown in Settings. */
    @Volatile var lastError: String? = null
        private set

    /**
 * Output format asked from the service. Starts with the studio-quality 48 kHz / 192 kbps
 * stream (the most human-sounding one the endpoint offers) and remembers a cheaper format only
 * if a voice / network refuses the high one – so the voice never breaks because of quality.
 */
    @Volatile private var outputFormat: String = FORMAT_HQ
    private val watchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Speaks [text] with [voice]; suspends until playback ends. */
    suspend fun speak(text: String, voice: String, onSpeaking: ((Boolean) -> Unit)? = null): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return true
        val mp3 = prefetch(clean, voice) ?: return false
        return playPrepared(mp3, onSpeaking)
    }

    /** Synthesises only (used to prepare the next sentence while the current one plays). */
    suspend fun prefetch(text: String, voice: String): ByteArray? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        return runCatching { withTimeout(SYNTHESIS_TIMEOUT_MS) { synthesize(clean, voice) } }
            .onFailure { lastError = it.message ?: "unreachable"; Log.w(TAG, "edge tts failed: $lastError") }
            .getOrNull()
    }

    /** Plays an already synthesised clip; suspends until it ends. */
    suspend fun playPrepared(mp3: ByteArray, onSpeaking: ((Boolean) -> Unit)? = null): Boolean {
        onSpeaking?.invoke(true)
        val ok = runCatching { play(mp3) }.getOrElse { false }
        onSpeaking?.invoke(false)
        return ok
    }

    /** Short connectivity test for Settings. */
    suspend fun test(voice: String = EdgeVoices.DEFAULT_EN): Boolean =
        runCatching { withTimeout(15_000) { synthesize("Velox is ready.", voice).size > 1000 } }.getOrDefault(false)

    /** One websocket round trip: config → text → audio chunks until `Path:turn.end`. */
    private suspend fun synthesize(text: String, voice: String): ByteArray {
        val url = "${ENDPOINT}?TrustedClientToken=$TRUSTED_TOKEN&ConnectionId=${java.util.UUID.randomUUID().toString().replace("-", "")}"
        val request = Request.Builder().url(url).headers(edgeHeaders()).build()
        val config = (
            "X-Timestamp:" + SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US).format(Date()) + "\r\n" +
                "Content-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n" +
                """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"$outputFormat"}}},"input":${jsonString(text)},"options":{"rate":"+0%","pitch":"+0Hz"},"speakingRate":1.0}"""
            ).toByteArray(Charsets.UTF_8)
        val payload = text.toByteArray(Charsets.UTF_8)
        val binary = ByteArray(2 + payload.size).also { payload.copyInto(it, 2) }   // 2-byte (big-endian) header length = 0

        return try {
            synthesizeOnce(request, config, binary)
        } catch (e: IOException) {
            // "no audio received" with the high-quality format → that voice only serves 24 kHz; retry once with the standard format
            if (outputFormat == FORMAT_HQ && e.message == "no audio received") {
                outputFormat = FORMAT_STD
                Log.w(TAG, "edge tts: 48 kHz refused, falling back to ${FORMAT_STD}")
                val cfg = String(config, Charsets.UTF_8).replace(FORMAT_HQ, FORMAT_STD).toByteArray(Charsets.UTF_8)
                synthesizeOnce(Request.Builder().url(url).headers(edgeHeaders()).build(), cfg, binary)
            } else throw e
        }
    }

    private suspend fun synthesizeOnce(request: Request, config: ByteArray, binary: ByteArray): ByteArray {
        val audio = ByteArrayOutputStream()
        var finished = false
        var cont: CancellableContinuation<ByteArray>? = null
        lateinit var ws: WebSocket
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(config.toByteString())
                webSocket.send(binary.toByteString())
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val b = bytes.toByteArray()
                if (b.size < 3) return
                val hl = ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
                val start = 2 + hl
                if (start < b.size) audio.write(b, start, b.size - start)
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Path:turn.end")) {
                    finished = true
                    runCatching { webSocket.close(1000, null) }
                    cont?.takeIf { it.isActive }?.resume(audio.toByteArray())
                }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!finished) cont?.takeIf { it.isActive }?.resume(audio.toByteArray())
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                cont?.takeIf { it.isActive }?.resumeWithException(IOException(if (code != null) "HTTP $code" else (t.message ?: "connection failed")))
            }
        }
        return suspendCancellableCoroutine { c ->
            cont = c
            ws = http.newWebSocket(request, listener)
            // Fail fast: when not a single audio byte arrives in time (hung connection instead of a
            // clean 403) the socket is cancelled so the next engine can speak instead of silence.
            val watchdog: Job = watchdogScope.launch {
                delay(FIRST_AUDIO_TIMEOUT_MS)
                if (!finished && audio.size() == 0) {
                    runCatching { ws.cancel() }
                    if (c.isActive) c.resumeWithException(IOException("no audio within ${FIRST_AUDIO_TIMEOUT_MS / 1000}s"))
                }
            }
            c.invokeOnCancellation { watchdog.cancel(); runCatching { ws.cancel() } }
        }.also { if (it.size < 200) throw IOException("no audio received") }
    }

    private fun edgeHeaders(): okhttp3.Headers {
        val b = okhttp3.Headers.Builder()
        val h = headers()
        var i = 0
        while (i + 1 < h.size) { b.add(h[i], h[i + 1]); i += 2 }
        return b.build()
    }

    private fun headers(): List<String> = listOf(
        "Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold",
        "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0",
        "Sec-MS-GEC", secMsGec(),
        "Sec-MS-GEC-Version", SEC_MS_GEC_VERSION,
    )

    /** Minimal JSON string escaping for the input text. */
    private fun jsonString(s: String): String = buildString {
        append('"')
        for (ch in s) when {
            ch == '"' -> append("\\\"")
            ch == '\\' -> append("\\\\")
            ch == '\n' -> append("\\n")
            ch == '\r' -> append("\\r")
            ch == '\t' -> append("\\t")
            ch.code < 0x20 -> append("\\u%04x".format(ch.code))
            else -> append(ch)
        }
        append('"')
    }

    /** Plays an MP3 blob with MediaPlayer; suspends until it ends or is cancelled. */
    private suspend fun play(bytes: ByteArray): Boolean = withContext(Dispatchers.Main) {
        val file = File.createTempFile("velox_edge", ".mp3", context.cacheDir)
        file.writeBytes(bytes)
        suspendCancellableCoroutine { cont ->
            val mp = runCatching { MediaPlayer() }.getOrNull()
            if (mp == null) { file.delete(); cont.resume(false); return@suspendCancellableCoroutine }
            var done = false
            fun finish(ok: Boolean) { if (!done) { done = true; runCatching { mp.release() }; file.delete(); if (cont.isActive) cont.resume(ok) } }
            mp.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            mp.setOnCompletionListener { finish(true) }
            mp.setOnErrorListener { _, _, _ -> finish(false); true }
            cont.invokeOnCancellation { runCatching { mp.stop() }; finish(false) }
            runCatching { mp.setDataSource(file.absolutePath); mp.prepare() }
                .onFailure { finish(false) }
                .onSuccess { mp.start() }
        }
    }

    private companion object {
        const val TAG = "VeloxEdgeTts"
        const val ENDPOINT = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
        /** Public constant shipped in every Edge browser (not a secret, not a user key). */
        const val TRUSTED_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        const val SEC_MS_GEC_VERSION = "1-130.0.2849.68"
        const val FORMAT_HQ = "audio-48khz-192kbitrate-mono-mp3"
        const val FORMAT_STD = "audio-24khz-96kbitrate-mono-mp3"
        const val SYNTHESIS_TIMEOUT_MS = 12_000L
        const val FIRST_AUDIO_TIMEOUT_MS = 4_500L

        /** DRM token the endpoint expects: SHA-256 of (Windows file time rounded to 5 min + token). */
        fun secMsGec(): String {
            val ticks = (System.currentTimeMillis() / 1000 + 11644473600L) * 10_000_000L
            val rounded = ticks - ticks % 3_000_000_000L
            val digest = MessageDigest.getInstance("SHA-256").digest("$rounded+$TRUSTED_TOKEN".toByteArray(Charsets.US_ASCII))
            return digest.joinToString("") { "%02X".format(it) }
        }
    }
}
