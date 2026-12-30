package com.velox.ai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * "Google voice" – natural Bangla / English / Hindi speech **without any API key**.
 *
 * It uses Google's public translate text-to-speech endpoint (the same voice the Translate app
 * uses), which is reliable for Bangla on every device and needs nothing but internet. The chain
 * in [TextToSpeechManager] is therefore: Gemini TTS (user's key) → this → the device engine.
 * The endpoint accepts ~200 characters per request, so longer texts are split at sentence ends
 * and the MP3 pieces are played back-to-back.
 */
@Singleton
class CloudTts @Inject constructor(@ApplicationContext private val context: Context) {
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Language tag for the endpoint: bn / en / hi / ar / th – derived from the script of [text]. */
    fun languageFor(text: String, fallback: String = "bn"): String = when {
        BANGLA.containsMatchIn(text) -> "bn"
        DEVANAGARI.containsMatchIn(text) -> "hi"
        ARABIC.containsMatchIn(text) -> "ar"
        THAI.containsMatchIn(text) -> "th"
        text.any { it.code in 0x41..0x7A } -> "en"
        else -> fallback
    }

    /**
     * Speaks [text] and returns when playback has finished. Returns false when the voice could
     * not be fetched or played (the caller then falls back to the device engine).
     * [onProgress] reports each sentence so a caption can follow the speech.
     */
    suspend fun speak(text: String, lang: String, onSpeaking: (Boolean) -> Unit, onProgress: ((String) -> Unit)? = null): Boolean {
        val chunks = chunk(text)
        if (chunks.isEmpty()) return false
        onSpeaking(true)
        try {
            for (c in chunks) {
                val bytes = download(c, lang) ?: return false
                if (!play(bytes)) return false
                onProgress?.invoke(c)
            }
            return true
        } finally {
            onSpeaking(false)
        }
    }

    private suspend fun download(text: String, lang: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=$lang&q=${URLEncoder.encode(text, "UTF-8")}"
            val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 14) NEXORAAI/1.6").build()
            http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.bytes() ?: return@use null
                if (body.size < 400) null else body
            }
        }.onFailure { Log.w(TAG, "google voice failed: ${it.message}") }.getOrNull()
    }

    /** Plays an MP3 blob with MediaPlayer; suspends until it ends or is cancelled. */
    private suspend fun play(bytes: ByteArray): Boolean = withContext(Dispatchers.Main) {
        val file = File.createTempFile("velox_tts", ".mp3", context.cacheDir)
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

    private fun chunk(text: String, max: Int = 190): List<String> {
        val out = ArrayList<String>()
        for (para in text.split(Regex("\\n+"))) {
            var cur = StringBuilder()
            for (sentence in para.split(Regex("(?<=[।.!?;])\\s+"))) {
                if (sentence.length > max) {                       // very long "sentence": hard split on spaces
                    if (cur.isNotEmpty()) { out += cur.toString().trim(); cur = StringBuilder() }
                    var part = StringBuilder()
                    for (w in sentence.split(' ')) {
                        if (part.length + w.length + 1 > max) { out += part.toString().trim(); part = StringBuilder() }
                        part.append(w).append(' ')
                    }
                    cur = part
                    continue
                }
                if (cur.length + sentence.length + 1 > max) { out += cur.toString().trim(); cur = StringBuilder() }
                cur.append(sentence).append(' ')
            }
            if (cur.isNotBlank()) out += cur.toString().trim()
        }
        return out.filter { it.isNotBlank() }
    }

    private companion object {
        const val TAG = "VeloxCloudTts"
        val BANGLA = Regex("[\\u0980-\\u09FF]")
        val DEVANAGARI = Regex("[\\u0900-\\u097F]")
        val ARABIC = Regex("[\\u0600-\\u06FF]")
        val THAI = Regex("[\\u0E00-\\u0E7F]")
    }
}
