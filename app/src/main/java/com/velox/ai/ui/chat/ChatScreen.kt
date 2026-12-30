package com.velox.ai.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.velox.ai.data.local.ChatKind
import com.velox.ai.data.local.ChatMessageEntity
import com.velox.ai.data.local.ChatRole
import com.velox.ai.data.local.WorkflowEntity
import com.velox.ai.ui.components.AudioReactiveOrb
import com.velox.ai.ui.components.ExecutionLogCard
import com.velox.ai.ui.components.GlassCard
import com.velox.ai.ui.components.GlassChip
import com.velox.ai.ui.components.GlassIconButton
import com.velox.ai.ui.components.MarkdownText
import com.velox.ai.ui.components.ThinkingDots
import com.velox.ai.ui.components.VeloxTextField
import com.velox.ai.ui.theme.VeloxTheme
import java.io.File

private val EXAMPLES = listOf(
    "Play Arijit Singh on YouTube",
    "Remember that my exam is on 12 December",
    "Send 'Hi, how are you?' to Arafat on WhatsApp",
    "Summarize en.wikipedia.org/wiki/Android_(operating_system)",
    "What's the weather right now?",
)

/**
 * Tab 2 – Smart Chat: markdown replies, step-by-step execution logs, image attachments,
 * saved routines and a "save last run as routine" shortcut.
 */
@Composable
fun ChatScreen(vm: ChatViewModel = hiltViewModel()) {
    val chatItems by vm.items.collectAsStateWithLifecycle()
    val thinking by vm.thinking.collectAsStateWithLifecycle()
    val executing by vm.executing.collectAsStateWithLifecycle()
    val routines by vm.routines.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val attachment by vm.pendingAttachment.collectAsStateWithLifecycle()
    val speaking by vm.speaking.collectAsStateWithLifecycle()
    val level by vm.level.collectAsStateWithLifecycle()

    val scheme = MaterialTheme.colorScheme
    val busy = thinking || executing
    val listState = rememberLazyListState()

    var input by rememberSaveable { mutableStateOf("") }
    var showClearDialog by remember { mutableStateOf(false) }
    var showRoutineDialog by remember { mutableStateOf(false) }
    var routineName by rememberSaveable { mutableStateOf("") }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(vm::attach) }

    // Keep the newest entry visible while the agent streams steps.
    LaunchedEffect(chatItems.size, busy) {
        val lastIndex = chatItems.size - 1 + if (busy) 1 else 0
        if (lastIndex >= 0) listState.animateScrollToItem(lastIndex)
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        ChatHeader(
            assistantName = settings.assistantName,
            model = settings.model,
            onClear = { showClearDialog = true },
            onSaveRoutine = { routineName = ""; showRoutineDialog = true },
            canSaveRoutine = vm.canSaveRoutine,
        )
        if (routines.isNotEmpty()) {
            RoutinesStrip(routines, onRun = vm::runRoutine)
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (chatItems.isEmpty() && !busy) item(key = "empty") { EmptyState(onPick = { input = it }) }
            items(
                chatItems,
                key = { when (it) { is ChatItem.Message -> "m${it.message.id}"; is ChatItem.ToolGroup -> "g${it.id}" } },
            ) { item ->
                Box(Modifier.animateItem(fadeInSpec = tween(260), placementSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow), fadeOutSpec = tween(160))) {
                    when (item) {
                        is ChatItem.Message -> ChatBubble(item.message)
                        is ChatItem.ToolGroup -> ExecutionLogCard(item.steps, title = "Agent execution")
                    }
                }
            }
            if (busy) item(key = "thinking") { ThinkingBubble() }
        }
        attachment?.let { path -> AttachmentChip(path, onRemove = vm::clearAttachment) }
        InputBar(
            value = input,
            onValueChange = { input = it },
            assistantName = settings.assistantName,
            busy = busy,
            speaking = speaking,
            level = level,
            faceColor = settings.mascotFaceColor,
            accentColor = settings.mascotAccentColor,
            onSend = { vm.send(input); input = "" },
            onAttach = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onStop = vm::stop,
            onStopSpeaking = vm::stopSpeaking,
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear chat history?") },
            text = { Text("All messages stored on this device will be removed. Routines are kept.") },
            confirmButton = { TextButton(onClick = { vm.clearHistory(); showClearDialog = false }) { Text("Clear", color = VeloxTheme.extended.rose) } },
            dismissButton = { TextButton(onClick = { showClearDialog = false }) { Text("Cancel") } },
        )
    }
    if (showRoutineDialog) {
        AlertDialog(
            onDismissRequest = { showRoutineDialog = false },
            title = { Text("Save last run as routine") },
            text = {
                Column {
                    Text("Replays the exact tool calls of your last command instantly, even offline. Trigger phrase stays the original command.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    VeloxTextField(value = routineName, onValueChange = { routineName = it }, label = "Routine name", placeholder = "e.g. Good morning")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.saveRoutine(routineName) {}
                    showRoutineDialog = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showRoutineDialog = false }) { Text("Cancel") } },
        )
    }
}

/* ───────────────────────── header / routines ───────────────────────── */

@Composable
private fun ChatHeader(assistantName: String, model: String, onClear: () -> Unit, onSaveRoutine: () -> Unit, canSaveRoutine: Boolean) {
    val ext = VeloxTheme.extended
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.GraphicEq, null, tint = ext.accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Smart Chat", style = MaterialTheme.typography.titleLarge)
            Text("$assistantName · $model", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onSaveRoutine, enabled = canSaveRoutine) {
            Icon(Icons.Rounded.Bolt, contentDescription = "Save last run as routine", tint = if (canSaveRoutine) ext.accent else ext.textSecondary.copy(alpha = 0.5f))
        }
        IconButton(onClick = onClear) { Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear chat", tint = ext.textSecondary) }
    }
}

@Composable
private fun RoutinesStrip(routines: List<WorkflowEntity>, onRun: (WorkflowEntity) -> Unit) {
    LazyRow(
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(routines, key = { it.id }) { routine ->
            GlassChip(routine.name, onClick = { onRun(routine) }, icon = Icons.Rounded.Bolt)
        }
    }
}

/* ───────────────────────── bubbles ───────────────────────── */

@Composable
private fun ChatBubble(m: ChatMessageEntity) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    when {
        m.role == ChatRole.USER -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.widthIn(max = 330.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                m.attachmentPath?.let { path -> AttachmentThumb(path) }
                if (m.content.isNotBlank()) {
                    val bubbleShape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)
                    Box(
                        Modifier
                            .shadow(6.dp, shape = bubbleShape, spotColor = ext.accentAlt.copy(alpha = 0.35f))
                            .clip(bubbleShape)
                            .background(Brush.linearGradient(listOf(ext.gradientButtonStart, ext.gradientButtonEnd))),
                    ) {
                        SelectionText(m.content, Color.White, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                    }
                }
            }
        }

        m.kind == ChatKind.ERROR -> GlassCard(Modifier.fillMaxWidth(), cornerRadius = 18.dp, glow = false, contentPadding = PaddingValues(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape)
                        .background(Brush.linearGradient(listOf(ext.rose.copy(alpha = 0.28f), ext.rose.copy(alpha = 0.12f)))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.ErrorOutline, null, tint = ext.rose, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Couldn't finish that", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = ext.textPrimary)
                    Spacer(Modifier.height(2.dp))
                    Text(m.content, style = MaterialTheme.typography.bodyMedium, color = ext.textSecondary)
                }
            }
        }

        else -> Row(Modifier.fillMaxWidth()) {
            val bubble = RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)
            Box(
                Modifier
                    .widthIn(max = 350.dp)
                    .shadow(8.dp, bubble, spotColor = ext.accentAlt.copy(alpha = if (ext.dark) 0.4f else 0.12f), ambientColor = ext.glowA.copy(alpha = if (ext.dark) 0f else 0.5f))
                    .clip(bubble)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = if (ext.dark) 0.06f else 0.92f), ext.glassAlt.copy(alpha = if (ext.dark) 0.95f else 0.70f)),
                        ),
                    )
                    .drawBehind {
                        drawRoundRect(
                            brush = Brush.linearGradient(listOf(Color.White.copy(alpha = if (ext.dark) 0.18f else 0.9f), ext.accentAlt.copy(alpha = 0.18f))),
                            cornerRadius = CornerRadius(20.dp.toPx()),
                            style = Stroke(width = 1.dp.toPx()),
                        )
                    },
            ) {
                MarkdownText(m.content, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
            }
        }
    }
}

@Composable
private fun SelectionText(text: String, color: Color, modifier: Modifier) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(text, color = color, style = MaterialTheme.typography.bodyMedium, modifier = modifier)
    }
}

@Composable
private fun AttachmentThumb(path: String) {
    Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.height(160.dp).fillMaxWidth()) {
        AsyncImage(model = File(path), contentDescription = "Attached image", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun ThinkingBubble() {
    val ext = VeloxTheme.extended
    Surface(
        shape = RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, ext.accent.copy(alpha = 0.25f)),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            ThinkingDots(color = ext.accent)
            Spacer(Modifier.width(10.dp))
            Text("Working…", style = MaterialTheme.typography.bodyMedium, color = ext.textSecondary)
        }
    }
}

@Composable
private fun EmptyState(onPick: (String) -> Unit) {
    val ext = VeloxTheme.extended
    Column(
        Modifier.fillMaxWidth().padding(top = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AudioReactiveOrb(amplitude = 0f, isActive = false, modifier = Modifier.size(96.dp))
        Spacer(Modifier.height(18.dp))
        Text("Ask Velox anything", style = MaterialTheme.typography.titleMedium)
        Text("Commands run as real tool calls on your device — every step is logged below the reply.", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp))
        Spacer(Modifier.height(14.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            EXAMPLES.forEach { GlassChip(it, onClick = { onPick(it) }) }
        }
    }
}

/* ───────────────────────── input ───────────────────────── */

@Composable
private fun AttachmentChip(path: String, onRemove: () -> Unit) {
    val ext = VeloxTheme.extended
    Surface(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = ext.accentAlt.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, ext.accentAlt.copy(alpha = 0.5f)),
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(model = File(path), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)))
            Spacer(Modifier.width(10.dp))
            Text(File(path).name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Rounded.Close, "Remove attachment", tint = ext.textSecondary, modifier = Modifier.clickable(onClick = onRemove).padding(4.dp))
        }
    }
}

@Composable
private fun InputBar(
    value: String,
    onValueChange: (String) -> Unit,
    assistantName: String,
    busy: Boolean,
    speaking: Boolean,
    level: Float,
    faceColor: Int,
    accentColor: Int,
    onSend: () -> Unit,
    onAttach: () -> Unit,
    onStop: () -> Unit,
    onStopSpeaking: () -> Unit,
) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        if (speaking && !busy) {
            // the assistant's face, talking – tap to stop the speech
            com.velox.ai.ui.components.InlineMascotFace(
                mood = com.velox.ai.service.Mood.TALK, level = level, faceColor = faceColor, accentColor = accentColor,
                size = 48.dp, onClick = onStopSpeaking,
            )
        } else if (busy) {
            GlassIconButton(Icons.Rounded.Cancel, onStop, size = 48.dp, activeTint = ext.rose, contentDescription = "Stop current task")
        } else {
            GlassIconButton(Icons.Rounded.AttachFile, onAttach, size = 48.dp, contentDescription = "Attach image")
        }
        Spacer(Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = scheme.surface.copy(alpha = 0.95f),
            border = BorderStroke(1.dp, ext.accent.copy(alpha = 0.25f)),
            modifier = Modifier.weight(1f),
        ) {
            TextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Message $assistantName…", color = ext.textSecondary, style = MaterialTheme.typography.bodyMedium) },
                maxLines = 5,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = ext.accent,
                    focusedTextColor = scheme.onSurface,
                    unfocusedTextColor = scheme.onSurface,
                ),
            )
        }
        Spacer(Modifier.width(8.dp))
        val canSend = value.isNotBlank() && !busy
        Box(
            Modifier
                .size(48.dp)
                .shadow(10.dp, CircleShape, spotColor = ext.accent.copy(alpha = 0.5f))
                .clip(CircleShape)
                .background(if (canSend) Brush.linearGradient(listOf(ext.gradientButtonStart, ext.gradientButtonEnd)) else Brush.linearGradient(listOf(scheme.outline, scheme.outline)))
                .clickable(enabled = canSend, onClick = onSend),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send", tint = if (canSend) Color.White else ext.textSecondary)
        }
    }
}
