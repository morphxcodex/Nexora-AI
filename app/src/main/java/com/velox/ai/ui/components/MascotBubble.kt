package com.velox.ai.ui.components

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import coil.decode.ImageDecoderDecoder
import coil.decode.GifDecoder
import coil.request.ImageRequest
import com.velox.ai.service.MascotButton
import com.velox.ai.service.MascotFaceView
import com.velox.ai.service.MascotStyle
import com.velox.ai.service.Mood
import com.velox.ai.ui.theme.VeloxTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The agent's animated face as a Compose widget – same drawn character as the system-wide
 * overlay ([MascotFaceView]) or the user's custom image / GIF. [level] (0..1) is the voice
 * loudness that drives the mouth and the "beat" while talking.
 */
@Composable
fun MascotFace(
    mood: Mood,
    level: Float,
    faceColor: Int,
    accentColor: Int,
    opacity: Float,
    modifier: Modifier = Modifier,
    customPath: String? = null,
    customIsVideo: Boolean = false,
) {
    val context = LocalContext.current
    if (!customPath.isNullOrBlank() && File(customPath).exists()) {
        val beat = 1f + level * 0.08f
        val pose = modifier
            .graphicsLayer { scaleX = beat; scaleY = beat; rotationZ = when (mood) { Mood.THINK -> -8f; Mood.SAD, Mood.CRY -> -5f; Mood.HAPPY, Mood.LAUGH -> 6f; else -> 0f } }
            .alpha(opacity.coerceIn(0f, 1f))
        if (customIsVideo) {
            // Looping, muted video clipped to the circle by [CircleVideoView] itself.
            AndroidView(
                modifier = pose.clip(CircleShape),
                factory = { ctx -> com.velox.ai.service.CircleVideoView(ctx).apply { setVideoPath(customPath) } },
                update = { it.resume() },
            )
            return
        }
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(File(customPath))
                .decoderFactory(if (android.os.Build.VERSION.SDK_INT >= 28) ImageDecoderDecoder.Factory() else GifDecoder.Factory())
                .build(),
            contentDescription = "Assistant",
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,   // fills the circle
            modifier = pose,
        )
        return
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx -> MascotFaceView(ctx).apply { this.faceColor = faceColor; this.accentColor = accentColor; this.mood = mood; this.alpha = opacity } },
        update = { v -> v.faceColor = faceColor; v.accentColor = accentColor; v.mood = mood; v.level = level; v.alpha = opacity },
    )
}

/** Where the floating face may be: free, or tucked into a screen edge. */
private enum class Dock { FREE, LEFT, RIGHT }

/**
 * The in-app **speaking bubble**: a small animated face that appears while the assistant is
 * thinking, acting or talking (and the system-wide overlay is not active). It can be dragged
 * anywhere; dropped on a screen edge it snaps there (fully visible) and gives a little bounce now and then until tapped. Tapping it opens a fan
 * of controls – × on top (stop), Home (minimise the app), Mic / Open app when enabled, and a
 * collapse button at the bottom.
 */
@Composable
fun FloatingMascotBubble(
    visible: Boolean,
    mood: Mood,
    level: Float,
    faceColor: Int,
    accentColor: Int,
    opacity: Float,
    scale: Float,
    customPath: String?,
    customIsVideo: Boolean = false,
    buttons: Set<String>,
    edgePeek: Boolean,
    onClose: () -> Unit,
    onMic: (() -> Unit)?,
    onOpenApp: (() -> Unit)?,
) {
    if (!visible) return
    val context = LocalContext.current
    val density = LocalDensity.current
    val ext = VeloxTheme.extended
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val facePx = with(density) { (92.dp * scale).toPx() }
        val screenW = with(density) { maxWidth.toPx() }
        val screenH = with(density) { maxHeight.toPx() }
        val margin = with(density) { 12.dp.toPx() }
        val u = with(density) { 1.dp.toPx() }                     // px per dp

        var rawX by rememberSaveable { mutableFloatStateOf(Float.MIN_VALUE) }
        var rawY by rememberSaveable { mutableFloatStateOf(Float.MIN_VALUE) }
        // always fully on the screen – the drag range never lets the face hang half off an edge.
        val minX = margin
        val maxX = (screenW - facePx - margin).coerceAtLeast(minX)
        if (rawX == Float.MIN_VALUE) { rawX = maxX; rawY = screenH * 0.3f }
        var dock by rememberSaveable { mutableStateOf(Dock.FREE) }
        var peek by remember { mutableStateOf(false) }
        var expanded by remember { mutableStateOf(false) }
        val squash = remember { Animatable(1f) }
        var stretchK by remember { mutableFloatStateOf(1f) }       // live stretch along the drag (1 = none)
        val stretchAnim = remember { Animatable(1f) }

        // periodic "peek" while tucked into an edge
        LaunchedEffect(dock, edgePeek) {
            while (dock != Dock.FREE && edgePeek) {
                delay(4_200)
                peek = true; delay(600); peek = false
            }
        }
        BackHandler(enabled = expanded) { expanded = false }

        // snapped to an edge = fully visible at the edge; "peek" is a little bounce, never half hiding.
        fun dockedX(d: Dock): Int {
            val base = when (d) { Dock.LEFT -> margin; Dock.RIGHT -> screenW - facePx - margin; Dock.FREE -> 0f }
            return base.roundToInt()
        }
        val targetX = if (dock == Dock.FREE) rawX.roundToInt() else dockedX(dock)
        val targetY = rawY.roundToInt()
        val x by animateFloatAsState(targetX.toFloat(), spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.8f), label = "mx")
        val y by animateFloatAsState(targetY.toFloat(), spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.8f), label = "my")

        // draggable anywhere – down to the very bottom of the screen – and it stays there.
        fun clampY(v: Float) = com.velox.ai.service.OrbLayout.clampY(v.toInt(), screenH.toInt(), facePx.toInt(), u).toFloat()

        fun onTap() {
            scope.launch {
                squash.animateTo(0.86f, tween(80))
                squash.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium))
            }
            if (dock != Dock.FREE) { dock = Dock.FREE; peek = false; return }
            expanded = !expanded
        }

        fun settle() {
            val threshold = facePx * 0.6f
            val nearLeft = rawX - minX < threshold
            val nearRight = maxX - rawX < threshold
            if (edgePeek && nearLeft) dock = Dock.LEFT else if (edgePeek && nearRight) dock = Dock.RIGHT else dock = Dock.FREE
        }

        val controlList = remember(buttons) {
            buildList {
                add("close")
                if (MascotButton.HOME.id in buttons) add(MascotButton.HOME.id)
                if (MascotButton.APP.id in buttons && onOpenApp != null) add(MascotButton.APP.id)
                if (MascotButton.MIC.id in buttons && onMic != null) add(MascotButton.MIC.id)
                add("collapse")
            }
        }

        // ── controls (drawn first so the face sits above them) ──
        // one tidy column next to the face (same geometry as the system-wide face), × on top, collapse below.
        val sideButtons = controlList.filter { it != "close" && it != "collapse" }
        val onLeft = x + facePx / 2 < screenW / 2
        val column = com.velox.ai.service.OrbLayout.buttonPositions(
            facePx, u, onLeft,
            sideButtons.map { id -> MascotButton.entries.firstOrNull { it.id == id } ?: MascotButton.MIC },
        ).associate { it.first.id to it.second }
        val side = if (onLeft) 1 else -1
        val stackX = side * (facePx / 2f + com.velox.ai.service.OrbLayout.SIDE_GAP_DP * u)
        val topGap = facePx / 2f + com.velox.ai.service.OrbLayout.TOP_GAP_DP * u
        // × goes below the face when the face sits at the very top (otherwise it would be cut by the screen edge)
        val stopBelow = com.velox.ai.service.OrbLayout.stopWouldClip(y.toInt(), facePx, u)
        controlList.forEachIndexed { index, id ->
            val pos = when (id) {
                "close" -> com.velox.ai.service.OrbLayout.Pos(0f, if (stopBelow) topGap else -topGap)
                "collapse" -> com.velox.ai.service.OrbLayout.Pos(0f, if (stopBelow) -topGap else topGap)
                else -> column[id] ?: com.velox.ai.service.OrbLayout.Pos(stackX, 0f)
            }
            val cx = x + facePx / 2 + pos.cx
            val cy = y + facePx / 2 + pos.cy
            val size = 44.dp
            key(id) {
                AnimatedVisibility(
                    visible = expanded,
                    enter = scaleIn(spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.3f) + fadeIn(tween(160, delayMillis = index * 30)),
                    exit = scaleOut(tween(120)) + fadeOut(tween(100)),
                    modifier = Modifier
                        .offset { IntOffset((cx - with(density) { size.toPx() } / 2).roundToInt(), (cy - with(density) { size.toPx() } / 2).roundToInt()) }
                        .zIndex(2f),
                ) {
                    val (icon, label) = when (id) {
                        "close" -> Icons.Rounded.Close to "Stop"
                        "collapse" -> Icons.Rounded.ExpandLess to "Collapse"
                        MascotButton.HOME.id -> Icons.Rounded.Home to "Home"
                        MascotButton.APP.id -> Icons.Rounded.Smartphone to "Open app"
                        else -> Icons.Rounded.Mic to "Microphone"
                    }
                    GlassIconButton(
                        icon,
                        onClick = {
                            expanded = false
                            when (id) {
                                "close" -> onClose()
                                "collapse" -> Unit
                                MascotButton.HOME.id -> runCatching { context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                MascotButton.APP.id -> onOpenApp?.invoke()
                                else -> onMic?.invoke()
                            }
                        },
                        size = size,
                        activeTint = if (id == "close") ext.rose else ext.accent,
                        contentDescription = label,
                    )
                }
            }
        }

        // ── the face ──
        val faceModifier = Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .zIndex(3f)
            .size(with(density) { facePx.toDp() })
            .graphicsLayer {
                val nudge = if (peek && dock != Dock.FREE) 1.07f else 1f
                scaleX = squash.value * stretchK * nudge
                scaleY = squash.value / stretchK * nudge
            }
            .shadow(10.dp, CircleShape, spotColor = Color(faceColor).copy(alpha = 0.5f))
            .clip(CircleShape)
            .background(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.18f * opacity), Color.Transparent)))
            .border(1.dp, Color.White.copy(alpha = 0.45f * opacity), CircleShape)
            .pointerInput(facePx, screenW, screenH, edgePeek) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var moved = false
                    var last = down.position
                    val startX = rawX; val startY = rawY
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) { if (!moved) onTap(); break }
                        val total = abs(change.position.x - down.position.x) + abs(change.position.y - down.position.y)
                        if (!moved && total > viewConfiguration.touchSlop) {
                            moved = true
                            if (expanded) expanded = false
                            if (dock != Dock.FREE) dock = Dock.FREE
                        }
                        if (moved) {
                            rawX = (startX + change.position.x - down.position.x).coerceIn(minX, maxX)
                            rawY = clampY(startY + change.position.y - down.position.y)
                            // jelly: stretch along the drag direction, release when slow
                            val vx = change.position.x - last.x; val vy = change.position.y - last.y
                            val v = kotlin.math.sqrt(vx * vx + vy * vy)
                            stretchK = 1f + (v / 40f).coerceIn(0f, 0.22f)
                        }
                        last = change.position
                        change.consume()
                    }
                    if (moved) {
                        settle()
                        scope.launch { stretchAnim.snapTo(stretchK); stretchAnim.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = Spring.StiffnessMediumLow)) { stretchK = value } }
                    }
                }
            }
        MascotFace(mood, level, faceColor, accentColor, opacity, faceModifier, customPath, customIsVideo)
    }
}

/** Compact face used inside a chat / response bubble: it talks while the reply is read aloud. */
@Composable
fun InlineMascotFace(
    mood: Mood,
    level: Float,
    faceColor: Int,
    accentColor: Int,
    size: Dp = 36.dp,
    onClick: (() -> Unit)? = null,
) {
    val bounce = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val mod = if (onClick != null) Modifier
        .size(size)
        .clip(CircleShape)
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown()
                val up = waitForUpOrCancellation()
                if (up != null) {
                    scope.launch { bounce.animateTo(0.84f, tween(70)); bounce.animateTo(1f, spring(dampingRatio = 0.4f)) }
                    onClick()
                }
            }
        }
    else Modifier.size(size)
    MascotFace(mood, level, faceColor, accentColor, 1f, mod.graphicsLayer { scaleX = bounce.value; scaleY = bounce.value })
}

/** Two-step safety confirmation card shown while a sensitive action waits for the user's answer. */
@Composable
fun ConfirmCard(title: String, question: String, stage: Int, detail: String? = null, onYes: () -> Unit, onNo: () -> Unit, modifier: Modifier = Modifier) {
    val ext = VeloxTheme.extended
    Row(
        modifier
            .widthIn(max = 380.dp)
            .shadow(16.dp, RoundedCornerShape(20.dp), spotColor = ext.amber.copy(alpha = 0.35f))
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.97f), ext.glassAlt.copy(alpha = 0.95f))))
            .border(1.dp, ext.amber.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InlineMascotFace(if (stage <= 1) Mood.SURPRISED else Mood.THINK, 0f, ext.accent.toArgb(), ext.accentAlt.toArgb(), size = 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            // header + title are bilingual on purpose: the user reads Bangla, the second line keeps the meaning unambiguous
            Text(
                if (stage <= 1) "অনুমতি দিন · Confirm · ১/২" else "শেষ যাচাই · Final check · ২/২",
                style = MaterialTheme.typography.labelSmall, color = ext.amber, fontWeight = FontWeight.SemiBold,
            )
            Text(title, style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(question, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 3, fontWeight = FontWeight.Medium)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = ext.textSecondary, maxLines = 3)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                GlassChip(if (stage <= 1) "হ্যাঁ, করো · Yes" else "হ্যাঁ, নিশ্চিত · Yes, sure", onClick = onYes, selected = true)
                GlassChip("না, বাদ দাও · No", onClick = onNo)
            }
        }
    }
}
