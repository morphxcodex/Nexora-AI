package com.velox.ai.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.velox.ai.ui.theme.VeloxTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.atan2
import kotlinx.coroutines.launch

/** Unit vector on the sphere (pre-computed once with remember). */
private class Particle(val x: Float, val y: Float, val z: Float, val seed: Float)

private const val PARTICLE_COUNT = 640
private const val TWO_PI = (2 * PI).toFloat()

/** Reverse-mode "infinite" animation evaluated from the clock – no animation object, pausable. */
private fun wave(ms: Long, periodMs: Long, from: Float, to: Float, easing: Easing = FastOutSlowInEasing): Float {
    val t = (ms % periodMs).toDouble() / periodMs
    val u = if (t < 0.5) (t * 2).toFloat() else ((1 - t) * 2).toFloat()
    return from + (to - from) * easing.transform(u)
}

/** Fibonacci sphere sampling – evenly spread points, no clumping. */
private fun buildParticles(): Array<Particle> {
    val golden = PI * (3.0 - sqrt(5.0))
    return Array(PARTICLE_COUNT) { i ->
        val t = (i + 0.5f) / PARTICLE_COUNT
        val y = 1f - 2f * t                              // 1 … -1 (top → bottom)
        val r = sqrt((1f - y * y).toDouble()).toFloat()  // ring radius at this latitude
        val phi = (i * golden).toFloat()
        Particle(cos(phi) * r, y, sin(phi) * r, (i % 23) / 23f)
    }
}

/**
 * The brand orb: a free-floating sphere of ~760 glowing particles (Fibonacci distribution) that
 * fills its box – no ring, no container, no border – and spins on its own. Drag it with a finger
 * to roll it a full 360° on both axes; on release it keeps spinning with the fling's momentum and
 * then eases back into its idle rotation. While the agent listens the ball swells with the
 * microphone level (and spins a little faster); while it thinks a wave travels around the sphere
 * and sparks orbit it. Back particles are small, dim and deep violet; front ones are larger,
 * bright lavender with white-hot glints, so the cloud reads as one solid, lit ball.
 *
 * efficiency: ONE frame clock drives the spin, the wobble, the pulse and the phase (the six
 * infinite transitions are gone); it runs at 60 fps while alive, ~30 fps at rest and pauses
 * completely while the app is in the background. Brushes are cached per size, particles are drawn
 * through one reused Paint on the native canvas (no per-particle allocations) – no GC churn.
 *
 * "3D jelly": the ball is a soft body – pressing squashes it, dragging stretches it along the
 * pull direction – anchored on the trailing side so the ball visibly extends *toward* the finger –
 * and releasing lets it snap back with an elastic overshoot (jelly). While the assistant speaks it
 * rises and falls with the voice ("beat") and breathes; without a live level (text-to-speech) a
 * syllable-like beat is synthesised so the ball always moves while talking.
 *
 * @param amplitude normalised 0..1 mic / voice level (from the recogniser's RMS callback)
 * @param isActive  true while listening / thinking / executing / speaking
 * @param isThinking adds a travelling wave around the equator while Gemini is working
 * @param speaking   true while the assistant talks → the ball beats up and down with the voice
 */
@Composable
fun AudioReactiveOrb(
    amplitude: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    isThinking: Boolean = false,
    speaking: Boolean = false,
) {
    val ext = VeloxTheme.extended
    val particles = remember { buildParticles() }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    /* ── soft-body jelly: squash on press, stretch along the drag, elastic snap-back ── */
    val jellyX = remember { Animatable(1f) }
    val jellyY = remember { Animatable(1f) }
    var jellyAngle by remember { mutableFloatStateOf(0f) }
    var stretchK by remember { mutableFloatStateOf(0f) }         // live stretch while dragging (0..0.24)
    var jellyActive by remember { mutableStateOf(false) }       // true from press/drag until the wobble has settled
    var pullX by remember { mutableFloatStateOf(0f) }            // smoothed unit vector of the pull (screen space, y down)
    var pullY by remember { mutableFloatStateOf(0f) }
    fun jellyBack() {
        val sx = 1f + stretchK; val sy = 1f - stretchK * 0.6f
        stretchK = 0f
        scope.launch { jellyX.snapTo(sx); jellyX.animateTo(1f, spring(dampingRatio = 0.32f, stiffness = Spring.StiffnessMediumLow)) }
        scope.launch {
            jellyY.snapTo(sy); jellyY.animateTo(1f, spring(dampingRatio = 0.32f, stiffness = Spring.StiffnessMediumLow))
            jellyActive = false
        }
    }
    val pressModifier = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            jellyActive = true; pullX = 0f; pullY = 0f
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            scope.launch { jellyX.animateTo(0.9f, tween(90)) }
            scope.launch { jellyY.animateTo(1.1f, tween(90)) }
            jellyAngle = 90f
            waitForUpOrCancellation()
            jellyBack()
        }
    }

    /* ── user-driven rotation (drag) + momentum, driven by the frame clock ── */
    val angleY = remember { mutableFloatStateOf(0f) }          // unbounded spin around the vertical axis
    val angleX = remember { mutableFloatStateOf(0f) }          // tilt, clamped so the ball never flips over
    var fling by remember { mutableFloatStateOf(0f) }          // deg/s left over from the last drag
    var dragging by remember { mutableStateOf(false) }
    var lastDragNanos by remember { mutableLongStateOf(0L) }
    val autoSpeed by animateFloatAsState(
        targetValue = when { dragging -> 0f; isActive -> 40f; else -> 14f },
        animationSpec = tween(900, easing = FastOutSlowInEasing),
        label = "autoSpin",
    )
    // Idle wobble / pulse / float / phase – computed from the clock in the loop below.
    var wobbleX by remember { mutableFloatStateOf(0f) }
    var wobbleZ by remember { mutableFloatStateOf(0f) }
    var pulse by remember { mutableFloatStateOf(1f) }
    var floatY by remember { mutableFloatStateOf(0f) }
    var phase by remember { mutableFloatStateOf(0f) }
    var sparkPhase by remember { mutableFloatStateOf(0f) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        var last = 0L
        var t0 = -1L
        var skip = false
        while (true) {
            if (!lifecycleState.isAtLeast(Lifecycle.State.STARTED)) { delay(400); last = 0; skip = false; continue }   // background: nothing to animate
            val now = withFrameNanos { it }
            if (t0 < 0) t0 = now
            val dt = if (last == 0L) 16f else ((now - last) / 1_000_000_000f).coerceIn(0f, 0.1f)
            last = now
            val alive = isActive || speaking || dragging || jellyActive || abs(fling) > 2f
            if (!alive) {                                   // at rest: every other frame (~30 fps) is plenty
                skip = !skip
                if (skip) continue
            }
            if (!dragging) {
                angleY.floatValue = (angleY.floatValue + (autoSpeed + fling) * dt) % 360f
                fling = if (abs(fling) > 2f) fling * exp(-3.4f * dt) else 0f
            }
            val ms = (now - t0) / 1_000_000L
            wobbleX = wave(ms, 14_000L, -9f, 9f)
            wobbleZ = wave(ms, 22_000L, -5f, 5f)
            pulse = wave(ms, 4_800L, 0.975f, 1.025f)
            floatY = wave(ms, 10_400L, -1f, 1f)
            phase = ((ms % 3_800L) / 3_800f) * TWO_PI
            sparkPhase = ((ms % 6_500L) / 6_500f) * TWO_PI
        }
    }
    val dragModifier = Modifier.pointerInput(Unit) {
        detectDragGestures(
            onDragStart = {
                dragging = true; jellyActive = true; fling = 0f; lastDragNanos = System.nanoTime()
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            },
            onDragEnd = { dragging = false; jellyBack() },
            onDragCancel = { dragging = false; jellyBack() },
        ) { change, drag ->
            change.consume()
            val now = System.nanoTime()
            val dt = ((now - lastDragNanos) / 1_000_000_000f).coerceAtLeast(0.008f)
            lastDragNanos = now
            val degY = drag.x * 0.45f
            angleY.floatValue = (angleY.floatValue + degY) % 360f
            angleX.floatValue = (angleX.floatValue - drag.y * 0.45f).coerceIn(-72f, 72f)
            fling = ((fling * 0.5f) + (degY / dt) * 0.5f).coerceIn(-900f, 900f)
            // stretch along the direction of travel – the faster the finger, the longer the ball
            val len = sqrt(drag.x * drag.x + drag.y * drag.y)
            if (len > 0.5f) {                                     // smooth the pull direction (no jitter)
                pullX += (drag.x / len - pullX) * 0.35f
                pullY += (drag.y / len - pullY) * 0.35f
                val pl = sqrt(pullX * pullX + pullY * pullY)
                if (pl > 0.01f) { pullX /= pl; pullY /= pl }
                jellyAngle = Math.toDegrees(atan2(pullY, pullX).toDouble()).toFloat()
            }
            val speed = len / dt
            stretchK = stretchK * 0.6f + (speed / 7000f).coerceIn(0f, 0.26f) * 0.4f
        }
    }

    /* ── speaking beat: the ball rises with the voice and falls back, breathing as it goes.
       Text-to-speech has no microphone level, so a syllable-like level is synthesised then. ── */
    val talkLevel = remember { Animatable(0f) }
    LaunchedEffect(speaking) {
        if (!speaking) { talkLevel.animateTo(0f, tween(220)); return@LaunchedEffect }
        while (true) {
            val rest = (0.18f + (0..100).random() / 100f * 0.22f)
            val peak = (0.55f + (0..100).random() / 100f * 0.45f)
            talkLevel.animateTo(peak, tween(70 + (0..50).random()))
            talkLevel.animateTo(rest, tween(60 + (0..60).random()))
            if ((0..100).random() < 22) kotlinx.coroutines.delay((90L..250L).random())   // word gaps
        }
    }
    val live = amplitude.coerceIn(0f, 1f)
    val level = if (speaking && live < 0.05f) talkLevel.value else live

    val beatY by animateFloatAsState(
        targetValue = if (speaking) -(6f + level * 18f) else 0f,   // dp
        animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMedium),
        label = "speakBeat",
    )
    val breath by animateFloatAsState(
        targetValue = if (speaking) 1f + level * 0.06f else 1f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium),
        label = "speakBreath",
    )

    val scale by animateFloatAsState(
        targetValue = if (isActive) 1f + live * 0.14f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "orbScale",
    )
    // one Paint for all particles – colour changes per particle, nothing is allocated per frame
    val particlePaint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }

    Spacer(
        modifier
            .then(pressModifier)
            .then(dragModifier)
            .graphicsLayer {
                val k = if (dragging) stretchK else 0f
                val ang = if (jellyActive) jellyAngle else 0f      // stretch axis = pull direction …
                rotationZ = ang
                // Anchor the TRAILING side while pulled: the far end stays, the ball extends toward the finger.
                val rad = Math.toRadians(ang.toDouble())
                val anchored = jellyActive && (abs(pullX) + abs(pullY)) > 0.01f     // stays until the wobble settles
                val ox = if (anchored) (0.5f - 0.30f * cos(rad)).toFloat() else 0.5f
                val oy = if (anchored) (0.5f - 0.30f * sin(rad)).toFloat() else 0.62f   // press: feet on the ground
                transformOrigin = TransformOrigin(ox, oy)
                scaleX = scale * pulse * (1f + k) * jellyX.value * breath
                scaleY = scale * pulse * (1f - k * 0.6f) * jellyY.value * breath
                translationY = floatY * 6.dp.toPx() + beatY.dp.toPx()
            }
            // … and the inner layer turns the content back, so the ball stretches without spinning
            .graphicsLayer {
                val ang = if (jellyActive) jellyAngle else 0f
                rotationZ = -ang
                val rad = Math.toRadians(ang.toDouble())
                transformOrigin = if (jellyActive && (abs(pullX) + abs(pullY)) > 0.01f) TransformOrigin((0.5f - 0.30f * cos(rad)).toFloat(), (0.5f - 0.30f * sin(rad)).toFloat())
                else TransformOrigin(0.5f, 0.62f)
            }
            .drawWithCache {
        val center = Offset(size.width / 2f, size.height / 2f)
        val half = size.minDimension / 2f
        val radius = half * 0.80f
        val activeDraw = isActive || speaking                // state read → brushes rebuilt when it flips
        // ── cached brushes: rebuilt only when the size / theme / active state changes ──
        val haloBrush = Brush.radialGradient(
            colors = listOf(
                ext.particleB.copy(alpha = if (activeDraw) 0.40f else 0.24f),
                ext.particleA.copy(alpha = if (activeDraw) 0.14f else 0.08f),
                Color.Transparent,
            ),
            center = center, radius = half * 0.98f,
        )
        val bodyBrush = Brush.radialGradient(
            colors = listOf(
                Color.White.copy(alpha = if (ext.dark) 0.14f else 0.50f),
                ext.particleB.copy(alpha = if (ext.dark) 0.10f else 0.18f),
                ext.particleA.copy(alpha = if (ext.dark) 0.12f else 0.08f),
                Color.Transparent,
            ),
            center = Offset(center.x - radius * 0.28f, center.y - radius * 0.34f), radius = radius * 1.06f,
        )
        val bounceC = Offset(center.x + radius * 0.52f, center.y + radius * 0.56f)
        val bounceBrush = Brush.radialGradient(
            colors = listOf(Color.Transparent, ext.particleB.copy(alpha = if (ext.dark) 0.16f else 0.20f), Color.Transparent),
            center = bounceC, radius = radius * 0.70f,
        )
        val sparkBrushB = Brush.radialGradient(colors = listOf(ext.particleB, Color.Transparent), center = Offset.Zero, radius = radius * 0.11f)
        val sparkBrushW = Brush.radialGradient(colors = listOf(Color.White, Color.Transparent), center = Offset.Zero, radius = radius * 0.11f)
        val hiC = Offset(center.x - radius * 0.34f, center.y - radius * 0.40f)
        val hiBrush = Brush.radialGradient(
            colors = listOf(Color.White.copy(alpha = if (ext.dark) 0.20f else 0.60f), Color.Transparent),
            center = hiC, radius = radius * 0.50f,
        )
        onDrawBehind {
        val amp = if (speaking) maxOf(level, live) else live
        val active = activeDraw                            // talking counts as "alive" too
        val energy = if (active) 0.45f + amp * 0.55f else 0.16f
        val activeAlpha = if (active) 1f else 0.78f

        /* 1 ─ soft halo behind the ball (brand glow, fades out well inside the canvas – no edge) */
        drawCircle(brush = haloBrush, radius = half * 0.98f, center = center)

        /* 2 ─ glass sphere body (lit from the top-left) – everything fades to transparent, so the
               cloud reads as one solid lit ball with no rim, no stroke, no border */
        drawCircle(brush = bodyBrush, radius = radius * 1.06f, center = center)
        // soft lavender bounce light at the bottom-right (volume, kept well inside the sphere)
        drawCircle(brush = bounceBrush, radius = radius * 0.70f, center = bounceC)

        /* 3 ─ the particle sphere */
        val ry = Math.toRadians(angleY.floatValue.toDouble())
        val rx = Math.toRadians((angleX.floatValue + wobbleX).toDouble())
        val rz = Math.toRadians(wobbleZ.toDouble())
        val cosY = cos(ry).toFloat(); val sinY = sin(ry).toFloat()
        val cosX = cos(rx).toFloat(); val sinX = sin(rx).toFloat()
        val cosZ = cos(rz).toFloat(); val sinZ = sin(rz).toFloat()
        val dotBase = radius * 0.0175f
        val paint = particlePaint
        val nc = drawContext.canvas.nativeCanvas

        for (i in particles.indices) {
            val p = particles[i]
            // spin around Y, tilt around X, slow roll around Z
            val x1 = p.x * cosY + p.z * sinY
            val z1 = -p.x * sinY + p.z * cosY
            val y1 = p.y * cosX - z1 * sinX
            val z2 = p.y * sinX + z1 * cosX
            val x3 = x1 * cosZ - y1 * sinZ
            val y3 = x1 * sinZ + y1 * cosZ
            val depth = (z2 + 1f) / 2f                       // 0 = back, 1 = front

            // breathing + liquid wobble + audio swell + thinking wave
            var w = 1f + 0.03f * sin(phase + p.seed * 6.28f)
            w += 0.018f * sin(phase * 1.3f + p.x * 3.1f + p.y * 2.3f)
            if (active) w += amp * 0.11f * (0.5f + 0.5f * sin(phase * 2f + p.y * 4f))
            if (isThinking) w += 0.08f * sin(p.y * 9f + phase * 3f)
            val persp = 1f + z2 * 0.12f
            val px = center.x + x3 * radius * w * persp
            val py = center.y + y3 * radius * w * persp

            val base = lerp(ext.particleA, ext.particleB, depth)
            val glint = if (depth > 0.84f) ((depth - 0.84f) / 0.16f) * 0.75f else 0f
            val color = lerp(base, Color.White, glint)
            // per-particle twinkle
            val twinkle = 0.72f + 0.28f * sin(phase * 1.7f + p.seed * 12.56f)
            val alpha = (0.14f + depth * 0.86f) * (0.50f + energy * 0.50f) * activeAlpha * twinkle
            val dot = dotBase * (0.5f + depth * 1.15f) * (1f + (if (active) amp * 0.7f else 0f))

            paint.color = color.copy(alpha = alpha).toArgb()
            nc.drawCircle(px, py, dot, paint)
        }

        /* 4 ─ orbiting sparks while active (gives the "alive" feel) – kept inside the canvas */
        if (active) {
            val sparkRadius = radius * 0.11f
            repeat(3) { k ->
                val a = sparkPhase + k * (TWO_PI / 3f)
                val orbit = radius * (1.04f + 0.03f * sin(phase + k))
                val sx = center.x + cos(a) * orbit
                val sy = center.y + sin(a) * orbit * 0.38f + sin(a + PI.toFloat()) * radius * 0.06f
                translate(left = sx, top = sy) {
                    drawCircle(brush = if (k % 2 == 0) sparkBrushB else sparkBrushW, radius = sparkRadius, center = Offset.Zero)
                }
            }
        }

        /* 5 ─ specular highlight (top-left) – the glass cue */
        drawCircle(brush = hiBrush, radius = radius * 0.50f, center = hiC)
        }                                   // onDraw
            }                               // drawWithCache
    )                                       // Spacer
}

private fun lerp(a: Color, b: Color, t: Float): Color {
    val f = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * f,
        green = a.green + (b.green - a.green) * f,
        blue = a.blue + (b.blue - a.blue) * f,
        alpha = a.alpha + (b.alpha - a.alpha) * f,
    )
}
