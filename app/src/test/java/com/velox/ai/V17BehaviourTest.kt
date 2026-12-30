package com.velox.ai

import com.velox.ai.ai.Fuzzy
import com.velox.ai.ai.Sentiment
import com.velox.ai.ai.isErrorMessage
import com.velox.ai.data.prefs.DEFAULT_SYSTEM_PROMPT
import com.velox.ai.service.MascotPlacement
import com.velox.ai.service.Mood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V17BehaviourTest {

    /* ───────── spelling mistakes / Banglish ───────── */

    @Test fun `app names are found despite typos`() {
        val apps = listOf("Messenger", "WhatsApp", "Messages", "YouTube", "Instagram", "PhonePe", "bKash", "Facebook", "Chrome")
        assertEquals("Messenger", Fuzzy.best("mesenger", apps))
        assertEquals("Messenger", Fuzzy.best("messenger", apps))
        assertEquals("YouTube", Fuzzy.best("you tube", apps))
        assertEquals("YouTube", Fuzzy.best("utube", apps))
        assertEquals("Instagram", Fuzzy.best("instragram", apps))
        assertEquals("PhonePe", Fuzzy.best("phonepay", apps))
        assertEquals("Facebook", Fuzzy.best("face book", apps))
        assertEquals("bKash", Fuzzy.best("bkas", apps))
    }

    @Test fun `a far-off name is not forced onto an unrelated app`() {
        val apps = listOf("FaceTime", "Calculator", "Clock")
        assertNull(Fuzzy.best("facebook", apps))
        assertNull(Fuzzy.best("ab", apps))
        assertNull(Fuzzy.best("", apps))
    }

    @Test fun `contacts and labels tolerate one or two typos`() {
        assertTrue(Fuzzy.matches("Arafat Rahman", "arafat rahaman"))
        assertTrue(Fuzzy.matches("Arafat Rahman", "Araf"))
        assertTrue(Fuzzy.similar("Settings", "seting"))
        assertTrue(Fuzzy.similar("Send", "sendd"))
        // labels: no "contains" – "Play" must never be treated as "Playlist"
        assertFalse(Fuzzy.similar("Playlist", "Play"))
        assertFalse(Fuzzy.similar("Autoplay", "Play"))
        assertTrue(Fuzzy.similar("Play", "plaay"))
        assertEquals(3, Fuzzy.levenshtein("kitten", "sitting"))
    }

    /* ───────── face placement by voice ───────── */

    @Test fun `placement requests in English are understood`() {
        assertEquals(MascotPlacement.TOP_LEFT, MascotPlacement.parse("move to the top left corner"))
        assertEquals(MascotPlacement.BOTTOM_RIGHT, MascotPlacement.parse("go to the bottom right corner please"))
        assertEquals(MascotPlacement.TOP_RIGHT, MascotPlacement.parse("go to the corner"))
        assertEquals(MascotPlacement.LEFT, MascotPlacement.parse("move to the left side"))
        assertEquals(MascotPlacement.CENTRE, MascotPlacement.parse("come to the centre"))
        assertEquals(MascotPlacement.ASIDE, MascotPlacement.parse("move aside, you are in the way"))
        assertEquals(MascotPlacement.ASIDE, MascotPlacement.parse("please step aside"))
        assertEquals(MascotPlacement.HIDE, MascotPlacement.parse("hide yourself"))
        assertEquals(MascotPlacement.SHOW, MascotPlacement.parse("come back"))
        assertEquals(MascotPlacement.TOP, MascotPlacement.parse("move up"))
    }

    @Test fun `placement requests in Bangla are understood`() {
        assertEquals(MascotPlacement.TOP_RIGHT, MascotPlacement.parse("ডান কোণায় সরে যাও"))
        assertEquals(MascotPlacement.TOP_LEFT, MascotPlacement.parse("বাম দিকের উপরের কোণায় সরে যাও"))
        assertEquals(MascotPlacement.ASIDE, MascotPlacement.parse("সরে যাও"))
        assertEquals(MascotPlacement.LEFT, MascotPlacement.parse("বাম পাশে রাখো"))
        assertEquals(MascotPlacement.CENTRE, MascotPlacement.parse("মাঝখানে আনো"))
        assertEquals(MascotPlacement.HIDE, MascotPlacement.parse("তুমি লুকাও"))
        assertEquals(MascotPlacement.TOP, MascotPlacement.parse("উপরে যাও"))
        assertEquals(MascotPlacement.BOTTOM, MascotPlacement.parse("নিচে নামাও"))
    }

    @Test fun `ordinary commands are never mistaken for a placement`() {
        assertNull(MascotPlacement.parse("can you scroll down"))
        assertNull(MascotPlacement.parse("play a song"))
        assertNull(MascotPlacement.parse("open the file"))
        assertNull(MascotPlacement.parse("turn up the volume"))
        assertNull(MascotPlacement.parse("send a message to Arafat"))
        assertNull(MascotPlacement.parse("উপরের ভিডিওটা চালাও"))
    }

    /* ───────── feelings ───────── */

    @Test fun `feelings are read from Bangla and English words`() {
        assertEquals(Mood.LAUGH, Sentiment.moodOf("হাহা, দারুণ মজা হলো!"))
        assertEquals(Mood.LAUGH, Sentiment.moodOf("Haha that was funny 😂"))
        assertEquals(Mood.CRY, Sentiment.moodOf("আমার খুব মন খারাপ, কাঁদতে ইচ্ছা করছে"))
        assertEquals(Mood.CRY, Sentiment.moodOf("I am so sad today 😢"))
        assertEquals(Mood.SURPRISED, Sentiment.moodOf("Wow, সত্যি?"))
        assertEquals(Mood.HAPPY, Sentiment.moodOf("ধন্যবাদ, অসাধারণ!"))
        assertEquals(Mood.HAPPY, Sentiment.moodOf("Great, thanks a lot"))
        assertNull(Sentiment.moodOf("ফেসবুক খুলে দিয়েছি।"))
        assertNull(Sentiment.moodOf("Open WhatsApp and send hi"))
    }

    /* ───────── error lines are never spoken ───────── */

    @Test fun `error messages are detected and never read aloud`() {
        assertTrue(isErrorMessage("ERROR: Accessibility service is not enabled."))
        assertTrue(isErrorMessage("The request was rejected by the model. Try rephrasing it, or switch the model in Settings."))
        assertTrue(isErrorMessage("HTTP 400: INVALID_ARGUMENT: Please ensure that function response turn comes immediately after a function call turn."))
        assertTrue(isErrorMessage("The model did not answer – trying again."))
        assertTrue(isErrorMessage("Model not responding – the connection stalled."))
        assertTrue(isErrorMessage("Your Gemini API key was rejected. Please check it in Settings."))
        assertTrue(isErrorMessage("⏹ Stopped by user."))
        assertTrue(isErrorMessage("java.lang.Exception: timeout while connecting"))
    }

    @Test fun `ordinary replies are still spoken`() {
        assertFalse(isErrorMessage("ফেসবুক খুলে দিয়েছি, দেখুন।"))
        assertFalse(isErrorMessage("Message sent to Arafat."))
        assertFalse(isErrorMessage("Sorry, I could not open Facebook right now."))
        assertFalse(isErrorMessage("Sure, the weather in Dhaka is 31 degrees today."))
        assertFalse(isErrorMessage(""))
        assertFalse(isErrorMessage(null))
        val long = "timeout ".repeat(60) + "is explained here in detail"
        assertFalse(isErrorMessage(long))
    }

    @Test fun `prompt v15 understands typos, is universal and keeps errors silent`() {
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("Banglish"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("NEVER ask the user to repeat or spell correctly"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("Universal assistant"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("open facebook.com"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("never read it out"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("made by Its Morphx"))
    }
}
