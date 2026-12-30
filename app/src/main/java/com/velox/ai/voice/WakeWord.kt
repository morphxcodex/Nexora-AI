package com.velox.ai.voice

/**
 * Wake-word gate: when enabled, a spoken sentence is only treated as a command if it
 * addresses the assistant by name ("Hey Velox, turn on the flashlight").
 * Matching is fuzzy (Levenshtein) so "Vellox" / "Belox" still work; [sensitivity]
 * 0.3 = lenient … 1.0 = exact.
 */
object WakeWord {

    /** Returns the command without the wake word, or null if the assistant was not addressed. */
    fun strip(command: String, assistantName: String, sensitivity: Float): String? {
        val target = assistantName.trim().lowercase()
        if (target.isEmpty()) return command
        val tokens = command.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotBlank() }
        val threshold = 0.55f + 0.45f * sensitivity.coerceIn(0f, 1f)
        val hit = tokens.firstOrNull { similarity(it, target) >= threshold } ?: return null
        val regex = Regex("(?i)\\b(hey|hi|ok(ay)?|yo|hello|listen)?\\s*${Regex.escape(hit)}\\b[,.!?]*\\s*")
        return command.replace(regex, "").trim()
    }

    fun similarity(a: String, b: String): Float {
        if (a == b) return 1f
        val d = levenshtein(a, b)
        return 1f - d.toFloat() / maxOf(a.length, b.length).toFloat()
    }

    fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, curr.size)
        }
        return prev[b.length]
    }
}
