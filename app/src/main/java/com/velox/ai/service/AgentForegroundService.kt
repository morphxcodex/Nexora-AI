package com.velox.ai.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.velox.ai.MainActivity
import com.velox.ai.R
import android.util.Log
import com.velox.ai.ai.AgentOrchestrator
import com.velox.ai.ai.StopWords
import kotlinx.coroutines.delay
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.data.repo.WorkflowRepository
import com.velox.ai.voice.SpeechRecognizerManager
import com.velox.ai.voice.SttEvent
import com.velox.ai.voice.live.LiveVoiceEngine
import com.velox.ai.device.AppResolver
import com.velox.ai.voice.TextToSpeechManager
import com.velox.ai.voice.WakeWord
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Keeps Velox alive while the app is minimised or the screen is off.
 * Owns the microphone loop: STT events → wake-word gate → routines / orchestrator.
 * Also updates the low-profile notification and shows the kill-switch overlay.
 */
@AndroidEntryPoint
class AgentForegroundService : Service() {

    @Inject lateinit var state: AgentState
    @Inject lateinit var prefs: UserPreferences
    @Inject lateinit var stt: SpeechRecognizerManager
    @Inject lateinit var tts: TextToSpeechManager
    @Inject lateinit var orchestrator: AgentOrchestrator
    @Inject lateinit var workflows: WorkflowRepository
    @Inject lateinit var overlay: KillSwitchOverlay
    @Inject lateinit var live: LiveVoiceEngine
    @Inject lateinit var appResolver: AppResolver
    @Inject lateinit var mascot: AgentMascotOverlay
    @Inject lateinit var gate: ConfirmationGate

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sttJob: Job? = null
    private var statusJob: Job? = null
    private var ttsJob: Job? = null
    private var pauseJob: Job? = null
    /** stop-word recogniser that runs only while the Live model talks (barge-in). */
    private var bargeJob: Job? = null
    /** keeps trying to bring the Live voice back while it is down (never another voice meanwhile). */
    private var restoreJob: Job? = null
    private var liveSpeakJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        NotificationManagerCompat.from(this).createNotificationChannel(
            androidx.core.app.NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.agent_channel_name))
                .setDescription(getString(R.string.agent_channel_description))
                .setShowBadge(false)
                .build()
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_SET_LISTENING -> {
                if (!state.running.value) startAgent()
                setListening(intent.getBooleanExtra(EXTRA_LISTENING, true))
            }
            else -> startAgent()
        }
        return START_STICKY
    }

    private fun startAgent() {
        if (!goForeground(getString(R.string.agent_notification_idle))) { stopSelf(); return }
        state.setRunning(true)
        tts.init()
        tts.applySettings(prefs.current)
        // The mascot replaces the old STOP bubble: the floating face has its own × (Stop) button.
        // The bubble is only the fallback for phones without the Display-over-other-apps permission.
        if (prefs.current.mascotEnabled && mascot.canDraw) {
            overlay.hide()
            mascot.show()
        } else if (prefs.current.showKillSwitchOverlay) {
            overlay.show()
        } else {
            overlay.hide()
        }
        observeStatus()
        setListening(prefs.current.continuousListening)
    }

    /** Typed foreground start with graceful fallbacks for OEM-specific restrictions. */
    private fun goForeground(text: String): Boolean {
        val mic = hasMic()
        val type = if (Build.VERSION.SDK_INT >= 34) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                (if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        } else 0
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(text), type)
            true
        } catch (e: Exception) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(text), if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
                true
            } catch (e2: Exception) {
                false
            }
        }
    }

    private fun observeStatus() {
        statusJob?.cancel()
        statusJob = scope.launch {
            combine(state.listening, state.thinking, state.executing, state.speaking) { l, t, e, s -> listOf(l, t, e, s) }
                .collect { (listening, thinking, executing, speaking) ->
                    val liveNow = live.isActive
                    val text = when {
                        thinking || executing -> getString(R.string.agent_notification_thinking)
                        listening -> getString(R.string.agent_notification_listening)
                        else -> getString(R.string.agent_notification_idle)
                    }
                    state.setStatus(
                        when {
                            speaking -> if (liveNow) "Live · speaking" else "Speaking…"
                            thinking -> "Thinking…"
                            executing -> "Acting…"
                            listening -> if (liveNow) "Live · listening" else "Listening…"
                            else -> "Agent active"
                        }
                    )
                    overlay.setBusy(thinking || executing)
                    // while the agent acts, the screen must never time out (a black screen in the
                    // middle of an automation); released the moment the action is over.
                    if (executing || thinking) holdScreenOn() else releaseScreenOn()
                    runCatching { NotificationManagerCompat.from(this@AgentForegroundService).notify(NOTIFICATION_ID, notification(text)) }
                }
        }
        // Device TTS drives the "speaking" flag on the standard path; Live audio sets it itself.
        ttsJob?.cancel()
        ttsJob = scope.launch { tts.speaking.collect { if (!live.isActive) state.setSpeaking(it) } }
        // half-duplex with barge-in: while the assistant talks only a "stop" is honoured – never a command.
        pauseJob?.cancel()
        pauseJob = scope.launch { tts.micPaused.collect { stt.setStopOnly(it) } }
        // Live voice: its own playback drives the stop-word recogniser (the Live mic is paused meanwhile).
        liveSpeakJob?.cancel()
        liveSpeakJob = scope.launch { state.speaking.collect { on -> if (live.isActive) liveSpeaking(on) } }
    }

    /** Live is connected: the standard recogniser makes room for the Live microphone, the voice is back. */
    private fun onLiveConnected() {
        sttJob?.cancel(); sttJob = null
        bargeJob?.cancel(); bargeJob = null
        stt.stop()
        tts.suppressed = false
        restoreJob?.cancel()
    }

    /** Live is talking: free the microphone and listen for "stop" only; done talking: hand the mic back. */
    private fun liveSpeaking(on: Boolean) {
        if (on) {
            live.pauseCapture()
            stt.start(prefs.current.language.tag)
            stt.setStopOnly(true)
            bargeJob?.cancel()
            bargeJob = scope.launch { stt.events.collect { handle(it) } }
        } else {
            bargeJob?.cancel()
            bargeJob = null
            stt.setStopOnly(false)
            stt.stop()
            scope.launch { delay(450); if (live.isActive) live.resumeCapture() }
        }
    }

    /** The user said "stop" while the assistant was talking: silence at once (speech or Live audio). */
    private fun onBargeIn(text: String) {
        if (!StopWords.isStop(text)) return
        Log.i(TAG, "barge-in: stop")
        if (live.isActive) live.interrupt() else tts.stop()
        orchestrator.stopIfBusy(text)
    }

    /**
 * the Live voice dropped and the quick reconnects failed. The standard path takes the
 * commands meanwhile (text only – the voice never changes) and every 20 s Live is tried again;
 * when it is back the connect tone plays and the conversation continues in the same voice.
 */
    private fun startLiveRestoreLoop() {
        restoreJob?.cancel()
        restoreJob = scope.launch {
            var waitMs = 10_000L
            while (state.running.value && live.degraded) {
                delay(waitMs)
                waitMs = 20_000L
                if (!state.running.value || !live.degraded) break
                if (!prefs.current.liveVoice || prefs.current.apiKey.isBlank() || prefs.current.quietNow) break
                state.setStatus("Live voice · reconnecting…")
                if (live.start(onUnavailable = {
                        // still down: stay text-only, keep the legacy commands running and try again later
                        if (state.running.value) { tts.suppressed = true; startLegacyListening() }
                        if (live.degraded) startLiveRestoreLoop()
                    }, onIdle = { stopSelf() }, onConnected = { onLiveConnected() })) {
                    // Connecting: the standard path keeps serving commands (text only) until Live is really back.
                    startLegacyListening()
                    return@launch
                }
                startLegacyListening()
            }
        }
    }

    private fun setListening(on: Boolean) {
        if (on) {
            if (!hasMic()) {
                state.setListening(false)
                state.setStatus("Microphone permission required")
                return
            }
            // Preferred: realtime voice (Gemini Live API) – one consistent voice, server-side
            // speech detection, no STT → REST → TTS round trips. Falls back to the standard path.
            // Quiet hours (Settings → Voice) → standard path with speech off, never the realtime voice.
            val s = prefs.current
            if (s.liveVoice && s.apiKey.isNotBlank() && !s.quietNow) {
                sttJob?.cancel(); sttJob = null
                stt.stop()
                val started = live.start(
                    onUnavailable = {
                        // Live is down after it was THE voice: text-only replies (never another voice) + keep
                        // trying in the background. If Live never spoke in this session the standard voice stays.
                        if (live.degraded && live.everConnected) { tts.suppressed = true; startLiveRestoreLoop() }
                        if (state.running.value) startLegacyListening()
                    },
                    onIdle = { stopSelf() },
                    onConnected = { onLiveConnected() },
                )
                if (started) {
                    tts.suppressed = false
                    state.setTranscript("")
                    state.setAmplitude(0f)
                    return
                }
            }
            tts.suppressed = false
            startLegacyListening()
        } else {
            live.stop()
            sttJob?.cancel()
            sttJob = null
            bargeJob?.cancel()
            bargeJob = null
            restoreJob?.cancel()
            stt.setStopOnly(false)
            stt.stop()
            state.setListening(false)
            state.setAmplitude(0f)
            state.setTranscript("")
        }
    }

    /** Standard path: platform recogniser → wake-word gate → routines / orchestrator → TTS. */
    private fun startLegacyListening() {
        sttJob?.cancel()
        sttJob = scope.launch { stt.events.collect { handle(it) } }
        state.setListening(true)
        stt.start(prefs.current.language.tag)
    }

    private suspend fun handle(event: SttEvent) {
        when (event) {
            is SttEvent.Level -> state.setAmplitude(event.level)
            is SttEvent.Partial -> state.setTranscript(event.text)
            is SttEvent.Final -> if (event.whileSpeaking || tts.micPaused.value) onBargeIn(event.text) else onFinalTranscript(event.text)
            is SttEvent.Failure -> {
                if (event.code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) state.setStatus("Microphone permission required")
                else state.setStatus(event.message)
            }
            SttEvent.Started -> Unit
        }
    }

    private suspend fun onFinalTranscript(raw: String) {
        val settings = prefs.current
        var command = raw.trim()
        if (command.isEmpty()) return
        // Never act on our own voice: the mic is paused while we talk; anything that slips through
        // and matches what was just spoken is an echo and is dropped silently.
        if (tts.micPaused.value || tts.isEcho(raw)) return

        if (settings.wakeWordEnabled) {
            command = WakeWord.strip(command, settings.assistantName, settings.wakeWordSensitivity) ?: return
            if (command.isBlank()) command = "The user just said my name to get my attention. Greet them briefly and ask what they need."
        }

        state.setTranscript("")
        state.setAmplitude(0f)
        state.setUserCommand(command)
        // Safety confirmation ("yes" / "no") is handled deterministically, before anything else.
        if (gate.isPending && gate.handleVoice(command)) return
        // "stop" while a task is running (long scroll, automation…) cancels it immediately.
        if (orchestrator.stopIfBusy(command)) return
        // Saved routines bypass the model entirely → instant & offline.
        workflows.match(command)?.let { orchestrator.runRoutine(it); return }
        // "YouTube" on its own is not a request – ask what to do instead of opening anything.
        val bare = appResolver.isBareAppMention(command)
        orchestrator.submit(command, allowTools = !bare)
    }

    /* ───────────────────────── notification ───────────────────────── */

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AgentForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_velox)
            .setContentTitle(getString(R.string.agent_notification_title))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.action_stop), stop)
            .build()
    }

    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /* ───────────────────────── lifecycle ───────────────────────── */

    /** Keeps the display on during an action (max 3 min per action, renewed while the agent keeps working). */
    private var screenLock: PowerManager.WakeLock? = null
    private fun holdScreenOn() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        val lock = screenLock ?: run {
            @Suppress("DEPRECATION")
            pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "velox:agent-action").also { screenLock = it }
        }
        if (!lock.isHeld) runCatching { lock.acquire(180_000L) }
    }
    private fun releaseScreenOn() {
        screenLock?.let { l -> if (l.isHeld) runCatching { l.release() } }
    }

    override fun onDestroy() {
        sttJob?.cancel()
        statusJob?.cancel()
        ttsJob?.cancel()
        pauseJob?.cancel()
        bargeJob?.cancel()
        restoreJob?.cancel()
        liveSpeakJob?.cancel()
        tts.suppressed = false
        releaseScreenOn()
        live.stop()
        stt.stop()
        tts.stop()
        overlay.hide()
        mascot.hide()
        gate.reset()
        orchestrator.cancel()
        state.reset()
        state.setRunning(false)
        state.setStatus("Agent is off")
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VeloxService"
        const val CHANNEL_ID = "velox_agent"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.velox.ai.action.STOP_AGENT"
        const val ACTION_SET_LISTENING = "com.velox.ai.action.SET_LISTENING"
        const val EXTRA_LISTENING = "listening"
    }
}
