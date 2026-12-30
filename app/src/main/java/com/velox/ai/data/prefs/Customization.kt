package com.velox.ai.data.prefs

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Quiet hours (speech off): a minute-of-day range that may wrap midnight (23:00 → 07:00).
 * [startMinutes] == [endMinutes] means "off". Both are minutes since midnight (0..1439).
 */
fun inQuietHours(nowMinutes: Int, startMinutes: Int, endMinutes: Int): Boolean {
    if (startMinutes == endMinutes) return false
    val s = startMinutes.coerceIn(0, 1439)
    val e = endMinutes.coerceIn(0, 1439)
    val n = nowMinutes.coerceIn(0, 1439)
    return if (s < e) n in s until e else n >= s || n < e
}

/** "23:30" / "7:05" → minutes since midnight; null when the text is not a time. */
fun parseTimeMinutes(raw: String): Int? {
    val m = Regex("^\\s*(\\d{1,2})\\s*[:.]\\s*(\\d{2})\\s*$").find(raw) ?: return null
    val h = m.groupValues[1].toIntOrNull() ?: return null
    val min = m.groupValues[2].toIntOrNull() ?: return null
    if (h !in 0..23 || min !in 0..59) return null
    return h * 60 + min
}

/** How much of an answer is read aloud after an action (Settings → Voice → Spoken reply length). */
object SpeechVerbosity {
    const val SHORT = "short"
    const val FULL = "full"
    val ALL = listOf(SHORT, FULL)
    fun label(v: String): String = if (v == FULL) "Full answer" else "Short confirmation"
}

/**
 * One switchable instruction set ("skill") the user can install and activate – e.g. "Office
 * assistant", "Bangla tutor", "Coder". The built-in safety rules always stay on top; the active
 * set is appended to the system prompt (see `buildSystemPrompt`).
 */
@Serializable
data class InstructionProfile(
    val id: String,
    val name: String,
    val content: String = "",
    val builtin: Boolean = false,
) {
    companion object {
        const val BUILTIN_ID = "builtin"
        val BUILTIN = InstructionProfile(id = BUILTIN_ID, name = "Velox assistant", content = "", builtin = true)
        fun newId(): String = "p" + System.currentTimeMillis().toString(36) + (0..999).random()
    }
}

/** JSON codec for the persisted profile list + helpers to find / activate one. */
object InstructionProfiles {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val serializer = ListSerializer(InstructionProfile.serializer())
    val DEFAULT_LIST: List<InstructionProfile> = listOf(InstructionProfile.BUILTIN)

    fun decode(raw: String?): List<InstructionProfile> {
        val list = raw?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }
            .orEmpty()
            .filter { it.name.isNotBlank() }
            .map { it.copy(id = it.id.ifBlank { InstructionProfile.newId() }) }
        // The built-in set is always present and always exactly one entry.
        return listOf(InstructionProfile.BUILTIN) + list.filter { it.id != InstructionProfile.BUILTIN_ID && !it.builtin }
    }

    fun encode(list: List<InstructionProfile>): String = runCatching { json.encodeToString(serializer, list) }.getOrDefault("[]")

    fun find(list: List<InstructionProfile>, id: String): InstructionProfile =
        list.firstOrNull { it.id == id } ?: InstructionProfile.BUILTIN

    fun activeId(list: List<InstructionProfile>, id: String): String =
        if (list.any { it.id == id }) id else InstructionProfile.BUILTIN_ID

    /** Case-insensitive match by exact name first, then "contains" in either direction. */
    fun match(list: List<InstructionProfile>, query: String): InstructionProfile? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return list.firstOrNull { it.name.trim().lowercase() == q }
            ?: list.firstOrNull { it.name.lowercase().contains(q) }
            ?: list.firstOrNull { q.contains(it.name.lowercase()) && it.name.isNotBlank() }
    }
}

/** Request shapes the custom gateway can speak (Settings → Custom gateway). */
object GatewayMode {
    const val OPENAI = "openai"      // OpenAI-compatible /chat/completions (OpenRouter, Groq, Ollama, proxies …)
    const val GEMINI = "gemini"      // Gemini-compatible relay (:generateContent) with own URL + headers
    const val QUERY = "query"        // plain URL with the message as ?text=… (GET or form POST)
    const val JSON = "json"          // user-written JSON body template with {text} {system} {history} {model}
    val ALL = listOf(OPENAI, GEMINI, QUERY, JSON)
    fun label(mode: String): String = when (mode) {
        OPENAI -> "OpenAI-compatible"
        GEMINI -> "Gemini-compatible"
        QUERY -> "Query URL"
        JSON -> "Custom JSON"
        else -> mode
    }
    fun hint(mode: String): String = when (mode) {
        OPENAI -> "https://api.openai.com/v1/chat/completions · https://openrouter.ai/api/v1/chat/completions · http://192.168.0.5:11434/v1/chat/completions"
        GEMINI -> "https://your-relay.example.com/v1beta  (the app adds /models/<model>:generateContent)"
        QUERY -> "https://mysite.com/chat?text={text}"
        JSON -> "https://mysite.com/api/ask"
        else -> "https://mysite.com/api/ask"
    }
}

/** Starter instruction sets – one tap adds them, then they can be edited freely. */
val INSTRUCTION_TEMPLATES: List<Pair<String, String>> = listOf(
    "Office assistant" to "You are a calm, formal office assistant. Reply in short, polite sentences, " +
        "use a professional tone, and keep every confirmation to one line. Before doing anything on the phone, " +
        "state what you will do in five words or less, then do it.",
    "Bangla tutor" to "Explain everything in simple Bangla (বাংলা) first, then give the English term in brackets. " +
        "Use short examples from everyday life in Bangladesh. When the user asks about studies, give a step-by-step " +
        "plan with no more than five steps.",
    "Coder" to "When the user asks about code or technology, answer precisely: name the exact function, setting or " +
        "command, then one short example. Prefer the simplest working solution. No long introductions.",
    "Storyteller" to "Turn answers into vivid, friendly mini-stories with a clear beginning, middle and end. " +
        "Keep them under 120 words when spoken. Stay factual – never invent facts, only the telling is playful.",
)
