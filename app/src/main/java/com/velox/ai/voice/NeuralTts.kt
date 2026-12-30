package com.velox.ai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.util.Base64
import com.velox.ai.ai.GeminiResponse
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Premium neural voice: synthesises speech with Google's Gemini TTS model and plays the result.
 *
 * The request asks for `responseModalities = ["AUDIO"]` plus a prebuilt voice; the answer carries
 * the audio as base64 `inlineData` – either a complete WAV file (gemini-3.x-flash-lite-tts) or raw
 * 16-bit PCM (…-flash-tts-preview). WAV is played through [MediaPlayer], PCM through [AudioTrack].
 * Every step is cancellable so a new reply can interrupt the one being spoken.
 */
@Singleton
class NeuralTts @Inject constructor(@ApplicationContext private val context: Context) {

    /** Non-2xx answer from the TTS endpoint. [code] is the HTTP status (429 = rate limit, 400 = bad voice name …). */
    class SynthesisException(val code: Int, message: String) : Exception(message)

    sealed class Audio {
        class Wav(val bytes: ByteArray) : Audio()
        class Pcm(val bytes: ByteArray, val sampleRate: Int) : Audio()
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** Network round-trip only – no playback. Throws [SynthesisException] on HTTP errors. */
    suspend fun synthesize(text: String, apiKey: String, voice: String, model: String): Audio {
        // Only the text itself is sent. Any style prefix ("Say: …") risks being spoken aloud.
        val prompt = text.trim()
        val body: JsonObject = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", prompt) }) })
                })
            })
            put("generationConfig", buildJsonObject {
                put("responseModalities", JsonArray(listOf(JsonPrimitive("AUDIO"))))
                put("speechConfig", buildJsonObject {
                    put("voiceConfig", buildJsonObject {
                        put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", voice) })
                    })
                })
            })
        }
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(json.encodeToString(JsonObject.serializer(), body).toRequestBody(JSON_MEDIA))
            .build()

        val raw = executeCancellable(request)
        val parsed = json.decodeFromString(GeminiResponse.serializer(), raw)
        val inline = parsed.candidates?.firstOrNull()?.content?.parts?.firstNotNullOfOrNull { it.inlineData }
            ?: throw SynthesisException(200, "The TTS model returned no audio.")
        val bytes = Base64.decode(inline.data, Base64.DEFAULT)
        val rate = Regex("rate=(\\d+)").find(inline.mimeType)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
        return if (inline.mimeType.contains("wav")) Audio.Wav(bytes) else Audio.Pcm(bytes, rate)
    }

    /** OkHttp call that is cancelled together with the coroutine. */
    private suspend fun executeCancellable(request: Request): String = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: Call, e: java.io.IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: okhttp3.Response) {
                    response.use { resp ->
                        val text = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            if (cont.isActive) cont.resumeWithException(SynthesisException(resp.code, text.take(300)))
                        } else if (cont.isActive) {
                            cont.resume(text)
                        }
                    }
                }
            })
        }
    }

    /** Plays [audio] and returns when playback has finished (or throws on cancellation). */
    suspend fun play(audio: Audio) {
        when (audio) {
            is Audio.Wav -> playWav(audio.bytes)
            is Audio.Pcm -> playPcm(audio.bytes, audio.sampleRate)
        }
    }

    private suspend fun playWav(bytes: ByteArray) = withContext(Dispatchers.Main) {
        val file = File.createTempFile("velox_tts_", ".wav", context.cacheDir)
        val player = MediaPlayer()
        try {
            file.writeBytes(bytes)
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            player.setDataSource(file.absolutePath)
            suspendCancellableCoroutine { cont ->
                player.setOnCompletionListener { if (cont.isActive) cont.resume(Unit) }
                player.setOnErrorListener { _, _, _ -> if (cont.isActive) cont.resume(Unit); true }
                cont.invokeOnCancellation { runCatching { if (player.isPlaying) player.stop() } }
                player.prepare()
                player.start()
            }
        } finally {
            runCatching { player.release() }
            file.delete()
        }
    }

    private suspend fun playPcm(bytes: ByteArray, rate: Int) = withContext(Dispatchers.IO) {
        val minBuffer = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuffer, bytes.size))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        try {
            track.write(bytes, 0, bytes.size)
            val frames = bytes.size / 2 // 16-bit mono → 2 bytes per frame
            suspendCancellableCoroutine { cont ->
                track.setNotificationMarkerPosition(frames)
                track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                    override fun onMarkerReached(t: AudioTrack) { if (cont.isActive) cont.resume(Unit) }
                    override fun onPeriodicNotification(t: AudioTrack) = Unit
                })
                cont.invokeOnCancellation { runCatching { track.stop() } }
                track.play()
            }
        } finally {
            runCatching { track.release() }
        }
    }

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
