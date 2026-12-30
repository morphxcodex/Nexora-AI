package com.velox.ai.service

import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import com.velox.ai.ai.Fuzzy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import java.util.ArrayDeque
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Safe, main-thread-confined access to the live [VeloxAccessibilityService].
 * The service registers itself in `onServiceConnected`; every other component
 * (tool executor, messaging automation) talks to the screen through this bridge.
 *
 * All public functions are suspending and return benign defaults (`null` / `false`)
 * when the service is not enabled – callers turn that into a user-facing message.
 */
@Singleton
class AccessibilityBridge @Inject constructor(private val overlay: KillSwitchOverlay) {

    @Volatile var service: VeloxAccessibilityService? = null
    /** Package of the app currently in the foreground (tracked from WINDOW_STATE_CHANGED events). */
    @Volatile var foregroundPackage: String? = null
    /** the last click found its element but the element was disabled (greyed out). */
    @Volatile var lastClickDisabled: Boolean = false

    val isConnected: Boolean get() = service != null

    /* ───────────────────────────── public API ───────────────────────────── */

    /** Waits up to [timeoutMs] for a node matching [predicate] anywhere on screen. */
    suspend fun find(predicate: (AccessibilityNodeInfo) -> Boolean, timeoutMs: Long = 3000): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            val node = withService { s -> searchRoots(s).firstNotNullOfOrNull { findBfs(it, predicate) } }
            if (node != null) return node
            if (SystemClock.uptimeMillis() >= deadline) return null
            delay(150)
        }
    }

    /** Finds and clicks a node. Falls back to a tap gesture at the node's centre. */
    suspend fun click(predicate: (AccessibilityNodeInfo) -> Boolean, timeoutMs: Long = 3000): Boolean {
        val node = find(predicate, timeoutMs) ?: return false
        return clickNode(node)
    }

    /**
     * Clicks the element whose visible text / content-description matches [text]. Matching goes
     * from strict to loose, always preferring visible, clickable nodes – and never confusing a
     * word with a longer one ("Play" must not hit "Playlist"):
     *   exact → same after normalising case / punctuation / spacing → whole-word containment
     *   (clickable first, then any) → plain substring (clickable first, then any).
     * A short ripple marks the spot that was tapped.
     */
    suspend fun clickText(text: String, timeoutMs: Long = 3000): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        lastClickDisabled = false
        val norm = normalize(t)
        val word = wordPattern(norm)
        val each = (timeoutMs / 6).coerceAtLeast(200L)
        // a result row beats the search box that happens to contain the same text – non-editable nodes first.
        click({ n -> n.isVisibleToUser && !n.isEditable && labels(n).any { it.equals(t, true) } }, each).let { if (it) return true }
        click({ n -> n.isVisibleToUser && labels(n).any { it.equals(t, true) } }, each).let { if (it) return true }
        click({ n -> n.isVisibleToUser && labels(n).any { normalize(it) == norm } }, each).let { if (it) return true }
        val whole: (AccessibilityNodeInfo) -> Boolean = { n -> n.isVisibleToUser && labels(n).any { word.containsMatchIn(normalize(it)) } }
        click({ n -> whole(n) && (n.isClickable || n.parent?.isClickable == true) }, each).let { if (it) return true }
        click(whole, each).let { if (it) return true }
        val near: (AccessibilityNodeInfo) -> Boolean = { n -> n.isVisibleToUser && labels(n).any { Fuzzy.similar(it, t) } }
        click({ n -> near(n) && (n.isClickable || n.parent?.isClickable == true) }, each).let { if (it) return true }
        val loose: (AccessibilityNodeInfo) -> Boolean = { n ->
            // a label may only be "contained in the target" when it carries most of it –
            // "Infinity" must never stand in for "Infinity Codex".
            n.isVisibleToUser && labels(n).any { it.contains(t, true) || (t.length >= 3 && it.length >= 3 && t.contains(it, true) && it.length >= t.length * 0.6f) }
        }
        click({ n -> loose(n) && (n.isClickable || n.parent?.isClickable == true) }, each).let { if (it) return true }
        return click(loose, each)
    }

    /** "Play" as a whole word – letters / digits directly around it ("Playlist", "Autoplay") break the match. */
    private fun wordPattern(norm: String): Regex =
        Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(norm) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

    /** Long-presses the first element whose label contains [text] (context menus, options). */
    suspend fun longClickText(text: String, timeoutMs: Long = 3000): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val node = find({ n -> n.isVisibleToUser && labels(n).any { it.contains(t, true) } }, timeoutMs) ?: return false
        return withService { s ->
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.isEmpty) return@withService false
            overlay.flashTap(rect.exactCenterX(), rect.exactCenterY())
            pressAt(s, rect.exactCenterX(), rect.exactCenterY(), 650L)
        } ?: false
    }

    suspend fun clickNode(node: AccessibilityNodeInfo): Boolean =
        withService { s -> clickNode(s, node) } ?: false

    /**
     * Types [text] into the focused editable field; when nothing is focused it taps the first
     * visible editable field first (so the keyboard opens and the caret lands in it), then sets the text.
     */
    suspend fun typeText(text: String): Boolean = withService { s ->
        val editable = findBfsAny(s) { it.isEditable && it.isFocused }
            ?: findBfsAny(s) { it.isEditable && it.isVisibleToUser }?.also { clickNode(s, it) }
        editable != null && setText(editable, text)
    } ?: false

    /** Scans all windows for an editable node and sets its text (used by chat apps). */
    suspend fun setTextOnFirstEditable(text: String): Boolean = withService { s ->
        val editable = findBfsAny(s) { it.isEditable } ?: return@withService false
        setText(editable, text)
    } ?: false

    /** One real finger-like swipe (accessibility gesture) in [direction]; [times] repeats the swipe. */
    suspend fun scroll(direction: String, times: Int = 1, durationMs: Long = 420): Boolean = withService { s ->
        var ok = true
        val n = times.coerceIn(1, 20)
        for (i in 0 until n) {
            if (!scrollInternal(s, direction, durationMs)) ok = false
            if (i < n - 1) delay(durationMs + 180)   // a newly dispatched gesture cancels the one in progress – let it finish first
        }
        ok
    } ?: false

    /** A single slow, gentle swipe – one step of a continuous scroll. */
    suspend fun scrollOnce(direction: String, durationMs: Long = 420): Boolean = scroll(direction, 1, durationMs)

    suspend fun globalAction(action: Int): Boolean = withService { it.performGlobalAction(action) } ?: false

    /** Presses Enter/IME action on the focused field, or taps a Send/Search/Go style button. */
    suspend fun pressEnter(): Boolean = withService { s ->
        val focused = findBfsAny(s) { it.isFocused && it.isEditable }
        if (focused != null && android.os.Build.VERSION.SDK_INT >= 30 &&
            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        ) return@withService true
        val submit = findBfsAny(s) { n ->
            val label = (n.text ?: n.contentDescription)?.toString()?.lowercase() ?: return@findBfsAny false
            n.isClickable && (label == "send" || label == "search" || label == "go" || label == "enter" || label == "done" || label == "submit" || label == "ok" || label.startsWith("send"))
        }
        submit != null && clickNode(s, submit)
    } ?: false

    /**
     * Taps the first video of a YouTube results list: prefers a thumbnail, then any item whose
     * description carries a channel (" by ") or a duration (m:ss), then the first title view.
     * Search bars, tabs, menus and chips are skipped.
     */
    suspend fun clickFirstVideo(): Boolean = withService { s ->
        val idOf = { n: AccessibilityNodeInfo -> n.viewIdResourceName?.lowercase() ?: "" }
        val skip = listOf("search", "menu", "tab", "button", "chip", "filter", "avatar", "notification", "account", "toolbar", "header", "banner", "drawer", "navigation", "shorts", "stories", "carousel", "player")
        val clickable = { n: AccessibilityNodeInfo -> n.isVisibleToUser && (n.isClickable || n.parent?.isClickable == true) && skip.none { idOf(n).contains(it) } }
        val duration = Regex("\\d{1,2}:\\d{2}")
        val described: (AccessibilityNodeInfo) -> Boolean = { it.contentDescription?.toString()?.let { d -> d.contains(" by ") || duration.containsMatchIn(d) } == true }
        val node = findBfsAny(s) { clickable(it) && idOf(it).contains("thumbnail") }
            ?: findBfsAny(s) { clickable(it) && described(it) }
            ?: findBfsAny(s) { clickable(it) && idOf(it).contains("title") }
            // last resort: a result row that is visible but not marked clickable – tapped at its centre
            ?: findBfsAny(s) { it.isVisibleToUser && idOf(it).contains("thumbnail") }
            ?: findBfsAny(s) { it.isVisibleToUser && described(it) && it.text.isNullOrBlank() }
            ?: return@withService false
        clickNode(s, if (node.isClickable) node else node.parent ?: node)
    } ?: false

    /**
 * what sits under a screen point (fractions 0..1) – the deepest visible node whose bounds
 * contain it, e.g. "[button] Search {search_button}". `null` when the spot is empty. Used so a
 * positional tap never lands blind: the model is told what it is about to hit.
 */
    suspend fun describePoint(fx: Float, fy: Float): String? = withService { s ->
        val (x, y) = screenPoint(s, fx, fy)
        val r = Rect()
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collect(s, { n -> n.isVisibleToUser }, nodes, 1200)
        for (n in nodes) {
            n.getBoundsInScreen(r)
            if (r.isEmpty || !r.contains(x.toInt(), y.toInt())) continue
            val area = r.width().toLong() * r.height()
            if (area < bestArea) { bestArea = area; best = n }
        }
        val n = best ?: return@withService null
        val lab = labels(n).firstOrNull() ?: generateSequence(n.parent) { it.parent }.take(3).firstNotNullOfOrNull { labels(it).firstOrNull() }
        val kind = when {
            n.isEditable -> "input"
            n.isCheckable -> "toggle"
            n.isClickable -> "button"
            n.isScrollable -> "list"
            else -> "text"
        }
        "[" + kind + "] " + (lab ?: "(no label)") + (n.viewIdResourceName?.let { " {" + it.substringAfter(':') + "}" } ?: "")
    }

    /** Taps at a position given as fractions of the screen (0..1) – positional fallback when no node is found. */
    suspend fun tapRelative(fx: Float, fy: Float): Boolean = withService { s ->
        val (x, y) = screenPoint(s, fx, fy)
        overlay.flashTap(x, y)
        tapAt(s, x, y)
    } ?: false

    /**
     * Taps the same relative point [times] times, [gapMs] apart – e.g. YouTube's double-tap on the
     * right / left half of the video seeks 10 s forward / back and keeps adding 10 s per extra tap.
     */
    suspend fun tapRelativeTimes(fx: Float, fy: Float, times: Int, gapMs: Long = 160): Boolean = withService { s ->
        val (x, y) = screenPoint(s, fx, fy)
        val n = times.coerceIn(1, 12)
        for (i in 0 until n) {
            overlay.flashTap(x, y)
            tapAt(s, x, y)
            if (i < n - 1) delay(gapMs)
        }
        true
    } ?: false

    /** A real finger-like swipe between two relative points (0..1 of the active window) with a visible trail. */
    suspend fun swipeRelative(fromFx: Float, fromFy: Float, toFx: Float, toFy: Float, durationMs: Long = 420): Boolean = withService { s ->
        val (x1, y1) = screenPoint(s, fromFx, fromFy)
        val (x2, y2) = screenPoint(s, toFx, toFy)
        swipeOn(s, x1, y1, x2, y2, durationMs)
    } ?: false

    /** Screen size in pixels of the active window (falls back to the display metrics). */
    suspend fun screenSize(): Pair<Int, Int>? = withService { s -> screenRect(s).let { it.width() to it.height() } }

    /**
 * positional taps (tap_xy, swipes, the tap-dot) are relative to the REAL display – status
 * and navigation bars included – never to the active window. The active window can be a popup,
 * a dialog or the keyboard, and its bounds made every relative tap land in the wrong place.
 */
    private fun screenRect(s: VeloxAccessibilityService): Rect {
        runCatching {
            val wm = s.getSystemService(WindowManager::class.java) ?: return@runCatching
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.currentWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) return Rect(b)
            } else {
                @Suppress("DEPRECATION")
                val m = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(m)
                if (m.widthPixels > 0 && m.heightPixels > 0) return Rect(0, 0, m.widthPixels, m.heightPixels)
            }
        }
        val m = s.resources.displayMetrics
        return Rect(0, 0, m.widthPixels, m.heightPixels)
    }

    private fun screenPoint(s: VeloxAccessibilityService, fx: Float, fy: Float): Pair<Float, Float> {
        val rect = screenRect(s)
        return rect.left + rect.width() * fx.coerceIn(0f, 1f) to rect.top + rect.height() * fy.coerceIn(0f, 1f)
    }

    /** Clicks the first visible, clickable node whose label matches [regex] (e.g. "Skip ad"). */
    suspend fun clickTextMatching(regex: Regex, timeoutMs: Long = 1000): Boolean {
        val node = find({ n -> n.isVisibleToUser && labels(n).any { regex.containsMatchIn(it) } && (n.isClickable || n.parent?.isClickable == true) }, timeoutMs) ?: return false
        return clickNode(node)
    }

    /** True when the watch page (player + comments / related) is on screen, false on a results list. */
    suspend fun looksLikeYouTubePlayer(): Boolean {
        val watch = Regex("^(comments?|related|share|save|download|report|description|show more|subscribe|subscribed)$", RegexOption.IGNORE_CASE)
        return find({ n -> n.isVisibleToUser && (n.viewIdResourceName?.contains("player") == true || labels(n).any { watch.matches(it.trim()) }) }, 900) != null
    }

    /* ───────────────────── careful in-app search (YouTube, Telegram, …) ───────────────────── */

    /**
 * Taps the app's search icon – never the profile / account icon next to it: the node must carry a
 * box (editable) is on screen.
 */
    suspend fun openSearch(): Boolean {
        val idSearch = { n: AccessibilityNodeInfo ->
            val id = n.viewIdResourceName?.lowercase() ?: ""
            id.endsWith(":id/menu_item_search") || id.endsWith(":id/search_button") || id.endsWith(":id/search_icon") || id.endsWith(":id/search") || id.endsWith(":id/action_search") || id.endsWith(":id/search_bar")
        }
        val labelSearch = { n: AccessibilityNodeInfo -> labels(n).any { it.trim().equals("Search", true) || it.trim() == "খুঁজুন" || it.trim() == "অনুসন্ধান" } }
        val forbidden = listOf("account", "avatar", "profile", "menu_item_profile", "notification", "cast", "more")
        val node = find({ n ->
            val id = n.viewIdResourceName?.lowercase() ?: ""
            n.isVisibleToUser && !n.isEditable && (n.isClickable || n.parent?.isClickable == true) &&
                forbidden.none { id.contains(it) } && (idSearch(n) || labelSearch(n))
        }, 2_500) ?: return false
        if (!clickNode(node)) return false
        return find({ n -> n.isVisibleToUser && (n.isEditable || n.isFocused) }, 3_000) != null
    }

    /** True once a results list is on screen: at least [min] visible title rows (view-id …:id/title) or a "results" view. */
    suspend fun waitForResults(min: Int = 2, timeoutMs: Long = 6_000): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            val count = withService { s ->
                val found = ArrayList<AccessibilityNodeInfo>()
                collect(s, { n -> n.isVisibleToUser && (n.viewIdResourceName?.endsWith(":id/title") == true || n.viewIdResourceName?.contains("results") == true) }, found, 60)
                found.size
            } ?: 0
            if (count >= min) return true
            if (SystemClock.uptimeMillis() >= deadline) return false
            delay(250)
        }
    }

    /**
     * Picks the result whose title fits [query] best and taps it: exact title first, then the best
     * word overlap, "official" titles preferred, lyric / reaction / cover variants and very long
     * (playlist) titles demoted, upper rows preferred on a tie. Returns the tapped title or null
     * when nothing matches well enough – then nothing is tapped.
     */
    suspend fun clickBestResult(query: String): String? = withService { s ->
        val rows = ArrayList<AccessibilityNodeInfo>()
        collect(s, { n -> n.isVisibleToUser && n.viewIdResourceName?.endsWith(":id/title") == true && !n.text.isNullOrBlank() }, rows, 60)
        if (rows.isEmpty()) return@withService null
        val rect = Rect()
        rows.sortBy { it.getBoundsInScreen(rect); rect.top }
        val qWords = query.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.length >= 2 }.toSet()
        val qn = Fuzzy.normalize(query)
        if (qWords.isEmpty()) return@withService null
        var best: AccessibilityNodeInfo? = null
        var bestScore = -1f
        var bestTitle = ""
        rows.forEachIndexed { idx, n ->
            val title = n.text?.toString()?.trim().orEmpty()
            val tl = title.lowercase()
            val hits = qWords.count { tl.contains(it) }
            var score = when {
                Fuzzy.normalize(title) == qn -> 100f
                tl.contains(query.lowercase().trim()) -> 84f
                else -> 60f * hits / qWords.size
            }
            if (Regex("official|অফিসিয়াল").containsMatchIn(tl)) score += 8f
            if (Regex("\\b(lyrics?|lyric video|audio only|teaser|trailer|reaction|review|cover|remix|ringtone|status video|whatsapp status)\\b").containsMatchIn(tl)) score -= 7f
            if (title.length > 110) score -= 15f
            score -= idx * 0.5f
            if (score > bestScore) { bestScore = score; best = n; bestTitle = title }
        }
        if (best == null || bestScore < 30f) null else if (clickNode(s, best)) bestTitle else null
    }

    /** Dismisses YouTube's sign-in / Premium prompts ("Not now", "No thanks", …) when one covers the player. */
    suspend fun dismissYouTubePrompt(): Boolean {
        val dismiss = Regex("^(not now|no thanks|maybe later|later|skip|skip ad|skip ads|dismiss|close|no, thanks)$", RegexOption.IGNORE_CASE)
        val node = find({ n -> n.isVisibleToUser && labels(n).any { dismiss.matches(it.trim()) } && (n.isClickable || n.parent?.isClickable == true) }, 500) ?: return false
        return clickNode(node)
    }

    /**
     * Human-readable dump of the current screen for the model – every visible label, button,
     * toggle (with its state) and input field (with its text), each with its position on the
     * screen as fractions (0.00 = left/top edge, 1.00 = right/bottom edge), e.g.
     * `- [button] Send @(.92 .86)` – so a tap can be aimed exactly even without a label.
     */
    suspend fun readScreen(): String = withService { s -> readScreenInternal(s) }
        ?: "ERROR: Accessibility service is not enabled. Ask the user to enable it in Settings → Permissions → Accessibility Service."

    /**
 * a real screenshot of the whole display (downscaled JPEG), API 30+ – the model sees the
 * screen like the user does. Null when the platform cannot take one (older Android, or the
 * service lacks the permission); the text dump is then all the model gets.
 */
    suspend fun captureScreen(): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val s = service ?: return null
        val shot = withContext(Dispatchers.Main) { takeScreenshot(s) } ?: return null
        return withContext(Dispatchers.IO) { runCatching { toJpeg(shot) }.getOrNull() }
    }

    /**
     * takeScreenshot(Executor, Callback) exists since API 30, takeScreenshot(displayId, Executor, Callback)
     * since API 35 – resolved reflectively so the same call works on every Android version.
     */
    private fun screenshotMethod(): java.lang.reflect.Method? {
        val cls = android.accessibilityservice.AccessibilityService::class.java
        val exec = java.util.concurrent.Executor::class.java
        val cb = android.accessibilityservice.AccessibilityService.TakeScreenshotCallback::class.java
        return runCatching { cls.getMethod("takeScreenshot", exec, cb) }.getOrNull()
            ?: runCatching { cls.getMethod("takeScreenshot", Int::class.javaPrimitiveType, exec, cb) }.getOrNull()
    }

    private suspend fun takeScreenshot(s: VeloxAccessibilityService): android.accessibilityservice.AccessibilityService.ScreenshotResult? = suspendCancellableCoroutine { cont ->
        val callback = object : android.accessibilityservice.AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(screenshot: android.accessibilityservice.AccessibilityService.ScreenshotResult) {
                if (cont.isActive) cont.resume(screenshot) else screenshot.hardwareBuffer.close()
            }
            override fun onFailure(code: Int) { Log.w(TAG, "screenshot failed: $code"); if (cont.isActive) cont.resume(null) }
        }
        val executor = ContextCompat.getMainExecutor(s)
        val method = screenshotMethod()
        runCatching {
            if (method == null) throw IllegalStateException("takeScreenshot not available")
            if (method.parameterTypes.size == 3) method.invoke(s, 0, executor, callback) else method.invoke(s, executor, callback)
        }.onFailure { Log.w(TAG, "screenshot error: ${it.message}"); if (cont.isActive) cont.resume(null) }
    }

    private fun toJpeg(shot: android.accessibilityservice.AccessibilityService.ScreenshotResult): ByteArray? {
        val buffer = shot.hardwareBuffer
        val colorSpace = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) shot.colorSpace else null
        val hardware = Bitmap.wrapHardwareBuffer(buffer, colorSpace)
        val source = hardware?.copy(Bitmap.Config.ARGB_8888, false)
        buffer.close()
        val bmp = source ?: return null
        val scale = (SCREENSHOT_MAX_PX.toFloat() / maxOf(bmp.width, bmp.height)).coerceAtMost(1f)
        val out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
        val bytes = java.io.ByteArrayOutputStream().use { bo -> out.compress(Bitmap.CompressFormat.JPEG, 62, bo); bo.toByteArray() }
        if (out !== bmp) out.recycle()
        bmp.recycle()
        return bytes
    }

    /** Text currently in the message composer: the focused input field, else the first editable field. */
    suspend fun composerText(): String? = withService { s ->
        (findBfsAny(s) { it.isFocused && it.isEditable } ?: findBfsAny(s) { it.isEditable && it.isVisibleToUser })?.text?.toString()
    }

    /**
 * presses a messenger's Send button and PROVES it – the composer must be empty afterwards
 * (or the screen must have moved on). Tries the semantic click first, then a real tap on the
 * button's centre, then the keyboard's Enter action; never reports "sent" on faith.
 */
    suspend fun pressSend(): String = withService { s ->
        val before = "${foregroundPackage ?: ""}|${readScreenInternal(s).hashCode()}"
        val label = Regex("^(send|send message|send now|send to|পাঠান|পাঠাও|পাঠিয়ে দিন|পাঠানো)$", RegexOption.IGNORE_CASE)
        val idOk = { n: AccessibilityNodeInfo -> n.viewIdResourceName?.lowercase()?.let { id -> id.endsWith(":id/send") || id.endsWith(":id/send_btn") || id.endsWith(":id/send_button") || id.endsWith(":id/btn_send") || id.endsWith(":id/send_button_v2") } == true }
        val screen = screenRect(s)
        val candidates = ArrayList<AccessibilityNodeInfo>()
        collect(s, { n ->
            if (!n.isVisibleToUser) return@collect false
            val r = Rect(); n.getBoundsInScreen(r)
            if (!r.intersect(screen) || r.isEmpty || r.width() > screen.width() * 0.6f) return@collect false
            n.isClickable && (idOk(n) || n.contentDescription?.toString()?.let { label.matches(it.trim()) } == true || n.text?.toString()?.let { label.matches(it.trim()) } == true)
        }, candidates, 40)
        // the real Send button sits in the lower part of the screen and is small – prefer that
        candidates.sortByDescending { n -> Rect().also { n.getBoundsInScreen(it) }.centerY() }
        for (node in candidates.take(4)) {
            val r = Rect(); node.getBoundsInScreen(r)
            val inLowerHalf = r.centerY() > screen.centerY()
            if (!inLowerHalf) continue
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(700)
            if (sentConfirmed(before)) return@withService "Sent – the Send button was pressed and the message field is empty again."
            overlay.flashTap(r.exactCenterX(), r.exactCenterY())
            tapAt(s, r.exactCenterX(), r.exactCenterY())
            delay(700)
            if (sentConfirmed(before)) return@withService "Sent – tapped the Send button and the message field is empty again."
        }
        pressEnter()
        delay(700)
        if (sentConfirmed(before)) return@withService "Sent – with the keyboard's Enter action (no Send button found)."
        "ERROR: The message is typed but the Send button did not respond – nothing was sent. Do not claim it was sent."
    } ?: "ERROR: Accessibility service is not enabled."

    private suspend fun sentConfirmed(before: String?): Boolean = composerText().isNullOrBlank()

    /** Breadth-first collection of up to [max] nodes matching [predicate]. */
    private fun collect(s: VeloxAccessibilityService, predicate: (AccessibilityNodeInfo) -> Boolean, out: ArrayList<AccessibilityNodeInfo>, max: Int) {
        for (root in searchRoots(s)) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited++ < 3000 && out.size < max) {
                val node = queue.removeFirst()
                if (predicate(node)) out += node
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
            }
        }
    }

    /* ───────────────────────────── internals (main thread) ───────────────────────────── */

    private suspend fun <T> withService(block: suspend (VeloxAccessibilityService) -> T): T? {
        val s = service ?: return null
        return withContext(Dispatchers.Main) { runCatching { block(s) }.getOrNull() }
    }

    private fun searchRoots(s: VeloxAccessibilityService): List<AccessibilityNodeInfo> {
        val roots = ArrayList<AccessibilityNodeInfo>(2)
        s.rootInActiveWindow?.let(roots::add)
        s.windows.forEach { w -> w.root?.let { r -> if (roots.none { it == r }) roots += r } }
        return roots
    }

    private fun findBfsAny(s: VeloxAccessibilityService, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        searchRoots(s).firstNotNullOfOrNull { findBfs(it, predicate) }

    private fun findBfs(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean,
        maxNodes: Int = 3000,
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < maxNodes) {
            val node = queue.removeFirst()
            if (predicate(node)) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
        }
        return null
    }

    /**
     * Clicks [node]: the semantic ACTION_CLICK on the nearest clickable ancestor when there is one
     * (no coordinates involved, so it can never miss), otherwise a real tap at the centre of the
     * part of the node that is actually ON the display (a half-scrolled row is tapped where it is
     * visible, never outside the screen). The tap-dot shows the exact spot either way.
     */
    private fun clickNode(s: VeloxAccessibilityService, node: AccessibilityNodeInfo): Boolean {
        val screen = screenRect(s)
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val visible = if (rect.intersect(screen) && !rect.isEmpty) rect else null
        if (visible != null) overlay.flashTap(visible.exactCenterX(), visible.exactCenterY())
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        // a greyed-out button cannot be pressed – say so instead of tapping on nothing and reporting success
        if (target != null && !target.isEnabled) { lastClickDisabled = true; return false }
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        if (visible == null) {
            Log.w(TAG, "click: node is not on the display (bounds $rect, screen $screen)")
            return false
        }
        val x = visible.exactCenterX()
        val y = visible.exactCenterY()
        Log.i(TAG, "tap (${x.toInt()}, ${y.toInt()}) <- node $rect on $screen")
        return tapAt(s, x, y)
    }

    private fun tapAt(s: VeloxAccessibilityService, x: Float, y: Float): Boolean = pressAt(s, x, y, 60L)
    private fun pressAt(s: VeloxAccessibilityService, x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return runCatching { s.dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }
    private fun labels(n: AccessibilityNodeInfo): List<String> = listOfNotNull(
        n.text?.toString()?.takeIf { it.isNotBlank() },
        n.contentDescription?.toString()?.takeIf { it.isNotBlank() },
    )
    /** lower-case, punctuation / whitespace collapsed – "Send  now:" and "send now" compare equal. */
    private fun normalize(v: String): String = v.lowercase().replace(Regex("[\\s\\p{Punct}।、…·]+"), " ").trim()

    private fun swipeOn(s: VeloxAccessibilityService, fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long = 420): Boolean {
        overlay.flashSwipe(fromX, fromY, toX, toY, durationMs)
        val path = Path().apply { moveTo(fromX, fromY); lineTo(toX, toY) }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return runCatching { s.dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    private fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        // Fallback for apps that reject SET_TEXT: focus → copy → paste.
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val s = service ?: return false
        val clipboard = s.getSystemService(ClipboardManager::class.java) ?: return false
        return runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText("velox", text))
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
    }

    /**
     * Scrolls the screen the way the user does: a real finger-like swipe gesture (visible trail
     * through the overlay). "down" = see the content below (finger moves up), "up" = back to the
     * content above (finger moves down), same idea for left / right. The invisible node action is
     * only the fallback for windows that refuse gestures.
     */
    private fun scrollInternal(s: VeloxAccessibilityService, direction: String, durationMs: Long = 420): Boolean {
        val rect = screenRect(s)
        val cx = rect.exactCenterX()
        val midY = rect.exactCenterY()
        val top = rect.top + rect.height() * 0.30f
        val bottom = rect.top + rect.height() * 0.72f
        val left = rect.left + rect.width() * 0.28f
        val right = rect.left + rect.width() * 0.72f
        val swiped = when (direction.lowercase()) {
            "up" -> swipeOn(s, cx, top, cx, bottom, durationMs)
            "left" -> swipeOn(s, left, midY, right, midY, durationMs)
            "right" -> swipeOn(s, right, midY, left, midY, durationMs)
            else -> swipeOn(s, cx, bottom, cx, top, durationMs)
        }
        if (swiped) return true

        // Fallback: the node's own scroll action (API 23+; minSdk is 24).
        val action: AccessibilityNodeInfo.AccessibilityAction = when (direction.lowercase()) {
            "up" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
            "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
            "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
            else -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
        }
        val scrollable = findBfsAny(s) { it.isScrollable && it.actionList.any { a -> a.id == action.id } }
        return scrollable != null && scrollable.performAction(action.id)
    }

    private fun readScreenInternal(s: VeloxAccessibilityService): String {
        val sb = StringBuilder()
        val screen = screenRect(s)
        val pkg = foregroundPackage ?: s.rootInActiveWindow?.packageName?.toString() ?: "unknown"
        sb.append("Foreground app: ").append(pkg).append('\n')
        // every element with what matters for acting on it (state, hint, position), listed top to bottom.
        val rows = ArrayList<Triple<Float, Float, String>>()
        val seen = HashSet<String>()
        var truncated = false
        for (root in searchRoots(s)) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited++ < 4000) {
                if (rows.size >= MAX_ITEMS) { truncated = true; break }
                val node = queue.removeFirst()
                if (!node.isVisibleToUser) { for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast); continue }
                val rawLabel = node.text?.toString()?.takeIf { it.isNotBlank() }
                    ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                // a password field's content is never handed to the model
                val label = if (node.isPassword) null else rawLabel
                val r = Rect()
                node.getBoundsInScreen(r)
                var fx = 2f
                var fy = 2f
                val pos = if (!r.isEmpty && r.intersect(screen)) {
                    fx = (r.exactCenterX() - screen.left) / screen.width()
                    fy = (r.exactCenterY() - screen.top) / screen.height()
                    " @(" + String.format(java.util.Locale.US, "%.2f %.2f", fx, fy) + ")"
                } else ""
                val type = when {
                    node.isEditable -> "input"
                    node.isCheckable -> "toggle " + if (node.isChecked) "on" else "off"
                    node.isClickable -> "button"
                    node.isScrollable -> "list"
                    else -> "text"
                }
                if (label != null || node.isEditable || node.isClickable) {
                    val key = "${label.orEmpty()}|$type|${node.viewIdResourceName.orEmpty()}|$pos"
                    if (seen.add(key)) {
                        val line = StringBuilder()
                        line.append("- [").append(type).append("] ").append(label.orEmpty().take(140))
                        if (node.isEditable) {
                            if (node.isPassword) line.append("(password field – content hidden)")
                            else if (label == null) {
                                val hint = if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString()?.takeIf { it.isNotBlank() } else null
                                line.append(if (hint != null) "(empty, hint: ${hint.take(60)})" else "(empty)")
                            }
                        }
                        val tags = ArrayList<String>()
                        if (!node.isEnabled) tags += "disabled"
                        if (node.isSelected) tags += "selected"
                        if (node.isFocused) tags += "focused"
                        if (tags.isNotEmpty()) line.append(" <").append(tags.joinToString(",")).append('>')
                        node.viewIdResourceName?.let { line.append(" {").append(it.substringAfter(':')).append('}') }
                        line.append(pos)
                        rows += Triple(fy, fx, line.toString())
                    }
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
            }
            if (truncated) break
        }
        rows.sortedWith(compareBy({ (it.first * 40).toInt() }, { it.second })).forEach { sb.append(it.third).append('\n') }
        if (truncated) sb.append("… (more elements exist – scroll and read the screen again to see them)\n")
        if (rows.isEmpty()) sb.append("(no readable elements – the screen may be secured, a video, or a game)\n")
        return sb.toString()
    }

    private companion object {
        const val TAG = "VeloxBridge"
        const val MAX_ITEMS = 200
        /** Longer side of the screenshot handed to the model (small = fast + cheap, still readable). */
        const val SCREENSHOT_MAX_PX = 720
    }
}
