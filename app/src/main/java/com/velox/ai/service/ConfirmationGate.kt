package com.velox.ai.service

import android.util.Log
import com.velox.ai.ai.VeloxTools
import com.velox.ai.data.local.ChatKind
import com.velox.ai.data.local.ChatMessageEntity
import com.velox.ai.data.local.ChatRole
import com.velox.ai.data.repo.ChatRepository
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.voice.TextToSpeechManager
import com.velox.ai.voice.live.LiveVoiceEngine
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Double verification for sensitive actions (see [SafetyPolicy]).
 *
 * Flow: `ToolExecutor` asks [request] before running a tool. When the policy says "verify", the
 * tool is **not** executed; instead the model gets `PENDING_CONFIRMATION` and asks the user out
 * loud ("Do you really want to call 999?"). The user's answer – spoken (Live or standard voice),
 * typed in the chat, or tapped in the confirmation card – arrives in [handleUtterance] /
 * [resolve]. Two explicit "yes" answers are needed (stage 1 → stage 2 → run); a "no" or anything
 * else cancels. Once a destructive command has been verified, its remaining steps run freely.
 */
@Singleton
class ConfirmationGate @Inject constructor(
    private val state: AgentState,
    private val prefs: UserPreferences,
    private val chat: ChatRepository,
    private val tts: TextToSpeechManager,
    private val tools: Lazy<com.velox.ai.ai.ToolExecutor>,
    private val live: Lazy<LiveVoiceEngine>,
) {
    class Pending(
        val tool: String, val args: JsonObject?, val title: String, val sensitive: SafetyPolicy.Sensitive,
        val stage: Int, val userText: String,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private var pending: Pending? = null
    private val approved = HashSet<String>()
    private var askJob: Job? = null

    val isPending: Boolean get() = pending != null

    fun isApproved(userText: String): Boolean = userText.isNotBlank() && approved.contains(userText)

    /**
     * Called before a tool runs. Returns an empty string when the call may proceed, otherwise the
     * text the model should receive (it then asks the user for confirmation).
     */
    fun request(tool: String, args: JsonObject?, userText: String): String {
        val sensitive = SafetyPolicy.needsConfirmation(tool, args, userText) ?: return ""
        if (isApproved(userText)) return ""
        if (pending != null) return "CANCELLED: another action is still waiting for the user's confirmation."
        val p = Pending(tool, args, VeloxTools.describe(tool, args), sensitive, 1, userText)
        pending = p
        publish(p)
        state.react(Mood.SURPRISED, 1500)
        Log.i(TAG, "confirmation required: ${sensitive.title}")
        return "PENDING_CONFIRMATION: This action is sensitive, so the app is showing a bilingual (Bangla + English) confirmation card. " +
            "Ask the user out loud, in ONE short sentence in the user's own language: \"${sensitive.spoken(1)}\" " +
            "Then say nothing else and call no tool until the user has answered."
    }

    private fun publish(p: Pending) {
        state.setPendingConfirmation(PendingConfirmation(title = p.sensitive.title, question = p.sensitive.spoken(p.stage), detail = p.sensitive.spoken(p.stage, forceBangla = !p.sensitive.isBangla), stage = p.stage))
        state.setStatus(if (p.stage == 1) "Confirm to continue · অনুমতি দিন" else "Final confirmation · শেষ যাচাই")
    }

    private fun clear() {
        pending = null
        askJob?.cancel(); askJob = null
        state.setPendingConfirmation(null)
    }

    /**
     * Feeds an utterance (speech transcript or typed text). Returns `true` when it was consumed as
     * an answer to the pending question, `false` when nothing is pending or the text is clearly a
     * new command (the pending action is cancelled in that case).
     */
    fun handleUtterance(text: String): Boolean {
        val p = pending ?: return false
        val t = text.trim()
        if (t.isEmpty()) return false
        return when (classify(t)) {
            Answer.YES -> { resolve(true); true }
            Answer.NO -> { resolve(false); true }
            Answer.UNCLEAR -> if (t.split(Regex("\\s+")).size >= 4) { cancel(speak = false); false } else true
        }
    }

    /** Spoken answer from the standard (non-Live) voice path: records it in the chat and applies it. */
    fun handleVoice(text: String): Boolean {
        val consumed = handleUtterance(text)
        if (consumed) scope.launch { runCatching { chat.insert(ChatMessageEntity(role = ChatRole.USER, content = text.trim())) } }
        return consumed
    }

    /** UI buttons / `confirmAction` tool. */
    fun resolve(answer: Boolean) {
        val p = pending ?: return
        if (!answer) { cancel(speak = true); return }
        if (p.stage < 2) {
            val next = Pending(p.tool, p.args, p.title, p.sensitive, 2, p.userText)
            pending = next
            publish(next)
            ask(next.sensitive.spoken(2))
        } else {
            clear()
            if (p.userText.isNotBlank()) approved += p.userText
            execute(p)
        }
    }

    fun cancel(speak: Boolean) {
        val p = pending ?: return
        clear()
        scope.launch {
            runCatching { chat.insert(ChatMessageEntity(role = ChatRole.MODEL, content = "বাতিল — ${p.title.lowercase()} করা হয়নি। · Cancelled – ${p.title.lowercase()} was not executed.")) }
            if (speak) say(if (p.sensitive.isBangla) "ঠিক আছে, বাতিল করা হলো। কিছুই করা হয়নি।" else "Okay, cancelled. Nothing was done.")
            state.setStatus("Cancelled")
            state.react(Mood.SAD, 1200)
        }
    }

    /** Called when the agent stops / Live session ends so a stale question never lingers. */
    fun reset() { if (pending != null) cancel(speak = false) else clear() }

    private enum class Answer { YES, NO, UNCLEAR }

    private fun classify(t: String): Answer {
        val s = t.lowercase().trim(' ', '.', '!', '?', ',', '"', '\'', '।')
        val no = listOf("no", "nope", "nah", "cancel", "stop", "don't", "dont", "never", "না", "না।", "থামো", "বাদ", "বন্ধ", "কক্ষনও")
        val yes = listOf(
            "yes", "yeah", "yep", "yup", "ok", "okay", "sure", "confirm", "confirmed", "do it", "go ahead", "proceed", "absolutely", "of course",
            "haan", "han", "hmm haan", "ji", "ji haan", "হ্যাঁ", "জি", "জী", "অবশ্যই", "ঠিক আছে", "করো", "করে দাও", "দাও", "অবশ্যই হ্যাঁ",
        )
        if (no.any { s == it || s.startsWith("$it ") || s.endsWith(" $it") }) return Answer.NO
        if (yes.any { s == it || s.startsWith("$it ") || s.endsWith(" $it") || s == "$it!" }) return Answer.YES
        if (Regex("^(yes|haan|হ্যাঁ|জি|ok|okay)[^.!?]*$").containsMatchIn(s)) return Answer.YES
        return Answer.UNCLEAR
    }

    /** Stage-2 question: spoken by the Live model (same voice) or the TTS voice. */
    private fun ask(question: String) {
        askJob?.cancel()
        askJob = scope.launch {
            val engine = live.get()
            if (engine.isActive) {
                delay(600)
                engine.askUser(question)
            } else {
                delay(350)
                if (prefs.current.autoSpeak) tts.speak(question)
            }
        }
    }

    private fun say(text: String) {
        val engine = live.get()
        if (engine.isActive) engine.notifyResult(text) else if (prefs.current.autoSpeak && !prefs.current.quietNow) tts.speak(text)
    }

    /** Runs the verified action and reports the outcome (log, chat, voice, mascot reaction). */
    private fun execute(p: Pending) {
        scope.launch(Dispatchers.Default) {
            mutex.withLock {
                state.setExecuting(true)
                state.setStatus("Verified – ${p.title.lowercase()}")
                val stepId = state.addStep(p.title, "verified twice")
                runCatching { chat.insert(ChatMessageEntity(role = ChatRole.TOOL, content = p.title, kind = ChatKind.TOOL_CALL, toolName = p.tool)) }
                val result = runCatching { tools.get().execute(p.tool, p.args, confirmed = true) { prog -> state.updateStep(stepId, StepStatus.RUNNING, prog) } }
                    .getOrElse { "ERROR: ${it.message ?: "action failed"}" }
                val failed = result.startsWith("ERROR")
                state.updateStep(stepId, if (failed) StepStatus.FAILED else StepStatus.DONE, result.take(200))
                runCatching { chat.insert(ChatMessageEntity(role = ChatRole.TOOL, content = result, kind = ChatKind.TOOL_RESULT, toolName = p.tool)) }
                state.setExecuting(false)
                val spoken = if (failed) "Sorry, that did not work. ${result.removePrefix("ERROR:").take(120)}" else result.take(140)
                if (live.get().isActive) live.get().notifyResult("The user verified the action \"${p.title}\" and it has been executed. Result: ${result.take(200)}. Tell the user in one short sentence.") else if (prefs.current.autoSpeak && !prefs.current.quietNow) tts.speak(spoken)
                state.react(if (failed) Mood.SAD else Mood.HAPPY, 2200)
            }
        }
    }

    private companion object { const val TAG = "VeloxSafety" }
}
