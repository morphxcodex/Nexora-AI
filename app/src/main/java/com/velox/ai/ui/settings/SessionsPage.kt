package com.velox.ai.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.velox.ai.data.local.ChatRole
import com.velox.ai.data.local.LiveKind
import com.velox.ai.data.local.LiveSessionEntity
import com.velox.ai.data.local.LiveTurnEntity
import com.velox.ai.data.repo.LiveSessionRepository
import com.velox.ai.ui.components.GlassCard
import com.velox.ai.ui.components.GlassChip
import com.velox.ai.ui.components.GlassIconButton
import com.velox.ai.ui.components.PulsingDot
import com.velox.ai.ui.components.SectionLabel
import com.velox.ai.ui.theme.VeloxTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Session list (newest first) + the turns of the session the user opened. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SessionsViewModel @Inject constructor(private val repo: LiveSessionRepository) : ViewModel() {
    val sessions: StateFlow<List<LiveSessionEntity>> =
        repo.observeSessions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _openId = MutableStateFlow<Long?>(null)
    val openId: StateFlow<Long?> = _openId.asStateFlow()

    val turns: StateFlow<List<LiveTurnEntity>> =
        _openId.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repo.observeTurns(id) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun toggle(id: Long) { _openId.value = if (_openId.value == id) null else id }

    fun delete(id: Long) = viewModelScope.launch {
        repo.delete(id)
        if (_openId.value == id) _openId.value = null
    }

    fun clearAll() = viewModelScope.launch {
        repo.clear()
        _openId.value = null
    }
}

/** Settings → Live sessions: realtime-saved voice conversations, newest first. */
@Composable
fun SettingsSessionsPage(onBack: () -> Unit) {
    val vm: SessionsViewModel = hiltViewModel()
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val openId by vm.openId.collectAsStateWithLifecycle()
    val turns by vm.turns.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.SESSIONS, onBack) { SessionsSection(sessions, openId, turns, vm) }
}

private val END_LABEL = mapOf(
    "user" to "ended", "idle" to "silent", "unavailable" to "dropped", "interrupted" to "interrupted",
)

@Composable
private fun SessionsSection(
    sessions: List<LiveSessionEntity>,
    openId: Long?,
    turns: List<LiveTurnEntity>,
    vm: SessionsViewModel,
) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    val running = sessions.count { it.endedAt == null }
    val saved = sessions.sumOf { it.turnCount }

    SectionLabel("Live sessions · saved in realtime")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                if (sessions.isEmpty()) "No Live sessions yet" else "${sessions.size} " + if (sessions.size == 1) "session" else "sessions",
                style = MaterialTheme.typography.titleMedium, color = scheme.onSurface,
            )
            Text(
                if (sessions.isEmpty()) "Start a Live voice conversation – every sentence and reply lands here the moment it is spoken."
                else "$saved lines saved" + if (running > 0) " · $running running now" else "",
                style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
            )
        }
        Spacer(Modifier.width(12.dp))
        var confirmClearAt by remember { mutableLongStateOf(0L) }
        if (sessions.isNotEmpty()) {
            val armed = confirmClearAt > 0
            GlassChip(if (armed) "Confirm delete all" else "Delete all", icon = Icons.Rounded.DeleteSweep, onClick = {
                if (armed) { vm.clearAll(); confirmClearAt = 0 } else confirmClearAt = System.currentTimeMillis()
            })
            if (armed) {
                androidx.compose.runtime.LaunchedEffect(confirmClearAt) {
                    kotlinx.coroutines.delay(4_000)
                    if (confirmClearAt > 0) confirmClearAt = 0
                }
            }
        }
    }

    sessions.forEach { s ->
        val open = openId == s.id
        val live = s.endedAt == null
        val end = s.endedAt ?: System.currentTimeMillis()
        val duration = (end - s.startedAt).coerceAtLeast(0)
        val title = s.title.ifBlank { "Live session · " + LiveSessionRepository.formatTime(s.startedAt) }
        var confirmDeleteAt by remember { mutableLongStateOf(0L) }
        val armed = confirmDeleteAt > 0
        if (armed) {
            androidx.compose.runtime.LaunchedEffect(s.id, confirmDeleteAt) {
                kotlinx.coroutines.delay(4_000)
                if (confirmDeleteAt > 0) confirmDeleteAt = 0
            }
        }
        GlassCard(
            Modifier.fillMaxWidth().clickable { vm.toggle(s.id) },
            cornerRadius = 22.dp,
            glow = live,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).clip(CircleShape).background(ext.accent.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.RecordVoiceOver, null, tint = ext.accent, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (live) { PulsingDot(ext.emerald); Spacer(Modifier.width(6.dp)); Text("Live now", style = MaterialTheme.typography.labelSmall, color = ext.emerald) }
                        else Text(END_LABEL[s.endReason] ?: "ended", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
                        Text(
                            "  ·  ${LiveSessionRepository.formatTime(s.startedAt)}  ·  ${LiveSessionRepository.formatDuration(duration)}  ·  ${s.turnCount} lines",
                            style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                GlassIconButton(
                    Icons.Rounded.Delete, onClick = { if (armed) vm.delete(s.id) else confirmDeleteAt = System.currentTimeMillis() },
                    modifier = Modifier.size(36.dp), size = 36.dp, shape = CircleShape, enabled = !live || armed,
                    active = armed, contentDescription = if (armed) "Confirm delete" else "Delete session",
                )
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = ext.textSecondary, modifier = Modifier.size(22.dp))
            }
            AnimatedVisibility(visible = open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(Modifier.padding(top = 10.dp)) {
                    if (s.model.isNotBlank()) Text("Model · ${s.model.removePrefix("models/")}", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
                    Spacer(Modifier.padding(top = 6.dp))
                    if (turns.isEmpty()) Text("Nothing saved in this session.", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, fontStyle = FontStyle.Italic)
                    turns.forEach { t -> TurnRow(t) }
                }
            }
        }
    }

    if (sessions.isEmpty()) {
        SectionLabel("How saving works")
        GlassCard(Modifier.fillMaxWidth(), cornerRadius = 22.dp, glow = false) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.History, null, tint = ext.accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    "A Live session starts the moment the live voice connects and a row is written at once. Each sentence you say, each reply, each tool call and its result are stored separately while the conversation runs – nothing waits for the app to close or restart. Close or kill the app mid-talk and the session is still complete.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** One saved line: user right-aligned (accent tint), assistant left (glass), tools/system as compact notes. */
@Composable
private fun TurnRow(t: LiveTurnEntity) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    when (t.kind) {
        LiveKind.TOOL_CALL, LiveKind.TOOL_RESULT -> Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
            Box(
                Modifier.width(64.dp).clip(RoundedCornerShape(8.dp)).background(if (t.kind == LiveKind.TOOL_CALL) ext.accentAlt.copy(alpha = 0.14f) else ext.amber.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (t.kind == LiveKind.TOOL_CALL) "action" else "result", style = MaterialTheme.typography.labelSmall, color = if (t.kind == LiveKind.TOOL_CALL) ext.accentAlt else ext.amber, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.width(10.dp))
            Text(t.content, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        }
        LiveKind.SYSTEM -> Text(t.content, style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, fontStyle = FontStyle.Italic, modifier = Modifier.padding(vertical = 4.dp))
        else -> {
            val mine = t.role == ChatRole.USER
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                Text(
                    t.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (mine) scheme.onSurface else scheme.onSurface,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(16.dp, 16.dp, if (mine) 4.dp else 16.dp, if (mine) 16.dp else 4.dp))
                        .background(if (mine) ext.accent.copy(alpha = 0.22f) else scheme.surfaceVariant.copy(alpha = 0.5f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}
