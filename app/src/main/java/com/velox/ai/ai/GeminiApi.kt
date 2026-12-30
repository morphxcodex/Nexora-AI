package com.velox.ai.ai

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Minimal, dependency-light client for the Gemini REST API
 * (`https://generativelanguage.googleapis.com/v1beta`), including function calling.
 *
 * Why REST instead of the old `com.google.ai.client.generativeai` SDK?
 * Google has deprecated that SDK for Android; the REST contract it wrapped is stable and
 * tiny, so we talk to it directly with OkHttp + kotlinx.serialization.
 */
@Singleton
class GeminiApi @Inject constructor() {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = false
        isLenient = true
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        // 2.5 Pro with thinking can take a while – keep the read timeout generous.
        .readTimeout(150, TimeUnit.SECONDS)
        .build()

    /** Models that rejected `thinkingConfig` (HTTP 400) – remembered so we stop sending it. */
    private val thinkingRejected: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Tried (in order, after the chosen model) when a model is unavailable – HTTP 404 / 429 / 503
     * even after the retry – so a reply never depends on one model. A fallback that worked is
     * remembered for a few minutes and goes first, so multi-round tool calls stay on one model.
     */
    private val fallbackModels = listOf("gemini-3.5-flash", "gemini-3.6-flash", "gemini-flash-latest", "gemini-3.8-flash")
    @Volatile private var lastWorking: Pair<String, Long>? = null      // model id → valid until (ms)

    /** Whether `thinkingBudget` may be sent for [model] (learned from earlier 400 responses). */
    fun thinkingSupported(model: String): Boolean = model.removePrefix("models/") !in thinkingRejected

    /**
     * Runs one `generateContent` round-trip (no streaming) with three safety nets:
     *  * HTTP 400 while `thinkingConfig` was sent → the model does not support the field on this
     *    generation; retry once without it and remember the model.
     *  * HTTP 500/503 (overloaded) → one retry after a short pause.
     *  * HTTP 404/429/503 on the chosen model → the same request on the next fallback model.
     */
    suspend fun generateContent(apiKey: String, model: String, request: GeminiRequest, onStatus: ((String) -> Unit)? = null): GeminiResponse {
        val id = model.removePrefix("models/")
        val remembered = lastWorking?.takeIf { it.second > System.currentTimeMillis() }?.first
        val order = (listOfNotNull(remembered?.takeIf { it != id }) + id + fallbackModels.filter { it != id }).distinct()
        var lastError: GeminiException? = null
        try {
            for ((i, m) in order.withIndex()) {
                // The chosen (or last working) model gets the full retry budget; fallbacks one extra try.
                val attempts = if (i == 0) RETRY_ATTEMPTS else 1
                try {
                    val response = generateWithRetry(apiKey, m, request, attempts, onStatus)
                    lastWorking = m to (System.currentTimeMillis() + REMEMBER_MS)
                    return response
                } catch (e: GeminiException) {
                    if (!e.retryable) throw e
                    lastError = e
                }
            }
        } finally {
            onStatus?.invoke("")
        }
        throw lastError ?: GeminiException("No Gemini model is reachable right now – try again in a minute.")
    }

    /**
     * Transient failures (429 rate limit, 5xx overload, network drops) are retried with growing
     * pauses – honouring the server's Retry-After when given – before the next model is tried, so a
     * busy minute never surfaces as "disconnected". [onStatus] gets a short line while waiting.
     */
    private suspend fun generateWithRetry(apiKey: String, id: String, request: GeminiRequest, attempts: Int, onStatus: ((String) -> Unit)?): GeminiResponse {
        var attempt = 0
        while (true) {
            try {
                return generateWith(apiKey, id, request)
            } catch (e: GeminiException) {
                if (!e.retryable || attempt >= attempts) throw e
                val wait = (e.retryAfterMs ?: BACKOFF_MS[attempt.coerceAtMost(BACKOFF_MS.lastIndex)]).coerceIn(500L, 30_000L)
                onStatus?.invoke("Server busy – reconnecting (${attempt + 1}/$attempts), ${"%.1f".format(wait / 1000f)} s…")
                delay(wait)
                attempt++
            }
        }
    }

    private suspend fun generateWith(apiKey: String, id: String, request: GeminiRequest): GeminiResponse {
        var payload = if (request.generationConfig?.thinkingConfig != null && !thinkingSupported(id)) withoutThinking(request) else request
        return try {
            post(apiKey, id, payload)
        } catch (e: GeminiException) {
            if (e.code == 400 && payload.generationConfig?.thinkingConfig != null) {
                thinkingRejected += id
                payload = withoutThinking(payload)
                post(apiKey, id, payload)
            } else {
                throw e
            }
        }
    }

    private fun withoutThinking(r: GeminiRequest): GeminiRequest =
        r.copy(generationConfig = r.generationConfig?.copy(thinkingConfig = null))

    private suspend fun post(apiKey: String, model: String, request: GeminiRequest): GeminiResponse {
        val url = "$BASE_URL/models/$model:generateContent"
        val payload = json.encodeToString(GeminiRequest.serializer(), request).toRequestBody(JSON_MEDIA)
        val httpRequest = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .post(payload)
            .build()

        val raw = execute(httpRequest)
        val response = json.decodeFromString(GeminiResponse.serializer(), raw)
        response.promptFeedback?.blockReason?.let { reason ->
            throw GeminiException("The request was blocked by safety filters ($reason).")
        }
        return response
    }

    /**
     * Same model order and retry policy as [generateContent], but the reply is **streamed**
     * (`streamGenerateContent`, SSE) and [onText] receives the accumulated answer text every time a
     * text delta arrives – so the UI can show it and the voice can start speaking the first
     * sentence long before the whole reply exists. Function calls are delivered exactly like in the
     * non-streaming call (merged from the stream, signatures included).
     */
    suspend fun streamGenerateContent(
        apiKey: String,
        model: String,
        request: GeminiRequest,
        onStatus: ((String) -> Unit)? = null,
        onText: ((String) -> Unit)? = null,
    ): GeminiResponse {
        val id = model.removePrefix("models/")
        val remembered = lastWorking?.takeIf { it.second > System.currentTimeMillis() }?.first
        val order = (listOfNotNull(remembered?.takeIf { it != id }) + id + fallbackModels.filter { it != id }).distinct()
        var lastError: GeminiException? = null
        try {
            for ((i, m) in order.withIndex()) {
                val attempts = if (i == 0) RETRY_ATTEMPTS else 1
                try {
                    var attempt = 0
                    while (true) {
                        try {
                            val response = generateWithStreaming(apiKey, m, request, onText)
                            lastWorking = m to (System.currentTimeMillis() + REMEMBER_MS)
                            return response
                        } catch (e: GeminiException) {
                            if (!e.retryable || attempt >= attempts) throw e
                            val wait = (e.retryAfterMs ?: BACKOFF_MS[attempt.coerceAtMost(BACKOFF_MS.lastIndex)]).coerceIn(500L, 30_000L)
                            onStatus?.invoke("Server busy – reconnecting (${attempt + 1}/$attempts), ${"%.1f".format(wait / 1000f)} s…")
                            delay(wait)
                            attempt++
                        }
                    }
                } catch (e: GeminiException) {
                    if (!e.retryable) throw e
                    lastError = e
                }
            }
        } finally {
            onStatus?.invoke("")
        }
        throw lastError ?: GeminiException("No Gemini model is reachable right now – try again in a minute.")
    }

    private suspend fun generateWithStreaming(apiKey: String, id: String, request: GeminiRequest, onText: ((String) -> Unit)?): GeminiResponse {
        var payload = if (request.generationConfig?.thinkingConfig != null && !thinkingSupported(id)) withoutThinking(request) else request
        return try {
            postStreaming(apiKey, id, payload, onText)
        } catch (e: GeminiException) {
            if (e.code == 400 && payload.generationConfig?.thinkingConfig != null) {
                thinkingRejected += id
                payload = withoutThinking(payload)
                postStreaming(apiKey, id, payload, onText)
            } else {
                throw e
            }
        }
    }

    /** POST `streamGenerateContent?alt=sse` and merge the stream into one response. */
    private suspend fun postStreaming(apiKey: String, model: String, request: GeminiRequest, onText: ((String) -> Unit)?): GeminiResponse {
        val url = "$BASE_URL/models/$model:streamGenerateContent?alt=sse"
        val payload = json.encodeToString(GeminiRequest.serializer(), request).toRequestBody(JSON_MEDIA)
        val httpRequest = Request.Builder().url(url).header("x-goog-api-key", apiKey).post(payload).build()
        return suspendCancellableCoroutine { cont ->
            val call = http.newCall(httpRequest)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isActive) return
                    cont.resumeWithException(GeminiException("Network error: ${e.message ?: "service unreachable"}"))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        if (!resp.isSuccessful) {
                            val text = runCatching { resp.body?.string() }.getOrNull().orEmpty()
                            val parsed = runCatching { json.decodeFromString(GeminiErrorEnvelope.serializer(), text) }.getOrNull()?.error
                            val message = parsed?.let { e -> "${e.status.ifBlank { "HTTP ${resp.code}" }}: ${e.message.ifBlank { "request failed" }}" } ?: "HTTP ${resp.code}: ${text.take(200)}"
                            val retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull()?.times(1000L)
                            if (cont.isActive) cont.resumeWithException(GeminiException(message, resp.code, retryAfter))
                            return
                        }
                        val merged = ArrayList<GeminiPart>()
                        val text = StringBuilder()
                        var finish: String? = null
                        var blockReason: String? = null
                        var whole = StringBuilder()
                        fun absorb(chunk: GeminiResponse) {
                            chunk.promptFeedback?.blockReason?.let { blockReason = it }
                            val cand = chunk.candidates?.firstOrNull() ?: return
                            cand.finishReason?.let { finish = it }
                            for (p in cand.content?.parts.orEmpty()) {
                                if (p.functionCall != null) { merged += p; continue }
                                if (p.thought == true) continue
                                val t = p.text
                                if (t.isNullOrEmpty()) { if (p.thoughtSignature != null) merged += p; continue }
                                val last = merged.lastOrNull()
                                if (last != null && last.functionCall == null) merged[merged.lastIndex] = last.copy(text = (last.text ?: "") + t, thoughtSignature = last.thoughtSignature ?: p.thoughtSignature)
                                else merged += p.copy(text = t, thought = null)
                                text.append(t)
                                onText?.invoke(text.toString())
                            }
                        }
                        runCatching {
                            val source = resp.body?.source() ?: throw IOException("empty body")
                            val dataLines = ArrayList<String>()
                            while (true) {
                                val line = source.readUtf8Line() ?: break
                                if (line.isEmpty()) { if (dataLines.isNotEmpty()) { absorbChunk(dataLines.joinToString("")) { absorb(it) }; dataLines.clear() } ; continue }
                                if (line.startsWith("data:")) dataLines += line.removePrefix("data:").trim()
                                else if (!line.startsWith(":")) whole.append(line)
                            }
                            if (dataLines.isNotEmpty()) absorbChunk(dataLines.joinToString("")) { absorb(it) }
                            if (merged.isEmpty() && whole.isNotEmpty()) absorbChunk(whole.toString()) { absorb(it) }
                        }.onFailure { if (cont.isActive) cont.resumeWithException(GeminiException("Stream error: ${it.message ?: "could not read the stream"}")); return }
                        blockReason?.let { if (cont.isActive) cont.resumeWithException(GeminiException("The request was blocked by safety filters ($it).")); return }
                        if (cont.isActive) cont.resume(GeminiResponse(candidates = listOf(GeminiCandidate(content = GeminiContent("model", merged), finishReason = finish))))
                    }
                }
            })
        }
    }

    /** One SSE event: either `[{…}]` (SSE array) or a bare `{…}` chunk. */
    private fun absorbChunk(raw: String, absorb: (GeminiResponse) -> Unit) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val element = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return
        val objects = if (element is JsonArray) element else JsonArray(listOf(element))
        for (o in objects) {
            val chunk = runCatching { json.decodeFromJsonElement(GeminiResponse.serializer(), o) }.getOrNull() ?: continue
            absorb(chunk)
        }
    }

    /** Lists every model the key can use with `generateContent` (for the model dropdown). */
    suspend fun listModels(apiKey: String): List<GeminiModelInfo> {
        val httpRequest = Request.Builder()
            .url("$BASE_URL/models?pageSize=200")
            .header("x-goog-api-key", apiKey)
            .get()
            .build()
        val raw = execute(httpRequest)
        val list = json.decodeFromString(GeminiModelList.serializer(), raw)
        return list.models.orEmpty()
            .filter { it.supportedGenerationMethods?.contains("generateContent") != false }
            .sortedBy { it.name }
    }

    /** Quick sanity check used by "Test Connection". */
    suspend fun ping(apiKey: String, model: String): String {
        val request = GeminiRequest(
            contents = listOf(GeminiContent("user", listOf(GeminiPart(text = "Reply with the single word: OK")))),
            generationConfig = GeminiGenerationConfig(temperature = 0f, maxOutputTokens = 256),
        )
        val response = generateContent(apiKey, model, request)
        val candidate = response.candidates?.firstOrNull() ?: throw GeminiException("The model returned no candidates.")
        return candidate.content?.parts.orEmpty().mapNotNull { it.text }.joinToString("").trim()
    }

    private suspend fun execute(request: Request): String = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) cont.resumeWithException(GeminiException("Network error: ${e.message ?: "service unreachable"}"))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val parsed = runCatching { json.decodeFromString(GeminiErrorEnvelope.serializer(), text) }
                            .getOrNull()?.error
                        val message = parsed?.let { e ->
                            "${e.status.ifBlank { "HTTP ${resp.code}" }}: ${e.message.ifBlank { "request failed" }}"
                        } ?: "HTTP ${resp.code}: ${text.take(200)}"
                        val retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull()?.times(1000L)
                        if (!cont.isCancelled) cont.resumeWithException(GeminiException(message, resp.code, retryAfter))
                    } else if (!cont.isCancelled) {
                        cont.resume(text)
                    }
                }
            }
        })
    }

    private companion object {
        const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        const val RETRY_ATTEMPTS = 3
        const val REMEMBER_MS = 5 * 60_000L
        val BACKOFF_MS = longArrayOf(1_200L, 3_000L, 6_000L, 10_000L)
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
