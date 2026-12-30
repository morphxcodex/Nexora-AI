package com.velox.ai

import com.velox.ai.ai.StopWords
import com.velox.ai.ai.friendlyError
import com.velox.ai.voice.isEchoOfSpoken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** barge-in words, echo guard never blocks "stop", friendly-error texts for silent failures. */
class V16BehaviourTest {

    @Test fun `stop words in English and Bangla stop the speech`() {
        listOf("stop", "Stop!", "stop it", "please stop", "shut up", "be quiet", "quiet", "enough",
               "থামো", "থামো এখনি", "চুপ করো", "বন্ধ করো", "যথেষ্ট", "একটু থামো", "আর বলো না").forEach {
            assertTrue("'$it' should be a stop word", StopWords.isStop(it))
        }
    }

    @Test fun `ordinary commands are not stop words`() {
        listOf("open YouTube", "play a song", "scroll down", "wait 5 seconds", "new note", "স্ক্রল করো", "নতুন নোট").forEach {
            assertFalse("'$it' must not be a stop word", StopWords.isStop(it))
        }
    }

    @Test fun `a stop word is never mistaken for the assistant's own echo`() {
        val end = 0L
        // the assistant may have just said "…when you say stop I stop" – the user's "stop" must still count
        assertFalse(isEchoOfSpoken("stop", "Say stop and I will stop.", end, 300))
        assertFalse(isEchoOfSpoken("থামো", "থামতে চাইলে থামো বলবেন।", end, 300))
    }

    @Test fun `a 400 rejection stays a short on-screen line and is never a long technical message`() {
        val f = friendlyError("HTTP 400: INVALID_ARGUMENT: Please ensure that function response turn comes immediately after a function call turn.")
        assertTrue(f.length < 120)
        assertTrue(f.contains("rejected", ignoreCase = true) || f.contains("model", ignoreCase = true))
        assertFalse(f.contains("INVALID_ARGUMENT"))
        assertFalse(f.contains("function"))
    }

    @Test fun `stalled connection error is classified transient`() {
        assertTrue(com.velox.ai.ai.isTransientError("Model not responding – the connection stalled."))
        assertTrue(com.velox.ai.ai.isTransientError("Stream error: timeout"))
    }

    @Test fun `echo guard tolerates punctuation and case in both scripts`() {
        val end = 5_000L
        assertTrue(isEchoOfSpoken("Facebook opened for you!", "Facebook opened for you.", end, end + 200))
        assertTrue(isEchoOfSpoken("ফেসবুক খুলে দিয়েছি", "ফেসবুক খুলে দিয়েছি।", end, end + 200))
        assertEquals("set alarm 7 30", com.velox.ai.voice.normalizeSpeech("Set alarm ৭:৩০!"))
    }
}
