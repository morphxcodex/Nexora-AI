package com.velox.ai.service

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/** One control that can appear next to the face when it is tapped (all of them configurable in Settings → Mascot). */
enum class MascotButton(val id: String, val label: String, val short: String) {
    STOP("stop", "Stop the agent", "Stop"),
    HOME("home", "Go to the home screen", "Home"),
    APP("app", "Open NEXORA AI", "Open app"),
    MIC("mic", "Microphone on / off", "Mic"),
    CHAT("chat", "Open the chat", "Chat"),
    TORCH("torch", "Flashlight on / off", "Torch"),
    LOCK("lock", "Lock the screen", "Lock"),
    RECENTS("recents", "Recent apps", "Recents"),
    CAMERA("camera", "Open the camera", "Camera"),
    NOTIFICATIONS("notifications", "Notification shade", "Alerts");

    companion object {
        val DEFAULT: Set<String> = setOf(STOP.id, HOME.id, APP.id, MIC.id)
        fun fromIds(csv: String?): List<MascotButton> {
            val ids = csv?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: DEFAULT
            return entries.filter { it.id in ids }.ifEmpty { listOf(STOP, HOME) }
        }
    }
}

/** How the face is drawn: the built-in animated face, a user-picked image / GIF, or a video. */
object MascotStyle { const val FACE = "face"; const val CUSTOM = "custom"; const val VIDEO = "video" }

/**
 * The agent's floating **face**: a small animated character that lives above other apps while
 * the agent runs. It listens, thinks, talks (mouth and beat follow the voice level), laughs
 * after a successful action, cries on errors and blinks – see [Mood].
 *
 * Interaction: drag it anywhere; drop it on a screen edge and it half-hides ("peeks") until
 * tapped. Tap it and a fan of control buttons opens on the side facing the screen centre
 * (Stop / Home / Open app / Mic – configurable in Settings); tap again or the × to close them.
 * Everything (style, colour, opacity, size, buttons, edge-peek) is customisable in Settings,
 * including a custom image / GIF or a looping video (always shown as a circle) instead of the face.
 */
@Singleton
class AgentMascotOverlay @Inject constructor(
    @ApplicationContext private val context: Context,
    private val state: AgentState,
    private val controller: AgentController,
    private val prefs: com.velox.ai.data.prefs.UserPreferences,
    private val device: com.velox.ai.device.DeviceController,
) {
    private val wm: WindowManager get() = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val positionPrefs = context.getSharedPreferences("velox_mascot", Context.MODE_PRIVATE)

    private var root: FrameLayout? = null
    private var faceHost: FrameLayout? = null
    private var faceView: MascotFaceView? = null
    private var imageView: ImageView? = null
    private var videoView: CircleVideoView? = null
    private var controls: FrameLayout? = null
    private val controlButtons = ArrayList<Pair<View, MascotButton>>()
    private lateinit var faceParams: WindowManager.LayoutParams
    private lateinit var controlParams: WindowManager.LayoutParams
    private var config: Config? = null
    private var expanded = false
    private var docked = false          // snapped to the left (dockedLeft) or right edge – fully visible
    private var dockedLeft = true
    private var peekJob: Job? = null
    private var observeJob: Job? = null
    private var reactiveMood: Mood? = null
    private var reactiveUntil = 0L
    private var previewHide: Runnable? = null
    private var hiddenByUser = false
    private var hiddenAt: Pair<Int, Int>? = null
    /** "make room": the face stepped aside while a video / music plays and remembers its old spot. */
    private var dodgeJob: Job? = null
    private var dodgeSaved: Pair<Int, Int>? = null
    private var dodging = false
    /** the user dragged the face while a video played – it stays exactly where they put it. */
    private var userPlacedDuringPlayback = false

    private data class Config(
        val enabled: Boolean, val style: String, val imagePath: String, val faceColor: Int, val accentColor: Int,
        val opacity: Float, val scale: Float, val buttons: List<MascotButton>, val edgePeek: Boolean, val autoDodge: Boolean, val feelings: Boolean,
    )

    val isShowing: Boolean get() = root != null
    val canDraw: Boolean get() = Settings.canDrawOverlays(context)

    fun show() {
        if (root != null) return
        if (!canDraw) { Log.w(TAG, "overlay permission missing"); return }
        runCatching { buildWindows() }.onFailure { Log.w(TAG, "mascot show failed: ${it.message}"); teardown() }
    }

    fun hide() {
        previewHide?.let { handler.removeCallbacks(it) }; previewHide = null
        teardown()
    }

    /** Shows the face for a few seconds from Settings (preview) even when the agent is off. */
    fun preview(durationMs: Long = 9_000) {
        show()
        reactiveMood = Mood.HAPPY; reactiveUntil = System.currentTimeMillis() + 1_400
        previewHide?.let { handler.removeCallbacks(it) }
        previewHide = Runnable { if (!state.running.value) hide() }.also { handler.postDelayed(it, durationMs) }
    }

    fun applySettings() { if (root != null) rebuildForConfig() }

    /* ───────────────────────────── window plumbing ───────────────────────────── */

    private fun currentConfig(): Config {
        val s = prefs.current
        return Config(
            enabled = s.mascotEnabled, style = s.mascotStyle, imagePath = s.mascotImagePath,
            faceColor = s.mascotFaceColor, accentColor = s.mascotAccentColor, opacity = s.mascotOpacity,
            scale = s.mascotScale, buttons = MascotButton.fromIds(s.mascotButtons), edgePeek = s.mascotEdgePeek, autoDodge = s.mascotAutoDodge, feelings = s.mascotFeelings,
        )
    }

    private fun faceSizePx(): Int = (dp(92f) * (config?.scale ?: 1f)).toInt()

    private fun buildWindows() {
        config = currentConfig()
        val size = faceSizePx()
        root = FrameLayout(context).apply { clipChildren = false }
        faceHost = FrameLayout(context).apply {
            val pad = dp(10f).toInt()
            setPadding(pad, pad, pad, pad)
            clipChildren = false
            clipToPadding = false
        }
        root!!.addView(faceHost, FrameLayout.LayoutParams(size + dp(20f).toInt(), size + dp(20f).toInt()))
        installFace()
        faceParams = WindowManager.LayoutParams(
            size + dp(20f).toInt(), size + dp(20f).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = positionPrefs.getInt("x", dp(16f).toInt())
            y = positionPrefs.getInt("y", dp(220f).toInt())
        }
        makeDraggable(faceHost!!)
        wm.addView(root, faceParams)
        clampIntoScreen(animate = false)
        observe()
    }

    private fun installFace() {
        val host = faceHost ?: return
        val cfg = config ?: return
        host.removeAllViews()
        videoView?.releasePlayer()
        faceView = null; imageView = null; videoView = null
        val size = faceSizePx()
        if (cfg.style == MascotStyle.CUSTOM || cfg.style == MascotStyle.VIDEO) {
            if (cfg.style == MascotStyle.VIDEO) {
                val vv = CircleVideoView(context).apply {
                    alpha = cfg.opacity
                    setOnVideoError { android.widget.Toast.makeText(context, "Mascot video could not be played", android.widget.Toast.LENGTH_SHORT).show() }
                    setVideoPath(cfg.imagePath)
                }
                host.addView(vv, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
                videoView = vv
                return
            }
            loadCustomDrawable(cfg.imagePath)?.let { drawable ->
                val iv = ImageView(context).apply {
                    // GIFs keep their own animation; still images are wrapped so the picture is a circle.
                    setImageDrawable(if (drawable is AnimatedImageDrawable) drawable.also { it.start() } else drawable)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    alpha = cfg.opacity
                    clipToCircle()
                }
                host.addView(iv, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
                imageView = iv
                return
            }
        }
        val fv = MascotFaceView(context).apply {
            faceColor = cfg.faceColor
            accentColor = cfg.accentColor
            alpha = cfg.opacity
        }
        host.addView(fv, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        faceView = fv
    }

    private fun loadCustomDrawable(path: String): Drawable? {
        if (path.isBlank() || !File(path).exists()) return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= 28) {
                val source = ImageDecoder.createSource(File(path))
                ImageDecoder.decodeDrawable(source) { decoder, _, _ -> decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
            } else {
                BitmapFactory.decodeFile(path)?.let { BitmapDrawable(context.resources, it) }
            }
        }.getOrNull()
    }

    private fun rebuildForConfig() {
        val old = config
        val next = currentConfig()
        if (old == next) return
        config = next
        val keepX = faceParams.x; val keepY = faceParams.y
        val wasExpanded = expanded
        val wasDodging = dodging; val savedSpot = dodgeSaved
        teardown(keepPosition = true)
        if (!next.enabled) return
        runCatching { buildWindows() }.onFailure { teardown() }
        if (root != null) {
            faceParams.x = keepX; faceParams.y = keepY; runCatching { wm.updateViewLayout(root, faceParams) }
            // a rebuild (settings change) in the middle of a dodge must not strand the face at the edge.
            if (wasDodging && savedSpot != null) { dodging = true; dodgeSaved = savedSpot }
        }
        if (wasExpanded) expandControls()
    }

    private fun teardown(keepPosition: Boolean = false) {
        collapseControls()
        peekJob?.cancel(); peekJob = null
        observeJob?.cancel(); observeJob = null
        dodgeJob?.cancel(); dodgeJob = null
        dodging = false; dodgeSaved = null
        root?.let { r -> runCatching { wm.removeView(r) } }
        videoView?.releasePlayer()
        root = null; faceHost = null; faceView = null; imageView = null; videoView = null
        if (!keepPosition) reactiveMood = null
    }

    private fun observe() {
        observeJob?.cancel()
        observeJob = scope.launch {
            launch { state.mood.collect { applyMood() } }
            launch {
                state.amplitude.collect { level ->
                    faceView?.level = level
                    imageView?.let { iv -> beatImage(iv, level) }
                    videoView?.let { vv -> beatImage(vv, level) }
                }
            }
            launch {
                state.reactions.collect { (m, ms) ->
                if (config?.feelings == false && m != Mood.SURPRISED) return@collect   // "Show feelings" off: only safety surprises
                reactiveMood = m; reactiveUntil = System.currentTimeMillis() + ms
                applyMood()
                delay(ms + 50)
                if (System.currentTimeMillis() >= reactiveUntil) { reactiveMood = null; applyMood() }
            }
        }
        scope.launch {
            prefs.settings.collectLatest { s ->
                val c = config ?: return@collectLatest
                val n = currentConfig()
                if (n != c) { if (root != null) rebuildForConfig() else if (s.mascotEnabled && state.running.value) show() }
                else { faceView?.alpha = s.mascotOpacity; imageView?.alpha = s.mascotOpacity; videoView?.alpha = s.mascotOpacity }
            }
            }
        }
        applyMood()
        startPeekLoop()
        startDodgeLoop()
    }

    /* ───────────────────────── make room + voice placement ───────────────────────── */

    /**
     * While another app plays sound or video (YouTube, Netflix, a player, a game) the face glides to
     * the nearest left / right edge in the upper part of the screen – it never sits in front of what
     * the user is watching – and glides back to its old spot when the playback ends. The assistant's
     * own voice does not count as playback.
     */
    private fun startDodgeLoop() {
        dodgeJob?.cancel()
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        dodgeJob = scope.launch {
            var quietSince = 0L
            while (true) {
                delay(800)
                val playing = config?.autoDodge == true && runCatching { am.isMusicActive }.getOrDefault(false) && !state.speaking.value
                if (playing) {
                    quietSince = 0L
                    if (MascotDodge.shouldDodge(playing, dodging, hiddenByUser, expanded, userPlacedDuringPlayback, root != null)) dodge()
                } else {
                    if (quietSince == 0L) quietSince = System.currentTimeMillis()
                    val quietFor = System.currentTimeMillis() - quietSince
                    if (!MascotDodge.quietLongEnough(quietFor)) continue
                    if (dodging) undodge()
                    else userPlacedDuringPlayback = false                 // playback over: the user may place it again
                }
            }
        }
    }

    private fun dodge() {
        val m = dp(10f).toInt()
        val leftX = m
        val rightX = (screenW() - width() - m).coerceAtLeast(leftX)
        val targetX = if (faceParams.x + width() / 2 <= screenW() / 2) leftX else rightX
        dodgeSaved = faceParams.x to faceParams.y
        dodging = true
        docked = false
        // sideways only – the face keeps its height (it never jumps to the top) and the dodge
        // spot is NOT saved as its home; the user's own place is restored afterwards.
        slideTo(targetX, faceParams.y, 560, persist = false)
    }

    private fun undodge() {
        dodging = false
        val p = dodgeSaved ?: return
        dodgeSaved = null
        slideTo(p.first, p.second, 560, persist = false)
    }

    fun place(p: MascotPlacement) {
        val r = root ?: return
        when (p) {
            MascotPlacement.HIDE -> {
                if (!hiddenByUser) { hiddenByUser = true; hiddenAt = faceParams.x to faceParams.y; r.visibility = View.INVISIBLE }
                return
            }
            MascotPlacement.SHOW -> {
                if (hiddenByUser) { hiddenByUser = false; r.visibility = View.VISIBLE; hiddenAt?.let { slideTo(it.first, it.second, 360) }; hiddenAt = null }
                reactiveMood = Mood.HAPPY; reactiveUntil = System.currentTimeMillis() + 1_200; applyMood()
                return
            }
            else -> Unit
        }
        if (hiddenByUser) { hiddenByUser = false; hiddenAt = null; r.visibility = View.VISIBLE }
        if (expanded) collapseControls()
        docked = false
        val m = dp(10f).toInt()
        val top = dp(56f).toInt()
        val bottom = OrbLayout.yRange(screenH(), width(), dp(1f)).last
        val left = m
        val right = (screenW() - width() - m).coerceAtLeast(left)
        val cx = (screenW() - width()) / 2
        val cy = top + (bottom - top) / 2
        val (x, y) = when (p) {
            MascotPlacement.TOP_LEFT -> left to top
            MascotPlacement.TOP_RIGHT -> right to top
            MascotPlacement.BOTTOM_LEFT -> left to bottom
            MascotPlacement.BOTTOM_RIGHT -> right to bottom
            MascotPlacement.LEFT -> left to cy
            MascotPlacement.RIGHT -> right to cy
            MascotPlacement.TOP -> cx to top
            MascotPlacement.BOTTOM -> cx to bottom
            MascotPlacement.CENTRE -> cx to cy
            MascotPlacement.ASIDE -> (if (faceParams.x + width() / 2 <= screenW() / 2) left else right) to faceParams.y
            else -> return
        }
        slideTo(x, y, 520)
        reactiveMood = Mood.HAPPY; reactiveUntil = System.currentTimeMillis() + 1_200
        applyMood()
    }

    private fun applyMood() {
        val base = state.mood.value
        val now = System.currentTimeMillis()
        val m = reactiveMood?.takeIf { now < reactiveUntil } ?: base
        faceView?.mood = m
        imageView?.let { poseImage(it, m) }
        videoView?.let { poseImage(it, m) }
        val active = base != Mood.IDLE
        if (docked && config?.edgePeek == true) slideTo(dockX(), 420)   // stays fully visible at the edge, awake or asleep
    }

    private fun beatImage(iv: View, level: Float) {
        val s = (config?.scale ?: 1f) * (1f + level * 0.08f)
        iv.scaleX = s; iv.scaleY = s
    }

    private fun poseImage(iv: View, m: Mood) {
        val tilt = when (m) { Mood.THINK -> -9f; Mood.SAD, Mood.CRY -> -5f; Mood.HAPPY, Mood.LAUGH -> 6f; else -> 0f }
        iv.animate().rotation(tilt).setDuration(260).start()
    }

    /* ───────────────────────────── position ───────────────────────────── */

    private val displayRect: android.graphics.Rect by lazy {
        val app = context.resources.displayMetrics
        val real = runCatching {
            context.getSystemService(android.hardware.display.DisplayManager::class.java)?.displays?.firstOrNull()?.let { d ->
                android.util.DisplayMetrics().also { d.getRealMetrics(it) }
            }
        }.getOrNull()
        if (real != null && real.widthPixels > 0 && real.heightPixels > 0) android.graphics.Rect(0, 0, real.widthPixels, real.heightPixels)
        else android.graphics.Rect(0, 0, app.widthPixels, app.heightPixels)
    }
    /** the REAL display – status and navigation bars included – so the face can be dragged to the very bottom. */
    private fun screenW(): Int = displayRect.width()
    private fun screenH(): Int = displayRect.height()
    private fun width(): Int = faceParams.width

    private fun dockX(): Int = OrbLayout.dockX(dockedLeft, screenW(), width(), dp(1f))
    private fun minX(): Int = OrbLayout.xRange(screenW(), width(), dp(1f)).first
    private fun maxX(): Int = OrbLayout.xRange(screenW(), width(), dp(1f)).last

    /** A small bounce while snapped to an edge – reminds the user the face is there without hiding it. */
    private fun nudge() {
        val host = faceHost ?: return
        host.animate().scaleX(1.06f).scaleY(1.06f).setDuration(200).withEndAction {
            host.animate().scaleX(1f).scaleY(1f).setDuration(260).start()
        }.start()
    }

    private fun clampIntoScreen(animate: Boolean) {
        val x = faceParams.x.coerceIn(minX(), maxX())
        val y = OrbLayout.clampY(faceParams.y, screenH(), width(), dp(1f))
        if (animate) slideTo(x, y, 320) else { faceParams.x = x; faceParams.y = y; updateFace() }
    }

    private fun updateFace() { root?.let { runCatching { wm.updateViewLayout(it, faceParams) } }; if (expanded) placeControls() }

    private fun slideTo(x: Int, durationMs: Long, persist: Boolean = true) { slideTo(x, faceParams.y, durationMs, persist) }

    private fun slideTo(x: Int, y: Int, durationMs: Long, persist: Boolean = true) {
        val startX = faceParams.x; val startY = faceParams.y
        if (startX == x && startY == y) { if (persist) savePosition(); return }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                val e = 1f - (1f - t) * (1f - t) * (1f - t)      // ease-out cubic
                faceParams.x = (startX + (x - startX) * e).toInt()
                faceParams.y = (startY + (y - startY) * e).toInt()
                updateFace()
            }
            doOnEnd { if (persist) savePosition() }
            start()
        }
    }

    /** The face's resting place: where the user dragged or placed it – restored on the next start. */
    private fun savePosition() { runCatching { positionPrefs.edit().putInt("x", faceParams.x).putInt("y", faceParams.y).apply() } }

    private fun ValueAnimator.doOnEnd(block: () -> Unit) { addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: android.animation.Animator) = block()
    }) }

    /** While hidden on an edge the face "peeks" every few seconds so the user remembers it. */
    private fun startPeekLoop() {
        peekJob?.cancel()
        peekJob = scope.launch {
            while (true) {
                delay(4_200)
                if (docked && !expanded && config?.edgePeek == true && state.mood.value == Mood.IDLE) nudge()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(v: View) {
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        v.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; startX = faceParams.x; startY = faceParams.y; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt(); val dy = (event.rawY - downY).toInt()
                    if (!moved && abs(dx) + abs(dy) > dp(8f)) {
                        moved = true; if (expanded) collapseControls(); docked = false
                        if (dodging) { dodging = false; dodgeSaved = null; userPlacedDuringPlayback = true }
                    }
                    if (moved) {
                        faceParams.x = (startX + dx).coerceIn(minX(), maxX())
                        faceParams.y = OrbLayout.clampY(startY + dy, screenH(), width(), dp(1f))
                        updateFace()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onTap() else { settle(); savePosition() }   // it stays exactly where the user put it
                    true
                }
                else -> false
            }
        }
    }

    private fun settle() {
        val threshold = dp(36f).toInt()
        val nearLeft = faceParams.x - minX() < threshold
        val nearRight = maxX() - faceParams.x < threshold
        if (config?.edgePeek == true && (nearLeft || nearRight)) {
            docked = true; dockedLeft = nearLeft
            slideTo(dockX(), 360)
        } else {
            docked = false
            clampIntoScreen(animate = true)
            positionPrefs.edit().putInt("x", faceParams.x).putInt("y", faceParams.y).apply()
        }
    }

    private fun onTap() {
        docked = false                                   // it was snapped, fully visible – a tap releases it …
        if (expanded) collapseControls() else expandControls()   // … and toggles the controls like anywhere else
        faceView?.bounce()
        videoView?.resume()
    }

    /* ───────────────────────────── controls ───────────────────────────── */

    private fun expandControls() {
        if (expanded || root == null) return
        val buttons = config?.buttons.orEmpty()
        if (buttons.isEmpty()) return
        val host = FrameLayout(context).apply { clipChildren = false }
        controls = host
        controlButtons.clear()
        buttons.forEach { b ->
            val v = ControlButtonView(context, b, config?.accentColor ?: 0xFF7C3AED.toInt()).apply {
                alpha = 0f; scaleX = 0.4f; scaleY = 0.4f
                setOnClickListener { perform(b) }
            }
            host.addView(v)
            controlButtons += v to b
        }
        // The controls live in their own SMALL window (face + orbit) so the rest of the screen keeps
        // working; a tap on the window outside the buttons collapses the fan.
        val (cw, ch) = OrbLayout.controlWindowSize(faceSizePx().toFloat(), dp(1f), buttons)
        controlParams = WindowManager.LayoutParams(
            cw, ch,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.LEFT }
        host.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) { collapseControls(); true } else false }
        expanded = true
        runCatching { wm.addView(host, controlParams) }.onFailure { controls = null; expanded = false; return }
        placeControls()
        controlButtons.forEachIndexed { i, (v, _) ->
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(i * 35L).setDuration(220L).start()
        }
    }

    private fun placeControls() {
        val host = controls ?: return
        if (!::faceParams.isInitialized || !::controlParams.isInitialized) return
        val r = faceParams
        val faceCx = r.x + r.width / 2; val faceCy = r.y + r.height / 2
        // the control window is centred on the face but never leaves the display – a window
        // clips whatever crosses its edge, so every button is placed relative to the face centre
        // INSIDE the (possibly shifted) window, and × moves below the face when there is no room above.
        val winW = controlParams.width; val winH = controlParams.height
        val left = (faceCx - winW / 2f).toInt().coerceIn(0, (screenW() - winW).coerceAtLeast(0))
        val top = (faceCy - winH / 2f).toInt().coerceIn(0, (screenH() - winH).coerceAtLeast(0))
        controlParams.x = left; controlParams.y = top
        runCatching { wm.updateViewLayout(host, controlParams) }
        val fcx = faceCx - left; val fcy = faceCy - top
        val size = dp(OrbLayout.BUTTON_DP).toInt()
        val u = dp(1f)
        val stopBelow = OrbLayout.stopWouldClip(r.y, faceSizePx().toFloat(), u)
        // a tidy vertical column right next to the face (constant gap), on the side facing the
        // screen centre; × sits centred on top of the face (below it when the face is at the very top).
        val positions = OrbLayout.buttonPositions(faceSizePx().toFloat(), u, faceCx < screenW() / 2, controlButtons.map { it.second }, stopBelow)
        controlButtons.forEachIndexed { i, (v, _) ->
            val p = positions[i].second
            val cx = fcx + p.cx
            val cy = fcy + p.cy
            val lp = v.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(size, size).also { v.layoutParams = it }
            lp.width = size; lp.height = size
            lp.leftMargin = (cx - size / 2f).toInt(); lp.topMargin = (cy - size / 2f).toInt()
            lp.gravity = Gravity.TOP or Gravity.LEFT
            v.layoutParams = lp
            v.translationZ = 10f
        }
        host.bringToFront()
    }

    private fun collapseControls() {
        val host = controls ?: run { expanded = false; return }
        controls = null
        expanded = false
        controlButtons.forEach { (v, _) -> v.animate().alpha(0f).scaleX(0.4f).scaleY(0.4f).setDuration(140L).start() }
        handler.postDelayed({ runCatching { wm.removeView(host) } }, 160)
        controlButtons.clear()
    }

    private fun perform(b: MascotButton) {
        collapseControls()
        runCatching {
            when (b) {
                MascotButton.STOP -> controller.stopAgent()
                MascotButton.HOME -> context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                MascotButton.APP -> {
                    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                    if (launch != null) context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
                MascotButton.MIC -> controller.toggleListening()
                MascotButton.CHAT -> controller.openApp()
                MascotButton.TORCH -> device.toggleTorch()
                MascotButton.LOCK -> scope.launch { device.lockScreen() }
                MascotButton.RECENTS -> scope.launch { device.openRecents() }
                MascotButton.CAMERA -> device.openCamera()
                MascotButton.NOTIFICATIONS -> scope.launch { device.openNotifications() }
            }
        }.onFailure { Log.w(TAG, "button ${b.id} failed: ${it.message}") }
    }

    private fun dp(v: Float): Float = v * context.resources.displayMetrics.density

    private companion object { const val TAG = "VeloxMascot" }
}

/* ───────────────────────────── the drawn face ───────────────────────────── */

/* The glossy animated face itself lives in MascotFaceView.kt (same package). */

/** A small round glass button with a hand-drawn glyph (no Compose / no vector resources needed). */
class ControlButtonView(context: Context, private val which: MascotButton, accent: Int) : View(context) {
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0.35f, 0.3f, 1f, intArrayOf(lighten(accent, 0.55f), accent, darken(accent, 0.25f)), floatArrayOf(0f, 0.6f, 1f), android.graphics.Shader.TileMode.CLAMP)
        setShadowLayer(10f, 0f, 4f, 0x33000000)
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f; color = Color.WHITE; alpha = 170 }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private var appIcon: Drawable? = null
    private val rect = RectF()
    private val path = Path()
    private var pressed = false

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        if (which == MascotButton.APP) appIcon = runCatching { context.packageManager.getApplicationIcon(context.packageName) }.getOrNull()
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pressed = true; animate().scaleX(0.9f).scaleY(0.9f).setDuration(90).start(); v.performClick(); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { pressed = false; animate().scaleX(1f).scaleY(1f).setDuration(140).start(); true }
                else -> false
            }
        }
    }

    /** The whole view is the touch target; a press is also a click. */
    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = min(width, height) / 2f - 3f
        c.drawCircle(cx, cy, r, bg)
        c.drawCircle(cx, cy, r - 1.5f, rim)
        val u = r / 12f
        glyph.strokeWidth = 1.9f * u
        when (which) {
            MascotButton.STOP -> { rect.set(cx - 3.6f * u, cy - 3.6f * u, cx + 3.6f * u, cy + 3.6f * u); c.drawRoundRect(rect, 1.2f * u, 1.2f * u, fill) }
            MascotButton.HOME -> {
                path.reset(); path.moveTo(cx - 5f * u, cy - 0.5f * u); path.lineTo(cx, cy - 5f * u); path.lineTo(cx + 5f * u, cy - 0.5f * u)
                path.lineTo(cx + 3.6f * u, cy - 0.5f * u); path.lineTo(cx + 3.6f * u, cy + 4.6f * u); path.lineTo(cx - 3.6f * u, cy + 4.6f * u)
                path.lineTo(cx - 3.6f * u, cy - 0.5f * u); path.close(); c.drawPath(path, glyph)
                rect.set(cx - 1.1f * u, cy + 1.2f * u, cx + 1.1f * u, cy + 4.6f * u); c.drawRect(rect, glyph)
            }
            MascotButton.APP -> appIcon?.let { d ->
                val s = (r * 1.1f).toInt(); d.setBounds((cx - s / 2f).toInt(), (cy - s / 2f).toInt(), (cx + s / 2f).toInt(), (cy + s / 2f).toInt()); d.draw(c)
            } ?: run { c.drawCircle(cx, cy, 4f * u, fill) }
            MascotButton.MIC -> {
                rect.set(cx - 2.2f * u, cy - 5f * u, cx + 2.2f * u, cy + 1.6f * u); c.drawRoundRect(rect, 2.2f * u, 2.2f * u, fill)
                path.reset(); path.moveTo(cx - 4.2f * u, cy - 0.8f * u); path.quadTo(cx - 4.2f * u, cy + 4.2f * u, cx, cy + 4.2f * u); path.quadTo(cx + 4.2f * u, cy + 4.2f * u, cx + 4.2f * u, cy - 0.8f * u)
                c.drawPath(path, glyph)
                c.drawLine(cx, cy + 4.2f * u, cx, cy + 6f * u, glyph)
            }
            MascotButton.CHAT -> {
                path.reset(); path.addRoundRect(RectF(cx - 5f * u, cy - 4.4f * u, cx + 5f * u, cy + 2.4f * u), 2.4f * u, 2.4f * u, Path.Direction.CW)
                c.drawPath(path, glyph)
                path.reset(); path.moveTo(cx - 2.4f * u, cy + 2.2f * u); path.lineTo(cx - 3.6f * u, cy + 4.8f * u); path.lineTo(cx + 0.2f * u, cy + 2.4f * u)
                c.drawPath(path, glyph)
            }
            MascotButton.TORCH -> {
                rect.set(cx - 3f * u, cy - 5.2f * u, cx + 3f * u, cy - 1f * u); c.drawRoundRect(rect, 1.2f * u, 1.2f * u, glyph)
                rect.set(cx - 1.8f * u, cy - 1f * u, cx + 1.8f * u, cy + 5.2f * u); c.drawRoundRect(rect, 0.9f * u, 0.9f * u, fill)
                c.drawPoint(cx, cy - 3.1f, fill)
            }
            MascotButton.LOCK -> {
                path.reset(); path.moveTo(cx - 3.2f * u, cy - 1f * u); path.lineTo(cx - 3.2f * u, cy - 3.2f * u); path.quadTo(cx, cy - 6.6f * u, cx + 3.2f * u, cy - 3.2f * u); path.lineTo(cx + 3.2f * u, cy - 1f * u)
                c.drawPath(path, glyph)
                rect.set(cx - 4.6f * u, cy - 1f * u, cx + 4.6f * u, cy + 4.6f * u); c.drawRoundRect(rect, 1.4f * u, 1.4f * u, fill)
            }
            MascotButton.RECENTS -> {
                rect.set(cx - 4.6f * u, cy - 3.4f * u, cx + 1.4f * u, cy + 2.4f * u); c.drawRoundRect(rect, 1.2f * u, 1.2f * u, glyph)
                rect.set(cx - 1.4f * u, cy - 1.4f * u, cx + 4.6f * u, cy + 4.6f * u); c.drawRoundRect(rect, 1.2f * u, 1.2f * u, fill)
            }
            MascotButton.CAMERA -> {
                rect.set(cx - 5f * u, cy - 3.2f * u, cx + 5f * u, cy + 4f * u); c.drawRoundRect(rect, 1.6f * u, 1.6f * u, glyph)
                rect.set(cx - 2.4f * u, cy - 4.8f * u, cx + 1f * u, cy - 3f * u); c.drawRect(rect, glyph)
                c.drawCircle(cx, cy + 0.4f * u, 2.2f * u, fill)
            }
            MascotButton.NOTIFICATIONS -> {
                path.reset(); path.moveTo(cx - 4.4f * u, cy + 2.6f * u); path.quadTo(cx - 4.4f * u, cy - 4.8f * u, cx, cy - 4.8f * u); path.quadTo(cx + 4.4f * u, cy - 4.8f * u, cx + 4.4f * u, cy + 2.6f * u)
                c.drawPath(path, glyph)
                c.drawLine(cx - 5.4f * u, cy + 2.6f * u, cx + 5.4f * u, cy + 2.6f * u, glyph)
                rect.set(cx - 1.2f * u, cy + 3.4f * u, cx + 1.2f * u, cy + 5f * u); c.drawRoundRect(rect, 0.6f * u, 0.6f * u, fill)
            }
        }
    }

    private fun darken(c: Int, f: Float): Int = Color.rgb((Color.red(c) * (1f - f)).toInt(), (Color.green(c) * (1f - f)).toInt(), (Color.blue(c) * (1f - f)).toInt())
    private fun lighten(c: Int, f: Float): Int = Color.rgb((Color.red(c) + (255 - Color.red(c)) * f).toInt(), (Color.green(c) + (255 - Color.green(c)) * f).toInt(), (Color.blue(c) + (255 - Color.blue(c)) * f).toInt())
}
