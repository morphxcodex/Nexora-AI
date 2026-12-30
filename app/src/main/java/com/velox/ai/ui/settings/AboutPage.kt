package com.velox.ai.ui.settings

import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.velox.ai.BuildConfig
import com.velox.ai.R
import com.velox.ai.ui.components.GlassCard
import com.velox.ai.ui.components.GlassIconButton
import com.velox.ai.ui.components.GradientButton
import com.velox.ai.ui.components.StatusBadge
import com.velox.ai.ui.theme.VeloxTheme

const val TELEGRAM_CHANNEL = "https://t.me/ItsMorphx"
const val TELEGRAM_SUPPORT = "https://t.me/ItsMorphx"

/**
 * Settings → About & developer: a profile page for the Nexora AI custom build – developer credit,
 * links, what the app can do, user guide, privacy policy, terms, security & certificates, FAQ.
 * Everything is in-app and offline; only what a user needs, nothing about how it is built.
 */
@Composable
fun AboutProfileScreen(onBack: () -> Unit) {
    val ext = VeloxTheme.extended
    val context = LocalContext.current
    val certSha = remember { signingCertificateSha256(context) }

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(Icons.Rounded.ArrowBack, onBack, size = 44.dp, shape = CircleShape, contentDescription = "Back")
                Spacer(Modifier.width(12.dp))
                Icon(Icons.Rounded.Person, null, tint = ext.accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("About & developer", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            }
        }

        /* ── profile hero ── */
        item {
            GlassCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, glow = false, contentPadding = PaddingValues(20.dp)) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(112.dp).clip(RoundedCornerShape(30.dp)).background(Color.Black),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painterResource(R.drawable.nexora_ai_logo),
                            contentDescription = "Nexora AI",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("NEXORA AI", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium, color = ext.textSecondary)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusBadge(true, "Made by Its Morphx")
                        StatusBadge(true, "Custom Edition")
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GradientButton(
                            "Telegram channel", { openLink(context, TELEGRAM_CHANNEL) },
                            modifier = Modifier.weight(1f), height = 46.dp, icon = Icons.Rounded.Forum,
                        )
                        GradientButton(
                            "Help & support", { openLink(context, TELEGRAM_SUPPORT) },
                            modifier = Modifier.weight(1f), height = 46.dp, icon = Icons.Rounded.HelpOutline,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("t.me/ItsMorphx", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
                }
            }
        }

        /* ── developer card ── */
        item {
            GlassCard(Modifier.fillMaxWidth(), cornerRadius = 22.dp, glow = false, contentPadding = PaddingValues(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(56.dp).clip(CircleShape)
                            .background(Brush.linearGradient(listOf(ext.accent.copy(alpha = 0.25f), ext.accentAlt.copy(alpha = 0.18f)))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("IM", style = MaterialTheme.typography.titleMedium, color = ext.accent, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Its Morphx", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                        Text("NEXORA AI · @ItsMorphx", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
                    }
                    StatusBadge(true, "Verified")
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "NEXORA AI custom build. Made by Its Morphx. 🚀 " +
                        "Updates, news and support: t.me/ItsMorphx.",
                    style = MaterialTheme.typography.bodySmall, color = ext.textSecondary,
                )
            }
        }

        /* ── what it can do + quick start (open) ── */
        item {
            DocCard(Icons.Rounded.Bolt, "What Nexora AI can do", "Voice · automation · answers · memory · personalisation", true, CAPABILITIES)
        }
        item {
            DocCard(Icons.Rounded.Send, "Quick start", "Six steps from install to the first command", true, QUICK_START)
        }
        item {
            DocCard(Icons.Rounded.School, "User guide", "Voice, chat, on-screen actions, safety, settings", false, USER_GUIDE)
        }

        /* ── policies & documents ── */
        item {
            Text("Policies & documents", style = MaterialTheme.typography.titleSmall, color = ext.textSecondary, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
        }
        item {
            DocCard(Icons.Rounded.PrivacyTip, "Privacy policy", "What stays on the phone, what is sent, what is never collected", false, PRIVACY)
        }
        item {
            DocCard(Icons.Rounded.Gavel, "Terms of use & notice", "Fair use, responsibility, third-party services", false, TERMS)
        }
        item {
            DocCard(Icons.Rounded.VerifiedUser, "Security & certificates", "Signing certificate · encryption · network safety", false, SECURITY + "> $certSha")
        }
        item {
            DocCard(Icons.Rounded.Description, "Documents & notices", "Everything published with the app, in one place", false, DOCUMENTS)
        }
        item {
            DocCard(Icons.Rounded.HelpOutline, "FAQ", "Common questions", false, FAQ)
        }
        item {
            DocCard(Icons.Rounded.Bolt, "What's new in ${BuildConfig.VERSION_NAME}", "Latest improvements", false, WHATS_NEW)
        }

        item {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                Spacer(Modifier.height(14.dp))
                Image(
                    painterResource(R.drawable.nexora_ai_logo), contentDescription = null,
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.Crop,
                )
                Spacer(Modifier.height(8.dp))
                Text("NEXORA AI · Made by Its Morphx. 🚀", style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
                Text("@ItsMorphx · © 2026", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
            }
        }
    }
}

/** One expandable document card: bullets ("- "), sub-headers ("# ") and paragraphs. */
@Composable
private fun DocCard(icon: ImageVector, title: String, subtitle: String, initiallyOpen: Boolean, lines: List<String>) {
    val ext = VeloxTheme.extended
    var open by remember { mutableStateOf(initiallyOpen) }
    GlassCard(Modifier.fillMaxWidth(), cornerRadius = 22.dp, glow = false, contentPadding = PaddingValues(0.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(ext.accent.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = ext.accent, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Collapse" else "Expand", tint = ext.textSecondary)
        }
        AnimatedVisibility(visible = open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    lines.forEach { line ->
                        val l = line.trim()
                        when {
                            l.startsWith("# ") -> Text(l.removePrefix("# "), style = MaterialTheme.typography.labelLarge, color = ext.accentAlt, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                            l.startsWith("- ") -> DocBullet(l.removePrefix("- "))
                            l.startsWith("> ") -> Text(l.removePrefix("> "), style = MaterialTheme.typography.bodySmall, color = ext.textPrimary, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 10.dp))
                            else -> Text(l, style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DocBullet(text: String) {
    val ext = VeloxTheme.extended
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 6.dp).size(6.dp).clip(CircleShape).background(ext.accentAlt))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
    }
}

/** SHA-256 fingerprint of the APK signing certificate used by this installed custom build. */
private fun signingCertificateSha256(context: android.content.Context): String = runCatching {
    val pm = context.packageManager
    val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
    }
    val sig = signatures?.firstOrNull()?.toByteArray() ?: return "—"
    java.security.MessageDigest.getInstance("SHA-256").digest(sig).joinToString("") { "%02x".format(it) }
}.getOrDefault("—")

private val CAPABILITIES = listOf(
    "- Talk to it by voice or type – it answers in Bangla or English in a natural, human-like voice.",
    "- Open and operate apps: tap, type, scroll (even continuously until you say “stop”), search and play on YouTube.",
    "- Send messages on WhatsApp, Messenger, Telegram or SMS by contact name.",
    "- Make calls, set alarms and timers, switch the flashlight, Wi-Fi, Bluetooth and more.",
    "- Work inside the app on screen through real taps and swipes – e.g. “ফেসবুকে আস্তে আস্তে স্ক্রল করতে থাকো”.",
    "- Answer current questions with a live Google search and read the result aloud with sources.",
    "- Remember facts about you (family, dates, preferences) and use them later.",
    "- Save a command as a routine and replay it instantly.",
    "- Personalisation: your details, preferences and custom rules, plus switchable instruction sets (skills).",
    "- Your own AI endpoint instead of a Gemini key (custom gateway), realtime live voice, and a speaking mascot.",
)

private val QUICK_START = listOf(
    "# 1 · Connect an AI",
    "- Settings → Gemini API: paste your key and tap Test connection.  Or Settings → Custom gateway: enter your own endpoint and tap Test gateway.",
    "# 2 · Permissions",
    "- Settings → Permissions: allow Microphone; Accessibility for on-screen actions; Notifications, Phone, SMS and Contacts for the features you use.",
    "# 3 · Choose the voice",
    "- Settings → Voice & talking: the built-in neural voice works without a key; “Get free key” enables the studio-grade Bangla voice (Sarvam).",
    "# 4 · Start",
    "- Go to Home and tap the orb. It listens – speak naturally, e.g. “ফেসবুক ওপেন করো” or “What's the weather today?”.",
    "# 5 · Act inside apps",
    "- Say what to do on screen: “আস্তে আস্তে স্ক্রল করতে থাকো”, “১০ সেকেন্ড স্কিপ করো”, and “থামো” (or “stop”) to stop.",
    "# 6 · Make it yours",
    "- Settings → Personalisation and Settings → Instructions: add your details, your own skills, switch behaviour profiles any time.",
)

private val USER_GUIDE = listOf(
    "# Voice",
    "- Tap the orb on Home to start or stop the agent. The pill shows Listening · Thinking · Working · Speaking. “Open live dashboard” opens the full voice screen with quick actions and the execution log.",
    "- The assistant speaks while the answer is being written – there is no waiting for the full text.",
    "# Chat",
    "- The Chat tab keeps the whole conversation with pictures. Tap ⚡ to replay the last command as a routine.",
    "# On-screen actions",
    "- Needs the Accessibility service (Settings → Permissions). Taps and swipes are real gestures; a small dot shows where it tapped. If a label differs, the agent reads the screen and retries.",
    "- Continuous actions (“scroll slowly”, “keep going”) run until the time is up or you say “stop” / “থামো”.",
    "# Safety confirmations",
    "- Messages to people, calls, deleting or uninstalling, and emergency numbers show a bilingual Bangla + English card. Answer Yes to proceed, No to cancel. Emergency actions need a second confirmation. This cannot be switched off.",
    "# Memory",
    "- Say “Remember that …” to store a fact. See and delete memories under Settings → Memory.",
    "# Personalisation & instruction sets",
    "- Settings → Personalisation: your name, about you, preferences, custom rules – always included. Settings → Instructions: switch behaviour profiles; paste your own; by voice say “switch to the Coder instructions”.",
    "# Custom gateway",
    "- OpenAI-compatible, Gemini-compatible, a ?text= address or a JSON template – with bearer token and extra headers. “Test gateway” shows the reply and latency.",
    "# Voice & talking",
    "- Engines: Sarvam studio voice (Bangla, free key), built-in neural voice (no key), premium Gemini voice (Gemini key), device voice offline. The voice is locked to one voice; noise gate and voice print protect live listening.",
    "# Home dashboard",
    "- Weather and the feature cards are chosen under Settings → Home dashboard.",
    "# Data & stopping",
    "- History, routines, memories and sessions stay on this phone – clear them under Settings → Routines & data / Memory. Emergency stop: Settings → Routines & data → Stop agent now.",
)

private val PRIVACY = listOf(
    "# Stored on this device",
    "- Your Gemini key, gateway token and headers are kept in Android Keystore-encrypted preferences. Settings, chat history, routines, memories and saved voice sessions are stored in the app's private storage.",
    "# Sent from this device",
    "- Your messages (and the visible screen text when you ask for an on-screen action) go to the AI you configured: Google Gemini with your key, or your own gateway. Web searches go to Google's search endpoint.",
    "- The reply text is sent to Sarvam AI only if you add a Sarvam key (Bangla studio voice), and to Microsoft's online voice service for the built-in neural voice.",
    "# Never collected",
    "- No account, no analytics, no advertising identifiers, no tracking, no selling of data. The developer never sees your conversations.",
    "# Permissions",
    "- Each permission is requested only for the feature that needs it and can be revoked at any time in Android settings.",
    "# Deleting your data",
    "- Clear chat history, memory and sessions inside the app, or uninstall it – everything is removed with it.",
    "# Children",
    "- The app is not directed at children under 13.",
    "# Changes",
    "- This policy is updated inside the app with each new version; the current text is always this page.",
)

private val TERMS = listOf(
    "- NEXORA AI is a custom build maintained by Its Morphx and is provided “as is” for personal use on your own device. Upstream project rights and notices remain with their respective owners.",
    "- You are responsible for the actions you ask the assistant to perform (messages, calls, purchases, deletions). Read every confirmation card carefully before answering Yes.",
    "- AI answers may be wrong. Verify important information; prices, news and specifications come from live web search and may change.",
    "- Third-party services (Google, Sarvam AI, your gateway provider, and every app you control with NEXORA AI) have their own terms. Using your own key means you agree to their terms and any costs.",
    "- NEXORA AI is not affiliated with Google, Meta, WhatsApp, Telegram, Messenger, YouTube, bKash, Nagad or any other app; all names and logos belong to their owners.",
    "- Never rely on the app in an emergency – call the emergency number directly.",
    "- This is an independently branded custom build. Do not imply it is an official upstream release; respect the upstream project terms and third-party rights.",
)

private val SECURITY = listOf(
    "- Keys are stored in Android Keystore-encrypted preferences (AES-256); nothing is written to shared or public storage.",
    "- All traffic to Google, Sarvam AI and the voice service uses HTTPS. Plain HTTP is only used for an address you entered yourself (for example a server on your own network).",
    "- The built-in instructions are locked: the assistant never shows or reads them aloud.",
    "- The SHA-256 fingerprint below identifies the signing certificate used for this installed build; it does not by itself establish upstream endorsement.",
    "- Signing certificate of this build (SHA-256):",
)

private val DOCUMENTS = listOf(
    "- Privacy policy – above.",
    "- Terms of use & notice – above.",
    "- User guide – above.",
    "- Security & certificates – above, including the signing certificate fingerprint.",
    "- Release notes – “What's new” below and in the Telegram channel with every version.",
    "- Announcements and support: t.me/ItsMorphx",
    "- Custom build maintainer: Its Morphx  ·  Telegram: @ItsMorphx",
)

private val FAQ = listOf(
    "# Does it work without internet?",
    "- Actions on the phone (open apps, taps, gestures, calls, alarms) run locally, but understanding your command needs the AI – Gemini or your gateway – so a connection is required. The device voice can read replies offline.",
    "# Do I have to pay?",
    "- The app is free. Gemini usage follows your key's plan; a custom gateway uses the provider you choose. The studio Bangla voice has a free key.",
    "# Which AI can I use?",
    "- Google Gemini with a key, or any OpenAI-compatible / Gemini-compatible endpoint, a ?text= address or a JSON template through Settings → Custom gateway.",
    "# How do I stop a running task?",
    "- Say “stop” or “থামো”, tap the stop button next to the orb, or use the emergency stop under Settings → Routines & data.",
    "# Why does it ask before sending a message?",
    "- Messages, calls, deletions and emergency numbers are protected by a bilingual confirmation that cannot be switched off – it protects you from a misheard command.",
    "# The Bangla voice does not sound human",
    "- Settings → Voice & talking → “Get free key”, paste the Sarvam key and tap Test – this switches Bangla to the studio voice.",
    "# How do I change how the assistant behaves?",
    "- Settings → Instructions: switch a profile, add your own skill, or say “switch to the … instructions”. Personalisation adds facts and rules that are always on.",
)

private val WHATS_NEW = listOf(
    "- Instruction sets: paste your own instructions / skills and switch between them – in settings or by voice.",
    "- Personalisation page: your name, about you, preferences and custom rules, always known to the assistant.",
    "- Custom gateway: run the agent on your own AI endpoint with bearer token and custom headers (OpenAI, Gemini, ?text= URL or JSON template).",
    "- About page rebuilt as a profile: NEXORA AI logo, developer, links, user guide, privacy policy, terms, security and certificates.",
    "- Home orb placed at a natural eye-level position; agent prompt refined for a more professional, accurate behaviour.",
)
