package com.velox.ai.voice.live

import android.util.Base64
import android.util.Log
import com.velox.ai.ai.GeminiFunctionDeclaration
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Model ids that only exist on the Live (WebSocket) API – they answer 400 on generateContent. */
object LiveModels {
    /** Verified live (Dec 2026): speech-to-speech, Bangla + English, native function calling. */
    const val LIVE = "gemini-3.8-live"
    const val ENDPOINT = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    /** Input/output format of every 3.x Live model: raw 16-bit little-endian PCM, mono. */
    const val SAMPLE_RATE = 24_000
    const val PCM_MIME = "audio/pcm; rate=24000"
    /** Tried next when the primary Live model is busy (429) or gone (404). */
    const val LIVE_ALT = "gemini-3.1-flash-live-preview"
    val ROTATION: List<String> = listOf(LIVE, LIVE_ALT)
}

/** One function call requested by the Live model (id must be echoed in the response). */
data class LiveToolCall(val id: String?, val name: String, val args: JsonObject)

data class LiveToolResult(val id: String?, val name: String, val result: String)

/** Everything the Live server tells us, already decoded. Emitted on OkHttp's reader thread. */
sealed interface LiveEvent {
    /** setupComplete received – the session is ready for audio / text. */
    data object Connected : LiveEvent
    /** Unrecoverable protocol / transport problem (the socket is closed or will close). */
    data class Failed(val message: String) : LiveEvent
    data class VoiceActivity(val started: Boolean) : LiveEvent
    data class UserTranscript(val text: String) : LiveEvent
    /** Incremental transcript of what the model is saying. */
    data class AssistantTranscript(val text: String) : LiveEvent
    /** Raw PCM16 mono 24 kHz bytes spoken by the model. */
    data class AssistantAudio(val pcm: ByteArray) : LiveEvent
    /** The user interrupted the model – stop playback and drop the partial transcript. */
    data object Interrupted : LiveEvent
    data class ToolCalls(val calls: List<LiveToolCall>) : LiveEvent
    data object TurnComplete : LiveEvent
    /** The server will drop the connection soon (10-minute session limit) – reconnect with the handle. */
    data object GoAway : LiveEvent
    data class Closed(val reason: String) : LiveEvent
}

/**
 * Thin client for the Gemini **Live API** (`BidiGenerateContent` over WebSocket).
 *
 * Protocol (verified against the live endpoint, Dec 2026):
 *  - first message is `setup` (model, AUDIO modality, voice, system instruction, tools, VAD config);
 *  - microphone audio is streamed as `realtimeInput.audio` (base64 PCM16 24 kHz) – it must keep
 *    flowing, silence included, because the *server* performs voice-activity detection and ends
 *    the user's turn after `silenceDurationMs` without speech;
 *  - the model answers with `serverContent.modelTurn.parts[].inlineData` (PCM16 24 kHz) plus
 *    `inputTranscription` / `outputTranscription`, `toolCall` for functions and `turnComplete`;
 *  - function results go back as one `toolResponse` carrying every call's id.
 *
 * See https://ai.google.dev/gemini-api/docs/live-api and the Live API reference.
 */
@Singleton
class LiveVoiceSession @Inject constructor() {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val http: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)   // server may be silent while the user is silent
        .connectTimeout(15, TimeUnit.SECONDS)
        .build()
    private val declarationSerializer = ListSerializer(GeminiFunctionDeclaration.serializer())

    @Volatile private var ws: WebSocket? = null
    /** Handle of the latest session checkpoint – lets a reconnect resume the same conversation. */
    @Volatile var resumptionHandle: String? = null
        private set
    /** Model of the session that is (or was last) actually connected – the engine reconnects with it first. */
    @Volatile var connectedModel: String? = null
        private set
    @Volatile private var pendingModel: String? = null
    /** Setup-stage error codes that mean "this model is busy / gone – try the next one". */
    private val ROTATE_CODES = setOf(404, 429, 503)

    val isConnected: Boolean get() = ws != null

    /**
     * Opens a socket and sends the setup message. Connection problems arrive asynchronously as
     * [LiveEvent.Failed] / [LiveEvent.Closed]; returns false only when a socket is already open.
     */
    fun connect(
        apiKey: String,
        model: String,
        voiceName: String,
        systemPrompt: String,
        tools: List<GeminiFunctionDeclaration>,
        resumeHandle: String?,
        /** Models to try, in order, when [model] refuses the handshake (HTTP 429 / 404). */
        rotation: List<String> = emptyList(),
        onEvent: (LiveEvent) -> Unit,
    ): Boolean {
        if (ws != null) return false
        val chain = (listOf(model) + rotation).distinct()
        openModel(0, chain, apiKey, voiceName, systemPrompt, tools, resumeHandle, onEvent)
        return true
    }

    private fun openModel(
        index: Int,
        chain: List<String>,
        apiKey: String,
        voiceName: String,
        systemPrompt: String,
        tools: List<GeminiFunctionDeclaration>,
        resumeHandle: String?,
        onEvent: (LiveEvent) -> Unit,
    ) {
        val model = chain[index]
        val url = "${LiveModels.ENDPOINT}?key=$apiKey"
        val setup = buildSetup(model, voiceName, systemPrompt, tools, resumeHandle)
        pendingModel = model
        val socket = http.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                /** true once setupComplete arrived – model errors after that are session errors, not a bad model. */
                private var established = false

                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.i(TAG, "live socket open → setup ($model)")
                    webSocket.send(setup)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    // A setup rejected by the server arrives as {"error":{"code":429|404|503,…}}:
                    // before any session exists, move on to the next Live model instead of failing.
                    val errCode = runCatching {
                        (json.parseToJsonElement(text) as? JsonObject)?.get("error")?.let { (it as? JsonObject)?.get("code")?.jsonPrimitive?.intOrNull }
                    }.getOrNull()
                    if (!established && errCode != null && errCode in ROTATE_CODES && index < chain.lastIndex) {
                        Log.w(TAG, "live model $model rejected setup (error $errCode) → trying ${chain[index + 1]}")
                        if (ws === webSocket) ws = null
                        openModel(index + 1, chain, apiKey, voiceName, systemPrompt, tools, resumeHandle, onEvent)
                        return
                    }
                    val ev = runCatching { parse(text) }.onFailure { Log.w(TAG, "live parse: ${it.message}") }.getOrNull() ?: return
                    if (ev is LiveEvent.Connected) { established = true; connectedModel = model }
                    onEvent(ev)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    if (ws === webSocket) ws = null
                    onEvent(LiveEvent.Closed("closing $code ${reason.take(120)}".trim()))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (ws === webSocket) ws = null
                    onEvent(LiveEvent.Closed("closed $code ${reason.take(120)}".trim()))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (ws === webSocket) ws = null
                    val code = response?.code
                    // Busy (429) or retired (404) model → silently continue with the next Live model.
                    if ((code == 429 || code == 404) && index < chain.lastIndex) {
                        Log.w(TAG, "live model $model refused (HTTP $code) → trying ${chain[index + 1]}")
                        openModel(index + 1, chain, apiKey, voiceName, systemPrompt, tools, resumeHandle, onEvent)
                        return
                    }
                    onEvent(
                        LiveEvent.Failed(
                            when {
                                code == 429 -> "Live voice is at its concurrency limit right now (HTTP 429)."
                                code != null && code >= 400 -> "Live voice refused the connection (HTTP $code)."
                                else -> "Live voice connection lost: ${t.javaClass.simpleName}"
                            },
                        ),
                    )
                }
            },
        )
        ws = socket
    }

    /** Streams one chunk of microphone audio (PCM16 LE, mono, 24 kHz). */
    fun sendAudio(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        val socket = ws ?: return
        val payload = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("audio", buildJsonObject {
                    put("mimeType", LiveModels.PCM_MIME)
                    put("data", Base64.encodeToString(pcm, Base64.NO_WRAP))
                })
            })
        }
        socket.send(payload.toString())
    }

    /** Tells the server the microphone was switched off (flushes its buffered audio). */
    fun endAudioStream() {
        ws?.send(buildJsonObject { put("realtimeInput", buildJsonObject { put("audioStreamEnd", true) }) }.toString())
    }

    /** Appends text to the conversation without starting a turn (used to seed recent chat history). */
    fun sendHistory(turns: List<Pair<String, String>>) {
        if (turns.isEmpty()) return
        val payload = buildJsonObject {
            put("clientContent", buildJsonObject {
                putJsonArray("turns") {
                    turns.forEach { (role, text) ->
                        add(buildJsonObject {
                            put("role", role)
                            putJsonArray("parts") { add(buildJsonObject { put("text", text) }) }
                        })
                    }
                }
                put("turnComplete", false)
            })
        }
        ws?.send(payload.toString())
    }

    /** Sends a plain text turn from the "user" side (used for system-style prompts such as safety questions). */
    fun sendText(text: String) {
        if (text.isBlank()) return
        val payload = buildJsonObject {
            put("clientContent", buildJsonObject {
                putJsonArray("turns") {
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") { add(buildJsonObject { put("text", text) }) }
                    })
                }
                put("turnComplete", true)
            })
        }
        ws?.send(payload.toString())
    }

    /** Shows the model an image (the screen after an action) without ending the turn – Live accepts inlineData parts in clientContent. */
    fun sendImage(jpegBase64: String, note: String) {
        val payload = buildJsonObject {
            put("clientContent", buildJsonObject {
                putJsonArray("turns") {
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", note) })
                            add(buildJsonObject {
                                put("inlineData", buildJsonObject { put("mimeType", "image/jpeg"); put("data", jpegBase64) })
                            })
                        }
                    })
                }
                put("turnComplete", false)
            })
        }
        ws?.send(payload.toString())
    }

    /** Returns the results of every function call of a toolCall message (ids echoed back). */
    fun sendToolResponses(results: List<LiveToolResult>) {
        if (results.isEmpty()) return
        val payload = buildJsonObject {
            put("toolResponse", buildJsonObject {
                putJsonArray("functionResponses") {
                    results.forEach { r ->
                        add(buildJsonObject {
                            r.id?.let { put("id", it) }
                            put("name", r.name)
                            put("response", buildJsonObject { put("result", r.result) })
                        })
                    }
                }
            })
        }
        ws?.send(payload.toString())
    }

    fun disconnect(reason: String = "client stopped") {
        val socket = ws ?: return
        ws = null
        runCatching { socket.close(1000, reason) }
    }

    /* ───────────────────────────── message building ───────────────────────────── */

    private fun buildSetup(
        model: String,
        voiceName: String,
        systemPrompt: String,
        tools: List<GeminiFunctionDeclaration>,
        resumeHandle: String?,
    ): String {
        val declarations = json.encodeToJsonElement(declarationSerializer, tools)
        val setup = buildJsonObject {
            put("setup", buildJsonObject {
                put("model", "models/$model")
                put("generationConfig", buildJsonObject {
                    putJsonArray("responseModalities") { add("AUDIO") }
                    put("speechConfig", buildJsonObject {
                        put("voiceConfig", buildJsonObject {
                            put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", voiceName) })
                        })
                    })
                    put("temperature", 0.7f)
                })
                put("systemInstruction", buildJsonObject {
                    putJsonArray("parts") { add(buildJsonObject { put("text", systemPrompt) }) }
                })
                if (declarations is JsonArray && declarations.isNotEmpty()) {
                    put("tools", JsonArray(listOf(buildJsonObject { put("functionDeclarations", declarations) })))
                }
                // Transcript of what the model says → shown in the chat and stored as history.
                put("outputAudioTranscription", buildJsonObject {})
                // Server-side VAD: a 0.9 s pause ends the user's turn (default is shorter and cuts
                // people off mid-sentence, which made the agent act on half-heard commands).
                put("realtimeInputConfig", buildJsonObject {
                    put("automaticActivityDetection", buildJsonObject {
                        put("silenceDurationMs", 900)
                        put("prefixPaddingMs", 120)
                    })
                })
                resumeHandle?.let { put("sessionResumption", buildJsonObject { put("handle", it) }) }
            })
        }
        return setup.toString()
    }

    /* ───────────────────────────── message parsing ───────────────────────────── */

    private fun parse(text: String): LiveEvent? {
        if (text.isBlank()) return null
        val m = json.parseToJsonElement(text) as? JsonObject ?: return null
        m["error"]?.let { e ->
            val obj = e as? JsonObject
            return LiveEvent.Failed(obj?.get("message")?.jsonPrimitive?.contentOrNull?.take(200) ?: "Live API error")
        }
        if (m.containsKey("setupComplete")) return LiveEvent.Connected
        if (m.containsKey("goAway")) return LiveEvent.GoAway
        (m["sessionResumptionUpdate"] as? JsonObject)?.get("newHandle")?.jsonPrimitive?.contentOrNull?.let {
            resumptionHandle = it
        }
        (m["voiceActivity"] as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull?.let {
            return LiveEvent.VoiceActivity(it == "ACTIVITY_START")
        }
        (m["toolCall"] as? JsonObject)?.get("functionCalls")?.let { raw ->
            val calls = raw.jsonArray.mapNotNull { el ->
                val fc = el as? JsonObject ?: return@mapNotNull null
                val name = fc["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                LiveToolCall(fc["id"]?.jsonPrimitive?.contentOrNull, name, fc["args"] as? JsonObject ?: JsonObject(emptyMap()))
            }
            return LiveEvent.ToolCalls(calls)
        }
        if (m.containsKey("toolCallCancellation")) return null
        (m["inputTranscription"] as? JsonObject)?.str("text")?.let { return LiveEvent.UserTranscript(it) }
        (m["outputTranscription"] as? JsonObject)?.str("text")?.let { return LiveEvent.AssistantTranscript(it) }
        val sc = m["serverContent"] as? JsonObject ?: return null
        (sc["modelTurn"] as? JsonObject)?.get("parts")?.let { parts ->
            val arr = parts.jsonArray
            var audio: ByteArray? = null
            var transcript: String? = null
            for (el in arr) {
                val part = el as? JsonObject ?: continue
                val inline = part["inlineData"] as? JsonObject
                if (inline != null) {
                    val b64 = inline.str("data") ?: continue
                    runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()?.let { bytes ->
                        audio = if (audio == null) bytes else audio!! + bytes
                    }
                } else part.str("text")?.let { transcript = (transcript ?: "") + it }
            }
            // A part carries either audio or (rarely) text – audio is what we play.
            if (audio != null) return LiveEvent.AssistantAudio(audio!!)
            if (!transcript.isNullOrBlank()) return LiveEvent.AssistantTranscript(transcript!!)
        }
        sc.str("inputTranscription")?.let { return LiveEvent.UserTranscript(it) }
        sc.str("outputTranscription")?.let { return LiveEvent.AssistantTranscript(it) }
        if (sc["interrupted"]?.jsonPrimitive?.contentOrNull == "true") return LiveEvent.Interrupted
        if (sc["turnComplete"]?.jsonPrimitive?.contentOrNull == "true") return LiveEvent.TurnComplete
        return null
    }

    private fun JsonObject.str(key: String): String? {
        val el = this[key] as? kotlinx.serialization.json.JsonPrimitive ?: return null
        if (el is kotlinx.serialization.json.JsonNull) return null
        return el.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private companion object {
        const val TAG = "VeloxLive"
    }
}
