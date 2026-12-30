package com.velox.ai.ai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Thrown for any Gemini API failure (network, HTTP error, blocked prompt, empty response).
 * [retryable] marks transient failures (rate limit, overload, network) that are retried with backoff;
 * [retryAfterMs] carries the server's Retry-After hint when present.
 */
class GeminiException(message: String, val code: Int = 0, val retryAfterMs: Long? = null) : Exception(message) {
    val retryable: Boolean get() = code in RETRYABLE_CODES || message?.startsWith("Network error") == true
    companion object { val RETRYABLE_CODES = setOf(408, 425, 429, 500, 502, 503, 504) }
}

/* ───────────────────────────── Request DTOs ───────────────────────────── */

@Serializable
data class GeminiContent(val role: String, val parts: List<GeminiPart>)

/**
 * One content part. Parts received from the model that carry a [thoughtSignature] (Gemini 3+)
 * must be sent back *exactly as received* – see https://ai.google.dev/gemini-api/docs/thought-signatures.
 */
@Serializable
data class GeminiPart(
    val text: String? = null,
    @SerialName("inlineData") val inlineData: GeminiInlineData? = null,
    val functionCall: GeminiFunctionCall? = null,
    val functionResponse: GeminiFunctionResponse? = null,
    /** True for "thought" summary parts returned by thinking models (never sent back). */
    val thought: Boolean? = null,
    /** Opaque reasoning token. Mandatory on functionCall parts of the current turn (Gemini 3 → HTTP 400 if missing). */
    @SerialName("thoughtSignature") val thoughtSignature: String? = null,
)

@Serializable
data class GeminiInlineData(
    @SerialName("mimeType") val mimeType: String,
    val data: String,
)

@Serializable
data class GeminiFunctionCall(val name: String, val args: JsonObject? = null, /** Call id (Gemini 3) – echo it back in the functionResponse. */ val id: String? = null)

@Serializable
data class GeminiFunctionResponse(val name: String, val response: JsonObject, val id: String? = null)

@Serializable
data class GeminiRequest(
    val systemInstruction: GeminiContent? = null,
    val contents: List<GeminiContent>,
    val tools: List<GeminiTool>? = null,
    val toolConfig: GeminiToolConfig? = null,
    val generationConfig: GeminiGenerationConfig? = null,
)

@Serializable
data class GeminiTool(val functionDeclarations: List<GeminiFunctionDeclaration>)

@Serializable
data class GeminiFunctionDeclaration(
    val name: String,
    val description: String,
    val parameters: GeminiSchema? = null,
)

/** OpenAPI-3 style schema understood by Gemini's function-calling API. */
@Serializable
data class GeminiSchema(
    val type: String,
    val description: String? = null,
    val properties: Map<String, GeminiSchema>? = null,
    val required: List<String>? = null,
    val items: GeminiSchema? = null,
    @SerialName("enum") val enumValues: List<String>? = null,
)

@Serializable
data class GeminiToolConfig(val functionCallingConfig: GeminiFunctionCallingConfig)

@Serializable
data class GeminiFunctionCallingConfig(val mode: String = "AUTO")

@Serializable
data class GeminiGenerationConfig(
    val temperature: Float = 0.4f,
    val topP: Float? = null,
    val maxOutputTokens: Int = 4096,
    val thinkingConfig: GeminiThinkingConfig? = null,
)

/**
 * thinkingBudget = 0 disables "thinking" on Flash-class models → much faster voice replies.
 * Some generations (e.g. Flash-Lite) reject the field with HTTP 400; [GeminiApi] then retries
 * without it and remembers that for the model.
 */
@Serializable
data class GeminiThinkingConfig(val thinkingBudget: Int, val includeThoughts: Boolean? = null)

/* ───────────────────────────── Response DTOs ───────────────────────────── */

@Serializable
data class GeminiResponse(
    val candidates: List<GeminiCandidate>? = null,
    val promptFeedback: GeminiPromptFeedback? = null,
)

@Serializable
data class GeminiCandidate(
    val content: GeminiContent? = null,
    val finishReason: String? = null,
    val safetyRatings: JsonElement? = null,
)

@Serializable
data class GeminiPromptFeedback(val blockReason: String? = null)

/** Shape of a non-2xx response body: {"error": {"code": 400, "message": "...", "status": "INVALID_ARGUMENT"}} */
@Serializable
data class GeminiErrorEnvelope(val error: GeminiError? = null)

@Serializable
data class GeminiError(val code: Int = 0, val message: String = "", val status: String = "")

@Serializable
data class GeminiModelList(val models: List<GeminiModelInfo>? = null)

@Serializable
data class GeminiModelInfo(
    val name: String,
    val displayName: String? = null,
    val supportedGenerationMethods: List<String>? = null,
)

/* ───────────────────────────── JSON argument helpers ─────────────────────────────
 * Gemini occasionally returns numbers as strings or booleans as "on"/"true".
 * These helpers make tool execution tolerant of that. */

fun JsonObject.str(key: String): String? {
    val p = this[key] as? JsonPrimitive ?: return null
    if (p is kotlinx.serialization.json.JsonNull) return null
    return p.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
}

fun JsonObject.int(key: String): Int? {
    val p = this[key] as? JsonPrimitive ?: return null
    return p.intOrNull ?: p.contentOrNull?.trim()?.toIntOrNull()
}

fun JsonObject.bool(key: String): Boolean? {
    val p = this[key] as? JsonPrimitive ?: return null
    p.booleanOrNull?.let { return it }
    return when (p.contentOrNull?.trim()?.lowercase()) {
        "on", "true", "1", "enable", "enabled", "yes", "turn on" -> true
        "off", "false", "0", "disable", "disabled", "no", "turn off" -> false
        else -> null
    }
}
