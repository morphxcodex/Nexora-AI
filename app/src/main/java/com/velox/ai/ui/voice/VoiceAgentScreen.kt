package com.velox.ai.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.velox.ai.ui.components.AudioReactiveOrb
import com.velox.ai.ui.components.ExecutionLogCard
import com.velox.ai.ui.components.GlassCard
import com.velox.ai.ui.components.GlassChip
import com.velox.ai.ui.components.GlassIconButton
import com.velox.ai.ui.components.GradientButton
import com.velox.ai.ui.components.MarkdownText
import com.velox.ai.ui.components.PulsingDot
import com.velox.ai.ui.components.ThinkingDots
import com.velox.ai.ui.theme.VeloxTheme
import java.util.Calendar

/**
 * Live voice dashboard (opened from Home → “Open live dashboard”): particle orb, live
 * transcription, response bubble, execution log, quick actions and Start / Stop Agent.
 */
@Composable
fun VoiceAgentScreen(
    onOpenSettings: () -> Unit,
    onOpenChat: () -> Unit,
    onBack: (() -> Unit)? = null,
    vm: VoiceAgentViewModel = hiltViewModel(),
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val listening by vm.listening.collectAsStateWithLifecycle()
    val thinking by vm.thinking.collectAsStateWithLifecycle()
    val executing by vm.executing.collectAsStateWithLifecycle()
    val speaking by vm.speaking.collectAsStateWithLifecycle()
    val transcript by vm.transcript.collectAsStateWithLifecycle()
    val response by vm.response.collectAsStateWithLifecycle()
    val amplitude by vm.amplitude.collectAsStateWithLifecycle()
    val steps by vm.steps.collectAsStateWithLifecycle()
    val status by vm.statusText.collectAsStateWithLifecycle()

    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val busy = thinking || executing

    /* Microphone permission is requested right before it is needed – never on launch. */
    fun micGranted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    var startAgentAfterMic by remember { mutableStateOf(false) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when {
            startAgentAfterMic -> vm.startAgent()
            granted -> vm.setListening(true)
        }
        startAgentAfterMic = false
    }
    val onStartAgent = {
        if (settings.continuousListening && !micGranted()) {
            startAgentAfterMic = true
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else vm.startAgent()
    }
    val onMic = {
        if (running) vm.toggleListening()
        else if (!micGranted()) micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        else vm.setListening(true)
    }

    Box(Modifier.fillMaxSize()) {
        // Soft brand glow concentrated behind the orb (the scaffold paints the base background)
        Box(
            Modifier
                .fillMaxWidth()
                .height(520.dp)
                .background(Brush.radialGradient(listOf(ext.glowA.copy(alpha = if (ext.dark) 0.22f else 0.35f), Color.Transparent), radius = 950f))
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(10.dp))
            VoiceHeader(settings.userName, settings.assistantName, status, running, busy, onBack = onBack, onSettings = onOpenSettings)
            if (settings.apiKey.isBlank() && !settings.gatewayActive) {
                Spacer(Modifier.height(14.dp))
                ApiKeyBanner(onOpenSettings)
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    AudioReactiveOrb(
                        amplitude = amplitude,
                        isActive = listening || busy || speaking,
                        isThinking = thinking,
                        speaking = speaking,
                        modifier = Modifier.size(240.dp),
                    )
                    Spacer(Modifier.height(22.dp))
                    TranscriptCard(transcript, listening, settings.assistantName)
                }
            }
            AnimatedVisibility(visible = response.isNotBlank(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column {
                    Spacer(Modifier.height(16.dp))
                    val searchQuery by vm.lastSearch.collectAsStateWithLifecycle()
                    ResponseCard(response, speaking, busy, amplitude, settings.assistantName, settings.mascotFaceColor, settings.mascotAccentColor, onSpeak = vm::speakAgain, onDismiss = vm::dismissResponse, onStopSpeaking = vm::stopSpeaking, searchQuery = searchQuery)
                }
            }
            AnimatedVisibility(visible = steps.isNotEmpty(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column {
                    Spacer(Modifier.height(12.dp))
                    ExecutionLogCard(steps, compact = true)
                }
            }
            Spacer(Modifier.height(20.dp))
            QuickActions(enabled = !busy) { vm.runCommand(it.prompt) }
            Spacer(Modifier.height(22.dp))
            ControlsRow(
                running = running,
                listening = listening,
                busy = busy,
                onAgent = { if (running) vm.stopAgent() else onStartAgent() },
                onMic = onMic,
                onChat = onOpenChat,
                onCancel = vm::cancelCurrentTask,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                if (running) "Background mode active · Velox keeps listening with the screen off" else "Starting the agent keeps Velox alive in the background",
                style = MaterialTheme.typography.labelSmall,
                color = ext.textSecondary,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun VoiceHeader(
    userName: String,
    assistantName: String,
    status: String,
    running: Boolean,
    busy: Boolean,
    onBack: (() -> Unit)?,
    onSettings: () -> Unit,
) {
    val ext = VeloxTheme.extended
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        onBack?.let {
            GlassIconButton(Icons.Rounded.ArrowBack, it, size = 44.dp, shape = CircleShape, contentDescription = "Back to home")
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(greeting(userName), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(
                if (running) "$assistantName · $status" else "$assistantName · Agent is off",
                style = MaterialTheme.typography.bodyMedium,
                color = ext.textSecondary,
            )
        }
        Spacer(Modifier.width(12.dp))
        val dot = if (busy) ext.accent else if (running) ext.emerald else ext.textSecondary
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(dot.copy(alpha = 0.14f))
                .drawBehind { drawRoundRect(color = dot.copy(alpha = 0.5f), cornerRadius = CornerRadius(size.minDimension / 2f), style = Stroke(width = 1.dp.toPx())) }
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PulsingDot(dot)
            Spacer(Modifier.width(7.dp))
            Text(
                when { busy -> "Working"; running -> "Live"; else -> "Idle" },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = dot,
            )
        }
        Spacer(Modifier.width(10.dp))
        GlassIconButton(Icons.Rounded.Settings, onSettings, size = 44.dp, shape = CircleShape, contentDescription = "Open settings")
    }
}

@Composable
private fun ApiKeyBanner(onOpenSettings: () -> Unit) {
    val ext = VeloxTheme.extended
    GlassCard(Modifier.fillMaxWidth(), cornerRadius = 18.dp, glow = false, contentPadding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Key, null, tint = ext.amber)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Activate your agent", style = MaterialTheme.typography.titleSmall)
                Text("Add your Gemini API key to enable voice & chat commands.", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
            }
        }
        Spacer(Modifier.height(10.dp))
        GradientButton("Open Settings", onOpenSettings, modifier = Modifier.fillMaxWidth(), height = 44.dp, icon = Icons.Rounded.Bolt)
    }
}

@Composable
private fun TranscriptCard(transcript: String, listening: Boolean, assistantName: String) {
    val ext = VeloxTheme.extended
    AnimatedVisibility(visible = transcript.isNotBlank() || listening, enter = fadeIn(), exit = fadeOut()) {
        GlassCard(
            Modifier.fillMaxWidth().heightIn(min = 56.dp),
            cornerRadius = 18.dp, glow = false,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (transcript.isNotBlank()) {
                Text(transcript, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ThinkingDots(color = ext.accent)
                    Spacer(Modifier.width(10.dp))
                    Text("Listening… speak naturally or start with \"$assistantName\"", style = MaterialTheme.typography.bodyMedium, color = ext.textSecondary)
                }
            }
        }
    }
}

@Composable
private fun ResponseCard(
    response: String, speaking: Boolean, busy: Boolean, level: Float, assistantName: String, faceColor: Int, accentColor: Int,
    onSpeak: () -> Unit, onDismiss: () -> Unit, onStopSpeaking: () -> Unit, searchQuery: String? = null,
) {
    val ext = VeloxTheme.extended
    val context = LocalContext.current
    GlassCard(Modifier.fillMaxWidth(), cornerRadius = 20.dp, glow = false) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // the assistant's animated face: it talks while the reply is read aloud (tap = stop talking)
            com.velox.ai.ui.components.InlineMascotFace(
                mood = if (speaking) com.velox.ai.service.Mood.TALK else if (busy) com.velox.ai.service.Mood.THINK else com.velox.ai.service.Mood.IDLE,
                level = level, faceColor = faceColor, accentColor = accentColor, size = 34.dp, onClick = if (speaking) onStopSpeaking else null,
            )
            Spacer(Modifier.width(8.dp))
            Text(assistantName, style = MaterialTheme.typography.labelLarge)
            if (speaking) {
                Spacer(Modifier.width(10.dp))
                Text("speaking", style = MaterialTheme.typography.labelSmall, color = ext.accentAlt)
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onSpeak) { Icon(Icons.Rounded.VolumeUp, "Speak again", tint = ext.accent) }
            IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Dismiss", tint = ext.textSecondary) }
        }
        Spacer(Modifier.height(6.dp))
        MarkdownText(response)
        if (!searchQuery.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassChip("Google-এ ফলাফল দেখুন", icon = Icons.Rounded.Search, onClick = {
                    runCatching {
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.google.com/search?q=" + java.net.URLEncoder.encode(searchQuery, "UTF-8"))))
                    }
                })
            }
        }
    }
}

@Composable
private fun QuickActions(enabled: Boolean, onAction: (QuickAction) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(QUICK_ACTIONS, key = { it.label }) { action ->
            GlassChip(action.label, onClick = { onAction(action) }, icon = Icons.Rounded.Bolt)
        }
    }
}

@Composable
private fun ControlsRow(
    running: Boolean,
    listening: Boolean,
    busy: Boolean,
    onAgent: () -> Unit,
    onMic: () -> Unit,
    onChat: () -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        GlassIconButton(
            icon = if (listening) Icons.Rounded.Mic else Icons.Rounded.MicOff,
            onClick = onMic,
            active = listening,
            size = 62.dp,
            contentDescription = if (listening) "Stop listening" else "Start listening",
        )
        Box(Modifier.width(196.dp)) {
            if (running) {
                GradientButton("Stop Agent", onAgent, icon = Icons.Rounded.Stop, destructive = true, modifier = Modifier.fillMaxWidth(), height = 60.dp)
            } else {
                GradientButton("Start Agent", onAgent, icon = Icons.Rounded.Bolt, modifier = Modifier.fillMaxWidth(), height = 60.dp)
            }
        }
        if (busy) {
            GlassIconButton(Icons.Rounded.Cancel, onCancel, size = 62.dp, contentDescription = "Cancel current task", activeTint = VeloxTheme.extended.rose)
        } else {
            GlassIconButton(Icons.Rounded.ChatBubble, onChat, size = 62.dp, contentDescription = "Open chat")
        }
    }
}

private fun greeting(name: String): String {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val part = when {
        hour < 5 -> "Good night"
        hour < 12 -> "Good morning"
        hour < 17 -> "Good afternoon"
        else -> "Good evening"
    }
    return if (name.isBlank()) part else "$part, $name"
}
