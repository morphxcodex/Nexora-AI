package com.velox.ai

import com.velox.ai.ai.friendlyError
import com.velox.ai.ai.isTransientError
import com.velox.ai.data.prefs.SpeechVerbosity
import com.velox.ai.data.prefs.inQuietHours
import com.velox.ai.data.prefs.parseTimeMinutes
import com.velox.ai.voice.isEchoOfSpoken
import com.velox.ai.voice.normalizeSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** behaviour rules that are pure Kotlin: echo guard, quiet hours, transient-error policy. */
class V15BehaviourTest {

    /* ───────── echo guard: the assistant never answers its own voice ───────── */

    @Test fun `normalisation folds punctuation, case and Bangla digits`() {
        assertEquals("set alarm 7 30 am", normalizeSpeech("Set alarm ৭:৩০ AM!"))
        assertEquals("open youtube", normalizeSpeech("  Open   YouTube… "))
    }

    @Test fun `a transcript identical to what was just spoken is an echo`() {
        val end = 10_000L
        assertTrue(isEchoOfSpoken("ফেসবুক খুলে দিয়েছি", "ফেসবুক খুলে দিয়েছি।", end, end + 400))
        assertTrue(isEchoOfSpoken("facebook opened", "Facebook opened for you.", end, end + 900))
    }

    @Test fun `a long fragment of the spoken text is an echo`() {
        val end = 0L
        assertTrue(isEchoOfSpoken("message sent to arafat", "Okay, message sent to Arafat. Done.", end, 500))
    }

    @Test fun `a short answer is never treated as an echo even if the question contained it`() {
        val end = 0L
        val question = "Send a message to Riad? Please say yes or no."
        assertFalse(isEchoOfSpoken("yes", question, end, 300))
        assertFalse(isEchoOfSpoken("না", "আপনি কি অনুমতি দিচ্ছেন? হ্যাঁ বা না বলুন।", end, 300))
        assertFalse(isEchoOfSpoken("stop", "Okay, stopped.", end, 300))
    }

    @Test fun `a new command is not an echo`() {
        val end = 0L
        assertFalse(isEchoOfSpoken("open youtube and play lofi", "ফেসবুক খুলে দিয়েছি।", end, 500))
        assertFalse(isEchoOfSpoken("turn on wifi", "Message sent to Arafat.", end, 500))
    }

    @Test fun `echo detection only applies during the speech and a short window after it`() {
        assertFalse(isEchoOfSpoken("facebook opened", "Facebook opened for you.", 10_000L, 10_000L + 2_501))
        assertTrue(isEchoOfSpoken("facebook opened", "Facebook opened for you.", 10_000L, 10_000L + 2_499))
        // while the speech is still running (end in the future) the mic is muted anyway
        assertFalse(isEchoOfSpoken("facebook opened", "Facebook opened for you.", 20_000L, 10_000L))
    }

    /* ───────── quiet hours ───────── */

    @Test fun `quiet hours wrap midnight`() {
        assertTrue(inQuietHours(23 * 60 + 30, 23 * 60, 7 * 60))   // 23:30
        assertTrue(inQuietHours(3 * 60, 23 * 60, 7 * 60))          // 03:00
        assertFalse(inQuietHours(12 * 60, 23 * 60, 7 * 60))        // noon
        assertTrue(inQuietHours(9 * 60 + 5, 9 * 60, 17 * 60))      // same-day window
        assertFalse(inQuietHours(18 * 60, 9 * 60, 17 * 60))
        assertFalse(inQuietHours(0, 7 * 60, 7 * 60))               // start == end → off
    }

    @Test fun `time strings parse or are rejected`() {
        assertEquals(23 * 60, parseTimeMinutes("23:00"))
        assertEquals(7 * 60 + 5, parseTimeMinutes("7:05"))
        assertEquals(null, parseTimeMinutes("25:00"))
        assertEquals(null, parseTimeMinutes("abc"))
        assertEquals(null, parseTimeMinutes("7:5"))
    }

    /* ───────── connection problems are never spoken ───────── */

    @Test fun `transient connection errors are classified as silent`() {
        assertTrue(isTransientError("Network error: connect timed out"))
        assertTrue(isTransientError("HTTP 429: quota exceeded"))
        assertTrue(isTransientError("HTTP 503: model overloaded"))
        assertTrue(isTransientError("Live voice connection lost: EOFException"))
        assertTrue(isTransientError("No Gemini model is reachable right now – try again in a minute."))
        assertTrue(isTransientError("Custom gateway could not be reached (timeout)"))
        assertTrue(isTransientError(null) == false)
    }

    @Test fun `errors the user must fix are not transient`() {
        assertFalse(isTransientError("HTTP 401: API key not valid"))
        assertFalse(isTransientError("HTTP 403: permission denied"))
        assertFalse(isTransientError("The request was blocked by safety filters (SAFETY)."))
        assertFalse(isTransientError("HTTP 404: models/x is not found"))
        // an empty reply is now treated like a dropped connection (silent retry instead of an error)
        assertTrue(isTransientError("The model returned an empty reply."))
    }

    @Test fun `friendly error stays short for a transient failure`() {
        val f = friendlyError("Network error: Unable to resolve host \"generativelanguage.googleapis.com\"")
        assertTrue(f.length < 90)
        assertTrue(f.contains("internet", ignoreCase = true))
    }

    /* ───────── spoken reply length option ───────── */

    @Test fun `speech verbosity has stable values and labels`() {
        assertEquals(listOf("short", "full"), SpeechVerbosity.ALL)
        assertEquals("Short confirmation", SpeechVerbosity.label("short"))
        assertEquals("Full answer", SpeechVerbosity.label("full"))
        assertEquals("Short confirmation", SpeechVerbosity.label("anything-else"))
    }
}
