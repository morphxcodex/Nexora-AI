package com.velox.ai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Base64
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Bangla voices of Sarvam AI's **Bulbul** model – studio-grade, genuinely human-sounding Bengali
 * speech (far beyond any phone voice). Optional: used only when the user enters a Sarvam API key
 * (free tier at dashboard.sarvam.ai) under Settings → Voice; Bangla sentences then go here first,
 * English sentences keep the built-in voice, and everything falls back to the built-in voice when
 * Sarvam is unreachable.
 */
object SarvamVoices {
    data class Spec(val id: String, val label: String, val model: String, val male: Boolean)

    const val DEFAULT = "arnab_bn_conversation"

    val bangla: List<Spec> = listOf(
        Spec(DEFAULT, "Arnab · warm, conversational (default)", "bulbul:v4-flash", true),
        Spec("bimal_bn_suspense", "Bimal · deep, dramatic", "bulbul:v4-flash", true),
        Spec("roopa_bn_conversational", "Roopa · soft (female)", "bulbul:v4-flash", false),
        Spec("anand", "Anand · calm (v3)", "bulbul:v3", true),
        Spec("shubh", "Shubh · clear (v3)", "bulbul:v3", true),
        Spec("kabir", "Kabir · mature (v3)", "bulbul:v3", true),
    )

    fun spec(id: String): Spec = bangla.firstOrNull { it.id == id } ?: bangla.first()
    fun label(id: String): String = spec(id).label
    fun isMale(id: String): Boolean = spec(id).male
}

@Singleton
class SarvamTts @Inject constructor(@ApplicationContext private val context: Context) {
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Volatile var lastError: String? = null
        private set

    /** Speaks Bangla [text]; suspends until playback ends. Returns false when anything fails (caller falls back). */
    suspend fun speak(text: String, apiKey: String, voice: String, onSpeaking: ((Boolean) -> Unit)? = null): Boolean {
        val wav = prefetch(text, apiKey, voice) ?: return false
        return playPrepared(wav, onSpeaking)
    }

    /** Synthesises only (used to prepare the next sentence while the current one plays). */
    suspend fun prefetch(text: String, apiKey: String, voice: String): ByteArray? {
        val clean = text.trim().take(2400)
        if (clean.isEmpty() || apiKey.isBlank()) return null
        return runCatching { withTimeout(SYNTHESIS_TIMEOUT_MS) { post(apiKey, body(clean, voice)) } }
            .onFailure { lastError = it.message ?: "unreachable"; Log.w(TAG, "sarvam tts failed: $lastError") }
            .getOrNull()
    }

    /** Plays an already synthesised clip; suspends until it ends. */
    suspend fun playPrepared(wav: ByteArray, onSpeaking: ((Boolean) -> Unit)? = null): Boolean {
        onSpeaking?.invoke(true)
        val ok = runCatching { play(wav) }.getOrElse { false }
        onSpeaking?.invoke(false)
        return ok
    }

    /** Short connectivity / key test for Settings. */
    suspend fun test(apiKey: String, voice: String): Boolean =
        runCatching { withTimeout(25_000) { post(apiKey, body("ভেলক্স প্রস্তুত।", voice)).size > 2_000 } }
            .onFailure { lastError = it.message ?: "unreachable" }
            .getOrDefault(false)

    private fun body(text: String, voice: String): String {
        val spec = SarvamVoices.spec(voice)
        return buildJsonObject {
            put("text", text)
            put("language_code", "bn-IN")
            put("speaker", spec.id)
            put("model", spec.model)
            put("speech_sample_rate", 24000)
            put("enable_preprocessing", true)
            put("pace", 1.0)
            put("loudness", 1.0)
            put("temperature", 0.6)
        }.toString()
    }

    private suspend fun post(apiKey: String, json: String): ByteArray = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(ENDPOINT)
            .addHeader("api-subscription-key", apiKey.trim())
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${txt.take(160)}")
            val root = runCatching { Json.parseToJsonElement(txt).jsonObject }.getOrNull() ?: throw IOException("bad response")
            val b64 = root["audios"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull
                ?: throw IOException(root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull ?: "no audio")
            Base64.decode(b64, Base64.DEFAULT).also { if (it.size < 1_000) throw IOException("no audio received") }
        }
    }

    /** Plays a WAV blob with MediaPlayer; suspends until it ends or is cancelled. */
    private suspend fun play(bytes: ByteArray): Boolean = withContext(Dispatchers.Main) {
        val file = File.createTempFile("velox_sarvam", ".wav", context.cacheDir)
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
        const val TAG = "VeloxSarvamTts"
        const val ENDPOINT = "https://api.sarvam.ai/text-to-speech"
        const val SYNTHESIS_TIMEOUT_MS = 15_000L
    }
}
