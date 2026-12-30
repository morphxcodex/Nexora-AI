package com.velox.ai.data.memory

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** One remembered fact ("User's sister is named Nusrat"). */
@Serializable
data class MemoryFact(val text: String, val at: Long)

/**
 * Long-term memory of the agent: short factual sentences the user told the assistant, kept on the
 * device (plain SharedPreferences – nothing personal leaves the phone). The most recent facts are
 * injected into every system prompt so the assistant *knows* them without a tool call; the
 * `remember` / `recall` / `forget` tools let the model manage them during a conversation.
 */
@Singleton
class MemoryStore @Inject constructor(@ApplicationContext context: Context) {

    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _facts = MutableStateFlow(load())
    val facts: StateFlow<List<MemoryFact>> = _facts.asStateFlow()

    @Synchronized
    fun remember(fact: String): String {
        val clean = fact.trim().replace(Regex("\\s+"), " ")
        if (clean.length < 3) return "ERROR: Nothing to remember – give one short sentence."
        if (clean.length > 240) return "ERROR: Keep a memory to one short sentence (max 240 characters)."
        val current = _facts.value.toMutableList()
        // same fact (ignoring case) → refresh its timestamp instead of duplicating
        current.removeAll { it.text.equals(clean, true) }
        current += MemoryFact(clean, System.currentTimeMillis())
        while (current.size > MAX_FACTS) current.removeAt(0)
        persist(current)
        return "Remembered: $clean"
    }

    @Synchronized
    fun forget(query: String?): String {
        val current = _facts.value.toMutableList()
        if (query.isNullOrBlank() || query.trim().equals("all", true) || query.trim().equals("everything", true)) {
            val n = current.size
            persist(emptyList())
            return if (n == 0) "There was nothing to forget." else "Forgot all $n " + plural(n, "memory", "memories") + "."
        }
        val q = query.trim()
        val matches = current.filter { it.text.contains(q, true) }
        if (matches.isEmpty()) return "ERROR: No memory matches \"$q\"."
        current.removeAll { it.text.contains(q, true) }
        persist(current)
        return "Forgot " + matches.size + " " + plural(matches.size, "memory", "memories") + "."
    }

    /** Tool result: the stored facts (optionally filtered by a keyword). */
    fun recall(query: String?): String {
        val q = query?.trim().orEmpty()
        val list = _facts.value.asReversed().filter { q.isEmpty() || it.text.contains(q, true) }
        if (list.isEmpty()) return if (q.isEmpty()) "Nothing remembered yet." else "No memory matches \"$q\"."
        return list.joinToString("\n") { "- ${it.text}" }
    }

    /** Compact block for the system prompt (newest first), or an empty string when nothing is stored. */
    fun summaryForPrompt(limit: Int = 12): String =
        _facts.value.asReversed().take(limit).joinToString("\n") { "- ${it.text}" }

    @Synchronized
    fun clear() = persist(emptyList())

    /** Writes straight to disk (synchronous `commit`) – a fact remembered seconds before the app is killed is never lost. */
    private fun persist(list: List<MemoryFact>) {
        prefs.edit().putString(KEY, json.encodeToString(kotlinx.serialization.builtins.ListSerializer(MemoryFact.serializer()), list)).commit()
        commit_ += 1
        _facts.value = list
    }
    private var commit_ = 0

    private fun load(): List<MemoryFact> = runCatching {
        json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(MemoryFact.serializer()), prefs.getString(KEY, "[]") ?: "[]")
    }.getOrDefault(emptyList())

    private fun plural(n: Int, one: String, many: String): String = if (n == 1) one else many

    private companion object {
        const val FILE = "velox_memory"
        const val KEY = "facts"
        const val MAX_FACTS = 60
    }
}
