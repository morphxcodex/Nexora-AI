package com.velox.ai.ui.home

import androidx.compose.ui.geometry.Offset
import androidx.compose.animation.togetherWith
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.expandVertically
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedContent
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Thunderstorm
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.Umbrella
import androidx.compose.material.icons.rounded.WbCloudy
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.velox.ai.data.local.WorkflowEntity
import com.velox.ai.data.prefs.HomeCard
import com.velox.ai.data.weather.WeatherKind
import com.velox.ai.ui.components.AudioReactiveOrb
import com.velox.ai.ui.components.GlassCard
import com.velox.ai.ui.components.GlassIconButton
import com.velox.ai.ui.components.GradientButton
import com.velox.ai.ui.components.PulsingDot
import com.velox.ai.ui.theme.VeloxTheme
import java.util.Locale

/** Static description of a feature card (label, caption, icon). */
private data class CardSpec(val id: String, val label: String, val subtitle: String, val icon: ImageVector)

private val CARD_SPECS = listOf(
    CardSpec(HomeCard.SCREEN, "Screen", "Read the screen", Icons.Rounded.PhoneAndroid),
    CardSpec(HomeCard.CHAT, "Chat", "Smart chat", Icons.Rounded.ChatBubbleOutline),
    CardSpec(HomeCard.LANGUAGE, "Language", "Bangla · English", Icons.Rounded.Translate),
    CardSpec(HomeCard.ROUTINES, "Routines", "Saved routines", Icons.Rounded.Repeat),
    CardSpec(HomeCard.BATTERY, "Battery", "Device status", Icons.Rounded.BatteryChargingFull),
    CardSpec(HomeCard.FLASHLIGHT, "Flashlight", "Toggle torch", Icons.Rounded.FlashlightOn),
    CardSpec(HomeCard.NOTIFICATIONS, "Alerts", "Recent alerts", Icons.Rounded.Notifications),
    CardSpec(HomeCard.TIMER, "Timer", "5-minute timer", Icons.Rounded.Timer),
    CardSpec(HomeCard.MEMORY, "Memory", "What I remember", Icons.Rounded.Psychology),
)

/**
 * Home dashboard – the glanceable entry point of the agent.
 *
 * Hierarchy (top → bottom): header (chat · shimmering wordmark + greeting · settings) → the
 * free-floating particle orb (tap = power on/off) → status pill (+ stop) → live transcript →
 * live weather card → up to three bouncy feature cards that slide in one after another. The
 * floating glass navigation is drawn by the scaffold, not here.
 */
@Composable
fun HomeScreen(
    onOpenChat: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenVoice: () -> Unit,
    vm: HomeViewModel = hiltViewModel(),
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val listening by vm.listening.collectAsStateWithLifecycle()
    val thinking by vm.thinking.collectAsStateWithLifecycle()
    val executing by vm.executing.collectAsStateWithLifecycle()
    val speaking by vm.speaking.collectAsStateWithLifecycle()
    val transcript by vm.transcript.collectAsStateWithLifecycle()
    val amplitude by vm.amplitude.collectAsStateWithLifecycle()
    val status by vm.statusText.collectAsStateWithLifecycle()
    val weather by vm.weather.collectAsStateWithLifecycle()
    val cardOutput by vm.cardOutput.collectAsStateWithLifecycle()

    val ext = VeloxTheme.extended
    val context = LocalContext.current

    /* Microphone permission is requested only when the user powers the agent on. */
    fun micGranted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.powerOn() }

    val onPowerTap = {
        if (running) vm.powerOff()
        else if (settings.continuousListening && !micGranted()) micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        else vm.powerOn()
    }

    /* Staggered entrance: orb, then pill, then weather, then cards. */
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val orbIn by animateFloatAsState(if (entered) 1f else 0f, spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessLow), label = "orbIn")
    val pillIn by animateFloatAsState(if (entered) 1f else 0f, tween(450, delayMillis = 160, easing = FastOutSlowInEasing), label = "pillIn")
    val weatherIn by animateFloatAsState(if (entered) 1f else 0f, tween(450, delayMillis = 260, easing = FastOutSlowInEasing), label = "weatherIn")

    val statusText = when {
        !running -> "${settings.assistantName.uppercase(Locale.getDefault())} OFF · TAP TO START"
        listening -> "LISTENING…"
        thinking -> "THINKING…"
        executing -> "WORKING…"
        speaking -> "SPEAKING…"
        else -> "${settings.assistantName.uppercase(Locale.getDefault())} ON · TAP TO STOP"
    }
    val pillAccent = when {
        !running -> ext.amber
        listening -> ext.accent
        thinking || executing -> ext.accentAlt
        else -> ext.emerald
    }

    /*
 * the orb sits at a natural eye-level position instead of right under the wordmark. The
 * gap above it is computed from the real height, so a small phone gets a compact gap and a tall
 * phone a generous one – the status pill, hint, weather and cards stay attached below it.
 * (DashboardMetrics): the orb sits a little higher and the block below it – everything
 * except the bottom navigation pill – follows upwards with tighter gaps.
 */
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val orbSize = DashboardMetrics.orbSize(maxHeight.value).dp
        val orbLift = DashboardMetrics.orbLift(maxHeight.value).dp
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(6.dp))

            /* ── Header: shimmering wordmark + greeting (Chat / Settings live in the bottom pill) ── */
            Column(
                Modifier.fillMaxWidth().padding(top = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ShimmerWordmark(name = settings.assistantName.take(12), start = ext.gradientButtonStart, end = ext.gradientButtonEnd)
                Text(
                    HomeViewModel.greeting(settings),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            /* ── Orb: free-floating particle ball (no ring, no container), lifted to eye level ── */
            Spacer(Modifier.height(orbLift))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(orbSize + 4.dp)
                    .graphicsLayer {
                        val s = 0.6f + 0.4f * orbIn
                        scaleX = s; scaleY = s
                        alpha = orbIn
                    },
                contentAlignment = Alignment.Center,
            ) {
                AudioReactiveOrb(
                    amplitude = amplitude,
                    isActive = running && (listening || thinking || executing || speaking),
                    isThinking = thinking,
                    speaking = speaking,                       // beat with the voice while talking
                    modifier = Modifier
                        .size(orbSize)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onPowerTap),
                )
            }

            /* ── Status pill + stop ── */
            Row(
                Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = pillIn; translationY = (1f - pillIn) * 18.dp.toPx() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                StatusPill(text = statusText, active = running, accent = pillAccent, onClick = onPowerTap)
                AnimatedVisibility(visible = running, enter = fadeIn() + scaleIn(spring(dampingRatio = 0.6f)) + slideInVertically { it / 2 }) {
                    Row {
                        Spacer(Modifier.width(10.dp))
                        GlassIconButton(
                            icon = Icons.Rounded.Stop,
                            onClick = { vm.powerOff() },
                            size = 44.dp,
                            shape = CircleShape,
                            active = true,
                            activeTint = ext.rose,
                            contentDescription = "Stop agent",
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            AnimatedContent(
                targetState = if (running) (transcript.ifBlank { status.ifBlank { "Tap the orb to stop" } }) else "Tap the orb or the mic to power on",
                transitionSpec = { (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 6 }).togetherWith(fadeOut(tween(160))) },
                label = "homeHint",
            ) { hint ->
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (running && transcript.isNotBlank()) ext.textPrimary else ext.textSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
            }
            AnimatedVisibility(visible = running, enter = fadeIn(tween(300)) + expandVertically(), exit = fadeOut(tween(200)) + shrinkVertically()) {
                Text(
                    "Open live dashboard ›",
                    style = MaterialTheme.typography.labelMedium,
                    color = ext.accentAlt,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onOpenVoice)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }

            Spacer(Modifier.height(DashboardMetrics.BEFORE_WEATHER_DP.dp))

            /* ── Live weather ── */
            Box(
                Modifier.fillMaxWidth().graphicsLayer {
                    alpha = weatherIn
                    translationY = (1f - weatherIn) * 24.dp.toPx()
                },
            ) {
                WeatherCard(state = weather, celsius = settings.weatherCelsius, onTap = { vm.refreshWeather() })
            }

            Spacer(Modifier.height(DashboardMetrics.BEFORE_CARDS_DP.dp))

            /* ── Feature cards (up to 3, user-configurable in Settings) – slide in one by one ── */
            val specs = CARD_SPECS.filter { spec -> settings.homeCards.any { it == spec.id } }.take(HomeCard.MAX_VISIBLE)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                specs.forEachIndexed { index, spec ->
                    FeatureCard(
                        spec = spec,
                        index = index,
                        entered = entered,
                        modifier = Modifier.weight(1f),
                        onClick = { if (spec.id == HomeCard.CHAT) onOpenChat() else vm.runCard(spec.id) },
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }

/* ── Feature-card result dialog ── */
        cardOutput?.let { output ->
            OutputDialog(output = output, onDismiss = { vm.dismissOutput() }, onRunRoutine = { vm.runRoutine(it); onOpenVoice() })
        }
    }
}

/* ───────────────────────────── pieces ───────────────────────────── */

/** Pill under the orb: "VELOX OFF · TAP TO START" / "LISTENING…" – tap powers the agent on/off. */
@Composable
private fun StatusPill(text: String, active: Boolean, accent: Color, onClick: () -> Unit) {
    val ext = VeloxTheme.extended
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium), label = "pillScale")
    // colour (fill + rim + text) glides between amber → violet → emerald as the state changes
    val fillActive by animateColorAsState(accent.copy(alpha = if (ext.dark) 0.22f else 0.16f), tween(400), label = "pillFill")
    val rimActive by animateColorAsState(accent.copy(alpha = 0.65f), tween(400), label = "pillRim")
    val textActive by animateColorAsState(accent, tween(400), label = "pillText")
    val fill = if (active) fillActive else if (ext.dark) ext.glass.copy(alpha = 0.95f) else Color.White.copy(alpha = 0.9f)
    val rim = if (active) rimActive else if (ext.dark) ext.accent.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.95f)
    Row(
        Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(if (ext.dark) 14.dp else 12.dp, RoundedCornerShape(50), spotColor = accent.copy(alpha = if (ext.dark) 0.5f else 0.0f), ambientColor = ext.glowA.copy(alpha = if (ext.dark) 0f else 0.5f))
            .clip(RoundedCornerShape(50))
            .background(fill)
            .drawBehind { drawRoundRect(color = rim, cornerRadius = CornerRadius(size.minDimension / 2f), style = Stroke(width = 1.dp.toPx())) }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // mic icon (off) cross-fades into a pulsing dot (on)
        AnimatedContent(targetState = active, transitionSpec = { (fadeIn(tween(220)) + scaleIn()).togetherWith(fadeOut(tween(160)) + scaleOut()) }, label = "pillIcon") { on ->
            if (on) PulsingDot(color = textActive, size = 9.dp)
            else Icon(Icons.Rounded.Mic, contentDescription = null, tint = ext.textSecondary, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.2.sp,
            color = if (active) textActive else ext.textPrimary,
            maxLines = 1,
        )
    }
}

/** Gradient wordmark with a slow light sweep running across it. */
@Composable
private fun ShimmerWordmark(name: String, start: Color, end: Color) {
    val transition = rememberInfiniteTransition(label = "wordmark")
    val sweep by transition.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(3200, delayMillis = 900, easing = LinearEasing), RepeatMode.Restart),
        label = "sweep",
    )
    val brush = Brush.linearGradient(
        colors = listOf(start, end, Color.White.copy(alpha = 0.85f), end, start),
        start = Offset(-700f + sweep * 1400f, 0f),
        end = Offset(-100f + sweep * 1400f, 120f),
    )
    Text(
        name,
        style = TextStyle(brush = brush, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
        maxLines = 1,
    )
}

/** Live weather: icon · temperature · description · place, humidity & wind. Tap = refresh. */
@Composable
private fun WeatherCard(state: WeatherUi, celsius: Boolean, onTap: () -> Unit) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    GlassCard(onClick = onTap, contentPadding = PaddingValues(16.dp), glow = false) {
        when (state) {
            WeatherUi.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(ext.accentAlt.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = ext.accentAlt)
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("LIVE WEATHER", style = MaterialTheme.typography.labelSmall, color = ext.accentAlt, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("Fetching your forecast…", style = MaterialTheme.typography.bodyMedium, color = ext.textSecondary)
                }
            }

            is WeatherUi.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(ext.amber.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.CloudOff, null, tint = ext.amber, modifier = Modifier.size(24.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("LIVE WEATHER", style = MaterialTheme.typography.labelSmall, color = ext.accentAlt, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(state.message, style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                Text("Tap to retry", style = MaterialTheme.typography.labelSmall, color = ext.accentAlt, fontWeight = FontWeight.SemiBold)
            }

            is WeatherUi.Ready -> {
                val w = state.weather
                val temp = if (celsius) w.temperatureC else w.temperatureC * 9.0 / 5.0 + 32.0
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(56.dp)
                            .shadow(8.dp, CircleShape, spotColor = ext.accentAlt.copy(alpha = if (ext.dark) 0.4f else 0f), ambientColor = ext.glowA.copy(alpha = if (ext.dark) 0f else 0.5f))
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(Color.White.copy(alpha = if (ext.dark) 0.08f else 0.9f), ext.accentAlt.copy(alpha = 0.14f)))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(weatherIcon(w.kind), contentDescription = w.description, tint = weatherTint(w.kind, ext), modifier = Modifier.size(28.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("LIVE WEATHER", style = MaterialTheme.typography.labelSmall, color = ext.accentAlt, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(String.format(Locale.US, "%.0f", temp), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, color = ext.textPrimary)
                            Text("°${if (celsius) "C" else "F"}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = ext.textSecondary, modifier = Modifier.padding(start = 2.dp, bottom = 2.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(w.description, style = MaterialTheme.typography.bodyMedium, color = ext.textSecondary, modifier = Modifier.padding(bottom = 5.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${w.place} · Humidity ${w.humidity}% · Wind ${String.format(Locale.US, "%.0f", w.windKmh)} km/h",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh weather", tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

private fun weatherIcon(kind: WeatherKind): ImageVector = when (kind) {
    WeatherKind.CLEAR_DAY -> Icons.Rounded.WbSunny
    WeatherKind.CLEAR_NIGHT -> Icons.Rounded.NightlightRound
    WeatherKind.PARTLY_DAY -> Icons.Rounded.WbCloudy
    WeatherKind.PARTLY_NIGHT -> Icons.Rounded.WbCloudy
    WeatherKind.CLOUDY -> Icons.Rounded.Cloud
    WeatherKind.FOG -> Icons.Rounded.Air
    WeatherKind.RAIN -> Icons.Rounded.Umbrella
    WeatherKind.SNOW -> Icons.Rounded.AcUnit
    WeatherKind.STORM -> Icons.Rounded.Thunderstorm
}

private fun weatherTint(kind: WeatherKind, ext: com.velox.ai.ui.theme.ExtendedColors): Color = when (kind) {
    WeatherKind.CLEAR_DAY -> ext.amber
    WeatherKind.CLEAR_NIGHT -> ext.accentAlt
    WeatherKind.RAIN, WeatherKind.STORM -> ext.accent
    WeatherKind.SNOW -> ext.accent
    else -> ext.textSecondary
}

/**
 * Square glass tile: icon on a gradient tile, label, one-line caption. Presses down with a spring
 * and slides in with a delay of [index] × 90 ms after the screen appears.
 */
@Composable
private fun FeatureCard(spec: CardSpec, index: Int, entered: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val ext = VeloxTheme.extended
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium), label = "cardPress")
    val inAlpha by animateFloatAsState(if (entered) 1f else 0f, tween(420, delayMillis = 320 + index * 90, easing = FastOutSlowInEasing), label = "cardIn")
    GlassCard(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale * (0.9f + 0.1f * inAlpha)
                scaleY = pressScale * (0.9f + 0.1f * inAlpha)
                alpha = inAlpha
                translationY = (1f - inAlpha) * 28.dp.toPx()
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        cornerRadius = 20.dp,
        glow = false,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column {
            Box(
                Modifier
                    .size(42.dp)
                    .shadow(8.dp, RoundedCornerShape(14.dp), spotColor = ext.accentAlt.copy(alpha = if (ext.dark) 0.5f else 0.25f))
                    .clip(RoundedCornerShape(14.dp))
                    .background(Brush.linearGradient(listOf(ext.accentAlt.copy(alpha = if (ext.dark) 0.30f else 0.18f), ext.accent.copy(alpha = 0.26f)))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(spec.icon, contentDescription = spec.label, tint = ext.accentAlt, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.height(12.dp))
            Text(spec.label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = ext.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(spec.subtitle, style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Result of a feature card: free text, or a list of saved routines with Run buttons. */
@Composable
private fun OutputDialog(output: CardOutput, onDismiss: () -> Unit, onRunRoutine: (WorkflowEntity) -> Unit) {
    val ext = VeloxTheme.extended
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        GlassCard(Modifier.padding(24.dp).fillMaxWidth(), contentPadding = PaddingValues(20.dp)) {
            when (output) {
                is CardOutput.Text -> {
                    Text(output.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = ext.textPrimary)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        output.body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (output.isError) ext.rose else ext.textPrimary,
                        modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    )
                    Spacer(Modifier.height(18.dp))
                    GradientButton(text = "Close", onClick = onDismiss, modifier = Modifier.fillMaxWidth(), height = 48.dp)
                }

                is CardOutput.Routines -> {
                    Text("Saved routines", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = ext.textPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text("Tap a routine to replay its steps with the agent.", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
                    Spacer(Modifier.height(10.dp))
                    LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(output.items, key = { it.id }) { routine ->
                            RoutineRow(routine, onClick = { onRunRoutine(routine) })
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    GradientButton(text = "Close", onClick = onDismiss, modifier = Modifier.fillMaxWidth(), height = 48.dp)
                }
            }
        }
    }
}

@Composable
private fun RoutineRow(routine: WorkflowEntity, onClick: () -> Unit) {
    val ext = VeloxTheme.extended
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ext.accentAlt.copy(alpha = if (ext.dark) 0.14f else 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Repeat, null, tint = ext.accentAlt, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(routine.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = ext.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("“${routine.trigger}”", style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text("Run", style = MaterialTheme.typography.labelMedium, color = ext.accentAlt, fontWeight = FontWeight.Bold)
    }
}

