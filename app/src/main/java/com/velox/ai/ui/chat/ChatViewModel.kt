package com.velox.ai.ui.chat

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velox.ai.ai.AgentOrchestrator
import com.velox.ai.data.local.ChatMessageEntity
import com.velox.ai.data.local.ChatKind
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.data.repo.ChatRepository
import com.velox.ai.data.local.WorkflowEntity
import com.velox.ai.data.repo.WorkflowRepository
import com.velox.ai.service.ExecutionStep
import com.velox.ai.voice.TextToSpeechManager
import kotlinx.coroutines.flow.combine
import com.velox.ai.service.StepStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject

/** A timeline entry: either a chat message or a group of tool call/result rows. */
sealed interface ChatItem {
    data class Message(val message: ChatMessageEntity) : ChatItem
    data class ToolGroup(val id: Long, val steps: List<ExecutionStep>, val timestamp: Long) : ChatItem
}

/**
 * Groups consecutive TOOL_CALL / TOOL_RESULT rows into one [ChatItem.ToolGroup] so the UI
 * renders a single "Agent execution" card instead of loose rows.
 */
fun groupChatItems(messages: List<ChatMessageEntity>): List<ChatItem> {
    val out = ArrayList<ChatItem>()
    var group = ArrayList<ExecutionStep>()
    var pendingIndex = HashMap<String, Int>()
    var groupStart = 0L

    fun close() {
        if (group.isNotEmpty()) out += ChatItem.ToolGroup(groupStart, group.toList(), groupStart)
        group = ArrayList()
        pendingIndex = HashMap()
    }

    for (m in messages) {
        when (m.kind) {
            ChatKind.TOOL_CALL -> {
                if (group.isEmpty()) groupStart = m.timestamp
                pendingIndex[m.toolName.orEmpty()] = group.size
                group += ExecutionStep(id = m.id, title = m.content, status = StepStatus.RUNNING)
            }
            ChatKind.TOOL_RESULT -> {
                if (group.isEmpty()) groupStart = m.timestamp
                val idx = pendingIndex.remove(m.toolName.orEmpty())
                val failed = m.content.startsWith("ERROR")
                if (idx != null && idx < group.size) {
                    val step = group[idx]
                    group[idx] = step.copy(status = if (failed) StepStatus.FAILED else StepStatus.DONE, detail = m.content.take(220))
                } else {
                    group += ExecutionStep(id = m.id, title = m.toolName ?: "tool", detail = m.content.take(220), status = if (failed) StepStatus.FAILED else StepStatus.DONE)
                }
            }
            else -> {
                close()
                out += ChatItem.Message(m)
            }
        }
    }
    close()
    return out
}

@HiltViewModel
class ChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val chat: ChatRepository,
    private val workflows: WorkflowRepository,
    private val orchestrator: AgentOrchestrator,
    private val prefs: UserPreferences,
    private val tts: TextToSpeechManager,
) : ViewModel() {

    val settings = prefs.settings
    val thinking = orchestrator.state.thinking
    val executing = orchestrator.state.executing
    /** True while the reply is read aloud (device / neural TTS or the Live voice). */
    val speaking = combine(tts.speaking, orchestrator.state.speaking) { a, b -> a || b }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    /** Voice loudness while talking (0 when no microphone level is available). */
    val level = orchestrator.state.amplitude

    /** Stops the speech only – the task (if any) keeps running. */
    fun stopSpeaking() = tts.stop()

    val items: StateFlow<List<ChatItem>> = chat.observeMessages()
        .map(::groupChatItems)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val routines: StateFlow<List<WorkflowEntity>> = workflows.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _pendingAttachment = MutableStateFlow<String?>(null)
    val pendingAttachment: StateFlow<String?> = _pendingAttachment.asStateFlow()

    val canSaveRoutine: Boolean get() = orchestrator.lastRunCalls.isNotEmpty()

    /** Copies a picked image into app-private storage (the picker's URI grant is temporary). */
    fun attach(uri: Uri) {
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) { copyToPrivateStorage(uri) }
            _pendingAttachment.value = path
        }
    }

    fun clearAttachment() { _pendingAttachment.value = null }

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && _pendingAttachment.value == null) return
        if (trimmed.startsWith("/")) { handleSlashCommand(trimmed); return }
        if (orchestrator.stopIfBusy(trimmed)) return
        orchestrator.submit(trimmed, _pendingAttachment.value)
        _pendingAttachment.value = null
    }

    fun stop() = orchestrator.cancel()

    fun runRoutine(routine: WorkflowEntity) { orchestrator.runRoutine(routine) }

    fun deleteRoutine(routine: WorkflowEntity) { viewModelScope.launch { workflows.delete(routine) } }

    fun saveRoutine(name: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch { onResult(orchestrator.saveLastRunAsRoutine(name)) }
    }

    fun clearHistory() {
        viewModelScope.launch {
            orchestrator.cancel()
            chat.clear()
            orchestrator.resetSession()
        }
    }

    /** `/clear` and `/stop` shortcuts for power users. */
    private fun handleSlashCommand(command: String) {
        when (command.lowercase()) {
            "/clear" -> clearHistory()
            "/stop" -> stop()
        }
    }

    private fun copyToPrivateStorage(uri: Uri): String? = try {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri)
        val ext = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            ?: uri.lastPathSegment?.substringAfterLast('.', "jpg")?.take(5) ?: "jpg"
        val dir = File(context.filesDir, "attachments").apply { mkdirs() }
        val target = File(dir, "${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.$ext")
        resolver.openInputStream(uri)?.use { input -> FileOutputStream(target).use { output -> input.copyTo(output) } }
        if (target.exists() && target.length() > 0) target.absolutePath else null
    } catch (e: Exception) {
        null
    }
}
