package com.velox.ai.service

import android.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "eyes": the most recent screenshot of the phone screen (JPEG), taken by the ToolExecutor right
 * after a screen action. The orchestrator attaches it to the next model turn (REST) and the Live
 * engine sends it to the model – so the assistant can SEE what the user sees and check for itself
 * whether an action worked, instead of trusting the tap alone.
 */
@Singleton
class ScreenEye @Inject constructor() {
    @Volatile private var shot: Pair<Long, ByteArray>? = null

    fun put(jpeg: ByteArray) { shot = System.currentTimeMillis() to jpeg }

    /** The latest screenshot when it is not older than [maxAgeMs], else null. */
    fun latest(maxAgeMs: Long = MAX_AGE_MS): ByteArray? {
        val s = shot ?: return null
        return if (System.currentTimeMillis() - s.first <= maxAgeMs) s.second else null
    }

    /** Same as [latest], base64 for the API (`inlineData.data`). */
    fun latestBase64(maxAgeMs: Long = MAX_AGE_MS): String? = latest(maxAgeMs)?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

    fun clear() { shot = null }

    companion object {
        const val MIME = "image/jpeg"
        const val MAX_AGE_MS = 8_000L
    }
}
