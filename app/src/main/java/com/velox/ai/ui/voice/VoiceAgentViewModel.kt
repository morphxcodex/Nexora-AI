package com.velox.ai.ui.voice

import androidx.lifecycle.ViewModel
import com.velox.ai.ai.AgentOrchestrator
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.service.AgentController
import com.velox.ai.service.AgentState
import com.velox.ai.voice.TextToSpeechManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** One-tap suggestions shown under the orb. */
data class QuickAction(val label: String, val prompt: String)

val QUICK_ACTIONS = listOf(
    QuickAction("Flashlight", "Toggle the flashlight"),
    QuickAction("Battery & status", "What's my battery level and device status?"),
    QuickAction("Read screen", "Read what's on my screen and summarise it in one sentence"),
    QuickAction("YouTube", "Open YouTube and search for lo-fi beats"),
    QuickAction("Alarm 7:30", "Set an alarm for 7:30 AM labelled Wake up"),
    QuickAction("Wi-Fi", "Turn on Wi-Fi"),
    QuickAction("5-min timer", "Start a 5 minute timer"),
)

@HiltViewModel
class VoiceAgentViewModel @Inject constructor(
    prefs: UserPreferences,
    private val state: AgentState,
    private val controller: AgentController,
    private val orchestrator: AgentOrchestrator,
    private val tts: TextToSpeechManager,
) : ViewModel() {

    val settings = prefs.settings
    val running = state.running
    val listening = state.listening
    val thinking = state.thinking
    val executing = state.executing
    val speaking = state.speaking
    val transcript = state.transcript
    val response = state.response
    val amplitude = state.amplitude
    val lastSearch = state.lastSearch
    val steps = state.steps
    val statusText = state.statusText

    fun startAgent() = controller.startAgent()
    fun stopAgent() = controller.stopAgent()
    fun setListening(on: Boolean) = controller.setListening(on)
    fun toggleListening() = controller.toggleListening()

    /** Typed / chip command – runs through the same agent loop as voice. */
    fun runCommand(text: String) { if (!orchestrator.stopIfBusy(text)) orchestrator.submit(text) }

    /** Emergency stop for the current task (keeps the agent running). */
    fun cancelCurrentTask() = orchestrator.cancel()

    fun speakAgain() {
        val text = state.response.value
        if (text.isNotBlank()) { tts.init(); tts.speak(text) }
    }

    fun dismissResponse() = state.setResponse("")

    /** Stops the current speech only (the × on the talking face). */
    fun stopSpeaking() = tts.stop()
}
