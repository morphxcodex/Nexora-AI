package com.velox.ai.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Emergency "Stop" button floating above every app while the agent is running.
 * Implemented with classic Views (no ComposeView) so it does not need a lifecycle owner.
 * Draggable; its ring turns red while the agent is actively controlling the screen.
 */
@Singleton
class KillSwitchOverlay @Inject constructor(
    @ApplicationContext private val context: Context,
    private val controller: AgentController,
) {

    private var view: TextView? = null
    private var busy = false
    private val wm: WindowManager get() = context.getSystemService(WindowManager::class.java)

    fun show() {
        if (view != null || !Settings.canDrawOverlays(context)) return
        val size = dp(56f).toInt()
        val textView = TextView(context).apply {
            text = "STOP"
            textSize = 11f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            elevation = 10f
            background = ring(busy)
            contentDescription = "Stop Velox agent"
            setOnClickListener { controller.stopAgent() }
        }
        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(12f).toInt()
            y = dp(140f).toInt()
        }
        makeDraggable(textView, params)
        try {
            wm.addView(textView, params)
            view = textView
        } catch (t: Throwable) {
            view = null
        }
    }

    fun hide() {
        view?.let { v -> runCatching { wm.removeView(v) } }
        view = null
    }

    /** Red ring while a tool is controlling the screen. */
    fun setBusy(b: Boolean) {
        if (busy == b) return
        busy = b
        view?.apply {
            background = ring(b)
            alpha = if (b) 1f else 0.88f
        }
    }

    val isShowing: Boolean get() = view != null

    /**
     * Brief ripple where the agent just tapped, so the user can see what is being pressed.
     * Needs the Display-over-other-apps permission; silently does nothing without it.
     * Must be called on the main thread.
     */
    fun flashTap(x: Float, y: Float) {
        if (!Settings.canDrawOverlays(context)) return
        runCatching {
            val size = dp(44f).toInt()
            val dot = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    colors = intArrayOf(0x99FFFFFF.toInt(), 0x00FFFFFF.toInt())
                    setStroke(dp(2.5f).toInt(), 0xCC7C3AED.toInt())
                }
                alpha = 0f
                // the solid centre dot (like Android's "Show taps")
                addView(View(context).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE67C3AED.toInt()) }
                }, FrameLayout.LayoutParams(dp(14f).toInt(), dp(14f).toInt(), Gravity.CENTER))
            }
            val params = WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                this.x = (x - size / 2f).toInt()
                this.y = (y - size / 2f).toInt()
            }
            wm.addView(dot, params)
            dot.animate().alpha(1f).scaleX(1.5f).scaleY(1.5f).setDuration(160L)
                .withEndAction {
                    dot.animate().alpha(0f).scaleX(2.1f).scaleY(2.1f).setDuration(260L)
                        .withEndAction { runCatching { wm.removeView(dot) } }
                        .start()
                }
                .start()
        }
    }

    /**
     * A dot that travels along the swipe the agent performs (start → end over [durationMs]) with a
     * fading trail, so a scroll looks like a finger moving across the screen. Main thread only.
     */
    fun flashSwipe(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long = 420L) {
        if (!Settings.canDrawOverlays(context)) return
        runCatching {
            val size = dp(40f).toInt()
            val dot = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    colors = intArrayOf(0x80FFFFFF.toInt(), 0x00FFFFFF.toInt())
                    setStroke(dp(2.5f).toInt(), 0xCC7C3AED.toInt())
                }
                addView(View(context).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE67C3AED.toInt()) }
                }, FrameLayout.LayoutParams(dp(14f).toInt(), dp(14f).toInt(), Gravity.CENTER))
                alpha = 0f
            }
            val params = WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.LEFT; x = (fromX - size / 2f).toInt(); y = (fromY - size / 2f).toInt() }
            wm.addView(dot, params)
            dot.animate().alpha(1f).setDuration(80L).withEndAction {
                dot.animate().x(toX - size / 2f).y(toY - size / 2f).setDuration(durationMs).withEndAction {
                    dot.animate().alpha(0f).scaleX(1.8f).scaleY(1.8f).setDuration(180L).withEndAction { runCatching { wm.removeView(dot) } }.start()
                }.start()
            }.start()
            // trail: three faint ghosts left along the path
            for (i in 1..3) {
                val t = i / 4f
                val ghost = View(context).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x667C3AED.toInt()) }
                    alpha = 0f
                }
                val gs = dp(12f).toInt()
                val gp = WindowManager.LayoutParams(
                    gs, gs,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply { gravity = Gravity.TOP or Gravity.LEFT; x = (fromX + (toX - fromX) * t - gs / 2f).toInt(); y = (fromY + (toY - fromY) * t - gs / 2f).toInt() }
                wm.addView(ghost, gp)
                ghost.animate().alpha(1f).setStartDelay((durationMs * t).toLong()).setDuration(60L).withEndAction {
                    ghost.animate().alpha(0f).setDuration(260L).withEndAction { runCatching { wm.removeView(ghost) } }.start()
                }.start()
            }
        }
    }

    /* ───────────────────────── internals ───────────────────────── */

    private fun ring(alert: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        colors = if (alert) intArrayOf(0xFFB3123C.toInt(), 0xFF5A0A22.toInt()) else intArrayOf(0xFF2A1A5E.toInt(), 0xFF141722.toInt())
        setStroke(dp(2f).toInt(), if (alert) 0xFFFF3B5C.toInt() else 0xFF00F0FF.toInt())
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(v: TextView, params: WindowManager.LayoutParams) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        v.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y; moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (Math.abs(dx) + Math.abs(dy) > 12) moved = true
                    if (moved) {
                        // Gravity is TOP|END, so x grows leftwards.
                        params.x = (startX - dx).coerceAtLeast(0)
                        params.y = (startY + dy).coerceAtLeast(0)
                        runCatching { wm.updateViewLayout(v, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) v.performClick()
                    true
                }
                else -> false
            }
        }
    }

    private fun dp(value: Float): Float = value * context.resources.displayMetrics.density

    @Suppress("unused")
    private fun View.log() = toString()
}
