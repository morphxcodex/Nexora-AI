package com.velox.ai.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velox.ai.ai.AgentOrchestrator
import com.velox.ai.ai.ToolExecutor
import com.velox.ai.ai.VeloxTools
import com.velox.ai.data.local.WorkflowEntity
import com.velox.ai.data.prefs.HomeCard
import com.velox.ai.data.prefs.LanguagePref
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.data.prefs.UserSettings
import com.velox.ai.data.memory.MemoryStore
import com.velox.ai.data.repo.WorkflowRepository
import com.velox.ai.data.weather.Weather
import com.velox.ai.data.weather.WeatherRepository
import com.velox.ai.device.DeviceController
import com.velox.ai.service.AgentController
import com.velox.ai.service.AgentState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Calendar
import javax.inject.Inject

/** Weather card state machine. */
sealed interface WeatherUi {
    data object Loading : WeatherUi
    data class Ready(val weather: Weather) : WeatherUi
    data class Failed(val message: String) : WeatherUi
}

/** Result of tapping a feature card, shown in a glass dialog on the Home screen. */
sealed interface CardOutput {
    data class Text(val title: String, val body: String, val isError: Boolean = false) : CardOutput
    data class Routines(val items: List<WorkflowEntity>) : CardOutput
}

/**
 * Home dashboard: agent power state, live weather, feature-card actions. The Home tab is the
 * "always-on" glanceable surface; the full voice dashboard (transcript overlay, quick chips,
 * execution log) lives one tap away.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val prefs: UserPreferences,
    private val controller: AgentController,
    private val weatherRepo: WeatherRepository,
    private val tools: ToolExecutor,
    private val device: DeviceController,
    private val workflows: WorkflowRepository,
    private val orchestrator: AgentOrchestrator,
    private val memory: MemoryStore,
    state: AgentState,
) : ViewModel() {

    val settings: StateFlow<UserSettings> = prefs.settings
    val running = state.running
    val listening = state.listening
    val thinking = state.thinking
    val executing = state.executing
    val speaking = state.speaking
    val transcript = state.transcript
    val response = state.response
    val amplitude = state.amplitude
    val statusText = state.statusText

    val routines: StateFlow<List<WorkflowEntity>> =
        workflows.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /* ───────────── weather ───────────── */
    private val _weather = MutableStateFlow<WeatherUi>(WeatherUi.Loading)
    val weather: StateFlow<WeatherUi> = _weather.asStateFlow()
    private var weatherJob: Job? = null

    /* ───────────── feature-card output ───────────── */
    private val _cardOutput = MutableStateFlow<CardOutput?>(null)
    val cardOutput: StateFlow<CardOutput?> = _cardOutput.asStateFlow()

    init {
        // Re-fetch when the user changes the weather settings (city / device location / on-off).
        viewModelScope.launch {
            prefs.settings
                .map { Triple(it.weatherEnabled, it.weatherUseDeviceLocation, it.weatherCity) }
                .distinctUntilChanged()
                .collect { loadWeather(force = false) }
        }
    }

    fun refreshWeather() = loadWeather(force = true)

    private fun loadWeather(force: Boolean) {
        val s = prefs.current
        if (!s.weatherEnabled) {
            weatherJob?.cancel()
            _weather.value = WeatherUi.Failed("Weather card is turned off. Enable it in Settings → Home dashboard.")
            return
        }
        weatherJob?.cancel()
        weatherJob = viewModelScope.launch {
            _weather.value = WeatherUi.Loading
            _weather.value = try {
                WeatherUi.Ready(
                    weatherRepo.fetch(
                        useDeviceLocation = s.weatherUseDeviceLocation,
                        fallbackLat = s.weatherLat,
                        fallbackLon = s.weatherLon,
                        fallbackCity = s.weatherCity,
                        force = force,
                    ),
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                WeatherUi.Failed(e.message ?: "Could not reach the weather service.")
            }
        }
    }

    /* ───────────── agent power ───────────── */
    fun powerOn() = controller.startAgent()
    fun powerOff() = controller.stopAgent()

    /* ───────────── feature cards ───────────── */
    fun runCard(id: String) {
        when (id) {
            HomeCard.SCREEN -> launchTool("Screen context", VeloxTools.READ_SCREEN_CONTEXT)
            HomeCard.LANGUAGE -> cycleLanguage()
            HomeCard.ROUTINES -> viewModelScope.launch {
                _cardOutput.value = workflows.getAll().takeIf { it.isNotEmpty() }
                    ?.let { CardOutput.Routines(it) }
                    ?: CardOutput.Text("Routines", "No saved routines yet. Run a task in Chat and tap “Save as routine” to remember it here.")
            }
            HomeCard.BATTERY -> launchTool("Device status", VeloxTools.GET_DEVICE_STATUS)
            HomeCard.FLASHLIGHT -> viewModelScope.launch {
                _cardOutput.value = result("Flashlight", device.toggleHardware("flashlight", enable = null))
            }
            HomeCard.NOTIFICATIONS -> launchTool("Recent notifications", VeloxTools.READ_NOTIFICATIONS)
            HomeCard.TIMER -> viewModelScope.launch {
                _cardOutput.value = result("Timer", device.setAlarm("timer", 0, 5, "Velox timer"))
            }
            HomeCard.MEMORY -> _cardOutput.value = CardOutput.Text(
                title = "What I remember",
                body = memory.recall(null).let { if (it == "Nothing remembered yet.") "Nothing yet. Tell me something worth remembering in Chat – e.g. \"Remember that my exam is on 12 December\" – and I will keep it here." else it },
            )
            HomeCard.CHAT -> Unit // navigation is handled by the screen
        }
    }

    private fun launchTool(title: String, tool: String) {
        viewModelScope.launch {
            _cardOutput.value = CardOutput.Text(title, "Working…")
            _cardOutput.value = result(title, tools.execute(tool, null))
        }
    }

    private fun result(title: String, raw: String): CardOutput.Text =
        CardOutput.Text(title, raw, isError = raw.trimStart().startsWith("ERROR", ignoreCase = true))

    fun cycleLanguage() {
        val order = listOf(LanguagePref.BANGLA, LanguagePref.ENGLISH, LanguagePref.BILINGUAL)
        val next = order[(order.indexOf(prefs.current.language) + 1) % order.size]
        prefs.update { it.copy(language = next) }
        _cardOutput.value = when (next) {
            LanguagePref.BANGLA -> CardOutput.Text("Language", "ভাষা পরিবর্তন করা হয়েছে: বাংলা। Velox এখন বাংলায় কথা বলবে ও বুঝবে।")
            LanguagePref.ENGLISH -> CardOutput.Text("Language", "Language set to English. Velox will listen and reply in English.")
            LanguagePref.BILINGUAL -> CardOutput.Text("Language", "Language set to Bilingual (বাংলা + English). You can mix both languages in one sentence.")
        }
    }

    /** Replays a saved routine in the orchestrator; the dialog closes and the screen opens the dashboard. */
    fun runRoutine(routine: WorkflowEntity) {
        orchestrator.runRoutine(routine)
        _cardOutput.value = null
    }

    fun dismissOutput() { _cardOutput.value = null }

    companion object {
        /** Time-of-day greeting in the user's language; falls back gracefully without a name. */
        fun greeting(settings: UserSettings, hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): String {
            val name = settings.userName.trim().takeIf { it.isNotEmpty() }
            return when (settings.language) {
                LanguagePref.BANGLA -> {
                    val g = when (hourOfDay) {
                        in 5..11 -> "শুভ সকাল"
                        in 12..16 -> "শুভ দুপুর"
                        in 17..20 -> "শুভ সান্ধ্যা"
                        else -> "শুভ রাত্রি"
                    }
                    if (name != null) "$g, $name" else g
                }
                else -> {
                    val g = when (hourOfDay) {
                        in 5..11 -> "Good morning"
                        in 12..16 -> "Good afternoon"
                        in 17..20 -> "Good evening"
                        else -> "Good night"
                    }
                    if (name != null) "$g, $name" else g
                }
            }
        }
    }
}
