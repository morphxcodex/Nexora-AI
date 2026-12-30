package com.velox.ai.service

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

enum class StepStatus { RUNNING, DONE, FAILED }

/** What the agent's face should express – derived from the agent flags, plus short reactions. */
enum class Mood { IDLE, LISTEN, THINK, ACT, TALK, HAPPY, SAD, SURPRISED, LAUGH, CRY }

/** A sensitive action waiting for the user's double verification (see ConfirmationGate). */
data class PendingConfirmation(
    val title: String,
    val question: String,
    /** The same question in the other language (Bangla ↔ English) – shown under [question]. */
    val detail: String? = null,
    /** 1 = first question, 2 = final "are you absolutely sure" question. */
    val stage: Int,
)

/** One line in the "Agent execution" log (Opening Messenger → Searching Arafat → Sending). */
data class ExecutionStep(
    val id: Long,
    val title: String,
    val detail: String = "",
    val status: StepStatus = StepStatus.RUNNING,
)

/**
 * Single source of truth for the agent's runtime state, shared by the foreground service,
 * the orchestrator and every screen. Pure in-memory – nothing here is persisted.
 */
@Singleton
class AgentState @Inject constructor() {

    private val _running = MutableStateFlow(false)
    private val _listening = MutableStateFlow(false)
    private val _thinking = MutableStateFlow(false)
    private val _executing = MutableStateFlow(false)
    private val _speaking = MutableStateFlow(false)
    private val _transcript = MutableStateFlow("")
    private val _response = MutableStateFlow("")
    private val _amplitude = MutableStateFlow(0f)
    private val _steps = MutableStateFlow<List<ExecutionStep>>(emptyList())
    private val _statusText = MutableStateFlow("Agent is off")
    private val _userCommand = MutableStateFlow("")
    private val _pendingConfirmation = MutableStateFlow<PendingConfirmation?>(null)
    /** The command currently being processed – used by the safety policy to spot destructive requests. */
    val userCommand: StateFlow<String> = _userCommand.asStateFlow()
    fun setUserCommand(v: String) { _userCommand.value = v }
    private val _lastSearch = MutableStateFlow<String?>(null)
    /** Query of the web search behind the current reply (drives the "open in Google" chip); null when none. */
    val lastSearch: StateFlow<String?> = _lastSearch.asStateFlow()
    fun setLastSearch(q: String?) { _lastSearch.value = q }
    val pendingConfirmation: StateFlow<PendingConfirmation?> = _pendingConfirmation.asStateFlow()
    fun setPendingConfirmation(v: PendingConfirmation?) { _pendingConfirmation.value = v }
    private val _mood = MutableStateFlow(Mood.IDLE)
    private val _reactions = MutableSharedFlow<Pair<Mood, Long>>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Base expression for the current phase (listening / thinking / acting / talking / idle). */
    val mood: StateFlow<Mood> = _mood.asStateFlow()
    /** One-off expressions (happy after a successful action, sad after a failed one, …) with a duration in ms. */
    val reactions: SharedFlow<Pair<Mood, Long>> = _reactions.asSharedFlow()
    fun setMood(m: Mood) { _mood.value = m }
    fun react(m: Mood, durationMs: Long = 2_500L) { _reactions.tryEmit(m to durationMs) }
    private val ids = AtomicLong(0)

    /** Foreground service alive. */
    val running: StateFlow<Boolean> = _running.asStateFlow()
    /** Microphone open & recogniser active. */
    val listening: StateFlow<Boolean> = _listening.asStateFlow()
    /** Waiting for Gemini. */
    val thinking: StateFlow<Boolean> = _thinking.asStateFlow()
    /** Running a tool (intents / accessibility). */
    val executing: StateFlow<Boolean> = _executing.asStateFlow()
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()
    val transcript: StateFlow<String> = _transcript.asStateFlow()
    val response: StateFlow<String> = _response.asStateFlow()
    /** Normalised 0..1 microphone level for the audio-reactive orb. */
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()
    val steps: StateFlow<List<ExecutionStep>> = _steps.asStateFlow()
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    fun setRunning(v: Boolean) { _running.value = v; refreshMood() }
    fun setListening(v: Boolean) { _listening.value = v; refreshMood() }
    fun setThinking(v: Boolean) { _thinking.value = v; refreshMood() }
    fun setExecuting(v: Boolean) { _executing.value = v; refreshMood() }
    fun setSpeaking(v: Boolean) { _speaking.value = v; refreshMood() }

    /** Talking > acting > thinking > listening > idle – the face always shows the current phase. */
    private fun refreshMood() {
        _mood.value = when {
            _speaking.value -> Mood.TALK
            _executing.value -> Mood.ACT
            _thinking.value -> Mood.THINK
            _listening.value -> Mood.LISTEN
            else -> Mood.IDLE
        }
    }
    fun setTranscript(v: String) { _transcript.value = v }
    fun setResponse(v: String) { _response.value = v }
    fun setAmplitude(v: Float) { _amplitude.value = v.coerceIn(0f, 1f) }
    fun setStatus(v: String) { _statusText.value = v }

    fun addStep(title: String, detail: String = ""): Long {
        val id = ids.incrementAndGet()
        _steps.update { (it + ExecutionStep(id, title, detail)).takeLast(30) }
        return id
    }

    fun updateStep(id: Long, status: StepStatus, detail: String? = null) {
        _steps.update { list -> list.map { if (it.id == id) it.copy(status = status, detail = detail ?: it.detail) else it } }
    }

    fun clearSteps() { _steps.value = emptyList() }

    /** Reset transient flags when the service dies unexpectedly. */
    fun reset() {
        _listening.value = false
        _thinking.value = false
        _executing.value = false
        _transcript.value = ""
        _amplitude.value = 0f
    }
}
