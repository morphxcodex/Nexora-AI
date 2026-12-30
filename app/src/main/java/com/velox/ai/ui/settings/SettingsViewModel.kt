package com.velox.ai.ui.settings

import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velox.ai.ai.AgentOrchestrator
import com.velox.ai.ai.CustomGateway
import com.velox.ai.ai.GatewayException
import com.velox.ai.ai.GeminiApi
import com.velox.ai.ai.GeminiException
import com.velox.ai.data.prefs.GatewayMode
import com.velox.ai.data.prefs.InstructionProfile
import com.velox.ai.data.skills.SkillFolder
import com.velox.ai.data.prefs.InstructionProfiles
import com.velox.ai.ai.friendlyError
import com.velox.ai.data.memory.MemoryFact
import com.velox.ai.data.memory.MemoryStore
import com.velox.ai.data.prefs.DEFAULT_SYSTEM_PROMPT
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.data.prefs.UserSettings
import com.velox.ai.data.repo.ChatRepository
import com.velox.ai.data.local.LiveSessionEntity
import com.velox.ai.data.local.WorkflowEntity
import com.velox.ai.data.repo.LiveSessionRepository
import com.velox.ai.data.repo.WorkflowRepository
import com.velox.ai.permissions.PermissionItem
import com.velox.ai.permissions.PermissionManager
import com.velox.ai.permissions.PermissionStatus
import com.velox.ai.service.AgentController
import android.content.Context
import com.velox.ai.service.AgentMascotOverlay
import dagger.hilt.android.qualifiers.ApplicationContext
import com.velox.ai.voice.SoundCues
import com.velox.ai.voice.TextToSpeechManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

sealed interface ConnectionState {
    data object Idle : ConnectionState
    /** [elapsedMs] drives the visible "testing… 3 s" counter, so the loading state is always noticeable. */
    data class Running(val elapsedMs: Long = 0L, val model: String = "") : ConnectionState
    data class Success(val detail: String) : ConnectionState
    data class Failed(val message: String) : ConnectionState
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val prefs: UserPreferences,
    private val api: GeminiApi,
    private val gateway: CustomGateway,
    private val permissions: PermissionManager,
    private val tts: TextToSpeechManager,
    private val chat: ChatRepository,
    private val workflows: WorkflowRepository,
    private val orchestrator: AgentOrchestrator,
    private val controller: AgentController,
    private val cues: SoundCues,
    private val memory: MemoryStore,
    sessions: LiveSessionRepository,
    @ApplicationContext private val appContext: Context,
    private val mascot: AgentMascotOverlay,
) : ViewModel() {

    val settings: StateFlow<UserSettings> = prefs.settings
    val voices = tts.voices
    val running = orchestrator.state.running
    val routines = workflows.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    /** Realtime-saved Live sessions (newest first) – drives the hub badge. */
    val liveSessions: StateFlow<List<LiveSessionEntity>> = sessions.observeSessions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _permissionStates = MutableStateFlow<Map<String, PermissionStatus>>(emptyMap())
    val permissionStates: StateFlow<Map<String, PermissionStatus>> = _permissionStates.asStateFlow()

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    init {
        tts.init()
        refreshPermissions()
    }

    /* ───────── permissions ───────── */

    /** Re-reads every permission – called on ON_RESUME so badges update right after a grant. */
    fun refreshPermissions() { _permissionStates.value = permissions.snapshot() }

    fun runtimePermissions(item: PermissionItem): List<String> = permissions.runtimePermissions(item)

    fun grantIntent(item: PermissionItem) = permissions.grantIntent(item)

    /* ───────── settings ───────── */

    fun update(transform: (UserSettings) -> UserSettings) {
        prefs.update(transform)
        tts.applySettings(prefs.current)
    }

    fun resetPrompt() = update { it.copy(systemPrompt = DEFAULT_SYSTEM_PROMPT) }

    /* ───────── instruction sets ───────── */

    fun activateProfile(id: String) = update { it.copy(activeInstructionId = InstructionProfiles.activeId(it.instructionProfiles, id)) }

    fun saveProfile(profile: InstructionProfile) {
        // the skills folder is the source of truth – the file is written first, then the list is re-read from it.
        runCatching { SkillFolder.write(appContext, profile) }
        refreshSkills()
    }

    /** Adds a new set from a template and makes it active right away. */
    fun addTemplate(name: String, content: String) {
        val p = InstructionProfile(id = InstructionProfile.newId(), name = name.trim(), content = content.trim())
        runCatching { SkillFolder.write(appContext, p) }
        refreshSkills()
        prefs.update { it.copy(activeInstructionId = InstructionProfiles.activeId(it.instructionProfiles, p.id)) }
    }

    fun deleteProfile(id: String) {
        // drop it from the cached list FIRST, otherwise the folder sync would write it back as a "forgotten" skill
        prefs.setInstructionProfiles(prefs.current.instructionProfiles.filter { it.id != id || it.builtin })
        runCatching { SkillFolder.delete(appContext, id) }
        refreshSkills()
    }

    /** re-reads every .md skill from the skills folder (new / edited files show up at once). */
    fun refreshSkills() {
        val list = runCatching { SkillFolder.sync(appContext, prefs.current.instructionProfiles, DEFAULT_SYSTEM_PROMPT, seed = false) }.getOrNull() ?: return
        prefs.setInstructionProfiles(list)
    }

    /** one .md document picked by the user becomes a new skill (active right away). */
    fun importSkill(uri: Uri) {
        val current = prefs.current.instructionProfiles
        val profile = runCatching { SkillFolder.importDocument(appContext, uri, current) }.getOrNull() ?: return
        runCatching { SkillFolder.write(appContext, profile) }
        refreshSkills()
        prefs.update { it.copy(activeInstructionId = InstructionProfiles.activeId(it.instructionProfiles, profile.id)) }
    }

    /** writes every skill as a .md file into the folder the user picked. */
    fun exportSkills(treeUri: Uri): Int =
        runCatching { SkillFolder.exportAll(appContext, treeUri, prefs.current.instructionProfiles, DEFAULT_SYSTEM_PROMPT) }.getOrDefault(0)

    /* ───────── personalisation ───────── */

    fun resetPersonalisation() = update { it.copy(personalAbout = "", personalLikes = "", personalSkills = "") }

    /* ───────── custom gateway ───────── */

    private val _gatewayTest = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val gatewayTest: StateFlow<ConnectionState> = _gatewayTest.asStateFlow()

    /** Sends "Reply with OK" through the configured gateway shape and shows what came back. */
    fun testGateway() {
        if (_gatewayTest.value is ConnectionState.Running) return
        val s = prefs.current
        if (!s.gatewayActive) { _gatewayTest.value = ConnectionState.Failed("Switch the gateway on and enter its address first."); return }
        viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            _gatewayTest.value = ConnectionState.Running(0L, s.gatewayModel.ifBlank { GatewayMode.label(s.gatewayMode) })
            val ticker = launch { while (true) { delay(200); _gatewayTest.value = ConnectionState.Running(SystemClock.elapsedRealtime() - started, s.gatewayModel) } }
            fun elapsed() = SystemClock.elapsedRealtime() - started
            suspend fun seen() { val m = elapsed(); if (m < 700) delay(700 - m) }
            try {
                val reply = withTimeout(GATEWAY_TEST_TIMEOUT_MS) { gateway.ping(s) }
                ticker.cancel(); seen()
                cues.connected()
                _gatewayTest.value = ConnectionState.Success("${GatewayMode.label(s.gatewayMode)} gateway answered “${reply.take(60)}” in ${elapsed()} ms")
            } catch (e: TimeoutCancellationException) {
                ticker.cancel(); seen()
                cues.disconnected()
                _gatewayTest.value = ConnectionState.Failed("No answer from the gateway after ${GATEWAY_TEST_TIMEOUT_MS / 1000} s – check the address and your network.")
            } catch (e: GatewayException) {
                ticker.cancel(); seen()
                cues.disconnected()
                _gatewayTest.value = ConnectionState.Failed(friendlyError(e.message ?: "Gateway request failed"))
            } catch (e: Exception) {
                ticker.cancel(); seen()
                cues.disconnected()
                _gatewayTest.value = ConnectionState.Failed(friendlyError(e.message ?: "Unknown error (${e.javaClass.simpleName})"))
            }
        }
    }

    fun resetGatewayTest() { _gatewayTest.value = ConnectionState.Idle }

    /* ───────── memory ───────── */

    val memories: StateFlow<List<MemoryFact>> = memory.facts

    fun forgetMemory(fact: MemoryFact) { memory.forget(fact.text) }

    fun clearMemory() { memory.clear() }

    /* ───────── Gemini connection test ───────── */

    private var testJob: Job? = null

    /** Pings the selected model with a hard [TEST_TIMEOUT_MS] budget and a visible progress counter. */
    fun testConnection() {
        val key = prefs.current.apiKey.trim()
        val model = prefs.current.model.trim()
        if (key.isBlank()) { _connection.value = ConnectionState.Failed("Enter your Gemini API key first."); return }
        if (testJob?.isActive == true) return
        testJob = viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            _connection.value = ConnectionState.Running(0L, model)
            val ticker = launch {                                   // visible "testing… n s" while we wait
                while (true) { delay(200); _connection.value = ConnectionState.Running(SystemClock.elapsedRealtime() - started, model) }
            }
            fun elapsed() = SystemClock.elapsedRealtime() - started
            suspend fun seen() { val m = elapsed(); if (m < 700) delay(700 - m) }   // never flash too fast to see
            try {
                val reply = withTimeout(TEST_TIMEOUT_MS) { api.ping(key, model) }
                ticker.cancel(); seen()
                cues.connected()
                _connection.value = ConnectionState.Success("$model is reachable · replied “${reply.take(40)}” in ${elapsed()} ms")
            } catch (e: TimeoutCancellationException) {
                ticker.cancel(); seen()
                cues.disconnected()
                _connection.value = ConnectionState.Failed("No answer from $model after ${TEST_TIMEOUT_MS / 1000} s – the model may be busy or unavailable for this key. Try gemini-3.5-flash.")
            } catch (e: GeminiException) {
                ticker.cancel(); seen()
                cues.disconnected()
                _connection.value = ConnectionState.Failed(friendlyError(e.message ?: "Request failed"))
            } catch (e: Exception) {
                ticker.cancel(); seen()
                cues.disconnected()
                _connection.value = ConnectionState.Failed(friendlyError(e.message ?: "Unknown error (${e.javaClass.simpleName})"))
            }
        }
    }

    /* ───────── speaking mascot ───────── */

    /** Shows the floating face for a few seconds so the user sees the current style live. */
    fun previewMascot() = mascot.preview()

    /**
     * Copies a user-picked image / GIF / video into app storage and uses it as the mascot.
     * [video] selects the VIDEO style, otherwise the CUSTOM (image / GIF) style.
     */
    fun setMascotMedia(uri: android.net.Uri, video: Boolean = false) {
        viewModelScope.launch {
            val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(appContext.filesDir, "mascot").apply { mkdirs() }
                    dir.listFiles()?.forEach { it.delete() }                 // keep only the current custom media
                    val mime = appContext.contentResolver.getType(uri)?.lowercase().orEmpty()
                    val ext = when {
                        video || mime.startsWith("video") -> "mp4"
                        mime.contains("gif") -> "gif"
                        mime.contains("png") -> "png"
                        mime.contains("webp") -> "webp"
                        mime.contains("jpg") || mime.contains("jpeg") -> "jpg"
                        else -> "png"
                    }
                    val out = java.io.File(dir, "custom.$ext")
                    appContext.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
                    if (out.length() > 0) out.absolutePath else null
                }.getOrNull()
            }
            if (saved != null) update { it.copy(mascotImagePath = saved, mascotStyle = if (video) com.velox.ai.service.MascotStyle.VIDEO else com.velox.ai.service.MascotStyle.CUSTOM) }
            else update { it.copy(mascotStyle = com.velox.ai.service.MascotStyle.FACE) }
        }
    }

    private companion object { const val TEST_TIMEOUT_MS = 30_000L; const val GATEWAY_TEST_TIMEOUT_MS = 45_000L }

    /* ───────── voice / data ───────── */

    /** Which engine spoke last ("Gemini TTS · Enceladus", "Google voice · bn", "Device voice · bn-BD" …). */
    val lastEngine = tts.lastEngine

    /** Voice-print enrolment: Idle → Running(progress 0..1) → Done / Failed. */
    sealed interface EnrollState {
        data object Idle : EnrollState
        data class Running(val progress: Float) : EnrollState
        data class Done(val hz: Float) : EnrollState
        data class Failed(val message: String) : EnrollState
    }
    private val _enroll = MutableStateFlow<EnrollState>(EnrollState.Idle)
    val enroll: StateFlow<EnrollState> = _enroll.asStateFlow()

    /** Records ~3.5 s of the owner's voice and stores its pitch as the voice print (Live voice then ignores other speakers). */
    fun enrollVoice() {
        if (_enroll.value is EnrollState.Running) return
        viewModelScope.launch(Dispatchers.IO) {
            _enroll.value = EnrollState.Running(0f)
            val result = runCatching {
                com.velox.ai.voice.VoiceEnroller.enroll(appContext, 3.5f) { p -> _enroll.value = EnrollState.Running(p) }
            }
            result.onSuccess { v ->
                prefs.update { it.copy(voicePrintHz = v.hz, voiceGate = true) }
                _enroll.value = EnrollState.Done(v.hz)
            }.onFailure { _enroll.value = EnrollState.Failed(it.message ?: "Could not learn the voice.") }
        }
    }

    fun clearVoicePrint() {
        _enroll.value = EnrollState.Idle
        prefs.update { it.copy(voicePrintHz = 0f, voiceGate = false) }
    }

    fun resetEnrollState() { _enroll.value = EnrollState.Idle }
    /** Language tag the device engine cannot speak (e.g. "bn-BD") – shown with an install hint. */
    val missingLanguage = tts.missingLanguage

    /** Speaks a sample text with the full engine chain – the user hears which voice actually works. */
    /** Male / female / unknown – guessed from the phone voice's name (Android voices carry no gender). */
    fun voiceGender(v: android.speech.tts.Voice): TextToSpeechManager.Gender = tts.voiceGender(v)

    /** Built-in voice reachability: null = not tested, true/false = last test. */
    private val _edgeTest = MutableStateFlow<Boolean?>(null)
    val edgeTest: StateFlow<Boolean?> = _edgeTest.asStateFlow()
    fun testEdgeVoice() {
        viewModelScope.launch {
            _edgeTest.value = null
            _edgeTest.value = withTimeoutOrNull(20_000) { tts.testEdgeVoice() } ?: false
        }
    }

    private val _sarvamTest = MutableStateFlow<Boolean?>(null)
    val sarvamTest: StateFlow<Boolean?> = _sarvamTest.asStateFlow()
    fun testSarvamVoice() {
        viewModelScope.launch {
            _sarvamTest.value = null
            _sarvamTest.value = withTimeoutOrNull(25_000) { tts.testSarvamVoice() } ?: false
        }
    }

    /** Any voice change takes effect at once: the pinned engine is dropped and the current speech stops. */
    fun changeVoice(transform: (com.velox.ai.data.prefs.UserSettings) -> com.velox.ai.data.prefs.UserSettings) {
        tts.stop()
        prefs.update { transform(it).copy(voicePrintEngine = "", voicePrintVoice = "", voicePrintLang = "") }
    }

    /** The fixed offline voice(s) in use – "Auto · …" until the first offline reply pins one. */
    fun deviceVoiceSummary(): String { tts.init(); return tts.deviceVoiceSummary() }

    fun testVoice(text: String) {
        val clean = text.trim().ifBlank { "নমস্কার, আমি আপনার সহকারী। Hello, I am your assistant." }
        tts.init(); tts.applySettings(prefs.current); tts.speak(clean)
    }

    fun previewVoice() {
        tts.init()
        tts.applySettings(prefs.current)
        val name = prefs.current.assistantName
        tts.speak("Hello, I am $name. আপনাকে সাহায্য করতে পেরে আনন্দিত। How can I help you today?")
    }

    fun deleteRoutine(routine: WorkflowEntity) { viewModelScope.launch { workflows.delete(routine) } }

    fun clearHistory() {
        viewModelScope.launch {
            orchestrator.cancel()
            chat.clear()
            orchestrator.resetSession()
        }
    }

    fun stopAgent() = controller.stopAgent()
}
