package com.velox.ai.ai

import android.util.Log
import com.velox.ai.data.local.ChatKind
import com.velox.ai.data.local.ChatMessageEntity
import com.velox.ai.data.local.ChatRole
import com.velox.ai.data.memory.MemoryStore
import com.velox.ai.data.prefs.SpeechVerbosity
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.data.repo.ChatRepository
import com.velox.ai.data.repo.ToolCallSpec
import com.velox.ai.data.local.WorkflowEntity
import com.velox.ai.data.repo.WorkflowRepository
import com.velox.ai.service.AgentState
import com.velox.ai.service.AgentMascotOverlay
import com.velox.ai.service.ConfirmationGate
import com.velox.ai.service.MascotPlacement
import com.velox.ai.service.Mood
import com.velox.ai.service.StepStatus
import com.velox.ai.voice.SoundCues
import com.velox.ai.voice.TextToSpeechManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.velox.ai.data.prefs.UserSettings
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The agent loop:
 *
 *  user text ──► Gemini (+ tool declarations) ──► functionCall(s)
 *                                                   │
 *             ┌─────────────────────────────────────┘
 *             ▼
 *  ToolExecutor runs the call on-device (intents / accessibility)
 *             │
 *             ▼
 *  functionResponse ──► Gemini ──► … more calls, or final text ──► UI + TTS
 *
 * Runs on its own scope so a request started from the foreground service is not
 * cancelled when the Activity is destroyed.
 */
@Singleton
class AgentOrchestrator @Inject constructor(
    private val prefs: UserPreferences,
    private val api: GeminiApi,
    private val gateway: CustomGateway,
    private val tools: ToolExecutor,
    private val chat: ChatRepository,
    private val workflows: WorkflowRepository,
    val state: AgentState,
    private val tts: TextToSpeechManager,
    private val cues: SoundCues,
    private val screenEye: com.velox.ai.service.ScreenEye,
    private val mascot: AgentMascotOverlay,
    private val memory: MemoryStore,
    private val gate: ConfirmationGate,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** False after a failed turn – the next good reply plays the "connected" cue. */
    @Volatile private var healthy = true
    private val mutex = Mutex()

    /** In-memory conversation (user/model/tool turns) sent to Gemini on every request. */
    private val session = ArrayList<GeminiContent>()
    @Volatile private var sessionLoaded = false
    /** the history was already reduced to text during this run (one 400 self-heal per run). */
    private var sessionSanitized = false

    @Volatile private var currentJob: Job? = null

    /** Tool calls made during the most recent run (used by "save as routine"). */
    @Volatile var lastRunCalls: List<ToolCallSpec> = emptyList(); private set
    @Volatile var lastRunCommand: String = ""; private set

    val isBusy: Boolean get() = currentJob?.isActive == true

    /**
     * Starts a turn. [attachmentPath] is an image copied into app-private storage. Returns the job so
     * callers can cancel it. With [allowTools] = false the model gets no tools at all – used when the
     * user only said a name ("YouTube") so it asks what to do instead of acting on a half-heard command.
     */
    fun submit(text: String, attachmentPath: String? = null, allowTools: Boolean = true): Job? {
        val command = normalizeUtterance(text)
        if (command.isEmpty() && attachmentPath == null) return null
        if (isBusy) return null
        // A sensitive action is waiting for the user's answer: "yes"/"no" is consumed here (deterministic,
        // no model in the loop). Anything that is clearly a new command cancels the pending action.
        if (gate.isPending && attachmentPath == null) {
            state.setUserCommand(command)
            scope.launch { runCatching { chat.insert(ChatMessageEntity(role = ChatRole.USER, content = command)) } }
            if (gate.handleUtterance(command)) return null
        }
        if (attachmentPath == null) MascotPlacement.parse(command)?.let { p ->
            state.setUserCommand(command)
            val job = scope.launch(start = CoroutineStart.LAZY) { mutex.withLock { runPlacement(command, p) } }
            currentJob = job
            job.start()
            return job
        }
        val job = scope.launch(start = CoroutineStart.LAZY) { mutex.withLock { runTurn(command, attachmentPath, allowTools) } }
        currentJob = job
        job.start()
        return job
    }

    fun cancel() {
        currentJob?.cancel()
        currentJob = null
        gate.reset()
        tts.stop()
    }

    /**
 * call, no waiting. Returns true when the utterance was consumed as a stop command.
 */
    fun stopIfBusy(text: String): Boolean {
        if (!isBusy || !StopWords.isStop(text)) return false
        scope.launch { runCatching { chat.insert(ChatMessageEntity(role = ChatRole.USER, content = text.trim())) } }
        cancel()
        val bangla = text.any { it.code in 0x0980..0x09FF }
        tts.speak(if (bangla) "ঠিক আছে, থেমে গেছি।" else "Okay, stopped.")
        return true
    }

    /** Lets other entry points (Live voice) register a run so "save as routine" works for them too. */
    fun noteRun(command: String, calls: List<ToolCallSpec>) {
        lastRunCommand = command
        lastRunCalls = calls
    }

    /** Replays a saved routine without calling Gemini (works offline). */
    fun runRoutine(routine: WorkflowEntity): Job? {
        if (isBusy) return null
        val job = scope.launch(start = CoroutineStart.LAZY) { mutex.withLock { replayRoutine(routine) } }
        currentJob = job
        job.start()
        return job
    }

    suspend fun saveLastRunAsRoutine(name: String): Boolean {
        if (lastRunCalls.isEmpty() || lastRunCommand.isBlank()) return false
        workflows.save(name.ifBlank { lastRunCommand.take(32) }, lastRunCommand, lastRunCalls)
        return true
    }

    suspend fun resetSession() {
        session.clear()
        sessionLoaded = false
    }

    /* ───────────────────────────── internals ───────────────────────────── */

    /** the face goes where the user said – a short confirmation, nothing else. */
    private suspend fun runPlacement(command: String, p: MascotPlacement) {
        try {
            chat.insert(ChatMessageEntity(role = ChatRole.USER, content = command))
            val bangla = command.any { it.code in 0x0980..0x09FF }
            val reply = if (!mascot.isShowing) {
                val s = prefs.current
                if (!s.mascotEnabled) { if (bangla) "ফ্লোটিং ফেস এখন বন্ধ আছে – Settings → Mascot থেকে চালু করুন।" else "The floating face is switched off – turn it on under Settings → Mascot." }
                else { if (bangla) "ফেসটা তখনই দেখা যায় যখন অ্যাসিস্ট্যান্ট চালু থাকে।" else "The face is only shown while the assistant is running." }
            } else {
                mascot.place(p)
                state.react(Mood.HAPPY, 1_500)
                when (p) {
                    MascotPlacement.HIDE -> if (bangla) "ঠিক আছে, আমি চোখের আড়ালে থাকছি।" else "Okay, I'll stay out of sight."
                    MascotPlacement.SHOW -> if (bangla) "আমি এখানেই আছি।" else "Here I am."
                    else -> if (bangla) "সরে গেছি।" else "Moved."
                }
            }
            chat.insert(ChatMessageEntity(role = ChatRole.MODEL, content = reply))
            state.setResponse(reply)
            val s = prefs.current
            if (s.autoSpeak && !s.quietNow) tts.speak(reply)
        } finally {
            clearCurrentJobIfMine()
        }
    }

    private suspend fun runTurn(text: String, attachmentPath: String?, allowTools: Boolean = true) {
        val settings = prefs.current
        state.setUserCommand(text)
        // the face laughs / cries / glows with what is being said.
        Sentiment.moodOf(text)?.let { state.react(it, 2_600) }
        if (settings.apiKey.isBlank() && !settings.gatewayActive) {
            fail("Add your Gemini API key first (Settings → Gemini API) or switch on your custom gateway (Settings → Custom gateway).")
            return
        }
        if (!sessionLoaded) loadSession()

        val attachment = attachmentPath?.let { withContext(Dispatchers.IO) { Attachments.load(it) } }
        val userParts = buildList {
            if (text.isNotBlank()) add(GeminiPart(text = text))
            attachment?.let { add(GeminiPart(inlineData = GeminiInlineData(it.mimeType, it.base64))) }
        }
        val userTurn = GeminiContent("user", userParts)
        session += userTurn
        if (text.isNotBlank()) {
            chat.insert(ChatMessageEntity(role = ChatRole.USER, content = text, attachmentPath = attachment?.path))
        } else {
            chat.insert(ChatMessageEntity(role = ChatRole.USER, content = "📷 Image", attachmentPath = attachment?.path))
        }
        trimSession()

        lastRunCommand = text
        lastRunCalls = emptyList()
        sessionSanitized = false
        state.clearSteps()
        state.setLastSearch(null)
        state.setThinking(true)
        state.setResponse("")

        try {
            var rounds = 0
            while (true) {
                val statusBefore = state.statusText.value
                // Instant speech: the reply is streamed and every finished sentence is spoken at once.
                // After an action only the first sentence is read (the full text stays in the chat);
                // a researched answer (web search) is read out in full – the user asked to HEAR it.
                val researched = lastRunCalls.any { it.name == VeloxTools.WEB_SEARCH || it.name == VeloxTools.READ_WEB_PAGE || it.name == VeloxTools.BROWSE_WEB }
                // Quiet hours replies are shown only, nothing is spoken.
                val quiet = settings.quietNow
                val instant = settings.autoSpeak && settings.instantSpeech && !quiet
                if (instant) tts.beginStream(rounds == 0 || researched)
                // the user's own endpoint (Settings → Custom gateway) replaces Gemini for chat + tools when on.
                val viaGateway = settings.gatewayActive
                // self-healing, all of it silent (one disconnect cue, status text, no spoken error):
                //  • a dropped / overloaded connection on the FIRST call → retried with a short back-off
                //  • HTTP 400 "rejected by the model" (usually a stale tool-call turn) → the history is
                //    reduced to plain text and the request repeated once
                //  • a connection that stalls (no byte for 45 s – "model not responding") → cancelled + retried
                var gotPartial = false
                var lastActivity = System.currentTimeMillis()
                var stalled = false
                val call: suspend () -> GeminiResponse = {
                    val request = buildRequest(settings, session.toList(), allowTools)
                    withContext(Dispatchers.IO) {
                        if (viaGateway) {
                            gateway.complete(settings, request) { partial ->
                                lastActivity = System.currentTimeMillis()
                                gotPartial = true
                                tts.streamText(partial)
                                state.setResponse(partial)
                            }
                        } else if (instant) {
                            api.streamGenerateContent(settings.apiKey, settings.model, request, { waiting ->
                                lastActivity = System.currentTimeMillis()
                                state.setStatus(if (waiting.isEmpty()) statusBefore else waiting)
                            }) { partial ->
                                lastActivity = System.currentTimeMillis()
                                gotPartial = true
                                tts.streamText(partial)
                                state.setResponse(partial)
                            }
                        } else {
                            api.generateContent(settings.apiKey, settings.model, request) { waiting ->
                                lastActivity = System.currentTimeMillis()
                                state.setStatus(if (waiting.isEmpty()) statusBefore else waiting)
                            }
                        }
                    }
                }
                suspend fun callWatched(): GeminiResponse = coroutineScope {
                    val job = async { call() }
                    val watchdog = launch {
                        while (true) {
                            delay(1_000)
                            if (System.currentTimeMillis() - lastActivity > THINK_STALL_MS) { stalled = true; job.cancel(); break }
                        }
                    }
                    try { job.await() } catch (e: CancellationException) {
                        if (stalled) throw GeminiException("Model not responding – the connection stalled.") else throw e
                    } finally { watchdog.cancel() }
                }
                val response = try {
                    callWatched()
                } catch (e: GeminiException) {
                    val badRequest = e.code == 400 || isBadRequest(e.message)
                    when {
                        badRequest && !sessionSanitized -> {
                            sessionSanitized = true
                            Log.w(TAG, "HTTP 400 – retrying with a text-only history: ${e.message}")
                            sanitizeSession()
                            state.setStatus("Recovering…")
                            callWatched()
                        }
                        rounds != 0 || gotPartial || !isTransientError(e.message) -> throw e
                        else -> {
                            Log.w(TAG, "transient error – retrying silently: ${e.message}")
                            cues.disconnectedThrottled()
                            var result: GeminiResponse? = null
                            var last: Exception = e
                            for (waitMs in RETRY_DELAYS_MS) {
                                state.setStatus("Reconnecting…")
                                delay(waitMs)
                                gotPartial = false
                                stalled = false
                                lastActivity = System.currentTimeMillis()
                                try { result = callWatched(); break } catch (ce: CancellationException) { throw ce } catch (ie: Exception) { last = ie }
                            }
                            result ?: throw last
                        }
                    }
                }
                val candidate = response.candidates?.firstOrNull()
                    ?: throw GeminiException("The model did not return a candidate (finishReason unknown).")

                val parts = candidate.content?.parts.orEmpty()
                val calls = parts.mapNotNull { it.functionCall }

                if (calls.isEmpty()) {
                    // Keep the model's text parts as received – the last one may carry a thoughtSignature
                    // that the API expects to see again in the next turn.
                    val textParts = parts.filter { it.thought != true && !it.text.isNullOrBlank() }
                    val answer = textParts.mapNotNull { it.text }.joinToString("").trim()
                    if (answer.isEmpty()) {
                        throw GeminiException(
                            when (candidate.finishReason) {
                                "MAX_TOKENS" -> "The reply was cut off (token limit). Try the Fast mode toggle or a shorter request."
                                "SAFETY" -> "The reply was blocked by the safety filter."
                                else -> "The model returned an empty reply."
                            }
                        )
                    }
                    session += GeminiContent("model", textParts)
                    chat.insert(ChatMessageEntity(role = ChatRole.MODEL, content = answer))
                    state.setResponse(answer)
                    Sentiment.moodOf(answer)?.let { state.react(it, 3_000) }
                    if (!healthy) { healthy = true; cues.connected() }
                    if (instant) {
                        tts.endStream(answer)
                    } else {
                        val spoken = when { rounds == 0 || researched || settings.speechVerbosity == SpeechVerbosity.FULL -> answer; else -> briefForSpeech(answer) }
                        if (settings.autoSpeak && !quiet && spoken.isNotBlank()) tts.speak(speechFriendly(spoken, if (researched) 1200 else 900))
                    }
                    return
                }

                // A tool-call turn: whatever the model said on the way is not read aloud.
                if (instant) tts.cancelStream()

                if (++rounds > MAX_TOOL_ROUNDS) throw GeminiException("Stopped after $MAX_TOOL_ROUNDS tool rounds – the task seems too complex.")

                // Record the model's function-call turn EXACTLY as received (thoughtSignature + id included):
                // Gemini 3 answers HTTP 400 "missing a thought_signature" when the parts are rebuilt by hand.
                val callParts = parts.filter { it.functionCall != null || (it.thought != true && !it.text.isNullOrBlank()) }
                session += GeminiContent("model", callParts)
                lastRunCalls = calls.map { ToolCallSpec(it.name, it.args ?: JsonObject(emptyMap())) }

                val responses = ArrayList<GeminiPart>(calls.size)
                state.setExecuting(true)
                try {
                    for (call in calls) {
                        val stepId = state.addStep(VeloxTools.describe(call.name, call.args))
                        chat.insert(ChatMessageEntity(role = ChatRole.TOOL, content = VeloxTools.describe(call.name, call.args), kind = ChatKind.TOOL_CALL, toolName = call.name))
                        val result = tools.execute(call.name, call.args) { progress ->
                            state.updateStep(stepId, StepStatus.RUNNING, progress)
                        }
                        val failed = result.startsWith("ERROR")
                        state.updateStep(stepId, if (failed) StepStatus.FAILED else StepStatus.DONE, result.take(200))
                        chat.insert(ChatMessageEntity(role = ChatRole.TOOL, content = result, kind = ChatKind.TOOL_RESULT, toolName = call.name))
                        responses += GeminiPart(
                            functionResponse = GeminiFunctionResponse(call.name, buildJsonObject { put("result", result) }, id = call.id)
                        )
                    }
                    // The face reacts to how the actions went (a pending safety question gets a surprised look).
                    val anyFailed = responses.any { it.functionResponse?.response?.get("result")?.toString()?.contains("ERROR") == true }
                    val anyPending = responses.any { it.functionResponse?.response?.get("result")?.toString()?.contains("PENDING_CONFIRMATION") == true }
                    state.react(when { anyPending -> Mood.SURPRISED; anyFailed -> Mood.SAD; else -> Mood.HAPPY }, 1800)
                } finally {
                    state.setExecuting(false)
                }
                session += GeminiContent("user", responses)
                // "eyes": the model also sees the screen after the action (only the newest shot is kept).
                screenEye.latest()?.let { shot -> attachScreenshot(shot) }
            }
        } catch (e: CancellationException) {
            chat.insert(ChatMessageEntity(role = ChatRole.MODEL, content = "⏹ Stopped by user.", kind = ChatKind.ERROR))
            state.setResponse("Stopped.")
            throw e
        } catch (e: Exception) {
            fail(e.message ?: "Unexpected error: ${e.javaClass.simpleName}")
        } finally {
            tts.cancelStream()                 // never leave a streamed answer half-open
            state.setThinking(false)
            state.setExecuting(false)
            clearCurrentJobIfMine()
        }
    }

    private suspend fun replayRoutine(routine: WorkflowEntity) {
        val steps = workflows.decode(routine.stepsJson)
        if (steps.isEmpty()) { fail("Routine \"${routine.name}\" has no steps."); return }
        workflows.markUsed(routine.id)
        state.setUserCommand(routine.name)
        state.clearSteps()
        state.setResponse("")
        chat.insert(ChatMessageEntity(role = ChatRole.USER, content = "⚡ ${routine.name}"))
        state.setStatus("Running routine ${routine.name}")
        try {
            for (step in steps) {
                val id = state.addStep(VeloxTools.describe(step.name, step.args))
                val result = tools.execute(step.name, step.args)
                state.updateStep(id, if (result.startsWith("ERROR")) StepStatus.FAILED else StepStatus.DONE, result.take(200))
                chat.insert(ChatMessageEntity(role = ChatRole.TOOL, content = result, kind = ChatKind.TOOL_RESULT, toolName = step.name))
                if (result.startsWith("ERROR")) break
            }
            val done = "Routine \"${routine.name}\" finished."
            chat.insert(ChatMessageEntity(role = ChatRole.MODEL, content = done))
            state.setResponse(done)
            if (prefs.current.autoSpeak && !prefs.current.quietNow) tts.speak(done)
        } finally {
            clearCurrentJobIfMine()
        }
    }

    private fun buildRequest(settings: UserSettings, contents: List<GeminiContent>, allowTools: Boolean): GeminiRequest {
        val id = settings.model
        val thinking = if (settings.fastMode && id.contains("flash") && !id.contains("lite") && api.thinkingSupported(id)) {
            GeminiThinkingConfig(thinkingBudget = 0)
        } else null
        var prompt = buildSystemPrompt(settings, memory.summaryForPrompt())
        if (!allowTools) {
            prompt += "\n\n(The user's message is only a name or a single word with no request. Do not act. " +
                "Reply with ONE short, friendly question in the user's language asking what they want to do with it.)"
        }
        return GeminiRequest(
            systemInstruction = GeminiContent("system", listOf(GeminiPart(text = prompt))),
            contents = contents,
            tools = if (allowTools) listOf(GeminiTool(VeloxTools.declarations)) else null,
            toolConfig = if (allowTools) GeminiToolConfig(GeminiFunctionCallingConfig("AUTO")) else null,
            generationConfig = GeminiGenerationConfig(
                temperature = 0.3f,                       // lower = more deterministic tool choice
                maxOutputTokens = if (settings.fastMode) 2048 else 8192,
                thinkingConfig = thinking,
            ),
        )
    }

    /** Seed the model context with the most recent persisted text messages. */
    private suspend fun loadSession() {
        val recent = chat.recent(20).filter { it.kind == ChatKind.TEXT }
        session.clear()
        recent.forEach { m ->
            session += GeminiContent(if (m.role == ChatRole.USER) "user" else "model", listOf(GeminiPart(text = m.content)))
        }
        sessionLoaded = true
    }

    /** Keep the context bounded: drop oldest turns but never start with a tool response. */
    private fun trimSession() {
        while (session.size > MAX_SESSION_TURNS) {
            session.removeAt(0)
        }
        while (session.isNotEmpty() && session.first().parts.any { it.functionResponse != null }) session.removeAt(0)
    }

    private suspend fun fail(message: String) {
        // Raw API errors ("INVALID_ARGUMENT: Function call … position 19 …") are logged for
        // debugging; the user sees one short, friendly sentence instead.
        Log.w(TAG, "agent error: $message")
        healthy = false
        cues.disconnectedThrottled()
        val friendly = friendlyError(message)
        chat.insert(ChatMessageEntity(role = ChatRole.MODEL, content = friendly, kind = ChatKind.ERROR))
        state.setResponse(friendly)
        // an error is NEVER spoken – not "API problem", not "rejected by the model". The cue and
        // the on-screen line say enough. The single exception is the very first run without an API key,
        // because then nothing at all can happen until the user adds one.
        val needsKey = message.contains("api key first")
        if (needsKey && prefs.current.autoSpeak && !prefs.current.quietNow) tts.speak(speechFriendly(friendly))
    }

    /** keeps the newest screenshot only, so the request never grows with every action. */
    private fun attachScreenshot(shot: ByteArray) {
        for (i in session.indices) {
            val c = session[i]
            if (c.parts.any { it.inlineData != null }) session[i] = GeminiContent(c.role, c.parts.filter { it.inlineData == null })
        }
        session.removeAll { it.parts.isEmpty() }
        val shotParts = listOf(
            GeminiPart(text = "Screenshot of the phone screen right now (after the actions above) – check with it whether the task is really done:"),
            GeminiPart(inlineData = GeminiInlineData(com.velox.ai.service.ScreenEye.MIME, android.util.Base64.encodeToString(shot, android.util.Base64.NO_WRAP))),
        )
        val last = session.lastOrNull()
        if (last != null && last.role == "user") session[session.lastIndex] = GeminiContent("user", last.parts + shotParts)
        else session += GeminiContent("user", shotParts)
    }

    /**
 * self-heal after HTTP 400: the conversation is reduced to its plain text (no tool calls,
 * tool responses, thought signatures or images). The model then answers from the text alone –
 * a stale function-call turn can no longer poison the request.
 */
    private fun sanitizeSession() {
        val cleaned = ArrayList<GeminiContent>()
        for (c in session) {
            val texts = c.parts.mapNotNull { it.text?.takeIf { t -> t.isNotBlank() } }
            if (texts.isEmpty()) continue
            val joined = texts.joinToString("\n").take(1500)
            val prev = cleaned.lastOrNull()
            if (prev != null && prev.role == c.role) cleaned[cleaned.lastIndex] = GeminiContent(c.role, prev.parts + GeminiPart(text = joined))
            else cleaned += GeminiContent(c.role, listOf(GeminiPart(text = joined)))
        }
        session.clear()
        session.addAll(cleaned)
    }

    private fun isBadRequest(message: String?): Boolean {
        val l = message?.lowercase() ?: return false
        return l.contains("400") || l.contains("invalid_argument") || l.contains("invalid argument") || l.contains("rejected by the model")
    }

    /**
     * First sentence of [text] for the voice reply (sentence ends: dari "।", ".", "!", "?", newline).
     * Falls back to the first 140 characters when no sentence mark is found.
     */
    private fun briefForSpeech(text: String): String {
        if (text.length <= BRIEF_MAX_CHARS) return text
        val end = text.indexOfFirst { it == '।' || it == '.' || it == '!' || it == '?' || it == '\n' }
        val brief = if (end > 0) text.substring(0, end + 1).trim() else text.take(BRIEF_MAX_CHARS).trim()
        return brief
    }

    /** Avoids a cancelled job's cleanup clearing the reference of a newer job. */
    private suspend fun clearCurrentJobIfMine() {
        val me = kotlinx.coroutines.currentCoroutineContext()[Job]
        synchronized(this) { if (currentJob === me) currentJob = null }
    }

    private companion object {
        const val TAG = "VeloxAgent"
        const val MAX_TOOL_ROUNDS = 12
        /** silent retry of the first model call after a dropped connection (1.2 s, 2.5 s, 4 s). */
        val RETRY_DELAYS_MS = longArrayOf(1_200L, 2_500L, 4_000L)
        /** no byte from the model for this long = "not responding" → the call is cancelled and retried. */
        const val THINK_STALL_MS = 45_000L
        const val MAX_SESSION_TURNS = 40
        const val BRIEF_MAX_CHARS = 140
        private val routineSerializer = ListSerializer(ToolCallSpec.serializer())
        private val json = Json { ignoreUnknownKeys = true }

        @Suppress("unused")
        private fun encodeRoutine(steps: List<ToolCallSpec>): String = json.encodeToString(routineSerializer, steps)
    }
}

/** Spoken / typed words that mean "stop what you are doing" (English + Bangla). */
object StopWords {
    private val WORDS = listOf(
        "stop", "stops", "stop it", "stop now", "halt", "cancel", "enough", "never mind", "nevermind", "that's all", "thats all", "no more",
        "থামো", "থামাও", "থামা", "থাম", "থামো এখনি", "এখন থামো", "বন্ধ", "বন্ধ করো", "বন্ধ কর", "যথেষ্ট", "আর না", "আর নাই", "অফ করো", "আর লাগবে না", "থেকে যাও",
        // barge-in (said while the assistant is talking)
        "shut up", "quiet", "be quiet", "silence", "hush", "no stop", "stop stop", "ok stop", "okay stop", "please stop",
        "চুপ", "চুপ করো", "চুপ থাকো", "থামো তো", "একটু থামো", "আর বলো না", "কথা বন্ধ করো", "থেকে যাও এখন", "এখনই থামো", "আর না থামো",
    )
    fun isStop(raw: String): Boolean {
        val t = raw.trim().lowercase().replace("'", "").trim(' ', '.', '!', '?', ',', '।')
        if (t.isEmpty()) return false
        return WORDS.any { t == it || t.startsWith("$it ") || t.endsWith(" $it") || t.startsWith("$it,") }
    }
}
