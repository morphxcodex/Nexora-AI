package com.velox.ai.service

import kotlin.math.max

/**
 * pure geometry and decisions for the floating face, kept free of Android types so the unit
 * tests can pin them: the tidy column of action buttons, the drag range (down to the real bottom of
 * the display) and the "make room for a video" rules (a user placement always wins).
 */
object OrbLayout {
    data class Pos(val cx: Float, val cy: Float)

    const val BUTTON_DP = 44f
    const val GAP_DP = 10f
    /** Space between the face's edge and the button column. */
    const val SIDE_GAP_DP = 40f
    /** Space between the face's top edge and the × button above it. */
    const val TOP_GAP_DP = 16f
    const val TOP_MARGIN_DP = 8f
    const val BOTTOM_MARGIN_DP = 6f
    /** the face never hangs half off the display – this is the closest it may get to an edge. */
    const val EDGE_MARGIN_DP = 4f
    /** Where a face snapped to an edge sits (fully visible). */
    const val DOCK_MARGIN_DP = 6f

    /**
     * Button centres relative to the face centre (px, [u] = px per dp): × centred on top of the
     * face, every other button in ONE vertical column with a constant gap, on the side that faces
     * the screen centre. The order of [buttons] is kept (top → bottom).
     */
    /** [stopBelow]: the face sits too close to the top of the display for the × above it, so × goes below the face. */
    fun buttonPositions(facePx: Float, u: Float, faceOnLeftHalf: Boolean, buttons: List<MascotButton>, stopBelow: Boolean = false): List<Pair<MascotButton, Pos>> {
        val dir = if (faceOnLeftHalf) 1f else -1f
        val stackX = dir * (facePx / 2f + SIDE_GAP_DP * u)
        val others = buttons.filter { it != MascotButton.STOP }
        val step = (BUTTON_DP + GAP_DP) * u
        return buttons.map { b ->
            if (b == MascotButton.STOP) b to Pos(0f, (if (stopBelow) 1f else -1f) * (facePx / 2f + TOP_GAP_DP * u))
            else b to Pos(stackX, (others.indexOf(b) - (others.size - 1) / 2f) * step)
        }
    }

    /** True when the × above the face would cross the top of the display (face top edge [faceTopY] px). */
    fun stopWouldClip(faceTopY: Int, facePx: Float, u: Float): Boolean =
        faceTopY - (TOP_GAP_DP + BUTTON_DP) * u < 0f

    /** Height of the button column (without ×) in px. */
    fun columnHeightPx(u: Float, count: Int): Float =
        if (count <= 0) 0f else count * BUTTON_DP * u + (count - 1) * GAP_DP * u

    /**
 * The control window (face + column + × on top) in px, centred on the face. It is derived
 * from the real button extents so that EVERY button lies completely inside it – a window clips
 * its content, and a button that crosses the edge is cut in half.
 */
    fun controlWindowSize(facePx: Float, u: Float, buttons: List<MascotButton>): Pair<Int, Int> {
        val column = columnHeightPx(u, buttons.count { it != MascotButton.STOP })
        val halfW = facePx / 2f + (SIDE_GAP_DP + BUTTON_DP / 2f + EDGE_MARGIN_DP) * u
        val halfH = max(
            facePx / 2f + (TOP_GAP_DP + BUTTON_DP / 2f + EDGE_MARGIN_DP) * u,
            (column + GAP_DP * u) / 2f + EDGE_MARGIN_DP * u,
        )
        return (2f * halfW).toInt() to (2f * halfH).toInt()
    }

    /** True when the button at [pos] (centre relative to the face centre) lies completely inside the [window]. */
    fun fitsWindow(pos: Pos, u: Float, window: Pair<Int, Int>): Boolean {
        val half = BUTTON_DP * u / 2f
        return kotlin.math.abs(pos.cx) + half <= window.first / 2f + 0.5f && kotlin.math.abs(pos.cy) + half <= window.second / 2f + 0.5f
    }

    /** Horizontal range for the face's left edge: fully on the display, never half off it. */
    fun xRange(screenW: Int, width: Int, u: Float): IntRange {
        val m = (EDGE_MARGIN_DP * u).toInt()
        return m..max(m, screenW - width - m)
    }

    fun clampX(x: Int, screenW: Int, width: Int, u: Float): Int {
        val r = xRange(screenW, width, u)
        return x.coerceIn(r.first, r.last)
    }

    /** X of a face snapped to the left / right edge – fully visible. */
    fun dockX(dockLeft: Boolean, screenW: Int, width: Int, u: Float): Int =
        if (dockLeft) (DOCK_MARGIN_DP * u).toInt() else max((DOCK_MARGIN_DP * u).toInt(), screenW - width - (DOCK_MARGIN_DP * u).toInt())

    /** Vertical range for the face's top edge: from just below the top of the display down to its real bottom. */
    fun yRange(screenH: Int, width: Int, u: Float): IntRange {
        val top = (TOP_MARGIN_DP * u).toInt()
        val bottom = max(top, screenH - width - (BOTTOM_MARGIN_DP * u).toInt())
        return top..bottom
    }

    fun clampY(y: Int, screenH: Int, width: Int, u: Float): Int {
        val r = yRange(screenH, width, u)
        return y.coerceIn(r.first, r.last)
    }
}

/** when the face steps aside for a video – and when it must not. */
object MascotDodge {
    /** Quiet time after playback ends before the face glides back / the user's placement lock lifts. */
    const val QUIET_MS = 3_000L

    /** Step aside only while something plays, the face is visible, no buttons are open and the user has not placed it during this playback. */
    fun shouldDodge(playing: Boolean, dodging: Boolean, hiddenByUser: Boolean, expanded: Boolean, userPlacedDuringPlayback: Boolean, shown: Boolean): Boolean =
        playing && shown && !dodging && !hiddenByUser && !expanded && !userPlacedDuringPlayback

    fun quietLongEnough(quietForMs: Long): Boolean = quietForMs >= QUIET_MS

    /** True while the user's placement stays in force: during playback, and until the quiet time after it. */
    fun placementLocks(userPlaced: Boolean, playing: Boolean, quietLongEnough: Boolean): Boolean =
        userPlaced && (playing || !quietLongEnough)
}
