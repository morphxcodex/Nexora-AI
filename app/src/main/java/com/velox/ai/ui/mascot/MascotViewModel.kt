package com.velox.ai.ui.mascot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velox.ai.ai.AgentOrchestrator
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.service.AgentMascotOverlay
import com.velox.ai.service.AgentState
import com.velox.ai.service.ConfirmationGate
import com.velox.ai.service.Mood
import com.velox.ai.service.PendingConfirmation
import com.velox.ai.voice.TextToSpeechManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Feeds the in-app speaking bubble ([com.velox.ai.ui.components.FloatingMascotBubble]) and the
 * safety confirmation card: current expression, voice level, whether to show at all (never while
 * the system-wide overlay already shows the face) and the pending double-verification question.
 */
@HiltViewModel
class MascotViewModel @Inject constructor(
    private val state: AgentState,
    private val tts: TextToSpeechManager,
    prefs: UserPreferences,
    private val mascot: AgentMascotOverlay,
    private val orchestrator: AgentOrchestrator,
    private val gate: ConfirmationGate,
) : ViewModel() {

    val settings = prefs.settings

    /** Talking whenever TTS plays (also in plain chat mode, where the foreground service is off). */
    val mood: StateFlow<Mood> = combine(state.mood, tts.speaking) { m, speaking ->
        if (m == Mood.IDLE && speaking) Mood.TALK else m
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Mood.IDLE)

    val level: StateFlow<Float> = state.amplitude

    val pending: StateFlow<PendingConfirmation?> = state.pendingConfirmation

    /** Show the in-app bubble only while something happens and the system overlay is not up. */
    val visible: StateFlow<Boolean> = combine(state.thinking, state.executing, state.speaking, tts.speaking, state.running) { t, e, s1, s2, running ->
        (t || e || s1 || s2) to running
    }.combine(prefs.settings) { (active, running), s ->
        active && !(running && s.mascotEnabled && mascot.canDraw)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** × on the bubble: stop whatever the assistant is doing (speech, thinking, actions). */
    fun stop() {
        orchestrator.cancel()
        tts.stop()
    }

    fun answer(yes: Boolean) = gate.resolve(yes)
}
