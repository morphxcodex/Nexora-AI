package com.velox.ai.service

/**
 * where the user wants the floating face – understood from spoken or typed requests in
 */
enum class MascotPlacement(val id: String, val label: String) {
    TOP_LEFT("top_left", "the top-left corner"),
    TOP_RIGHT("top_right", "the top-right corner"),
    BOTTOM_LEFT("bottom_left", "the bottom-left corner"),
    BOTTOM_RIGHT("bottom_right", "the bottom-right corner"),
    LEFT("left", "the left side"),
    RIGHT("right", "the right side"),
    TOP("top", "the top"),
    BOTTOM("bottom", "the bottom"),
    CENTRE("centre", "the centre"),
    /** "move aside" – the nearest left or right edge, at the current height. */
    ASIDE("aside", "the side"),
    HIDE("hide", "hidden"),
    SHOW("show", "visible again");

    companion object {
        private val SUBJECT = listOf(
            "face", "mascot", "emoji", "orb", "ball", "bubble", "yourself", "you",
            "ফেস", "ম্যাসকট", "ইমোজি", "বল", "গোল", "নিজে", "তুমি", "আপনি", "তোমাকে", "আপনাকে", "এটা", "ওরে",
        )
        private val MOVE_VERB = listOf(
            "move", "shift", "slide", "dock", "put", "place", "keep", "jump", "go", "come", "get", "step",
            "সরে", "সরা", "সরাও", "যাও", "যান", "রাখো", "রাখুন", "আনো", "আনুন", "নাও", "নিয়ে", "লাফাও", "ডাকো", "ডাকুন", "এসো", "আসো", "ওঠাও", "নামাও",
        )
        private val ASIDE_W = listOf("move aside", "step aside", "get out of the way", "make room", "out of the way", "সরে যাও", "সরে যান", "সরে দাঁড়াও", "পথ ছেড়ে", "জায়গা ছেড়ে")
        private val TOP_W = listOf("top", "upper", "up", "above", "উপর", "ওপর", "উর্ধ্ব", "মাথার দিকে")
        private val BOTTOM_W = listOf("bottom", "lower", "down", "below", "নিচ", "পায়ের দিকে")
        private val LEFT_W = listOf("left", "বাম", "লেফট")
        private val RIGHT_W = listOf("right", "ডান", "রাইট")
        private val CORNER_W = listOf("corner", "কোণা", "কোণ")
        private val SIDE_W = listOf("side", "edge", "পাশে", "কিনারা", "ধারে")
        private val CENTRE_W = listOf("center", "centre", "middle", "মাঝ", "মাঝখানে", "মাঝে")
        private val HIDE_W = listOf("hide", "hidden", "hide it", "লুকা", "লুকিয়ে", "লুকাও", "আড়াল")
        private val SHOW_W = listOf("show", "bring back", "come back", "back here", "ফিরে আয়", "ফিরে আসো", "আবার দেখাও", "সামনে আয়")
        /** Never a placement: these words make "up / down / left / right" part of another command. */
        private val BLOCK = listOf(
            "scroll", "স্ক্রল", "swipe", "page", "video", "ভিডিও", "song", "গান", "volume", "ভলিউম", "brightness",
            "message", "মেসেজ", "notification", "alarm", "অ্যালার্ম", "timer", "brightness", "zoom", "photo", "ছবি",
        )

        /** English words must match as whole words ("up" ≠ "update"); Bangla is matched as a substring. */
        private fun has(t: String, w: String): Boolean =
            if (w.all { it.code < 128 }) Regex("(?<![a-z0-9])" + Regex.escape(w) + "(?![a-z0-9])").containsMatchIn(t) else nfc(w) in t
        private fun any(t: String, words: List<String>) = words.any { has(t, it) }

        /**
 * Bangla vowels can be encoded in two ways (precomposed / decomposed) – one form for everything.
 */
        private fun nfc(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)

        fun parse(raw: String): MascotPlacement? {
            val t = nfc(" " + raw.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]+"), " ").replace(Regex("\\s+"), " ").trim() + " ")
            return parseNfc(t)
        }

        private fun parseNfc(t: String): MascotPlacement? {
            if (t.length < 3) return null
            if (any(t, BLOCK)) return null
            val aboutMascot = any(t, SUBJECT)
            val hasVerb = any(t, MOVE_VERB)
            // A position word alone ("up" in "up there") is not enough: the face or a move verb must be in the sentence.
            if (!aboutMascot && !hasVerb) return null
            if (any(t, HIDE_W)) return HIDE
            if (any(t, SHOW_W)) return SHOW
            val top = any(t, TOP_W); val bottom = any(t, BOTTOM_W)
            val left = any(t, LEFT_W); val right = any(t, RIGHT_W)
            val corner = any(t, CORNER_W); val side = any(t, SIDE_W); val centre = any(t, CENTRE_W)
            if (!top && !bottom && !left && !right && !corner && !side && !centre && any(t, ASIDE_W)) return ASIDE
            return when {
                left && top -> TOP_LEFT
                right && top -> TOP_RIGHT
                left && bottom -> BOTTOM_LEFT
                right && bottom -> BOTTOM_RIGHT
                left -> if (corner) TOP_LEFT else LEFT
                right -> if (corner) TOP_RIGHT else RIGHT
                top -> TOP
                bottom -> BOTTOM
                centre -> CENTRE
                side -> ASIDE
                corner -> if (aboutMascot || hasVerb) TOP_RIGHT else null
                else -> null
            }
        }
    }
}
