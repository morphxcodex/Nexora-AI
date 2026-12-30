package com.velox.ai.ai

import com.velox.ai.data.prefs.GatewayMode
import com.velox.ai.data.prefs.UserSettings
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Something went wrong while talking to the user's own endpoint – mapped to a friendly sentence by [friendlyError]. */
class GatewayException(message: String, val code: Int = 0) : Exception(message) {
    companion object {
        /** "Custom gateway …" prefix so the error mapper recognises it. */
        fun http(code: Int, body: String) = GatewayException(
            "Custom gateway HTTP $code: " + body.trim().take(220).ifBlank { "request failed" }, code,
        )
        fun empty() = GatewayException("Custom gateway returned an empty reply.")
        fun network(e: IOException) = GatewayException("Custom gateway network error: ${e.message ?: "service unreachable"}")
    }
}

/**
 * The user's **own AI endpoint** (Settings → Custom gateway) as a drop-in brain for the agent loop.
 *
 * Four request shapes are understood, all with optional bearer token / custom headers:
 *  * [GatewayMode.OPENAI] – OpenAI-compatible `chat/completions` (OpenRouter, Groq, Together, Ollama,
 *    LM Studio, Cloudflare AI Gateway …). Native function calling is used; the reply is streamed (SSE)
 *    so speech starts with the first sentence. A gateway that rejects `tools` gets the text protocol.
 *  * [GatewayMode.GEMINI] – a Gemini-compatible relay (`…:generateContent`) behind the user's own URL.
 *  * [GatewayMode.QUERY] – a plain URL that takes the message as `?text=…` (GET or form POST).
 *  * [GatewayMode.JSON] – a user-written JSON body template with `{text}` `{system}` `{history}` `{model}`.
 *
 * Whatever the shape, the result is returned in Gemini's response form so [AgentOrchestrator] needs no
 * second loop. Tools in the text-based shapes go through a tiny JSON protocol (see [toolProtocol]).
 */
@Singleton
class CustomGateway @Inject constructor() {

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(150, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = false; explicitNulls = false }

    /** One agent round-trip on the gateway. [onText] gets the growing answer text while it streams (OpenAI shape). */
    suspend fun complete(settings: UserSettings, request: GeminiRequest, onText: ((String) -> Unit)? = null): GeminiResponse {
        val system = request.systemInstruction?.parts.orEmpty().mapNotNull { it.text }.joinToString("\n").trim()
        val tools = request.tools?.firstOrNull()?.functionDeclarations.orEmpty()
        try {
            return when (settings.gatewayMode) {
                GatewayMode.GEMINI -> geminiCompat(settings, request)
                GatewayMode.OPENAI -> openAi(settings, system, request.contents, tools, onText)
                else -> flat(settings, system, request.contents, tools)
            }
        } catch (e: IllegalArgumentException) {
            // OkHttp rejects malformed URLs with IAE – turn it into something the user can act on.
            throw GatewayException("Custom gateway: the address is not a valid URL (\"${e.message?.take(80)}\").")
        }
    }

    /** "Test gateway": asks for the single word OK and returns what came back. */
    suspend fun ping(settings: UserSettings): String {
        val request = GeminiRequest(contents = listOf(GeminiContent("user", listOf(GeminiPart(text = "Reply with the single word: OK")))))
        val response = complete(settings, request)
        val parts = response.candidates?.firstOrNull()?.content?.parts.orEmpty()
        if (parts.any { it.functionCall != null }) return "(tool call – tools work on this gateway)"
        return parts.mapNotNull { it.text }.joinToString("").trim().ifBlank { throw GatewayException.empty() }
    }

    /* ───────────────────────── OpenAI-compatible (streamed) ───────────────────────── */

    private suspend fun openAi(s: UserSettings, system: String, contents: List<GeminiContent>, tools: List<GeminiFunctionDeclaration>, onText: ((String) -> Unit)?): GeminiResponse {
        val url = s.gatewayUrl.trim().ifBlank { DEFAULT_OPENAI_URL }
        val model = s.gatewayModel.trim().ifBlank { "gpt-4o-mini" }
        val conversation = openAiMessages(contents)
        var useTools = tools.isNotEmpty()
        var systemText = system
        repeat(2) {
            val messages = buildJsonArray {
                add(buildJsonObject { put("role", "system"); put("content", systemText) })
                conversation.forEach { add(it) }
            }
            val body = buildJsonObject {
                put("model", model)
                put("messages", messages)
                put("temperature", 0.3)
                put("stream", true)
                if (useTools) put("tools", buildJsonArray { tools.forEach { add(openAiTool(it)) } })
            }
            try {
                val parsed = postStreaming(s, url, body, onText)
                val calls = parsed.calls.map { (id, name, args) -> GeminiFunctionCall(name = name, args = args, id = id) }
                if (calls.isNotEmpty()) return callsResponse(calls)
                val text = parsed.text.trim()
                val fromText = extractToolCalls(text)
                if (fromText != null) return callsResponse(fromText)
                if (text.isEmpty()) throw GatewayException.empty()
                return textResponse(text)
            } catch (e: GatewayException) {
                // A gateway that does not understand "tools" (HTTP 400) gets the text protocol instead.
                if (useTools && e.code == 400 && e.message.orEmpty().contains("tool", true)) {
                    useTools = false
                    systemText = system + toolProtocol(tools)
                    return@repeat
                }
                throw e
            }
        }
        throw GatewayException("Custom gateway did not answer. Check the URL, model and headers.")
    }

    /** Accumulated stream: text so far + tool calls as (id, name, args). */
    private class Streamed(val text: String, val calls: List<Triple<String, String, JsonObject>>)

    /** POST with `stream: true`; consumes SSE deltas (text + tool_calls) and also accepts a plain JSON completion. */
    private suspend fun postStreaming(s: UserSettings, url: String, body: JsonObject, onText: ((String) -> Unit)?): Streamed = suspendCancellableCoroutine { cont ->
        val request = Request.Builder().url(url).headers(headers(s, "application/json", "text/event-stream"))
            .post(json.encodeToString(JsonObject.serializer(), body).toRequestBody(JSON_MEDIA)).build()
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(GatewayException.network(e))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    val isSse = resp.header("Content-Type")?.contains("event-stream", true) == true
                    try {
                        if (!resp.isSuccessful) {
                            val text = runCatching { resp.body?.string() }.getOrNull().orEmpty()
                            if (cont.isActive) cont.resumeWithException(GatewayException.http(resp.code, text))
                            return
                        }
                        if (!isSse) {
                            val text = resp.body?.string().orEmpty()
                            if (cont.isActive) cont.resume(parseCompletion(text))
                            return
                        }
                        val text = StringBuilder()
                        val calls = LinkedHashMap<Int, Triple<String, StringBuilder, StringBuilder>>()   // index → (id, name, args)
                        val source = resp.body?.source() ?: throw IOException("empty body")
                        while (true) {
                            val line = source.readUtf8Line()?.trim() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data == "[DONE]") break
                            val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                            obj["error"]?.let { err ->
                                val msg = (err as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: err.toString()
                                throw GatewayException.http(resp.code, msg)
                            }
                            val delta = obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("delta")?.jsonObject ?: continue
                            delta["content"]?.takeIf { it !is JsonObject }?.jsonPrimitive?.contentOrNull?.let { t ->
                                if (t.isNotEmpty()) { text.append(t); onText?.invoke(text.toString()) }
                            }
                            delta["tool_calls"]?.jsonArray?.forEach { tc ->
                                val o = tc.jsonObject
                                val idx = o["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: calls.size
                                val fn = o["function"]?.jsonObject
                                val cur = calls.getOrPut(idx) { Triple("", StringBuilder(), StringBuilder()) }
                                o["id"]?.jsonPrimitive?.contentOrNull?.let { if (it.isNotBlank()) calls[idx] = Triple(it, cur.second, cur.third) }
                                fn?.get("name")?.jsonPrimitive?.contentOrNull?.let { cur.second.append(it) }
                                fn?.get("arguments")?.jsonPrimitive?.contentOrNull?.let { cur.third.append(it) }
                            }
                        }
                        val list = calls.values.map { (id, name, args) ->
                            Triple(id.ifBlank { "call_$name" }, name.toString(), parseArgs(args.toString()))
                        }
                        if (cont.isActive) cont.resume(Streamed(text.toString(), list))
                    } catch (e: IOException) {
                        if (cont.isActive) cont.resumeWithException(GatewayException.network(e))
                    } catch (e: GatewayException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resumeWithException(GatewayException("Custom gateway sent an unreadable reply: ${e.message ?: e.javaClass.simpleName}"))
                    }
                }
            }
        })
    }

    private fun parseCompletion(raw: String): Streamed {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return Streamed(raw, emptyList())
        root["error"]?.let { throw GatewayException.http(200, it.toString()) }
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
        val message = choice?.get("message")?.jsonObject
        val text = message?.get("content").let { c -> when (c) { is JsonPrimitive -> c.contentOrNull ?: ""; is JsonArray -> c.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: "" }; else -> "" } }
            ?: choice?.get("text")?.jsonPrimitive?.contentOrNull ?: ""
        val calls = message?.get("tool_calls")?.jsonArray.orEmpty().mapNotNull { tc ->
            val o = tc.jsonObject
            val fn = o["function"]?.jsonObject ?: return@mapNotNull null
            val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            Triple(o["id"]?.jsonPrimitive?.contentOrNull ?: "call_$name", name, parseArgs(fn["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"))
        }
        return Streamed(text, calls)
    }

    private fun parseArgs(raw: String): JsonObject {
        val t = raw.trim().ifBlank { "{}" }
        return runCatching { json.parseToJsonElement(t).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
    }

    /** Gemini session → OpenAI `messages` (tool calls keep their ids so tool answers can be matched). */
    private fun openAiMessages(contents: List<GeminiContent>): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        val pendingIds = ArrayDeque<String>()
        var n = 0
        for (turn in contents) {
            val role = if (turn.role == "user") "user" else "assistant"
            val texts = turn.parts.mapNotNull { p -> p.text?.takeIf { t -> t.isNotBlank() && p.thought != true } }
            val image = turn.parts.firstOrNull { it.inlineData != null }?.inlineData
            val calls = turn.parts.mapNotNull { it.functionCall }
            val results = turn.parts.mapNotNull { it.functionResponse }
            if (texts.isEmpty() && image == null && calls.isEmpty() && results.isEmpty()) continue
            if (role == "user" && (texts.isNotEmpty() || image != null)) {
                out += buildJsonObject {
                    put("role", "user")
                    if (image == null) put("content", texts.joinToString("\n"))
                    else put("content", buildJsonArray {
                        texts.forEach { add(buildJsonObject { put("type", "text"); put("text", it) }) }
                        add(buildJsonObject {
                            put("type", "image_url")
                            put("image_url", buildJsonObject { put("url", "data:${image.mimeType};base64,${image.data}") })
                        })
                    })
                }
            }
            if (calls.isNotEmpty()) {
                out += buildJsonObject {
                    put("role", "assistant")
                    put("tool_calls", buildJsonArray {
                        calls.forEach { c ->
                            val id = c.id ?: "call_${n++}"
                            pendingIds.addLast(id)
                            add(buildJsonObject {
                                put("id", id)
                                put("type", "function")
                                put("function", buildJsonObject {
                                    put("name", c.name)
                                    put("arguments", json.encodeToString(JsonObject.serializer(), c.args ?: JsonObject(emptyMap())))
                                })
                            })
                        }
                    })
                }
            } else if (role == "assistant" && texts.isNotEmpty()) {
                out += buildJsonObject { put("role", "assistant"); put("content", texts.joinToString("\n")) }
            }
            results.forEach { r ->
                val id = r.id ?: pendingIds.removeFirstOrNull() ?: "call_x"
                out += buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", id)
                    put("content", r.response["result"]?.jsonPrimitive?.contentOrNull ?: r.response.toString())
                }
            }
        }
        return out
    }

    private fun openAiTool(d: GeminiFunctionDeclaration): JsonObject = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", d.name)
            put("description", d.description)
            d.parameters?.let { sch -> put("parameters", json.encodeToJsonElement(GeminiSchema.serializer(), sch).jsonObject) }
        })
    }

    /* ───────────────────────── Gemini-compatible relay ───────────────────────── */

    private suspend fun geminiCompat(s: UserSettings, request: GeminiRequest): GeminiResponse {
        val model = s.gatewayModel.trim().ifBlank { "gemini-3.5-flash" }.removePrefix("models/")
        var url = s.gatewayUrl.trim().trimEnd('/')
        if (url.isBlank()) throw GatewayException("Custom gateway: enter the relay address first (Settings → Custom gateway).")
        if (!url.contains(":generateContent")) url = "$url/models/$model:generateContent"
        val payload = json.encodeToString(GeminiRequest.serializer(), request).toRequestBody(JSON_MEDIA)
        val builder = Request.Builder().url(url).headers(headers(s, "application/json", "application/json"))
        if (s.apiKey.isNotBlank() && headerNames(s).none { it.equals("x-goog-api-key", true) }) builder.header("x-goog-api-key", s.apiKey.trim())
        val raw = execute(builder.post(payload).build())
        val parsed = runCatching { json.decodeFromString(GeminiResponse.serializer(), raw) }.getOrElse { throw GatewayException("Custom gateway sent a reply that is not in Gemini format.") }
        parsed.promptFeedback?.blockReason?.let { throw GatewayException("Custom gateway blocked the request ($it).") }
        if (parsed.candidates?.firstOrNull()?.content?.parts.isNullOrEmpty()) throw GatewayException.empty()
        return parsed
    }

    /* ───────────────────────── Query URL / custom JSON (text protocol) ───────────────────────── */

    private suspend fun flat(s: UserSettings, system: String, contents: List<GeminiContent>, tools: List<GeminiFunctionDeclaration>): GeminiResponse {
        val protocol = if (tools.isEmpty()) "" else toolProtocol(tools)
        val instructions = (system + protocol).trim()
        val history = flattenHistory(contents)
        val prompt = flatten(instructions, contents)
        val model = s.gatewayModel.trim().ifBlank { "custom" }
        val raw: String = if (s.gatewayMode == GatewayMode.JSON) {
            val template = s.gatewayBody.trim().ifBlank { """{"text":"{text}"}""" }
            val body = template
                .replace("{system}", jsonEscape(instructions))
                .replace("{history}", jsonEscape(history))
                .replace("{text}", jsonEscape(prompt))
                .replace("{model}", jsonEscape(model))
            runCatching { json.parseToJsonElement(body) }.getOrElse { throw GatewayException("Custom gateway: the JSON body template is not valid JSON (check quotes and commas).") }
            execute(Request.Builder().url(s.gatewayUrl.trim()).headers(headers(s, "application/json", "application/json")).post(body.toRequestBody(JSON_MEDIA)).build())
        } else {
            var url = s.gatewayUrl.trim()
            if (!url.startsWith("http")) url = "https://$url"
            url = url.replace("{model}", URLEncoder.encode(model, "UTF-8"))
            val post = s.gatewayMethod == "POST"
            if (url.contains("{text}")) url = url.replace("{text}", if (post) "" else URLEncoder.encode(prompt, "UTF-8"))
            else if (!post) url += (if (url.contains('?')) "&" else "?") + "text=" + URLEncoder.encode(prompt, "UTF-8")
            val builder = Request.Builder().url(url).headers(headers(s, if (post) "application/x-www-form-urlencoded" else null, "application/json, text/plain, */*"))
            val req = if (post) {
                val form = FormBody.Builder().add("text", prompt).add("model", model).build()
                builder.post(form).build()
            } else builder.get().build()
            execute(req)
        }
        val text = extractText(raw, s.gatewayResponsePath)
        val calls = extractToolCalls(text)
        if (calls != null) return callsResponse(calls)
        if (text.isBlank()) throw GatewayException.empty()
        return textResponse(text)
    }

    /* ───────────────────────── helpers ───────────────────────── */

    /**
     * Text protocol used when the endpoint has no native function calling: the model answers with a
     * single JSON object `{"tool": …, "args": …}` to call a tool, or plain text for the user.
     */
    fun toolProtocol(tools: List<GeminiFunctionDeclaration>): String {
        val schemas = runCatching { json.encodeToString(ListSerializer(GeminiFunctionDeclaration.serializer()), tools) }.getOrDefault("[]")
        return "\n\n## Tool calling (text protocol)\n" +
            "You can act on the phone ONLY through the tools listed below. To call one, reply with ONLY this JSON object " +
            "and nothing else: {\"tool\":\"<name>\",\"args\":{<parameters>}}. The result arrives as a line starting with " +
            "\"Tool result (<name>):\". Then continue – call the next tool, or give the final answer as plain text " +
            "(never JSON) once the task is done. One tool call per reply. Follow the tool descriptions exactly.\n" +
            "Tools (JSON schema):\n$schemas\n"
    }

    /** `[Instructions] … [Conversation] User: … Assistant: …` – the shape the text-based endpoints receive. */
    fun flatten(instructions: String, contents: List<GeminiContent>): String {
        val sb = StringBuilder()
        if (instructions.isNotBlank()) sb.append("[Instructions]\n").append(instructions.trim()).append("\n\n")
        sb.append("[Conversation]\n").append(flattenHistory(contents))
        return sb.toString()
    }

    private fun flattenHistory(contents: List<GeminiContent>): String {
        val sb = StringBuilder()
        for (turn in contents) {
            val who = if (turn.role == "user") "User" else "Assistant"
            for (p in turn.parts) {
                when {
                    p.functionCall != null -> sb.append("Assistant: ").append(json.encodeToString(buildJsonObject {
                        put("tool", p.functionCall.name)
                        put("args", p.functionCall.args ?: JsonObject(emptyMap()))
                    })).append('\n')
                    p.functionResponse != null -> {
                        val r = p.functionResponse.response["result"]
                        val text = (r as? JsonPrimitive)?.contentOrNull ?: p.functionResponse.response.toString()
                        sb.append("Tool result (").append(p.functionResponse.name).append("): ").append(text).append('\n')
                    }
                    p.inlineData != null -> sb.append(who).append(": [image attached]\n")
                    p.thought == true -> Unit
                    !p.text.isNullOrBlank() -> sb.append(who).append(": ").append(p.text.trim()).append('\n')
                }
            }
        }
        sb.append("Assistant:")
        return limit(sb.toString())
    }

    /** Keeps the instructions and the most recent turns when a transcript grows too long for a URL / small body. */
    private fun limit(s: String): String {
        if (s.length <= MAX_FLAT_CHARS) return s
        val keepHead = s.indexOf("[Conversation]").let { if (it > 0) it else 2000 }.coerceAtMost(3000)
        val keepTail = MAX_FLAT_CHARS - keepHead
        return s.substring(0, keepHead) + "\n… (older turns omitted) …\n" + s.substring(s.length - keepTail)
    }

    /** Pulls a JSON tool call out of a reply (`{"tool":…}` / `{"name":…,"arguments":…}` / array of those). */
    fun extractToolCalls(text: String): List<GeminiFunctionCall>? {
        var t = text.trim()
        if (t.startsWith("```")) t = t.removePrefix("```json").removePrefix("```JSON").removePrefix("```").removeSuffix("```").trim()
        if (!(t.startsWith("{") || t.startsWith("["))) return null
        val element = runCatching { json.parseToJsonElement(t) }.getOrNull() ?: return null
        val objects: List<JsonObject> = when (element) {
            is JsonArray -> element.mapNotNull { it as? JsonObject }
            is JsonObject -> listOf(element)
            else -> return null
        }
        val calls = objects.mapNotNull { o ->
            val fn = o["function"] as? JsonObject
            val name = o.str("tool") ?: o.str("name") ?: o.str("command") ?: fn?.str("name")
                ?: return@mapNotNull null
            val argsRaw = o["args"] ?: o["arguments"] ?: o["parameters"] ?: fn?.get("arguments")
            val args = when (argsRaw) {
                null -> JsonObject(emptyMap())
                is JsonObject -> argsRaw
                is JsonPrimitive -> parseArgs(argsRaw.contentOrNull ?: "{}")
                else -> JsonObject(emptyMap())
            }
            if (name.isBlank() || name.contains(' ')) return@mapNotNull null
            GeminiFunctionCall(name.trim(), args)
        }
        return if (calls.isEmpty()) null else calls
    }

    /** Finds the answer text in a reply body – a user-given path wins, then the usual shapes, else the raw body. */
    fun extractText(body: String, path: String): String {
        val raw = body.trim()
        if (path.isNotBlank()) return followPath(raw, path.trim()) ?: raw
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return raw
        fun at(vararg keys: String): String? {
            var node = root
            for (k in keys) {
                node = when (node) {
                    is JsonObject -> node[k] ?: return null
                    is JsonArray -> k.toIntOrNull()?.let { node.getOrNull(it) } ?: return null
                    else -> return null
                }
            }
            return when (node) {
                is JsonPrimitive -> node.contentOrNull
                is JsonObject -> (node["text"] as? JsonPrimitive)?.contentOrNull ?: node.toString()
                is JsonArray -> node.joinToString("") { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull ?: "" }
            }
        }
        for (candidate in listOf(listOf("choices", "0", "message", "content"), listOf("choices", "0", "text"), listOf("candidates", "0", "content", "parts"), listOf("message", "content"), listOf("content"), listOf("response"), listOf("reply"), listOf("answer"), listOf("output"), listOf("result"), listOf("text"), listOf("data", "response"), listOf("data", "content"), listOf("data", "text"), listOf("message"))) {
            val v = at(*candidate.toTypedArray())
            if (!v.isNullOrBlank()) return v.trim()
        }
        return raw
    }

    private fun followPath(raw: String, path: String): String? {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return null
        var node: kotlinx.serialization.json.JsonElement = root
        val tokens = Regex("([^.\\[\\]]+)|(\\[(-?\\d+)])").findAll(path).map { it.value }.toList()
        for (tok in tokens) {
            node = when {
                tok.startsWith("[") -> (node as? JsonArray)?.getOrNull(tok.trim('[', ']').toIntOrNull() ?: return null) ?: return null
                node is JsonObject -> node[tok] ?: return null
                node is JsonArray -> tok.toIntOrNull()?.let { node.getOrNull(it) } ?: return null
                else -> return null
            }
        }
        return when (node) {
            is JsonPrimitive -> node.contentOrNull
            is JsonObject -> node["text"]?.jsonPrimitive?.contentOrNull ?: node.toString()
            is JsonArray -> node.joinToString("") { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull ?: "" }
            else -> null
        }
    }

    private fun headerNames(s: UserSettings) = parseHeaders(s.gatewayHeaders).map { it.first }

    /** User headers ("Key: Value" per line) + bearer token; JSON content type is added when missing. */
    private fun headers(s: UserSettings, contentType: String?, accept: String): Headers {
        val b = Headers.Builder()
        parseHeaders(s.gatewayHeaders).forEach { (k, v) -> b.set(k, v) }
        if (s.gatewayBearer.isNotBlank() && parseHeaders(s.gatewayHeaders).none { it.first.equals("Authorization", true) }) {
            val token = s.gatewayBearer.trim()
            b.set("Authorization", if (token.startsWith("Bearer ", true) || token.startsWith("Basic ", true)) token else "Bearer $token")
        }
        if (contentType != null && parseHeaders(s.gatewayHeaders).none { it.first.equals("Content-Type", true) }) b.set("Content-Type", contentType)
        b.set("Accept", accept)
        return b.build()
    }

    private fun parseHeaders(raw: String): List<Pair<String, String>> = raw.lines().mapNotNull { line ->
        val l = line.trim()
        if (l.isEmpty() || l.startsWith("#")) return@mapNotNull null
        val i = l.indexOfFirst { it == ':' || it == '=' }
        if (i <= 0) return@mapNotNull null
        l.substring(0, i).trim() to l.substring(i + 1).trim()
    }

    /** Escapes for use INSIDE a JSON string literal (the template already has the quotes around {text}). */
    private fun jsonEscape(s: String): String = buildString(s.length + 16) {
        for (c in s) when (c) {
            '\\' -> append("\\\\"); '"' -> append("\\\""); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            '\b' -> append("\\b"); '\u000C' -> append("\\f")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
    }

    private suspend fun execute(request: Request): String = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(GatewayException.network(e))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    val text = runCatching { resp.body?.string() }.getOrNull().orEmpty()
                    if (!resp.isSuccessful) {
                        if (cont.isActive) cont.resumeWithException(GatewayException.http(resp.code, text))
                    } else if (cont.isActive) {
                        cont.resume(text)
                    }
                }
            }
        })
    }

    private fun partsResponse(parts: List<GeminiPart>) = GeminiResponse(candidates = listOf(GeminiCandidate(content = GeminiContent("model", parts), finishReason = "STOP")))
    private fun callsResponse(calls: List<GeminiFunctionCall>) = partsResponse(calls.map { GeminiPart(functionCall = it) })
    private fun textResponse(text: String) = partsResponse(listOf(GeminiPart(text = text)))

    private companion object {
        const val DEFAULT_OPENAI_URL = "https://api.openai.com/v1/chat/completions"
        const val MAX_FLAT_CHARS = 6000
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
