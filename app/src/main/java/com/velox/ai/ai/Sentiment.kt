package com.velox.ai.ai

import com.velox.ai.service.Mood

/**
 * reads the mood out of a sentence (emoji + words, English and Bangla) so the face can
 * laugh, cry, glow or look surprised while the user and the assistant talk.
 */
object Sentiment {
    private val CRY = listOf(
        "😢", "😭", "💔", "🥺", "crying", "i cried", "so sad", "miss you", " কাঁদ", "কান্না", "কাঁদলাম", "কাঁদছি", "কষ্ট", "মন খারাপ",
        "দুঃখ", "শোক", "বুক ফাটে", "কান্না আসছে", "কেঁদে ফেল",
    )
    private val LAUGH = listOf(
        "😂", "🤣", "😆", "😄", "😁", "haha", "ha ha", "lol", "lmao", "rofl", "joke", "funny", "মজা", "হাসি", "হাসাহাসি", "হাহা",
        "হি হি", "খিলখিল", "কৌতুক", "হাসালে", "হাসো", "হাসিয়ে", "হাসতে",
    )
    private val SURPRISE = listOf(
        "😮", "😲", "🤯", "wow", "omg", "really?", "অবাক", "ওয়াও", "সত্যি?", "আশ্চর্য", "বাহ্", "unbelievable", "no way",
    )
    private val HAPPY = listOf(
        "😀", "😃", "😊", "😍", "🥰", "😎", "🤗", "🎉", "💚", "great", "awesome", "love it", "glad", "happy", "thanks", "thank you",
        "nice", "wonderful", "perfect", "ভালো", "খুশি", "চমৎকার", "অসাধারণ", "ধন্যবাদ", "অভিনন্দন", "দারুণ", "আনন্দ", "জবরদস্ত", "সুন্দর",
    )

    fun moodOf(text: String): Mood? {
        val t = text.lowercase()
        if (t.isBlank()) return null
        if (CRY.any { it in t }) return Mood.CRY
        if (LAUGH.any { it in t }) return Mood.LAUGH
        if (SURPRISE.any { it in t }) return Mood.SURPRISED
        if (HAPPY.any { it in t }) return Mood.HAPPY
        return null
    }
}
