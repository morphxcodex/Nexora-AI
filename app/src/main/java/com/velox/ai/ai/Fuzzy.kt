package com.velox.ai.ai

/**
 * tolerant matching for everything the user says by voice or types quickly – spelling
 * mistakes, Banglish, half-heard words. Pure functions (unit-tested) used for app names,
 * contacts, screen labels and the Send button.
 */
object Fuzzy {

    /**

 */
    fun normalize(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC).lowercase().filter {
        it.isLetterOrDigit() || Character.getType(it.code) in MARKS
    }

    private val MARKS = setOf(Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt())

    /** Classic edit distance (insert / delete / substitute), O(n·m) – strings here are short. */
    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    /** How many typos are forgiven for a word of this length (short words: none / one). */
    fun allowedDistance(len: Int): Int = when {
        len >= 8 -> 3
        len >= 6 -> 2
        len >= 4 -> 1
        else -> 0
    }

    private fun isBanglaChar(c: Char): Boolean = c in '\u0980'..'\u09FF'
    private fun isLatinChar(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z'
    fun hasBangla(s: String): Boolean = s.any { isBanglaChar(it) }
    fun hasLatinLetters(s: String): Boolean = s.any { isLatinChar(it) }

    /** True when one text is written in Bangla letters only and the other in English letters only. */
    fun crossScript(a: String, b: String): Boolean =
        (hasBangla(a) && !hasLatinLetters(a) && hasLatinLetters(b) && !hasBangla(b)) ||
            (hasBangla(b) && !hasLatinLetters(b) && hasLatinLetters(a) && !hasBangla(a))

    /** Bangla consonant → rough sound class (vowels are dropped: names differ mostly in their vowels). */
    private val BN_SOUND: Map<Char, Char> = mapOf(
        'ক' to 'k', 'খ' to 'k', 'গ' to 'g', 'ঘ' to 'g', 'ঙ' to 'n', 'চ' to 'c', 'ছ' to 'c', 'জ' to 'j', 'ঝ' to 'j', 'ঞ' to 'n',
        'ট' to 't', 'ঠ' to 't', 'ড' to 't', 'ঢ' to 't', 'ণ' to 'n', 'ত' to 't', 'থ' to 't', 'দ' to 't', 'ধ' to 't', 'ন' to 'n',
        'প' to 'b', 'ফ' to 'b', 'ব' to 'b', 'ভ' to 'b', 'ম' to 'm', 'য' to 'j', 'র' to 'r', 'ল' to 'l',
        'শ' to 's', 'ষ' to 's', 'স' to 's', 'হ' to 'h', '\u09DC' to 'r', '\u09DD' to 'r', 'ৎ' to 't', 'ং' to 'n',
    )

    private val LATIN_DIGRAPHS = listOf(
        "kh" to "k", "gh" to "g", "ch" to "c", "jh" to "j", "th" to "t", "dh" to "t", "ph" to "b", "bh" to "b", "sh" to "s", "ng" to "n",
    )

    /** The consonant skeleton of one word, Bangla or English, so both spellings of a name end up equal. */
    fun soundKey(word: String): String {
        val w = java.text.Normalizer.normalize(word, java.text.Normalizer.Form.NFC)
            .replace("\u09A1\u09BC", "\u09DC").replace("\u09A2\u09BC", "\u09DD")
            .replace("\u09AF\u09BC", "")
        val raw = StringBuilder()
        if (hasBangla(w)) {
            for (c in w) BN_SOUND[c]?.let { raw.append(it) }
        } else {
            var t = w.lowercase().filter { it in 'a'..'z' }
            for ((from, to) in LATIN_DIGRAPHS) t = t.replace(from, to)
            for (c in t) when (c) {
                'a', 'e', 'i', 'o', 'u', 'y', 'w' -> {}
                'd' -> raw.append('t')
                'p', 'f', 'v' -> raw.append('b')
                'c', 'q', 'x' -> raw.append('k')
                'z' -> raw.append('j')
                else -> raw.append(c)
            }
        }
        val out = StringBuilder()
        for (c in raw) if (out.isEmpty() || out.last() != c) out.append(c)   // "mm" → "m"
        return out.toString()
    }

    private fun words(s: String): List<String> =
        s.split(Regex("[^\\p{L}\\p{M}]+")).filter { it.isNotEmpty() }

    /**
     * Every word of [query] sounds like some word of [label] (other script). A short word (fewer than three consonants) only counts
     * together with at least one solid word – alone it is too ambiguous – and one slip is forgiven only for longer words.
     */
    fun soundsLike(label: String, query: String): Boolean {
        val lw = words(label).map { soundKey(it) }.filter { it.isNotEmpty() }
        val qw = words(query).map { soundKey(it) }.filter { it.isNotEmpty() }
        if (lw.isEmpty() || qw.isEmpty()) return false
        val hit = qw.map { q -> lw.any { l -> l == q || (minOf(l.length, q.length) >= 4 && levenshtein(l, q) <= 1) } }
        return hit.all { it } && qw.any { it.length >= 3 }
    }

    /**
     * True when [label] and [query] mean the same thing: equal, one contains the other (≥ 3 chars)
     * or they differ by at most the tolerated number of typos. Works across scripts too –
     * "mesenger" ≈ "Messenger", "you tube" ≈ "YouTube", "instragram" ≈ "Instagram".
     */
    fun matches(label: String, query: String): Boolean {
        val a = normalize(label)
        val b = normalize(query)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val shorter = minOf(a.length, b.length)
        if (shorter >= 3 && (a.contains(b) || b.contains(a))) return true
        // a Bangla name against an English label (or the other way round) is compared by sound
        if (crossScript(label, query)) return soundsLike(label, query)
        if (shorter < 4) return false
        return levenshtein(a, b) <= allowedDistance(shorter)
    }

    /**
     * Strict variant for screen labels: equal or within the typo budget – NO "contains", so a
     * request for "Play" can never hit "Playlist" or "Autoplay" (those are handled by the exact /
     * whole-word steps first).
     */
    fun similar(label: String, query: String): Boolean {
        val a = normalize(label)
        val b = normalize(query)
        val shorter = minOf(a.length, b.length)
        if (a.isEmpty() || b.isEmpty() || shorter < 4) return a == b && a.isNotEmpty()
        return a == b || levenshtein(a, b) <= allowedDistance(shorter)
    }

    /** The option closest to [query] (unique best, inside the typo budget) or null. */
    fun best(query: String, options: Collection<String>): String? {
        val b = normalize(query)
        if (b.isEmpty()) return null
        var best: String? = null
        var bestScore = Int.MAX_VALUE
        for (o in options) {
            val a = normalize(o)
            if (a.isEmpty()) continue
            if (a == b) return o
            val shorter = minOf(a.length, b.length)
            val d = when {
                shorter >= 3 && (a.contains(b) || b.contains(a)) -> 0
                shorter < 4 -> Int.MAX_VALUE
                else -> levenshtein(a, b).takeIf { it <= allowedDistance(shorter) } ?: Int.MAX_VALUE
            }
            if (d < bestScore) { bestScore = d; best = o }
        }
        if (best != null && bestScore < Int.MAX_VALUE) return best
        // nothing matched in the same script – accept ONE option that sounds the same in the other script
        val sounding = options.filter { crossScript(it, query) && soundsLike(it, query) }
        return sounding.singleOrNull()
    }
}
