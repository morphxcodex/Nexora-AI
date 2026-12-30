package com.velox.ai.ui.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.velox.ai.ai.personalisationBlock
import com.velox.ai.data.skills.SkillFolder
import com.velox.ai.data.prefs.GatewayMode
import com.velox.ai.data.prefs.INSTRUCTION_TEMPLATES
import com.velox.ai.data.prefs.InstructionProfile
import com.velox.ai.data.prefs.UserSettings
import com.velox.ai.ui.components.GlassCard
import com.velox.ai.ui.components.GlassChip
import com.velox.ai.ui.components.GlassIconButton
import com.velox.ai.ui.components.GradientButton
import com.velox.ai.ui.components.SectionLabel
import com.velox.ai.ui.components.SettingRow
import com.velox.ai.ui.components.StatusBadge
import com.velox.ai.ui.components.VeloxSegmented
import com.velox.ai.ui.components.VeloxSwitch
import com.velox.ai.ui.components.VeloxTextField
import com.velox.ai.ui.theme.VeloxTheme

/* ───────────────────────── Custom gateway ───────────────────────── */

@Composable
fun SettingsGatewayPage(onBack: () -> Unit) {
    val vm: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val test by vm.gatewayTest.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.GATEWAY, onBack) { GatewaySection(settings, test, vm) }
}

@Composable
fun GatewaySection(settings: UserSettings, test: ConnectionState, vm: SettingsViewModel, showHeader: Boolean = true) {
    val ext = VeloxTheme.extended
    val mode = settings.gatewayMode
    val content: @Composable () -> Unit = {
        Text(
            "Switch this on to run the agent on your own AI endpoint. Chat, voice commands and on-phone actions all go through it; " +
                "the realtime voice mode and the Gemini premium voice still need the Gemini key.",
            style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
        )
        SettingRow("Use the custom gateway", "Takes effect at once – the Gemini key is then only used for voice extras.") {
            VeloxSwitch(settings.gatewayEnabled) { v -> vm.update { it.copy(gatewayEnabled = v); } }
        }
        SectionLabel("Request shape")
        VeloxSegmented(GatewayMode.ALL.map { it to GatewayMode.label(it) }, mode) { m -> vm.update { it.copy(gatewayMode = m) } }
        Text(
            when (mode) {
                GatewayMode.OPENAI -> "Works with OpenAI, OpenRouter, Groq, Together, DeepInfra, Ollama / LM Studio on your network, Cloudflare AI Gateway and any other service that speaks the /chat/completions format. Tools and streaming are supported natively."
                GatewayMode.GEMINI -> "A relay or proxy that forwards to Gemini in Google's format. The app adds /models/<model>:generateContent to the address; your headers (or the Gemini key) authenticate."
                GatewayMode.QUERY -> "A plain address that takes the whole request as ?text=… – exactly like mysite.com/chat?text=Hi. Put {text} where the message belongs. Tools work through a simple JSON protocol."
                else -> "You write the JSON body yourself. {text} = the full request, {system} = instructions only, {history} = conversation only, {model} = the model id. Tools work through a simple JSON protocol."
            },
            style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, modifier = Modifier.padding(top = 6.dp),
        )
        VeloxTextField(settings.gatewayName, { v -> vm.update { it.copy(gatewayName = v) } }, label = "Name (optional)", placeholder = "My server")
        VeloxTextField(
            settings.gatewayUrl, { v -> vm.update { it.copy(gatewayUrl = v) } },
            label = "Endpoint URL", placeholder = GatewayMode.hint(mode), keyboardType = KeyboardType.Uri,
            supportingText = if (mode == GatewayMode.OPENAI && settings.gatewayUrl.isBlank()) "Empty = https://api.openai.com/v1/chat/completions" else null,
        )
        if (mode == GatewayMode.OPENAI || mode == GatewayMode.GEMINI) {
            VeloxTextField(
                settings.gatewayModel, { v -> vm.update { it.copy(gatewayModel = v) } }, label = "Model id",
                placeholder = if (mode == GatewayMode.OPENAI) "gpt-4o-mini · openai/gpt-4o-mini · llama-3.1-70b-versatile" else "gemini-3.5-flash",
            )
        }
        if (mode == GatewayMode.QUERY) {
            SettingRow("Send as POST form", "Off = the request travels in the address (?text=…). On = it is sent as the form field “text” in the body.") {
                VeloxSwitch(settings.gatewayMethod == "POST") { v -> vm.update { it.copy(gatewayMethod = if (v) "POST" else "GET") } }
            }
        }
        if (mode == GatewayMode.JSON) {
            VeloxTextField(
                settings.gatewayBody, { v -> vm.update { it.copy(gatewayBody = v) } }, label = "JSON body template", singleLine = false, minLines = 3, maxLines = 8,
                placeholder = "{\"model\":\"{model}\",\"messages\":[{\"role\":\"user\",\"content\":\"{text}\"}]}",
                supportingText = "Placeholders: {text} {system} {history} {model}",
            )
        }
        SectionLabel("Authentication")
        VeloxTextField(
            settings.gatewayBearer, { v -> vm.update { it.copy(gatewayBearer = v) } }, label = "Bearer token (optional)", isSecret = true,
            keyboardType = KeyboardType.Password, supportingText = "Sent as “Authorization: Bearer <token>”. Stored encrypted on this device only.",
        )
        VeloxTextField(
            settings.gatewayHeaders, { v -> vm.update { it.copy(gatewayHeaders = v) } }, label = "Extra headers (one per line)", singleLine = false, minLines = 2, maxLines = 6,
            placeholder = "api-key: xxxx\nHTTP-Referer: https://mysite.com",
            supportingText = "Format “Name: value” each line – e.g. “x-goog-api-key: …”, “X-Title: NEXORA AI”.",
        )
        VeloxTextField(
            settings.gatewayResponsePath, { v -> vm.update { it.copy(gatewayResponsePath = v) } }, label = "Reply path (optional)",
            placeholder = "choices.0.message.content  ·  data.reply",
            supportingText = "Where the answer text sits in the reply. Leave empty to detect it automatically (OpenAI, Gemini, reply / answer / response / text …).",
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GradientButton("Test gateway", vm::testGateway, loading = test is ConnectionState.Running, height = 46.dp, icon = Icons.Rounded.Bolt)
            when (val t = test) {
                is ConnectionState.Success -> StatusBadge(true, "Connected")
                is ConnectionState.Failed -> StatusBadge(false, requiredText = "Failed")
                is ConnectionState.Running -> Text(
                    "Testing ${t.model.ifBlank { GatewayMode.label(mode) }}… ${String.format(java.util.Locale.US, "%.1f", t.elapsedMs / 1000f)} s",
                    style = MaterialTheme.typography.bodySmall, color = ext.accent,
                )
                else -> Unit
            }
        }
        AnimatedVisibility(visible = test is ConnectionState.Success || test is ConnectionState.Failed) {
            val text = when (val t = test) {
                is ConnectionState.Success -> t.detail
                is ConnectionState.Failed -> t.message
                else -> ""
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = if (test is ConnectionState.Success) ext.emerald else ext.rose)
        }
        GlassCard(Modifier.fillMaxWidth(), cornerRadius = 16.dp, glow = false, contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp)) {
            Text("Example", style = MaterialTheme.typography.labelMedium, color = ext.accentAlt, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                when (mode) {
                    GatewayMode.OPENAI -> "URL  https://openrouter.ai/api/v1/chat/completions\nModel  openai/gpt-4o-mini\nHeader  Authorization: Bearer sk-or-v1-…"
                    GatewayMode.GEMINI -> "URL  https://my-relay.com/v1beta\nModel  gemini-3.5-flash\nHeader  Authorization: Bearer <relay token>"
                    GatewayMode.QUERY -> "URL  https://mysite.com/chat?text={text}\nHeader  Authorization: Bearer <token>   (optional)"
                    else -> "URL  https://mysite.com/api/ask\nBody  {\"model\":\"{model}\",\"messages\":[{\"role\":\"user\",\"content\":\"{text}\"}]}"
                },
                style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, fontFamily = FontFamily.Monospace,
            )
        }
    }
    if (showHeader) {
        SettingsSection(
            icon = Icons.Rounded.Hub, title = "Custom gateway", subtitle = "Your own AI endpoint · bearer token · custom headers",
            badge = { StatusBadge(settings.gatewayActive, "On", "Off") },
        ) { content() }
    } else {
        content()
    }
}

/* ───────────────────────── Personalisation ───────────────────────── */

@Composable
fun SettingsPersonalisationPage(onBack: () -> Unit) {
    val vm: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.PERSONALISATION, onBack) { PersonalisationSection(settings, vm) }
}

@Composable
fun PersonalisationSection(settings: UserSettings, vm: SettingsViewModel) {
    val ext = VeloxTheme.extended
    SettingsSection(
        icon = Icons.Rounded.AccountCircle, title = "Personalisation", subtitle = "What the assistant knows about you – always on",
        badge = { if (settings.personalised) StatusBadge(true, "Set") },
    ) {
        Text(
            "Stays on this phone – the assistant simply knows who you are and how you like things done.",
            style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
        )
        VeloxTextField(settings.userName, { v -> vm.update { it.copy(userName = v) } }, label = "Your name / nickname", supportingText = "The assistant may use it now and then.")
        VeloxTextField(
            settings.personalAbout, { v -> vm.update { it.copy(personalAbout = v) } }, label = "About you", singleLine = false, minLines = 3, maxLines = 8,
            supportingText = "Who you are, work or study, your city, the people around you, your phone – anything worth knowing.",
        )
        VeloxTextField(
            settings.personalLikes, { v -> vm.update { it.copy(personalLikes = v) } }, label = "Your preferences", singleLine = false, minLines = 2, maxLines = 6,
            supportingText = "How you like replies (short / detailed), favourite apps, food, music, sports, language style…",
        )
        VeloxTextField(
            settings.personalSkills, { v -> vm.update { it.copy(personalSkills = v) } }, label = "Custom skills & rules", singleLine = false, minLines = 3, maxLines = 8,
            supportingText = "Shape the agent your way, e.g. “Call me ভাই”, “Always reply in simple Bangla”, “Explain tech terms with an example”, “Before opening any app, ask me first”.",
        )
        SectionLabel("The assistant sees")
        GlassCard(Modifier.fillMaxWidth(), cornerRadius = 16.dp, glow = false, contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp)) {
            val preview = personalisationBlock(settings).trim()
            if (preview.isBlank()) {
                Text("Nothing yet – fill in what you like and it appears here exactly as the assistant receives it.", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
            } else {
                Text(preview.removePrefix("## About the user (personalisation – always apply)").trim(), style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
            }
        }
        if (settings.personalised) {
            GlassChip("Clear personalisation", onClick = vm::resetPersonalisation)
        }
    }
}

/* ───────────────────────── Instruction sets ───────────────────────── */

@Composable
fun SettingsInstructionsPage(onBack: () -> Unit) {
    val vm: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    SettingsPage(SettingsRoutes.INSTRUCTIONS, onBack) { InstructionsSection(settings, vm) }
}

@Composable
fun InstructionsSection(settings: UserSettings, vm: SettingsViewModel) {
    val ext = VeloxTheme.extended
    var editing by remember { mutableStateOf<InstructionProfile?>(null) }
    var confirmDelete by remember { mutableStateOf<InstructionProfile?>(null) }
    val active = settings.activeInstruction
    val context = LocalContext.current
    var exported by remember { mutableStateOf<Int?>(null) }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importSkill(it) } }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { exported = vm.exportSkills(it) } }
    SettingsSection(
        icon = Icons.Rounded.AutoAwesome, title = "Skills & instruction sets", subtitle = "Switch how the agent behaves · every skill is a .md file in the skills folder",
        badge = { if (!active.builtin) StatusBadge(true, active.name.take(18)) },
    ) {
        Text(
            "A skill (instruction set) gives the agent a tone, a focus and extra abilities – one is active at a time, the built-in safety rules always stay on. " +
                "By voice: “switch to the Creativity instructions”.",
            style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
        )
        // the skills folder – one .md file per skill, readable and editable outside the app.
        GlassCard(Modifier.fillMaxWidth(), cornerRadius = 16.dp, glow = false) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Folder, null, tint = ext.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Skills folder", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            }
            Text(
                "Each skill is a Markdown file here (name, id and the instructions it follows). Add or edit a .md file, then tap Refresh – or restart the app.",
                style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
            )
            Text(SkillFolder.dir(context).absolutePath, style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                GlassChip("Refresh", icon = Icons.Rounded.Refresh, onClick = { exported = null; vm.refreshSkills() })
                GlassChip("Import .md", icon = Icons.Rounded.UploadFile, onClick = { importPicker.launch(arrayOf("*/*")) })
                GlassChip("Export all…", icon = Icons.Rounded.Download, onClick = { exportPicker.launch(null) })
            }
            exported?.let { n ->
                Text(
                    if (n > 0) "Exported $n .md file(s) to the folder you chose." else "Nothing was exported – pick a folder that allows creating files (e.g. Downloads).",
                    style = MaterialTheme.typography.bodySmall, color = if (n > 0) ext.emerald else ext.rose,
                )
            }
        }
        settings.instructionProfiles.forEach { profile ->
            ProfileRow(
                profile = profile,
                selected = profile.id == active.id,
                onClick = { vm.activateProfile(profile.id) },
                onEdit = { editing = profile },
                onDelete = { confirmDelete = profile },
            )
        }
        GradientButton("New skill (.md)", { editing = InstructionProfile(id = InstructionProfile.newId(), name = "", content = "") }, height = 46.dp, icon = Icons.Rounded.Add)
        SectionLabel("Quick add · ready-made sets")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            INSTRUCTION_TEMPLATES.forEach { (name, content) ->
                GlassChip("+ $name", onClick = { vm.addTemplate(name, content) })
            }
        }
    }
    editing?.let { draft ->
        ProfileEditor(
            profile = draft,
            isNew = settings.instructionProfiles.none { it.id == draft.id },
            onSave = { vm.saveProfile(it); editing = null },
            onCancel = { editing = null },
        )
    }
    confirmDelete?.let { profile ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete “${profile.name}”?") },
            text = { Text("The skill's .md file is removed from the skills folder on this phone. The built-in assistant stays available.") },
            confirmButton = { TextButton(onClick = { vm.deleteProfile(profile.id); confirmDelete = null }) { Text("Delete", color = ext.rose) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Keep") } },
        )
    }
}

@Composable
private fun ProfileRow(profile: InstructionProfile, selected: Boolean, onClick: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    val ext = VeloxTheme.extended
    GlassCard(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        cornerRadius = 16.dp, glow = false,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(22.dp).clip(CircleShape)
                    .background(if (selected) ext.accent else Color.Transparent)
                    .border(BorderStroke(2.dp, if (selected) ext.accent else ext.textSecondary.copy(alpha = 0.5f)), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(profile.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (profile.builtin) { Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.Lock, "Built-in", tint = ext.textSecondary, modifier = Modifier.size(14.dp)) }
                    if (selected) { Spacer(Modifier.width(8.dp)); StatusBadge(true, "Active") }
                }
                Text(
                    if (profile.builtin) "Built-in Velox assistant · accuracy first, short confirmations" else "${profile.content.length} characters · ${profile.content.trim().take(60).ifBlank { "empty" }}…",
                    style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (!profile.builtin) {
                GlassIconButton(icon = Icons.Rounded.Edit, onClick = onEdit, size = 38.dp, shape = CircleShape, contentDescription = "Edit")
                Spacer(Modifier.width(4.dp))
                GlassIconButton(icon = Icons.Rounded.DeleteOutline, onClick = onDelete, size = 38.dp, shape = CircleShape, contentDescription = "Delete")
            }
        }
    }
}

/** Full-screen editor for one instruction set (name + the instruction text itself). */
@Composable
private fun ProfileEditor(profile: InstructionProfile, isNew: Boolean, onSave: (InstructionProfile) -> Unit, onCancel: () -> Unit) {
    val ext = VeloxTheme.extended
    var name by remember(profile.id) { mutableStateOf(profile.name) }
    var content by remember(profile.id) { mutableStateOf(profile.content) }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        GlassCard(
            Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp, vertical = 24.dp),
            cornerRadius = 26.dp, glow = false, contentPadding = androidx.compose.foundation.layout.PaddingValues(18.dp),
        ) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AutoAwesome, null, tint = ext.accent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (isNew) "New skill" else "Edit skill", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                }
                VeloxTextField(name, { name = it.take(40) }, label = "Name", placeholder = "e.g. Office assistant, Coder, Bangla tutor")
                VeloxTextField(
                    content, { content = it }, label = "Instructions / skill", singleLine = false, minLines = 10, maxLines = 22,
                    placeholder = "Describe how the agent should behave while this set is active: tone, language style, focus, steps to follow, things to avoid…",
                )
                Text(
                    "Tip: write it like you would brief a person. Safety rules (confirmations for sensitive actions) cannot be overridden.",
                    style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onCancel) { Text("Cancel") }
                    Spacer(Modifier.weight(1f))
                    GradientButton(
                        "Save & activate" , { onSave(profile.copy(name = name.trim(), content = content.trim())) },
                        enabled = name.isNotBlank(), height = 46.dp, icon = Icons.Rounded.Check,
                    )
                }
            }
        }
    }
}

/** Opens a link in the browser / Telegram (used by the About page as well). */
fun openLink(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
