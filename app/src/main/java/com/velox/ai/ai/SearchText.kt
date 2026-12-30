package com.velox.ai.ai

/**
 * "type exactly what was said".
 *
 * A search phrase, a channel name or a song title must reach the search box as the user said it:
 * knows the user's own sentence, so it can check the text before it is typed: [verbatimFix] returns
 * the phrase to type instead when the model's text is a translation or a truncation of a Latin /
 * quoted phrase in the user's words – or `null` when the text is already faithful.
 */
object SearchText {
    /** English words that appear in a request but are never part of the phrase ("play", "open", "song", …). */
    private val STOP_WORDS = setOf(
        "play", "plays", "playing", "played", "song", "songs", "video", "videos", "music", "movie", "movies", "official",
        "open", "opens", "opening", "launch", "search", "searching", "find", "look", "google", "go", "show",
        "the", "and", "or", "for", "of", "on", "in", "to", "a", "an", "at", "by", "with", "from", "up", "down",
        "channel", "channels", "group", "groups", "page", "please", "pls", "me", "this", "that", "now", "app",
        "send", "message", "text", "call", "new", "chat", "note", "scroll", "tap", "click", "type", "get", "my",
        "i", "want", "need", "can", "you", "it", "is", "ok", "okay", "hi", "hello", "hey", "vs", "versus",
        "bhai", "bro", "dor", "koro", "kor", "koren", "amar", "ami", "theke", "ele", "esi", "tah", "ta", "ti",
    )
    /** App names are passed as appName, never typed as a search phrase. */
    private val APP_WORDS = setOf(
        "telegram", "youtube", "facebook", "whatsapp", "messenger", "instagram", "chrome", "bkash", "nagad", "settings",
        "camera", "gallery", "google", "twitter", "tiktok", "snapchat", "gmail", "maps", "spotify", "imo", "phonepe", "browser",
    )
    /** Request verbs that may stand in front of a phrase ("play Shape of You"). */
    private val LEAD_TRIM = setOf("play", "open", "search", "find", "show", "launch", "go", "type", "put", "start")
    /** Request words that may follow a phrase ("Shape of You song") – kept small so "of You" style title words survive. */
    private val TRAIL_TRIM = setOf("song", "songs", "video", "videos", "music", "movie", "movies", "official", "please", "pls", "now", "channel", "channels", "page", "bhai", "bro", "dor", "koro", "koren", "ta", "ti")
    private val LATIN_WORD = Regex("[A-Za-z0-9][A-Za-z0-9'’&.+#\\-]*")
    private val QUOTED = Regex("[\"“”]([^\"“”]{2,120})[\"“”]")
    private val GAP_OK = Regex("^[\\s,;/|()*\\-–—:]*$")

    /**
     * The phrases in [command] that deserve verbatim treatment: anything in quotes, plus runs of
     * adjacent Latin words (two or more words that are not all request words, or one brand-like
     * word of at least four letters that is not a request word).
     */
    fun phrases(command: String): List<String> {
        val out = ArrayList<String>()
        QUOTED.findAll(command).forEach { out += it.groupValues[1].trim() }
        val rest = QUOTED.replace(command, " ")
        val matches = LATIN_WORD.findAll(rest).toList()
        var i = 0
        while (i < matches.size) {
            val run = ArrayList<String>()
            run += matches[i].value
            var end = matches[i].range.last + 1
            var j = i + 1
            while (j < matches.size) {
                val gap = rest.substring(end, matches[j].range.first)
                if (GAP_OK.matches(gap)) { run += matches[j].value; end = matches[j].range.last + 1; j++ } else break
            }
            // "play Shape of You song" → "Shape of You" (request verb in front, request word at the end)
            val words = run.map { it.trim('.', ',') }.filter { it.isNotEmpty() }
                .dropWhile { it.lowercase() in LEAD_TRIM }.dropLastWhile { it.lowercase() in TRAIL_TRIM }
            val meaningful = words.filter { it.lowercase() !in STOP_WORDS && it.lowercase() !in APP_WORDS }
            val single = words.size == 1 && meaningful.size == 1 && words[0].length >= 4
            val qualifies = (words.size >= 2 && meaningful.isNotEmpty()) || single
            if (qualifies) out += words.joinToString(" ")
            i = j
        }
        return out.distinct()
    }

    /**
     * Returns the phrase that should be typed instead of [typed], or `null` when [typed] is fine:
     *  • it already contains every word of a phrase → fine
     *  • it contains only part of a phrase's words ("Infinity" for "Infinity Codex") → the phrase
     *  • it has no Latin letters at all and the command has exactly one phrase (translated) → the phrase
     * The best-overlapping phrase wins; a tie between several phrases is left alone.
     */
    fun verbatimFix(command: String, typed: String): String? {
        val phrases = phrases(command)
        if (phrases.isEmpty()) return null
        val t = typed.trim()
        if (t.isEmpty()) return null
        val tl = t.lowercase()
        var best: String? = null
        var bestHits = 0
        var tie = false
        for (ph in phrases) {
            val words = ph.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            val hits = words.count { w -> Regex("(?<![a-z0-9])" + Regex.escape(w) + "(?![a-z0-9])").containsMatchIn(tl) }
            if (hits == words.size) return null                       // the typed text already carries the whole phrase
            if (hits == 0) continue
            if (hits > bestHits) { bestHits = hits; best = ph; tie = false } else if (hits == bestHits) tie = true
        }
        if (best != null) return if (tie) null else best
        // nothing overlapped: a translated text (no Latin letters) is replaced only when unambiguous
        if (!hasLatin(t) && phrases.size == 1) return phrases[0]
        return null
    }

    /** True when [text] contains Latin letters. */
    fun hasLatin(text: String): Boolean = Regex("[A-Za-z]").containsMatchIn(text)
}
