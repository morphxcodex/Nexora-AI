package com.velox.ai.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * The assistant's animated face – a glossy, "jelly-ball" character drawn on the canvas:
 *
 *  * **Head**: one sphere with a soft 4-stop radial gradient (bright top-left → base → deep
 *    bottom-right), a wide specular highlight plus a small sharp glint, a faint rim light from the
 *    accent colour and a soft drop shadow – the same look at every palette colour, because every
 *    stop is derived from the chosen face / accent colour.
 *  * **Eyes**: big glassy eyes (sclera, tinted iris, pupil, two glints) that blink, look around,
 *    wink and close into happy arcs; soft brows follow the mood.
 *  * **Mouth**: a smile that opens with the voice level while talking (tongue + teeth glint),
 *    a round "o" when surprised, a downturn when sad; tears when crying, pulsing dots when thinking.
 *
 * Everything eases toward the targets of the current [Mood]; [level] (0..1) drives the mouth and
 * the beat while talking.
 *
 * **Performance:** the view redraws itself continuously, so it allocates nothing per frame – every
 * gradient is cached per size/colour and drawn through canvas transforms, solid colours are updated
 * in place, and the frame rate is capped (30 fps while animating, ~10 fps when resting) to keep
 * the CPU load and the battery drain low.
 */
class MascotFaceView(context: Context) : View(context) {
    var mood: Mood = Mood.IDLE
        set(value) { if (field != value) { field = value; retarget() } }
    var level: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f) }
    var faceColor: Int = DEFAULT_FACE
        set(value) { if (field != value) { field = value; colorsChanged() } }
    var accentColor: Int = DEFAULT_ACCENT
        set(value) { if (field != value) { field = value; colorsChanged() } }

    private data class Pose(var eye: Float = 1f, var px: Float = 0f, var py: Float = 0f, var mouth: Float = 0f, var smile: Float = 0.3f,
                            var brow: Float = 0f, var tilt: Float = 0f, var scale: Float = 1f, var tear: Float = 0f, var wink: Float = 0f, var round: Float = 0f)

    private val cur = Pose()
    private var tgt = Pose()
    private var blink = 0f                 // 0 open … 1 closed
    private var nextBlink = 1_800L
    private var blinkStart = -1L
    private var doubleBlink = false
    private var nextWink = 6_000L
    private var winkUntil = 0L
    private var lastFrame = 0L
    private var wander = 0f
    private var lastIdle = false

    /* ── paints (created once; only their colours change) ── */
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val irisPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iris = Paint(Paint.ANTI_ALIAS_FLAG)
    private val eyeWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val pupil = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF14101F.toInt() }
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; alpha = 240 }
    private val glintSmall = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; alpha = 170 }
    private val mouthFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A1A3F.toInt() }
    private val tongue = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF7FA6.toInt() }
    private val teeth = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; alpha = 225 }
    private val tearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF7CD4FF.toInt() }
    private val cheek = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF8FB1.toInt() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0xFF2A1740.toInt() }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tmp = RectF()
    private val path = Path()
    private val clip = Path()

    /* ── gradient cache: rebuilt only when the size or a colour changes ── */
    private var cacheW = -1
    private var cacheH = -1
    private var cCx = 0f; private var cCy = 0f; private var cR = 0f
    private var headShader: RadialGradient? = null
    private var rimShader: RadialGradient? = null
    private var shadowShader: RadialGradient? = null
    private var glossBig: RadialGradient? = null
    private var glossSmall: RadialGradient? = null
    private var cheekShader: RadialGradient? = null
    private var irisShader: RadialGradient? = null
    private val glossBigPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glossSmallPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cheekDraw = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        buildPaints()
        retarget()
    }

    private fun colorsChanged() { cacheW = -1; buildPaints() }

    /** Solid colours that depend on face / accent colour (no shaders here – they need the size). */
    private fun buildPaints() {
        val base = faceColor
        val accent = accentColor
        irisPaint.color = darken(base, 0.72f)
        mouthFill.color = darken(base, 0.80f)
        line.color = darken(base, 0.78f)
        dotPaint.color = accent
        cheek.color = blend(0xFFFF8FB1.toInt(), accent, 0.35f)
    }

    /** Size-dependent gradients (head, rim, shadow, glints, cheeks, iris) – all in local space. */
    private fun ensureGeometry(w: Int, h: Int) {
        if (w == cacheW && h == cacheH) return
        cacheW = w; cacheH = h
        val cx = w / 2f; val cy = h / 2f
        val r = min(w, h) / 2f * 0.88f
        cCx = cx; cCy = cy; cR = r
        val base = faceColor; val accent = accentColor
        headShader = RadialGradient(cx - r * 0.34f, cy - r * 0.42f, r * 1.32f,
            intArrayOf(lighten(base, 0.64f), lighten(base, 0.26f), base, darken(base, 0.34f)),
            floatArrayOf(0f, 0.36f, 0.72f, 1f), Shader.TileMode.CLAMP)
        rimShader = RadialGradient(cx + r * 0.28f, cy + r * 0.98f, r * 0.9f,
            intArrayOf((lighten(accent, 0.2f) and 0x00FFFFFF) or 0x80FFFFFF.toInt(), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        val shadowRgb = darken(base, 0.5f) and 0x00FFFFFF
        shadowShader = RadialGradient(cx, cy + r * 0.18f, r * 1.25f,
            intArrayOf(shadowRgb or 0x70000000.toInt(), shadowRgb or 0x20000000, Color.TRANSPARENT),
            floatArrayOf(0f, 0.72f, 1f), Shader.TileMode.CLAMP)
        headPaint.shader = headShader; rimPaint.shader = rimShader; shadowPaint.shader = shadowShader
        // glints are unit gradients at the origin, placed with canvas transforms
        glossBig = RadialGradient(0f, 0f, r * 0.56f, intArrayOf(Color.WHITE, 0x73FFFFFF.toInt(), Color.TRANSPARENT), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        glossBigPaint.shader = glossBig; glossBigPaint.alpha = 128
        glossSmall = RadialGradient(0f, 0f, r * 0.17f, intArrayOf(Color.WHITE, 0xD9FFFFFF.toInt(), Color.TRANSPARENT), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        glossSmallPaint.shader = glossSmall; glossSmallPaint.alpha = 242
        cheekShader = RadialGradient(0f, 0f, r * 0.19f,
            intArrayOf((cheek.color and 0x00FFFFFF) or 0xFF000000.toInt(), (cheek.color and 0x00FFFFFF) or 0x55000000, Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        cheekDraw.shader = cheekShader
        val ir = r * 0.175f * 0.80f
        val ic = irisPaint.color
        irisShader = RadialGradient(0f, -ir * 0.15f, ir, intArrayOf(lighten(ic, 0.35f), ic, darken(ic, 0.45f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        iris.shader = irisShader
    }

    private fun retarget() {
        when (mood) {
            Mood.IDLE -> tgt = Pose(eye = 1f, px = 0f, py = 0f, mouth = 0f, smile = 0.35f, brow = 0f, tilt = 0f, scale = 1f)
            Mood.LISTEN -> tgt = Pose(eye = 1.08f, px = 0f, py = -0.15f, mouth = 0.05f, smile = 0.6f, brow = 0.35f, tilt = 4f, scale = 1.03f)
            Mood.THINK -> tgt = Pose(eye = 0.95f, px = 0.55f, py = -0.6f, mouth = 0f, smile = 0.15f, brow = 0.85f, tilt = -7f, scale = 1f)
            Mood.ACT -> tgt = Pose(eye = 1f, px = 0f, py = 0.5f, mouth = 0.05f, smile = 0.3f, brow = 0.45f, tilt = 5f, scale = 1.02f)
            Mood.TALK -> tgt = Pose(eye = 0.88f, px = 0f, py = 0f, mouth = 0f, smile = 0.65f, brow = 0.3f, tilt = 0f, scale = 1.04f)
            Mood.HAPPY -> tgt = Pose(eye = 0.55f, px = 0f, py = -0.1f, mouth = 0.25f, smile = 1f, brow = 0.55f, tilt = 6f, scale = 1.06f)
            Mood.LAUGH -> tgt = Pose(eye = 0.18f, px = 0f, py = 0f, mouth = 0.85f, smile = 1f, brow = 0.6f, tilt = 0f, scale = 1.08f)
            Mood.SAD -> tgt = Pose(eye = 0.7f, px = 0f, py = 0.5f, mouth = 0f, smile = -0.7f, brow = -0.7f, tilt = -5f, scale = 0.97f)
            Mood.CRY -> tgt = Pose(eye = 0.6f, px = 0f, py = 0.45f, mouth = 0.3f, smile = -0.8f, brow = -0.9f, tilt = -6f, scale = 0.96f, tear = 1f)
            Mood.SURPRISED -> tgt = Pose(eye = 1.25f, px = 0f, py = -0.1f, mouth = 0.55f, smile = 0.05f, brow = 1f, tilt = 0f, scale = 1.09f, round = 1f)
        }
        if (mood != Mood.CRY) tgt.tear = 0f
        if (mood != Mood.SURPRISED) tgt.round = 0f
        dotPaint.color = accentColor
    }

    fun bounce() { cur.scale = 0.82f }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); lastFrame = 0; postInvalidate() }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 16f else min(now - lastFrame, 50L).toFloat()
        lastFrame = now
        ensureGeometry(width, height)
        val k = 1f - expDecay(dt / 1000f, 9f)        // ease factor toward the target pose
        cur.eye += (tgt.eye - cur.eye) * k; cur.px += (tgt.px - cur.px) * k; cur.py += (tgt.py - cur.py) * k
        cur.smile += (tgt.smile - cur.smile) * k; cur.brow += (tgt.brow - cur.brow) * k; cur.tilt += (tgt.tilt - cur.tilt) * k
        cur.tear += (tgt.tear - cur.tear) * k; cur.round += (tgt.round - cur.round) * k
        cur.scale += (tgt.scale - cur.scale) * (1f - expDecay(dt / 1000f, 6f))

        // mouth follows the voice level while talking (with a little smoothing). Without a live
        // level (text-to-speech in the chat, no microphone) a syllable-like pattern is synthesised.
        val lvl = when {
            level > 0.02f -> level
            mood == Mood.TALK -> 0.22f + 0.38f * (0.5f + 0.5f * sin(now / 95f)) * (0.55f + 0.45f * sin(now / 41f + 1.3f))
            else -> 0f
        }
        val mouthTarget = if (mood == Mood.TALK) 0.12f + lvl * 0.88f else tgt.mouth
        cur.mouth += (mouthTarget - cur.mouth) * (1f - expDecay(dt / 1000f, 18f))

        // blinking
        if (now >= nextBlink && blinkStart < 0) { blinkStart = now; doubleBlink = (0..5).random() == 0 }
        if (blinkStart >= 0) {
            val t = (now - blinkStart).toFloat()
            blink = if (t < 90f) t / 90f else if (t < 230f) 1f - (t - 90f) / 140f else 0f
            if (t >= 230f) {
                blinkStart = -1
                nextBlink = if (doubleBlink) now + 260L else now + 2_200L + (0..2_600L).random()
                doubleBlink = false
            }
        }
        // a wink now and then when pleased
        if (now >= nextWink) { winkUntil = now + 420L; nextWink = now + 7_000L + (0..6_000L).random() }
        val wink = if (now < winkUntil && (mood == Mood.HAPPY || mood == Mood.LAUGH || mood == Mood.IDLE)) 1f else 0f
        cur.wink += (wink - cur.wink) * (1f - expDecay(dt / 1000f, 22f))
        // idle eye wander
        wander += dt / 1000f * 0.9f
        if (mood == Mood.LISTEN || mood == Mood.IDLE) {
            tgt.px = sin(wander * 1.3f) * (if (mood == Mood.LISTEN) 0.45f else 0.15f)
            tgt.py = cos(wander * 0.9f) * (if (mood == Mood.LISTEN) 0.3f else 0.1f)
        }

        val cx = cCx
        val cy = cCy
        val r = cR
        val beat = if (mood == Mood.TALK) 1f + lvl * 0.07f else 1f
        val bob = if (mood == Mood.TALK) -lvl * r * 0.08f else sin(wander * 2.1f) * r * 0.02f
        canvas.save()
        canvas.rotate(cur.tilt, cx, cy)
        canvas.scale(cur.scale * beat, cur.scale * beat, cx, cy + bob)

        val headRx = r
        val headRy = r * 0.97f
        tmp.set(cx - headRx, cy - headRy, cx + headRx, cy + headRy)

        /* 0 ─ soft drop shadow under the ball */
        canvas.save(); canvas.translate(cx, cy + r * 0.18f); canvas.scale(1f, 0.72f); canvas.translate(-cx, -(cy + r * 0.18f))
        canvas.drawCircle(cx, cy + r * 0.18f, r * 1.25f, shadowPaint)
        canvas.restore()

        /* 1 ─ head: glossy sphere – bright top-left, deep bottom-right (every stop from the chosen colour) */
        canvas.drawOval(tmp, headPaint)
        // rim light from the accent colour, bottom-right, only inside the head
        clip.reset(); clip.addOval(tmp, Path.Direction.CW)
        canvas.save(); canvas.clipPath(clip); canvas.drawOval(tmp, rimPaint); canvas.restore()

        /* 2 ─ specular highlights: one wide soft sheen + one small sharp glint (top-left) */
        drawGloss(canvas, cx - r * 0.34f, cy - r * 0.50f, r * 0.56f, 0.50f, -32f, glossBigPaint)
        drawGloss(canvas, cx - r * 0.54f, cy - r * 0.64f, r * 0.17f, 0.62f, -32f, glossSmallPaint)

        /* 3 ─ cheeks (soft blush; stronger when happy) – alpha via the paint, geometry via transform */
        val cheekAlpha = when (mood) { Mood.HAPPY, Mood.LAUGH -> 1f; Mood.SAD, Mood.CRY -> 0.33f; else -> 0.58f }
        cheekDraw.alpha = (cheekAlpha * 255f).toInt()
        drawSoft(canvas, cx - r * 0.58f, cy + r * 0.22f, cheekDraw)
        drawSoft(canvas, cx + r * 0.58f, cy + r * 0.22f, cheekDraw)

        /* 4 ─ eyes */
        val eyeDx = r * 0.33f; val eyeY = cy - r * 0.10f
        val eyeRx = r * 0.175f
        val openL = (1f - maxOf(blink, cur.wink)) * cur.eye
        val openR = (1f - blink) * cur.eye
        val happyEyes = cur.smile > 0.75f && cur.eye < 0.6f
        drawEye(canvas, cx - eyeDx, eyeY, eyeRx, openL, cur.px, cur.py, happyEyes)
        drawEye(canvas, cx + eyeDx, eyeY, eyeRx, openR, cur.px, cur.py, happyEyes)

        /* 5 ─ brows (soft, short) */
        val browY = eyeY - eyeRx * 1.45f - cur.brow * r * 0.07f
        line.strokeWidth = r * 0.05f
        line.alpha = 170
        val browLen = eyeRx * 0.9f
        val by = browY + cur.brow * r * 0.04f - r * 0.02f
        path.reset(); path.moveTo(cx - eyeDx - browLen, by)
        path.quadTo(cx - eyeDx, browY - r * 0.07f, cx - eyeDx + browLen, by)
        canvas.drawPath(path, line)
        path.reset(); path.moveTo(cx + eyeDx - browLen, by)
        path.quadTo(cx + eyeDx, browY - r * 0.07f, cx + eyeDx + browLen, by)
        canvas.drawPath(path, line)
        line.alpha = 255

        /* 6 ─ mouth */
        val my = cy + r * 0.30f
        val mw = r * 0.28f * (1f + maxOf(0f, cur.smile) * 0.3f)
        val open = cur.mouth
        when {
            cur.round > 0.5f -> {                                     // surprised: round "o"
                tmp.set(cx - r * 0.13f, my - r * 0.02f, cx + r * 0.13f, my + r * 0.24f)
                canvas.drawOval(tmp, mouthFill)
                tmp.set(cx - r * 0.06f, my + r * 0.12f, cx + r * 0.06f, my + r * 0.24f)
                canvas.drawOval(tmp, tongue)
            }
            open > 0.04f -> {                                          // talking / laughing: open smiling mouth
                val depth = r * 0.16f * maxOf(0.3f, cur.smile) + open * r * 0.34f
                path.reset()
                path.moveTo(cx - mw, my)
                path.quadTo(cx, my + r * 0.08f, cx + mw, my)
                path.quadTo(cx + mw * 0.95f, my + depth, cx, my + depth)
                path.quadTo(cx - mw * 0.95f, my + depth, cx - mw, my)
                path.close()
                mouthFill.pathEffect = CornerPathEffect(r * 0.05f)
                canvas.drawPath(path, mouthFill)
                mouthFill.pathEffect = null
                canvas.save(); canvas.clipPath(path)
                tmp.set(cx - mw * 0.55f, my + depth - r * 0.14f, cx + mw * 0.55f, my + depth + r * 0.14f)
                canvas.drawOval(tmp, tongue)
                if (open > 0.3f) {
                    tmp.set(cx - mw * 0.7f, my - r * 0.02f, cx + mw * 0.7f, my + r * 0.06f)
                    canvas.drawOval(tmp, teeth)
                }
                canvas.restore()
            }
            else -> {                                                 // closed: smile / flat / sad curve
                line.strokeWidth = r * 0.06f
                val lift = if (cur.smile < 0) r * 0.06f else 0f
                path.reset(); path.moveTo(cx - mw, my + lift)
                path.quadTo(cx, my + cur.smile * r * 0.28f, cx + mw, my + lift)
                canvas.drawPath(path, line)
            }
        }

        /* 7 ─ tears (cry) */
        if (cur.tear > 0.02f) {
            val t = ((now % 900L) / 900f)
            var dx = -eyeDx
            while (true) {
                val ty = eyeY + r * 0.24f + t * r * 0.44f
                tearPaint.alpha = (255 * (1f - t) * cur.tear).toInt().coerceIn(0, 255)
                tmp.set(cx + dx - r * 0.05f, ty - r * 0.09f, cx + dx + r * 0.05f, ty + r * 0.06f)
                canvas.drawOval(tmp, tearPaint)
                if (dx > 0f) break
                dx = eyeDx
            }
            tearPaint.alpha = 255
        }

        /* 8 ─ thinking dots (top-right, pulsing) */
        if (mood == Mood.THINK) {
            for (i in 0 until 3) {
                val ph = ((now / 260f) + i * 0.33f) % 1f
                dotPaint.alpha = (90 + 165 * (0.5f + 0.5f * sin(ph * 2f * Math.PI.toFloat()))).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx + r * 0.72f + i * r * 0.16f, cy - r * (0.95f + 0.06f * sin(ph * 2f * Math.PI.toFloat())), r * 0.05f, dotPaint)
            }
            dotPaint.alpha = 255
        }
        canvas.restore()

        // frame pacing: 30 fps while anything moves, ~10 fps when resting (battery / CPU friendly)
        val idle = mood == Mood.IDLE && level <= 0.02f && blink == 0f && blinkStart < 0 && now >= winkUntil && cur.wink < 0.01f
        if (idle != lastIdle) { lastIdle = idle; if (!idle) { postInvalidate(); return } }
        postInvalidateDelayed(if (idle) IDLE_FRAME_MS else FRAME_MS)
    }

    /** One big glassy eye: sclera → tinted iris → pupil → two glints, soft upper lid; or a happy arc when closed. */
    private fun drawEye(c: Canvas, x: Float, y: Float, rx: Float, open: Float, px: Float, py: Float, happy: Boolean) {
        if (happy || open < 0.12f) {                                   // closed: smiling arc  ∩  (or a flat lid while blinking)
            line.strokeWidth = rx * 0.34f
            path.reset()
            if (happy) { path.moveTo(x - rx, y + rx * 0.2f); path.quadTo(x, y - rx * 0.9f, x + rx, y + rx * 0.2f) }
            else { path.moveTo(x - rx, y); path.quadTo(x, y + rx * 0.25f, x + rx, y) }
            c.drawPath(path, line)
            return
        }
        val ry = rx * 1.18f * maxOf(0.14f, open)
        tmp.set(x - rx, y - ry, x + rx, y + ry)
        clip.reset(); clip.addOval(tmp, Path.Direction.CW)
        c.save(); c.clipPath(clip)
        c.drawOval(tmp, eyeWhite)
        val ir = rx * 0.80f
        val ix = x + px * rx * 0.40f; val iy = y + py * ry * 0.50f
        c.save(); c.translate(ix, iy)
        c.drawCircle(0f, 0f, ir, iris)
        c.drawCircle(0f, 0f, ir * 0.50f, pupil)
        c.drawCircle(-ir * 0.36f, -ir * 0.40f, ir * 0.30f, glint)
        c.drawCircle(ir * 0.32f, ir * 0.34f, ir * 0.13f, glintSmall)
        c.restore()
        // upper lid shadow
        p.color = darken(faceColor, 0.6f); p.alpha = 70
        c.save(); c.translate(x, y - ry * 0.95f); c.scale(1f, 0.45f)
        c.drawCircle(0f, 0f, rx, p)
        c.restore()
        c.restore()
    }

    /** Soft elliptical sheen from the cached unit gradient, squashed by [squash] and turned by [angle]. */
    private fun drawGloss(c: Canvas, x: Float, y: Float, radius: Float, squash: Float, angle: Float, paint: Paint) {
        c.save()
        c.translate(x, y); c.rotate(angle); c.scale(1f, squash)
        c.drawCircle(0f, 0f, radius, paint)
        c.restore()
    }

    /** Soft radial blush from the cached unit gradient. */
    private fun drawSoft(c: Canvas, x: Float, y: Float, paint: Paint) {
        c.save()
        c.translate(x, y); c.scale(1f, 0.78f)
        c.drawCircle(0f, 0f, cR * 0.19f, paint)
        c.restore()
    }

    private fun expDecay(t: Float, rate: Float): Float = exp(-rate * t)

    private fun darken(c: Int, f: Float): Int = Color.rgb((Color.red(c) * (1f - f)).toInt(), (Color.green(c) * (1f - f)).toInt(), (Color.blue(c) * (1f - f)).toInt())
    private fun lighten(c: Int, f: Float): Int = Color.rgb((Color.red(c) + (255 - Color.red(c)) * f).toInt(), (Color.green(c) + (255 - Color.green(c)) * f).toInt(), (Color.blue(c) + (255 - Color.blue(c)) * f).toInt())
    private fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    companion object {
        const val DEFAULT_FACE = 0xFF7D6BFF.toInt()
        const val DEFAULT_ACCENT = 0xFFC9C0FF.toInt()
        private const val FRAME_MS = 33L
        private const val IDLE_FRAME_MS = 100L
    }
}
