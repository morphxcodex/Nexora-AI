package com.velox.ai.ui.settings

import com.velox.ai.ui.components.GlassIconButton
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import com.velox.ai.ui.components.PulsingDot
import androidx.compose.foundation.lazy.items
import com.velox.ai.service.MascotButton
import com.velox.ai.service.MascotFaceView
import com.velox.ai.service.MascotStyle
import com.velox.ai.service.Mood
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.AutoAwesome
import com.velox.ai.data.memory.MemoryFact
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.ui.platform.LocalContext
import com.velox.ai.data.prefs.PremiumVoices
import com.velox.ai.voice.PitchDetector
import com.velox.ai.voice.EdgeVoices
import com.velox.ai.voice.SarvamVoices
import com.velox.ai.voice.TextToSpeechManager
import androidx.compose.animation.shrinkVertically
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.velox.ai.data.prefs.GeminiModels
import com.velox.ai.data.prefs.HomeCard
import com.velox.ai.data.prefs.LanguagePref
import com.velox.ai.data.prefs.ThemeMode
import com.velox.ai.data.prefs.UserSettings
import com.velox.ai.permissions.PermissionCatalog
import com.velox.ai.permissions.PermissionStatus
import com.velox.ai.ui.components.GlassCard
import com.velox.ai.ui.components.GlassChip
import com.velox.ai.ui.components.GradientButton
import com.velox.ai.ui.components.LabeledSlider
import com.velox.ai.ui.components.SectionLabel
import com.velox.ai.data.prefs.SpeechVerbosity
import com.velox.ai.ui.components.SettingRow
import com.velox.ai.ui.components.StatusBadge
import com.velox.ai.ui.components.VeloxDropdown
import com.velox.ai.ui.components.VeloxSegmented
import com.velox.ai.ui.components.VeloxSwitch
import com.velox.ai.ui.components.VeloxTextField
import com.velox.ai.ui.theme.VeloxTheme
import java.util.Locale

/**
 * Tab 3 – Settings & Control Center: expandable glass cards for
 * A) Gemini API, B) Persona, C) Voice, D) Permissions, E) Appearance, F) Data, G) About.
 */
/** Destinations of the settings sub-pages – every area is its own page (hub → page). */
object SettingsRoutes {
    const val API = "settings/api"
    const val VOICE = "settings/voice"
    const val MASCOT = "settings/mascot"
    const val PERSONA = "settings/persona"
    const val PERSONALISATION = "settings/personalisation"
    const val INSTRUCTIONS = "settings/instructions"
    const val GATEWAY = "settings/gateway"
    const val PERMISSIONS = "settings/permissions"
    const val APPEARANCE = "settings/appearance"
    const val DASHBOARD = "settings/dashboard"
    const val DATA = "settings/data"
    const val MEMORY = "settings/memory"
    const val SESSIONS = "settings/sessions"
    const val ABOUT = "settings/about"
}

private class HubItem(val route: String, val icon: ImageVector, val title: String, val subtitle: String)

private val HUB = listOf(
    HubItem(SettingsRoutes.API, Icons.Rounded.Key, "Gemini API", "Your API key · model · connection test"),
    HubItem(SettingsRoutes.GATEWAY, Icons.Rounded.Hub, "Custom gateway", "Your own AI endpoint · bearer token · custom headers · ?text= URL"),
    HubItem(SettingsRoutes.VOICE, Icons.Rounded.RecordVoiceOver, "Voice & talking", "Speaking engines · voice lock · listening · wake word"),
    HubItem(SettingsRoutes.MASCOT, Icons.Rounded.Face, "Speaking mascot", "Animated face · custom image / GIF / video · buttons · edge peek"),
    HubItem(SettingsRoutes.PERSONA, Icons.Rounded.Person, "Assistant persona", "Assistant name · reply language · web search"),
    HubItem(SettingsRoutes.PERSONALISATION, Icons.Rounded.AccountCircle, "Personalisation", "Your name · about you · preferences · custom skills & rules"),
    HubItem(SettingsRoutes.INSTRUCTIONS, Icons.Rounded.AutoAwesome, "Skills & instructions", "Every skill is a .md file in the skills folder · switch or edit"),
    HubItem(SettingsRoutes.PERMISSIONS, Icons.Rounded.Shield, "Permissions", "Everything the agent may use on this phone"),
    HubItem(SettingsRoutes.APPEARANCE, Icons.Rounded.Palette, "Appearance", "Theme · overlay fallback"),
    HubItem(SettingsRoutes.DASHBOARD, Icons.Rounded.Home, "Home dashboard", "Feature cards · live weather"),
    HubItem(SettingsRoutes.DATA, Icons.Rounded.Storage, "Routines & data", "Saved routines · chat history · emergency stop"),
    HubItem(SettingsRoutes.MEMORY, Icons.Rounded.Psychology, "Memory", "Facts the assistant remembers"),
    HubItem(SettingsRoutes.SESSIONS, Icons.Rounded.History, "Live sessions", "Realtime-saved voice conversations"),
    HubItem(SettingsRoutes.ABOUT, Icons.Rounded.Info, "About & developer", "NEXORA AI · Made by Its Morphx · @ItsMorphx · user guide · privacy · help"),
)

private fun hubItem(route: String): HubItem = HUB.first { it.route == route }

/** Settings hub: one card per area, each opens its own page. */
@Composable
fun SettingsScreen(onOpen: (String) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val routines by vm.routines.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val permissionStates by vm.permissionStates.collectAsStateWithLifecycle()
    val memories by vm.memories.collectAsStateWithLifecycle()
    val lastEngine by vm.lastEngine.collectAsStateWithLifecycle()
    val liveSessions by vm.liveSessions.collectAsStateWithLifecycle()

    val ext = VeloxTheme.extended
    val grantedCount = PermissionCatalog.all.count { permissionStates[it.id] == PermissionStatus.GRANTED }
    val totalPerms = PermissionCatalog.all.size

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Column(Modifier.padding(bottom = 4.dp)) {
                Text("Control Center", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
                Text("Everything Velox can do — tap an area to open its page.", style = MaterialTheme.typography.bodyMedium, color = ext.textSecondary)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PulsingDot(color = if (running) ext.emerald else ext.textSecondary)
                    Text(if (running) "Agent running" else "Agent stopped", style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Rounded.VolumeUp, null, tint = ext.accent, modifier = Modifier.size(16.dp))
                    Text("Voice: $lastEngine", style = MaterialTheme.typography.labelMedium, color = ext.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        items(HUB, key = { it.route }) { item ->
            val badge: (@Composable () -> Unit)? = when (item.route) {
                SettingsRoutes.API -> { { StatusBadge(settings.apiKey.isNotBlank(), "Key set", "Setup needed") } }
                SettingsRoutes.GATEWAY -> { { StatusBadge(settings.gatewayActive, "On", "Off") } }
                SettingsRoutes.PERSONALISATION -> if (settings.personalised) { { StatusBadge(true, "Set") } } else null
                SettingsRoutes.INSTRUCTIONS -> { { StatusBadge(!settings.activeInstruction.builtin, settings.activeInstruction.name.take(16), "Default") } }
                SettingsRoutes.MASCOT -> { { StatusBadge(settings.mascotEnabled, "On", "Off") } }
                SettingsRoutes.PERMISSIONS -> { { StatusBadge(grantedCount == totalPerms, "$grantedCount/$totalPerms", "$grantedCount/$totalPerms") } }
                SettingsRoutes.DATA -> if (routines.isNotEmpty()) { { StatusBadge(true, "${routines.size} routine${if (routines.size == 1) "" else "s"}") } } else null
                SettingsRoutes.MEMORY -> if (memories.isNotEmpty()) { { StatusBadge(true, "${memories.size} remembered") } } else null
                SettingsRoutes.SESSIONS -> if (liveSessions.isNotEmpty()) { { StatusBadge(liveSessions.none { it.endedAt == null }, "${liveSessions.size} saved", "${liveSessions.count { it.endedAt == null }} live") } } else null
                else -> null
            }
            HubCard(item, badge) { onOpen(item.route) }
        }
    }
}

/** One tappable area card of the hub. */
@Composable
private fun HubCard(item: HubItem, badge: (@Composable () -> Unit)?, onClick: () -> Unit) {
    val ext = VeloxTheme.extended
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.98f else 1f, spring(dampingRatio = 0.7f), label = "hubPress")
    GlassCard(
        Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale },
        cornerRadius = 20.dp,
        glow = false,
        contentPadding = PaddingValues(0.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(interactionSource = interaction, indication = null, onClick = onClick).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(listOf(ext.accent.copy(alpha = 0.18f), ext.accentAlt.copy(alpha = 0.14f)))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(item.icon, null, tint = ext.accent, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            badge?.invoke()
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Rounded.ChevronRight, contentDescription = "Open", tint = ext.textSecondary, modifier = Modifier.size(22.dp))
        }
    }
}

/** Scaffold of a settings page: back button + title, scrollable content. */
@Composable
fun SettingsPage(route: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val item = hubItem(route)
    val ext = VeloxTheme.extended
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 20.dp, top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(Icons.Rounded.ArrowBack, onBack, size = 44.dp, shape = CircleShape, contentDescription = "Back")
            Spacer(Modifier.width(12.dp))
            Icon(item.icon, null, tint = ext.accent, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(item.title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/* ── the pages (each has its own ViewModel instance; everything below is shared singletons) ── */

@Composable
fun SettingsApiPage(onBack: () -> Unit, onOpenGateway: () -> Unit = {}) {
    val vm: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.API, onBack) { GeminiApiSection(settings, connection, vm, onOpenGateway) }
}

@Composable
fun SettingsPersonaPage(onBack: () -> Unit, onOpenInstructions: () -> Unit = {}, onOpenPersonalisation: () -> Unit = {}) {
    val vm: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.PERSONA, onBack) { PersonaSection(settings, vm, onOpenInstructions, onOpenPersonalisation) }
}

@Composable
fun SettingsVoicePage(onBack: () -> Unit, onOpenSessions: () -> Unit = {}) {
    val vm: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val voices by vm.voices.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.VOICE, onBack) { VoiceSection(settings, voices, vm, onOpenSessions) }
}

@Composable
fun SettingsMascotPage(onBack: () -> Unit) {
    val vm: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.MASCOT, onBack) { MascotSection(settings, vm) }
}

@Composable
fun SettingsAppearancePage(onBack: () -> Unit) {
    val vm: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.APPEARANCE, onBack) { AppearanceSection(settings, vm) }
}

@Composable
fun SettingsPermissionsPage(onBack: () -> Unit) {
    val vm: SettingsViewModel = hiltViewModel()
    SettingsPage(SettingsRoutes.PERMISSIONS, onBack) {
        SettingsSection(icon = Icons.Rounded.Shield, title = "Permissions", subtitle = "Grant or revoke anything the agent may use") { PermissionsSection(vm) }
    }
}

@Composable
fun SettingsDashboardPage(onBack: () -> Unit) {
    val vm: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.DASHBOARD, onBack) { HomeDashboardSection(settings, vm) }
}

@Composable
fun SettingsDataPage(onBack: () -> Unit) {
    val vm: SettingsViewModel = hiltViewModel()
    val routines by vm.routines.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.DATA, onBack) { DataSection(routines, running, vm) }
}

@Composable
fun SettingsMemoryPage(onBack: () -> Unit) {
    val vm: SettingsViewModel = hiltViewModel()
    val memories by vm.memories.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.MEMORY, onBack) { MemorySection(memories, vm) }
}

@Composable
fun SettingsAboutPage(onBack: () -> Unit) = AboutProfileScreen(onBack)

/**
 * Section container. In a page (no [onOpen]) it is simply a glass card with a header and the
 * content; the hub uses [HubCard] instead.
 */
@Composable
fun SettingsSection(
    icon: ImageVector,
    title: String,
    subtitle: String,
    initiallyExpanded: Boolean = false,
    badge: (@Composable () -> Unit)? = null,
    onOpen: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (onOpen != null) { HubCard(HubItem("", icon, title, subtitle), badge, onOpen); return }
    val ext = VeloxTheme.extended
    GlassCard(
        Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        glow = false,
        contentPadding = PaddingValues(0.dp),
    ) {
        Column {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape).background(ext.accent.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, tint = ext.accent, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
                }
                badge?.invoke()
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
        }
    }
}

/* ───────────────────────── A. Gemini API ───────────────────────── */

@Composable
private fun GeminiApiSection(settings: UserSettings, connection: ConnectionState, vm: SettingsViewModel, onOpenGateway: () -> Unit = {}) {
    val ext = VeloxTheme.extended
    SettingsSection(
        icon = Icons.Rounded.Key,
        title = "Gemini API configuration",
        subtitle = "API key · model · connection test",
        initiallyExpanded = settings.apiKey.isBlank(),
        badge = { StatusBadge(settings.apiKey.isNotBlank(), "Key set", "Setup needed") },
    ) {
        VeloxTextField(
            value = settings.apiKey,
            onValueChange = { v -> vm.update { it.copy(apiKey = v) } },
            label = "Gemini API key",
            placeholder = "AIza…",
            isSecret = true,
            keyboardType = KeyboardType.Password,
            supportingText = "Stored encrypted on this device (EncryptedSharedPreferences). It is only ever sent to Google's Gemini endpoint.",
        )
        val options = (GeminiModels.presets.map { it.first } + settings.model).distinct()
        VeloxDropdown(
            label = "Model",
            value = settings.model,
            options = options,
            optionLabel = { m -> GeminiModels.presets.firstOrNull { it.first == m }?.second ?: m },
            isSelected = { it == settings.model },
            onSelect = { m -> vm.update { it.copy(model = m) } },
            supportingText = "Chat & standard voice use this model. Realtime voice always runs on gemini-3.8-live (Live API) – see Voice section.",
        )
        VeloxTextField(
            value = settings.model,
            onValueChange = { v -> vm.update { it.copy(model = v.trim()) } },
            label = "Model id (editable)",
            supportingText = "Any model your key can access, e.g. ${GeminiModels.presets.last().first}",
        )
        SettingRow("Fast replies (less thinking)", "Off = the model thinks before acting (more accurate, a few seconds slower). On = lowest latency for voice.") {
            VeloxSwitch(settings.fastMode) { v -> vm.update { it.copy(fastMode = v) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GradientButton(
                "Test connection", vm::testConnection,
                loading = connection is ConnectionState.Running, height = 46.dp, icon = Icons.Rounded.Bolt,
            )
            when (val c = connection) {
                is ConnectionState.Success -> StatusBadge(true, "Connected")
                is ConnectionState.Failed -> StatusBadge(false, requiredText = "Failed")
                is ConnectionState.Running -> Text(
                    "Testing ${c.model}… ${String.format(java.util.Locale.US, "%.1f", c.elapsedMs / 1000f)} s",
                    style = MaterialTheme.typography.bodySmall, color = ext.accent,
                )
                else -> Unit
            }
        }
        AnimatedVisibility(visible = connection is ConnectionState.Success || connection is ConnectionState.Failed) {
            val text = when (val c = connection) {
                is ConnectionState.Success -> c.detail
                is ConnectionState.Failed -> c.message
                else -> ""
            }
            val color = if (connection is ConnectionState.Success) ext.emerald else ext.rose
            Text(text, style = MaterialTheme.typography.bodySmall, color = color)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
        SettingRow(
            title = "Custom gateway",
            subtitle = if (settings.gatewayActive) "On – the agent talks to your own endpoint" else "Use your own AI endpoint instead of a Gemini key (OpenAI, Gemini, ?text= URL, JSON)",
            modifier = Modifier.clickable(onClick = onOpenGateway),
        ) {
            Icon(Icons.Rounded.ChevronRight, "Open", tint = ext.textSecondary, modifier = Modifier.size(22.dp))
        }
        if (settings.gatewayActive) {
            Text(
                "Custom gateway is on – chat and commands go there. The Gemini key is still used for the voices.",
                style = MaterialTheme.typography.bodySmall, color = ext.amber,
            )
        }
    }
}

/* ───────────────────────── B. Persona ───────────────────────── */

@Composable
private fun PersonaSection(settings: UserSettings, vm: SettingsViewModel, onOpenInstructions: () -> Unit = {}, onOpenPersonalisation: () -> Unit = {}) {
    val ext = VeloxTheme.extended
    SettingsSection(
        icon = Icons.Rounded.Person,
        title = "Assistant persona",
        subtitle = "Name · reply language · web search",
    ) {
        VeloxTextField(settings.assistantName, { v -> vm.update { it.copy(assistantName = v) } }, label = "Assistant name", supportingText = "Also used as the wake word.")
        SectionLabel("Reply language · locked")
        VeloxSegmented(LanguagePref.entries.map { it to it.label }, settings.language) { lang -> vm.update { it.copy(language = lang) } }
        Text(
            when (settings.language) {
                LanguagePref.BANGLA -> "Always answers in Bangla, whatever you write."
                LanguagePref.ENGLISH -> "Always answers in English, whatever you write."
                LanguagePref.BILINGUAL -> "Bangla message → Bangla answer, English message → English answer. Never drifts."
            },
            style = MaterialTheme.typography.bodySmall,
            color = ext.textSecondary,
            modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(10.dp))
        SectionLabel("Web search · Google")
        Text(
            "Prices, news and “best …” questions are answered from a live Google search.",
            style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
        )
        SettingRow("Open Google in the browser too", "Also opens the Google results page after a search") {
            VeloxSwitch(settings.openSearchInBrowser) { v -> vm.update { it.copy(openSearchInBrowser = v) } }
        }
        Spacer(Modifier.height(10.dp))
        SectionLabel("Make it yours")
        SettingRow(
            title = "Personalisation",
            subtitle = "Your name, about you, preferences and custom rules – always known to the assistant.",
            modifier = Modifier.clickable(onClick = onOpenPersonalisation),
        ) {
            Icon(Icons.Rounded.ChevronRight, "Open", tint = ext.textSecondary, modifier = Modifier.size(22.dp))
        }
        val active = settings.activeInstruction
        SettingRow(
            title = "Instructions",
            subtitle = if (active.builtin) "Built-in instructions (locked) · add and switch your own skills (.md files in the skills folder)"
            else "Active skill: ${active.name} · switch or edit skills",
            modifier = Modifier.clickable(onClick = onOpenInstructions),
        ) {
            Icon(Icons.Rounded.ChevronRight, "Open", tint = ext.textSecondary, modifier = Modifier.size(22.dp))
        }
        Text(
            "Built-in instructions stay locked. Your own sets are added on top.",
            style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
        )
    }
}

/* ───────────────────────── C. Voice ───────────────────────── */

@Composable
private fun VoiceSection(settings: UserSettings, voices: List<android.speech.tts.Voice>, vm: SettingsViewModel, onOpenSessions: () -> Unit) {
    val ext = VeloxTheme.extended
    val context = LocalContext.current
    val lastEngine by vm.lastEngine.collectAsStateWithLifecycle()
    val missingLanguage by vm.missingLanguage.collectAsStateWithLifecycle()
    SettingsSection(
        icon = Icons.Rounded.RecordVoiceOver,
        title = "Voice & talking management",
        subtitle = "Realtime voice · text-to-speech · speech-to-text · wake word",
    ) {
        SectionLabel("Voice test")
        var sample by rememberSaveable { mutableStateOf("নমস্কার, আমি ভেলক্স। আজ আপনার কী সাহায্য করতে পারি?") }
        VeloxTextField(value = sample, onValueChange = { sample = it.take(200) }, label = "Sample text", supportingText = "Hear the voice: studio voice (Gemini TTS, your key) → fixed male phone voice (offline). Always male, always the same.")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GradientButton("Speak sample", { vm.testVoice(sample) }, height = 44.dp, icon = Icons.Rounded.VolumeUp)
            Text("Last used: $lastEngine", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, maxLines = 2)
        }
        missingLanguage?.let { tag ->
            SettingRow("Bangla voice missing", "No Bangla voice on this phone's engine – the built-in voice still speaks Bangla online.") {
                GlassChip("Install", onClick = { openTtsSettings(context) })
            }
        }
        SectionLabel("Voice print · one fixed voice")
        val printEngine = settings.voicePrintEngine
        SettingRow(
            title = if (printEngine.isBlank()) "Not pinned yet" else "Pinned voice",
            subtitle = when (printEngine) {
                "gemini" -> "${settings.voicePrintVoice.ifBlank { settings.lockedVoice }} · Gemini TTS – one studio voice for Bangla and English"
                "sarvam" -> "Sarvam studio (${SarvamVoices.label(settings.voicePrintVoice).substringBefore(" ·")}) · human-like Bangla"
                "edge" -> "Velox voice (${settings.voicePrintVoice}) · built-in neural"
                "cloud" -> "Google voice (${settings.voicePrintLang}) · no key needed"
                "device" -> "Phone voice (${settings.voicePrintLang.ifBlank { "auto" }}) · offline"
                else -> "The first reply you hear is detected and kept for good – later replies never switch to another voice."
            },
        ) {
            if (printEngine.isNotBlank()) {
                GlassChip("Re-detect", onClick = { vm.update { it.copy(voicePrintEngine = "", voicePrintVoice = "", voicePrintLang = "") } })
            }
        }
        if (printEngine.isNotBlank() && printEngine != "gemini" && printEngine != "edge" && printEngine != "sarvam") {
            Text(
                "A better voice is available: tap Re-detect, then Speak sample – the built-in voice gets pinned and stays.",
                style = MaterialTheme.typography.bodySmall, color = ext.accentAlt,
            )
        }
        SectionLabel("Live session · realtime save")
        SettingRow(
            title = "Saved per sentence",
            subtitle = "Every sentence and reply is saved to its session immediately.",
        ) {
            GlassChip("Open", icon = Icons.Rounded.History, onClick = onOpenSessions)
        }

        SectionLabel("Speaking voice · ${settings.assistantName}'s own voice, never changes")
        val deviceSummary = remember(settings.maleVoiceOnly, settings.ttsVoice, lastEngine) { vm.deviceVoiceSummary() }
        val edgeOk by vm.edgeTest.collectAsStateWithLifecycle()
        GlassCard(Modifier.fillMaxWidth(), cornerRadius = 22.dp, glow = false) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clip(CircleShape).background(ext.accent.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.RecordVoiceOver, null, tint = ext.accent, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Velox voice · built-in neural · male", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        (if (settings.sarvamApiKey.isNotBlank()) "Bangla: ${SarvamVoices.label(settings.sarvamVoice).substringBefore(" ·")} (Sarvam studio · human-like) → fallback Velox voice ${EdgeVoices.label(settings.edgeBnVoice).substringBefore(" ·")} · " else "Bangla: ${EdgeVoices.label(settings.edgeBnVoice).substringBefore(" ·")} · ") +
                            "English: ${EdgeVoices.label(settings.edgeEnVoice).substringBefore(" ·")}  →  fallback: " +
                            (if (settings.premiumVoice) "Gemini ${PremiumVoices.label(settings.premiumVoiceName).substringBefore(" ·")}" else "") + " → phone $deviceSummary",
                        style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassChip("Test built-in voice", icon = Icons.Rounded.VolumeUp, onClick = { vm.testEdgeVoice() })
                when (edgeOk) {
                    null -> Text("Not tested yet", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
                    true -> Text("● Reachable – this voice speaks", style = MaterialTheme.typography.bodySmall, color = ext.emerald)
                    false -> Text("● Unreachable on this network – fallback voice is used", style = MaterialTheme.typography.bodySmall, color = ext.rose)
                }
            }
        }
        SettingRow("0 · Sarvam studio voice for Bangla (most human-like)", "Optional studio voice for Bangla · free key from dashboard.sarvam.ai · Bangla sentences only.") {}
        VeloxTextField(
            value = settings.sarvamApiKey,
            onValueChange = { v -> vm.changeVoice { it.copy(sarvamApiKey = v) } },
            label = "Sarvam API key (blank = off)",
            placeholder = "paste your api-subscription-key",
            isSecret = true,
            keyboardType = KeyboardType.Password,
            supportingText = "Stored encrypted on this device. Sent only to api.sarvam.ai.",
        )
        AnimatedVisibility(visible = settings.sarvamApiKey.isNotBlank(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                VeloxDropdown(
                    label = "Bangla studio voice",
                    value = SarvamVoices.label(settings.sarvamVoice),
                    options = SarvamVoices.bangla.filter { !settings.maleVoiceOnly || it.male }.map { it.id },
                    optionLabel = { SarvamVoices.label(it) },
                    isSelected = { it == settings.sarvamVoice },
                    onSelect = { id -> vm.changeVoice { it.copy(sarvamVoice = id) } },
                    supportingText = "Arnab = warm conversational (recommended) · Bimal = deep · v3 voices = classic",
                )
                val sarvamOk by vm.sarvamTest.collectAsStateWithLifecycle()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassChip("Test Sarvam voice", icon = Icons.Rounded.VolumeUp, onClick = { vm.testSarvamVoice() })
                    GlassChip("Get free key", icon = Icons.Rounded.OpenInNew, onClick = { openUrl(context, "https://dashboard.sarvam.ai") })
                    when (sarvamOk) {
                        null -> Text("Not tested yet", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
                        true -> Text("● Working – this is the most human-like Bangla voice", style = MaterialTheme.typography.bodySmall, color = ext.emerald)
                        false -> Text("● Failed – check the key / internet (built-in voice is used)", style = MaterialTheme.typography.bodySmall, color = ext.rose)
                    }
                }
            }
        }
        SettingRow("1 · Velox voice (built-in)", "${settings.assistantName}'s own neural voice · Bangla + English · no key needed.") {
            VeloxSwitch(settings.edgeVoice) { v -> vm.changeVoice { it.copy(edgeVoice = v) } }
        }
        AnimatedVisibility(visible = settings.edgeVoice, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                VeloxDropdown(
                    label = "Bangla voice",
                    value = EdgeVoices.label(settings.edgeBnVoice),
                    options = EdgeVoices.bangla.filter { !settings.maleVoiceOnly || it.male }.map { it.id },
                    optionLabel = { EdgeVoices.label(it) },
                    isSelected = { it == settings.edgeBnVoice },
                    onSelect = { id -> vm.changeVoice { it.copy(edgeBnVoice = id) } },
                    supportingText = "Speaks every Bangla sentence (and Bangla sentences with English words).",
                )
                VeloxDropdown(
                    label = "English voice",
                    value = EdgeVoices.label(settings.edgeEnVoice),
                    options = EdgeVoices.english.filter { !settings.maleVoiceOnly || it.male }.map { it.id },
                    optionLabel = { EdgeVoices.label(it) },
                    isSelected = { it == settings.edgeEnVoice },
                    onSelect = { id -> vm.changeVoice { it.copy(edgeEnVoice = id) } },
                    supportingText = "Speaks English-only sentences.",
                )
            }
        }
        SettingRow("2 · Gemini studio voice (fallback)", "Used only while the built-in voice is unreachable · needs your API key") {
            VeloxSwitch(settings.premiumVoice) { v -> vm.changeVoice { it.copy(premiumVoice = v) } }
        }
        AnimatedVisibility(visible = settings.premiumVoice, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            VeloxDropdown(
                label = "Gemini fallback voice",
                value = PremiumVoices.label(settings.premiumVoiceName),
                options = PremiumVoices.all.filter { !settings.maleVoiceOnly || it.male }.map { it.id },
                optionLabel = { PremiumVoices.label(it) },
                isSelected = { it == settings.premiumVoiceName },
                onSelect = { id -> vm.changeVoice { it.copy(premiumVoiceName = id, lockedVoice = id) } },
                supportingText = "Male voices only – the assistant never speaks as a woman.",
            )
        }
        SettingRow("3 · Google voice (female · optional)", "Free public Google voice – a woman's voice. Off by default.") {
            VeloxSwitch(settings.cloudVoice) { v -> vm.changeVoice { it.copy(cloudVoice = v) } }
        }
        SettingRow("4 · Phone voice (offline)", "Only when nothing online works: one fixed MALE voice per language, fixed tone") {
            Text("Male only", style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
            Spacer(Modifier.width(8.dp))
            VeloxSwitch(settings.maleVoiceOnly) { v -> vm.changeVoice { it.copy(maleVoiceOnly = v, ttsVoice = "") } }
        }
        SettingRow("Voice lock", "One voice for every reply – never switches to another engine. If it is unreachable: a tone, text only.") {
            VeloxSwitch(settings.voiceLock) { v -> vm.changeVoice { it.copy(voiceLock = v) } }
        }
        SettingRow("Instant speech", "The reply is spoken sentence by sentence WHILE it is being written – no waiting for the full text") {
            VeloxSwitch(settings.instantSpeech) { v -> vm.update { it.copy(instantSpeech = v) } }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

        SectionLabel("Listening · noise & other voices (Live voice)")
        SettingRow("Noise cancellation", "Suppresses fans, traffic and chatter before they reach the model.") {
            VeloxSwitch(settings.noiseGate) { v -> vm.update { it.copy(noiseGate = v) } }
        }
        SettingRow(
            title = "Only my voice",
            subtitle = if (settings.voicePrintHz > 0f)
                "My voice ≈ ${settings.voicePrintHz.toInt()} Hz (${PitchDetector.genderLabel(settings.voicePrintHz)}) · speech with another pitch is ignored – even while ${settings.assistantName} is talking"
            else "Learn your voice once (3.5 s): anything that does not sound like you is then ignored",
        ) {
            VeloxSwitch(settings.voiceGate && settings.voicePrintHz > 0f, enabled = settings.voicePrintHz > 0f) { v -> vm.update { it.copy(voiceGate = v) } }
        }
        val enroll by vm.enroll.collectAsStateWithLifecycle()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when (val st = enroll) {
                is SettingsViewModel.EnrollState.Running -> GlassChip("Listening… ${"%.1f".format(st.progress * 3.5f)} s – speak now", icon = Icons.Rounded.RecordVoiceOver, onClick = {})
                else -> GradientButton(if (settings.voicePrintHz > 0f) "Learn my voice again" else "Teach my voice · 3.5 s", { vm.enrollVoice() }, height = 44.dp, icon = Icons.Rounded.RecordVoiceOver)
            }
            if (settings.voicePrintHz > 0f) GlassChip("Forget", onClick = { vm.clearVoicePrint() })
        }
        when (val st = enroll) {
            is SettingsViewModel.EnrollState.Done -> Text("Saved · ≈ ${st.hz.toInt()} Hz (${PitchDetector.genderLabel(st.hz)}) – Live voice now ignores other people.", style = MaterialTheme.typography.bodySmall, color = ext.emerald)
            is SettingsViewModel.EnrollState.Failed -> Text(st.message, style = MaterialTheme.typography.bodySmall, color = ext.rose)
            else -> Unit
        }
        Text(
            "Standard mode uses the phone's own speech recognition; the voice gate works in Live voice.",
            style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

        SectionLabel("Experimental · Live voice (gemini-3.8-live)")
        SettingRow(
            "Live voice (experimental · off by default)",
            "Direct two-way audio with Gemini Live. Needs a key with Live access.",
        ) {
            VeloxSwitch(settings.liveVoice) { v -> vm.update { it.copy(liveVoice = v) } }
        }
        SettingRow(
            "Reconnect silently when Live drops",
            "Dropped? A tone, then silent reconnect (up to 2½ min). No other voice meanwhile.",
        ) {
            VeloxSwitch(settings.liveReconnect) { v -> vm.update { it.copy(liveReconnect = v) } }
        }
        SettingRow("Connection sounds", "Rising tone on connect, falling tone on disconnect.") {
            VeloxSwitch(settings.soundCues) { v -> vm.update { it.copy(soundCues = v) } }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

        SectionLabel("Device voice · offline fallback")
        SettingRow("Auto-speak replies", "Read the agent's answers aloud") {
            VeloxSwitch(settings.autoSpeak) { v -> vm.update { it.copy(autoSpeak = v) } }
        }
        val languageTag = settings.language.tag
        val languageVoices = remember(voices, languageTag) { voices.filter { it.locale?.language == Locale.forLanguageTag(languageTag).language } }
        val genderOf: (android.speech.tts.Voice) -> TextToSpeechManager.Gender = { vm.voiceGender(it) }
        // Male-only policy: female voices are not offered at all (auto = best male voice).
        val offered = remember(languageVoices, settings.maleVoiceOnly, voices) {
            languageVoices.filter { !settings.maleVoiceOnly || genderOf(it) != TextToSpeechManager.Gender.FEMALE }
        }
        val voiceOptions = remember(offered) { listOf("") + offered.map { it.name } }
        VeloxDropdown(
            label = "Voice model",
            value = settings.ttsVoice.ifBlank { "Auto · best male voice" },
            options = voiceOptions,
            optionLabel = { name ->
                if (name.isBlank()) "Auto · best male voice · $languageTag"
                else languageVoices.firstOrNull { it.name == name }?.let { "${it.name} · ${genderOf(it).name.lowercase()} · ${if (it.isNetworkConnectionRequired) "online" else "offline"}" } ?: name
            },
            isSelected = { it == settings.ttsVoice },
            onSelect = { name -> vm.update { it.copy(ttsVoice = name) } },
            supportingText = if (languageVoices.isEmpty()) "No $languageTag voices installed – add one in the device's text-to-speech settings."
            else if (settings.maleVoiceOnly && offered.isEmpty()) "No male $languageTag voice on this phone – auto uses the best available voice, lowered and kept fixed. Install a male voice for a better result."
            else "${offered.size} voice(s) offered for $languageTag · fixed once used",
        )
        // Bangla only matters for the device voice – the premium voice speaks it natively.
        if (settings.language != LanguagePref.ENGLISH && !settings.premiumVoice) {
            val banglaReady = remember(voices) { voices.any { it.locale?.language == "bn" } }
            SettingRow(
                title = "Bangla voice",
                subtitle = if (banglaReady) "Installed · Bangla replies are read with a Bangla voice" else "Not installed on this phone – open the text-to-speech settings to download it",
            ) {
                if (!banglaReady) {
                    GlassChip("Install", onClick = { openTtsSettings(context) })
                } else {
                    Icon(Icons.Rounded.CheckCircle, null, tint = ext.emerald, modifier = Modifier.size(20.dp))
                }
            }
        }
        if (!settings.maleVoiceOnly) LabeledSlider("Pitch", settings.ttsPitch, 0.5f..2f) { v -> vm.update { it.copy(ttsPitch = v) } }
        else SettingRow("Pitch", "Fixed for the male voice (0.95 · lowered to 0.55 only if the phone has no male voice for a language)") {}
        LabeledSlider("Speech rate", settings.ttsRate, 0.5f..2f) { v -> vm.update { it.copy(ttsRate = v) } }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

        SectionLabel("Speech-to-text")
        SettingRow("Continuous listening", "Keep the microphone open while the agent runs; restarts after every phrase") {
            VeloxSwitch(settings.continuousListening) { v -> vm.update { it.copy(continuousListening = v) } }
        }
        SettingRow("Interrupt with \"stop\"", "While ${settings.assistantName} talks, only \"stop\" / \"থামো\" is honoured – other words are ignored until the reply ends.") {
            VeloxSwitch(settings.halfDuplex) { v -> vm.update { it.copy(halfDuplex = v) } }
        }
        // the segmented control sits BELOW its row – inside the row it squeezed the title into a tall, broken column
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingRow("Spoken reply length", "After an action: a one-line confirmation (default) or the complete answer read aloud") {}
            VeloxSegmented(SpeechVerbosity.ALL.map { it to SpeechVerbosity.label(it) }, settings.speechVerbosity) { v -> vm.update { it.copy(speechVerbosity = v) } }
        }
        SettingRow("Quiet hours", "Between the two times replies are shown as text only – nothing is spoken (safety questions are still asked).") {
            VeloxSwitch(settings.quietHoursEnabled) { v -> vm.update { it.copy(quietHoursEnabled = v) } }
        }
        AnimatedVisibility(visible = settings.quietHoursEnabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                VeloxTextField(settings.quietHoursStart, { v -> vm.update { it.copy(quietHoursStart = v.filter { c -> c.isDigit() || c == ':' }.take(5)) } }, label = "From", modifier = Modifier.weight(1f), supportingText = "e.g. 23:00")
                VeloxTextField(settings.quietHoursEnd, { v -> vm.update { it.copy(quietHoursEnd = v.filter { c -> c.isDigit() || c == ':' }.take(5)) } }, label = "Until", modifier = Modifier.weight(1f), supportingText = "e.g. 07:00")
            }
        }
        SettingRow("Wake word", "Only act when you say “${settings.assistantName}” first (hands-free mode)") {
            VeloxSwitch(settings.wakeWordEnabled) { v -> vm.update { it.copy(wakeWordEnabled = v) } }
        }
        AnimatedVisibility(visible = settings.wakeWordEnabled) {
            LabeledSlider(
                label = "Wake-word strictness",
                initial = settings.wakeWordSensitivity,
                range = 0.3f..1f,
                onCommit = { v -> vm.update { it.copy(wakeWordSensitivity = v) } },
                valueLabel = { v -> when { v < 0.5f -> "Lenient"; v < 0.8f -> "Balanced"; else -> "Strict" } },
            )
        }
    }
}

/* ───────────────────────── E. Appearance ───────────────────────── */

@Composable
private fun AppearanceSection(settings: UserSettings, vm: SettingsViewModel) {
    SettingsSection(
        icon = Icons.Rounded.Palette,
        title = "Appearance & safety overlay",
        subtitle = "Theme · floating kill switch",
    ) {
        SectionLabel("Theme")
        VeloxSegmented(ThemeMode.entries.map { it to it.label }, settings.themeMode) { mode -> vm.update { it.copy(themeMode = mode) } }
        SettingRow("Verify screen taps", "The agent checks the screen after every action and retries once if nothing happened.") {
            VeloxSwitch(settings.tapVerification) { v -> vm.update { it.copy(tapVerification = v) } }
        }
        SettingRow("STOP bubble fallback", "Floating Stop button above other apps while the mascot is off.") {
            VeloxSwitch(settings.showKillSwitchOverlay) { v -> vm.update { it.copy(showKillSwitchOverlay = v) } }
        }
    }
}

/* ───────────────────────── E1. Speaking mascot ───────────────────────── */

/**
 * Face + accent pairs in a soft, glossy "water-colour" style: the face colour becomes a bright
 * top-left → deep bottom-right sphere, the accent is the rim light, cheek blush and glint tint –
 * so every combination reads as one polished, Apple-like jelly ball.
 */
private val MascotPalette = listOf(
    Triple("Lavender", 0xFF7D6BFF.toInt(), 0xFFD6CFFF.toInt()),
    Triple("Aqua", 0xFF2AB8D9.toInt(), 0xFFB8F3FF.toInt()),
    Triple("Sky", 0xFF3D8BFF.toInt(), 0xFFC2DEFF.toInt()),
    Triple("Mint", 0xFF34C97B.toInt(), 0xFFC6F7DC.toInt()),
    Triple("Grape", 0xFFA45CF0.toInt(), 0xFFEBD4FF.toInt()),
    Triple("Rose", 0xFFF25C8A.toInt(), 0xFFFFD4E1.toInt()),
    Triple("Peach", 0xFFFF8E6E.toInt(), 0xFFFFDCCF.toInt()),
    Triple("Sunny", 0xFFFFB800.toInt(), 0xFFFFF0B8.toInt()),
    Triple("Coral", 0xFFFF5A5F.toInt(), 0xFFFFC9CB.toInt()),
    Triple("Slate", 0xFF7C8A9E.toInt(), 0xFFE1E7F0.toInt()),
)

/**
 * Inline preview – exactly what the floating face shows: the drawn face, or the chosen image / GIF /
 * video as a circle. It talks, blinks and reacts like the floating one.
 */
@Composable
private fun MascotPreview(face: Int, accent: Int, opacity: Float, mood: Mood, modifier: Modifier = Modifier, customPath: String? = null, customIsVideo: Boolean = false) {
    if (!customPath.isNullOrBlank() && java.io.File(customPath).exists()) {
        com.velox.ai.ui.components.MascotFace(mood, 0.6f, face, accent, opacity, modifier.clip(CircleShape), customPath, customIsVideo)
        return
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx -> MascotFaceView(ctx).apply { this.faceColor = face; this.accentColor = accent; this.mood = mood; this.alpha = opacity } },
        update = { v -> v.faceColor = face; v.accentColor = accent; v.mood = mood; v.alpha = opacity },
    )
}

@Composable
private fun MascotSection(settings: UserSettings, vm: SettingsViewModel) {
    val ext = VeloxTheme.extended
    var previewMood by remember { mutableStateOf(Mood.TALK) }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let { vm.setMascotMedia(it, video = false) } }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let { vm.setMascotMedia(it, video = true) } }
    SettingsSection(
        icon = Icons.Rounded.Face,
        title = "Speaking mascot",
        subtitle = "Animated face with feelings · image / GIF / video · buttons · edge peek · makes room for videos",
        badge = { StatusBadge(settings.mascotEnabled, "On", "Off") },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            MascotPreview(
                settings.mascotFaceColor, settings.mascotAccentColor, settings.mascotOpacity, previewMood, Modifier.size(84.dp),
                customPath = settings.mascotImagePath.takeIf { settings.mascotStyle == MascotStyle.CUSTOM || settings.mascotStyle == MascotStyle.VIDEO },
                customIsVideo = settings.mascotStyle == MascotStyle.VIDEO,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Live preview", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassChip("Talk", onClick = { previewMood = Mood.TALK }, selected = previewMood == Mood.TALK)
                    GlassChip("Happy", onClick = { previewMood = Mood.HAPPY }, selected = previewMood == Mood.HAPPY)
                    GlassChip("Think", onClick = { previewMood = Mood.THINK }, selected = previewMood == Mood.THINK)
                    GlassChip("Cry", onClick = { previewMood = Mood.CRY }, selected = previewMood == Mood.CRY)
                }
                GradientButton("Show floating face (9 s)", vm::previewMascot, height = 40.dp)
            }
        }
        SettingRow("Floating mascot", "Show the animated face above other apps while the agent runs (needs Display-over-other-apps)") {
            VeloxSwitch(settings.mascotEnabled) { v -> vm.update { it.copy(mascotEnabled = v) } }
        }
        SectionLabel("Style · custom media is always shown as a circle")
        VeloxSegmented(listOf(MascotStyle.FACE to "Animated face", MascotStyle.CUSTOM to "Image / GIF", MascotStyle.VIDEO to "Video"), settings.mascotStyle) { v -> vm.update { it.copy(mascotStyle = v) } }
        AnimatedVisibility(visible = settings.mascotStyle == MascotStyle.CUSTOM, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GradientButton("Choose image or GIF", { imagePicker.launch("image/*") }, height = 42.dp, icon = Icons.Rounded.Face)
                    if (settings.mascotImagePath.isNotBlank()) {
                        GlassChip("Remove", onClick = { vm.update { it.copy(mascotImagePath = "", mascotStyle = MascotStyle.FACE) } })
                    }
                }
                Text(
                    if (settings.mascotImagePath.isBlank()) "No file chosen yet – GIFs play animated, PNG / JPG / WEBP are shown as a still picture, cropped to a circle."
                    else "Using: ${settings.mascotImagePath.substringAfterLast('/')}",
                    style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
                )
            }
        }
        AnimatedVisibility(visible = settings.mascotStyle == MascotStyle.VIDEO, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GradientButton("Choose video", { videoPicker.launch("video/*") }, height = 42.dp, icon = Icons.Rounded.Face)
                    if (settings.mascotImagePath.isNotBlank()) {
                        GlassChip("Remove", onClick = { vm.update { it.copy(mascotImagePath = "", mascotStyle = MascotStyle.FACE) } })
                    }
                }
                Text(
                    if (settings.mascotImagePath.isBlank()) "MP4 / 3GP / WEBM – plays muted and loops, cropped to a circle."
                    else "Using: ${settings.mascotImagePath.substringAfterLast('/')}",
                    style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
                )
            }
        }
        AnimatedVisibility(visible = settings.mascotStyle == MascotStyle.FACE, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("Colour")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    MascotPalette.forEach { (name, face, accent) ->
                        val selected = settings.mascotFaceColor == face && settings.mascotAccentColor == accent
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Brush.linearGradient(listOf(Color(face), Color(accent))))
                                .border(2.dp, if (selected) ext.accent else Color.White.copy(alpha = 0.6f), CircleShape)
                                .clickable { vm.update { it.copy(mascotFaceColor = face, mascotAccentColor = accent) } },
                        )
                    }
                }
            }
        }
        LabeledSlider("Transparency", settings.mascotOpacity, 0.3f..1f, valueLabel = { "${(it * 100).toInt()}%" }) { v -> vm.update { it.copy(mascotOpacity = v) } }
        LabeledSlider("Size", settings.mascotScale, 0.7f..1.6f, valueLabel = { "${(it * 100).toInt()}%" }) { v -> vm.update { it.copy(mascotScale = v) } }
        SectionLabel("Buttons next to the face (tap the face to open them)")
        val chosen = settings.mascotButtons.split(',').map { it.trim() }.toSet()
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            MascotButton.entries.forEach { b ->
                GlassChip(b.short, onClick = {
                    val next = if (b.id in chosen) chosen - b.id else chosen + b.id
                    vm.update { it.copy(mascotButtons = MascotButton.entries.filter { e -> e.id in next }.joinToString(",") { e -> e.id }.ifBlank { MascotButton.DEFAULT.joinToString(",") }) }
                }, selected = b.id in chosen)
            }
        }
        SettingRow("Snap to screen edge", "Drag the face to a screen edge and it snaps there, fully visible – a little nudge now and then reminds you it is there") {
            VeloxSwitch(settings.mascotEdgePeek) { v -> vm.update { it.copy(mascotEdgePeek = v) } }
        }
        SettingRow("Make room for videos", "While a video or song plays the face steps aside to the nearest edge and glides back afterwards") {
            VeloxSwitch(settings.mascotAutoDodge) { v -> vm.update { it.copy(mascotAutoDodge = v) } }
        }
        SettingRow("Show feelings", "Laughs, cries, glows and looks surprised with the words – say \"move to the corner\", \"লুকাও\" or \"come back\" to place it") {
            VeloxSwitch(settings.mascotFeelings) { v -> vm.update { it.copy(mascotFeelings = v) } }
        }
    }
}

/* ───────────────────────── E2. Home dashboard ───────────────────────── */

@Composable
private fun HomeDashboardSection(settings: UserSettings, vm: SettingsViewModel) {
    SettingsSection(
        icon = Icons.Rounded.Home,
        title = "Home dashboard",
        subtitle = "Feature cards · live weather",
    ) {
        SectionLabel("Feature cards · pick up to ${HomeCard.MAX_VISIBLE}")
        HomeCard.all.chunked(3).forEach { rowCards ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowCards.forEach { (id, label) ->
                    val selected = id in settings.homeCards
                    GlassChip(
                        text = label.substringBefore(" ·"),
                        selected = selected,
                        onClick = {
                            vm.update { s ->
                                val next = if (selected) s.homeCards - id else (s.homeCards + id).takeLast(HomeCard.MAX_VISIBLE)
                                s.copy(homeCards = next)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(3 - rowCards.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        Spacer(Modifier.height(14.dp))
        SectionLabel("Live weather")
        SettingRow("Weather card", "Current conditions on the Home screen (Open-Meteo, no API key)") {
            VeloxSwitch(settings.weatherEnabled) { v -> vm.update { it.copy(weatherEnabled = v) } }
        }
        SettingRow("Use device location", "Needs Location permission – grant it under Permissions → Advanced") {
            VeloxSwitch(settings.weatherUseDeviceLocation) { v -> vm.update { it.copy(weatherUseDeviceLocation = v) } }
        }
        if (!settings.weatherUseDeviceLocation) {
            VeloxTextField(
                value = settings.weatherCity,
                onValueChange = { city -> vm.update { it.copy(weatherCity = city.take(40)) } },
                label = "City",
                placeholder = "Kushtia",
                supportingText = "Used for the forecast when device location is off",
            )
        }
        Spacer(Modifier.height(10.dp))
        VeloxSegmented(
            options = listOf(true to "°C Celsius", false to "°F Fahrenheit"),
            selected = settings.weatherCelsius,
        ) { celsius -> vm.update { it.copy(weatherCelsius = celsius) } }
    }
}

/* ───────────────────────── F. Routines & data ───────────────────────── */

@Composable
private fun DataSection(routines: List<com.velox.ai.data.local.WorkflowEntity>, running: Boolean, vm: SettingsViewModel) {
    val ext = VeloxTheme.extended
    var confirmClear by remember { mutableStateOf(false) }
    SettingsSection(
        icon = Icons.Rounded.Storage,
        title = "Routines, data & emergency stop",
        subtitle = "Saved routines · chat history · stop everything",
        badge = if (routines.isNotEmpty()) {
            { StatusBadge(true, "${routines.size} routine${if (routines.size == 1) "" else "s"}") }
        } else null,
    ) {
        SectionLabel("Routines")
        if (routines.isEmpty()) {
            Text("No routines yet. Run a command in Chat, then tap the ⚡ icon to replay it instantly next time.", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
        }
        routines.forEach { routine ->
            SettingRow(routine.name, "Trigger: “${routine.trigger}”") {
                IconButton(onClick = { vm.deleteRoutine(routine) }) { Icon(Icons.Rounded.DeleteOutline, "Delete routine", tint = ext.textSecondary) }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GradientButton("Clear chat history", { confirmClear = true }, destructive = true, height = 46.dp, icon = Icons.Rounded.DeleteOutline)
            if (running) {
                GradientButton("Stop agent now", vm::stopAgent, height = 46.dp, icon = Icons.Rounded.Stop)
            } else {
                Text("Agent is stopped", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear chat history?") },
            text = { Text("All messages stored on this device will be removed. Routines are kept.") },
            confirmButton = { TextButton(onClick = { vm.clearHistory(); confirmClear = false }) { Text("Clear", color = ext.rose) } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

/* ───────────────────────── Memory ───────────────────────── */

@Composable
private fun MemorySection(memories: List<MemoryFact>, vm: SettingsViewModel) {
    val ext = VeloxTheme.extended
    var confirmClear by remember { mutableStateOf(false) }
    SettingsSection(
        icon = Icons.Rounded.Psychology,
        title = "Memory",
        subtitle = "Facts the assistant remembers across chats",
        badge = if (memories.isNotEmpty()) { { StatusBadge(true, "${memories.size} remembered") } } else null,
    ) {
        if (memories.isEmpty()) {
            Text(
                "Nothing remembered yet – just tell the assistant in Chat (\u201cRemember that…\u201d).",
                style = MaterialTheme.typography.bodySmall,
                color = ext.textSecondary,
            )
        } else {
            memories.asReversed().forEach { fact ->
                SettingRow(title = fact.text, subtitle = java.text.SimpleDateFormat("d MMM · HH:mm", Locale.getDefault()).format(java.util.Date(fact.at))) {
                    GlassIconButton(
                        icon = Icons.Rounded.DeleteOutline,
                        onClick = { vm.forgetMemory(fact) },
                        size = 40.dp,
                        shape = CircleShape,
                        contentDescription = "Forget",
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            if (confirmClear) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Forget everything?", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { confirmClear = false }) { Text("Keep") }
                    TextButton(onClick = { vm.clearMemory(); confirmClear = false }) { Text("Forget all", color = ext.rose) }
                }
            } else {
                GlassChip("Forget everything", onClick = { confirmClear = true })
            }
        }
    }
}

private fun border(color: Color) = BorderStroke(1.dp, color)

/** Opens the system text-to-speech settings (Google engine filtered) so a Bangla voice can be installed. */
private fun openUrl(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun openTtsSettings(context: android.content.Context) {
    runCatching {
        context.startActivity(Intent("com.android.settings.TTS_SETTINGS").putExtra("com.android.settings.TTS_FILTER", "com.google.android.tts"))
    }.onFailure {
        runCatching { context.startActivity(Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage("com.google.android.tts")) }
    }
}
