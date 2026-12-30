package com.velox.ai.voice

/**
 * Pure helpers for the half-duplex microphone the assistant never listens to its own voice.
 * Kept free of Android types so they are unit-tested on the JVM.
 */

/** Lower-case, punctuation / whitespace collapsed, Bangla + Arabic-Indic digits → ASCII. */
fun normalizeSpeech(s: String): String {
    var t = s.trim().lowercase()
    t = Regex("[০-৯]").replace(t) { m -> (m.value[0] - '০').toString() }
    t = Regex("[۰-۹]").replace(t) { m -> (m.value[0] - '۰').toString() }
    t = Regex("[^\\p{L}\\p{N}]+").replace(t, " ")
    return t.replace(Regex("\\s+"), " ").trim()
}

/** Short answers / commands that must never be mistaken for an echo of the assistant's own voice. */
private val NEVER_ECHO = setOf(
    "yes", "no", "ok", "okay", "yeah", "yep", "nope", "stop", "cancel", "confirm", "sure",
    "হ্যাঁ", "না", "জি", "জী", "ঠিক আছে", "অনুমতি দিলাম", "থামো", "স্টপ", "বন্ধ করো",
)

/**
 * True when [transcript] is (a fragment of) what the assistant just said – i.e. the microphone
 * picked up the speaker instead of the user. Only results that arrive during the speech or within
 * [windowMs] after it ended count; a long enough fragment that appears inside the spoken text
 * (≥ 60 % of it as one continuous piece) is an echo.
 */
fun isEchoOfSpoken(transcript: String, spoken: String, spokenEndedAt: Long, now: Long, windowMs: Long = 2_500): Boolean {
    if (now < spokenEndedAt || now - spokenEndedAt > windowMs) return false
    val t = normalizeSpeech(transcript)
    val sp = normalizeSpeech(spoken)
    if (t.length < 6 || sp.length < 6) return false
    if (t in NEVER_ECHO) return false
    if (sp.contains(t)) return true
    val common = longestCommonSubstring(t, sp)
    return common.length >= 12 && common.length >= t.length * 0.6
}

private fun longestCommonSubstring(a: String, b: String): String {
    if (a.isEmpty() || b.isEmpty()) return ""
    val prev = IntArray(b.length + 1)
    val cur = IntArray(b.length + 1)
    var best = 0
    var bestEnd = 0
    for (i in 1..a.length) {
        for (j in 1..b.length) {
            cur[j] = if (a[i - 1] == b[j - 1]) prev[j - 1] + 1 else 0
            if (cur[j] > best) { best = cur[j]; bestEnd = i }
        }
        System.arraycopy(cur, 0, prev, 0, cur.size)
    }
    return a.substring(bestEnd - best, bestEnd)
}
