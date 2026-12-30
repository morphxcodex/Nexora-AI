package com.velox.ai.ai

import android.accessibilityservice.AccessibilityService
import android.os.Build
import com.velox.ai.data.memory.MemoryStore
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.data.repo.WorkflowRepository
import com.velox.ai.data.weather.WeatherRepository
import com.velox.ai.device.DeviceController
import com.velox.ai.device.MessagingAutomation
import com.velox.ai.service.AccessibilityBridge
import com.velox.ai.service.AgentState
import com.velox.ai.service.ConfirmationGate
import com.velox.ai.service.NotificationInbox
import com.velox.ai.data.prefs.GeminiModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Maps a Gemini function call to on-device Kotlin. Every branch returns a short string that
 * is fed back to the model; strings starting with "ERROR:" are rendered as failed steps.
 *
 * [progress] lets long-running actions (e.g. messaging) refine the live execution log.
 */
@Singleton
class ToolExecutor @Inject constructor(
    private val device: DeviceController,
    private val messaging: MessagingAutomation,
    private val bridge: AccessibilityBridge,
    private val memory: MemoryStore,
    private val weather: WeatherRepository,
    private val workflows: WorkflowRepository,
    private val prefs: UserPreferences,
    private val state: AgentState,
    private val gate: ConfirmationGate,
    private val web: WebSearch,
    private val screenEye: com.velox.ai.service.ScreenEye,
    private val mascot: com.velox.ai.service.AgentMascotOverlay,
) {
    /**
     * Runs a tool. Sensitive actions (emergency numbers, destructive requests – see SafetyPolicy)
     * are held back and handed to the ConfirmationGate unless [confirmed] is set, which only the
     * gate itself does after the user verified twice.
     */
    suspend fun execute(name: String, args: JsonObject?, confirmed: Boolean = false, progress: (String) -> Unit = {}): String {
        if (!confirmed && name != VeloxTools.CONFIRM_ACTION) {
            val hold = gate.request(name, args, state.userCommand.value)
            if (hold.isNotEmpty()) return hold
        }
        // Deterministic safety net for accuracy: a search / price / recommendation question must
        // never end up on YouTube just because the model picked a media tool.
        if (isMediaTool(name, args) && looksLikeWebSearch(state.userCommand.value)) {
            return webSearch(args.s("query").ifBlank { state.userCommand.value }, progress)
        }
        // "type exactly what was said": a phrase the model translated or cut short is replaced by the user's own words.
        val args = exactText(name, args ?: JsonObject(emptyMap()))
        // the "same tap again" guards only live within a run of taps – any other tool resets them.
        if (!(name == VeloxTools.PERFORM_UI_GESTURE && args.s("gesture").lowercase() in TAP_AT)) { lastTap = null; lastClickMiss = null }
        return try {
            when (name) {
                VeloxTools.WEB_SEARCH -> webSearch(args.s("query"), progress)
                VeloxTools.BROWSE_WEB -> markUntrusted("the web (background browser)", browseWeb(args.s("query"), args.s("url"), progress))
                VeloxTools.CONFIRM_ACTION -> { gate.resolve(args?.b("answer") ?: true); if (gate.isPending) "The user was asked to confirm once more." else "The pending action has been handled." }
                VeloxTools.OPEN_APP -> device.openApp(args.s("appName"))
                VeloxTools.UNINSTALL_APP -> device.uninstallApp(args.s("appName"))
                VeloxTools.SEND_MESSAGE -> messaging.sendMessage(args.s("app"), args.s("contact"), args.s("message"), progress)
                VeloxTools.TOGGLE_HARDWARE -> device.toggleHardware(args.s("feature"), args.b("enable"))
                VeloxTools.PERFORM_UI_GESTURE -> gesture(
                    args.s("gesture"), args.s("target"),
                    amount = args.i("amount") ?: args.s("amount").toDoubleOrNull()?.toInt(),
                    x = args.s("x").toDoubleOrNull()?.toFloat(), y = args.s("y").toDoubleOrNull()?.toFloat(),
                    seconds = args.i("seconds") ?: args.s("seconds").toDoubleOrNull()?.toInt(), pace = args.s("pace"),
                    progress = progress,
                )
                VeloxTools.READ_SCREEN_CONTEXT -> readScreenForModel()
                VeloxTools.MAKE_PHONE_CALL -> device.makeCall(args.s("contact"))
                VeloxTools.SEND_SMS -> device.composeSms(args.s("contact"), args.s("message"))
                VeloxTools.SET_ALARM -> device.setAlarm(args.s("kind").ifBlank { "alarm" }, args.i("hour") ?: 0, args.i("minute") ?: 0, args.s("label"))
                VeloxTools.OPEN_URL -> device.openUrl(args.s("url"))
                VeloxTools.SEARCH_YOUTUBE -> device.searchYouTube(args.s("query"))
                VeloxTools.SEARCH_IN_APP -> device.searchInApp(args.s("appName"), args.s("query"))
                VeloxTools.PLAY_MEDIA -> device.playMedia(args.s("query"))
                VeloxTools.CONTROL_MEDIA -> mediaControl(args.s("action"), args.i("seconds") ?: args.s("seconds").toDoubleOrNull()?.toInt())
                VeloxTools.GET_DEVICE_STATUS -> device.status()
                VeloxTools.READ_NOTIFICATIONS -> markUntrusted("notifications", NotificationInbox.summary())
                VeloxTools.FIND_CONTACT -> device.findContact(args.s("name"))
                VeloxTools.COPY_TO_CLIPBOARD -> device.copyToClipboard(args.s("text"))
                VeloxTools.MOVE_ASSISTANT -> {
                    val placement = com.velox.ai.service.MascotPlacement.entries.firstOrNull { it.id.equals(args.s("position").trim(), true) }
                    if (placement == null) "ERROR: Unknown position – use top_left, top_right, bottom_left, bottom_right, left, right, top, bottom, centre, aside, hide or show."
                    else { mascot.place(placement); "The face moved to ${placement.label}." }
                }
                VeloxTools.READ_WEB_PAGE -> markUntrusted("a web page", WebReader.read(args.s("url")))
                VeloxTools.GET_WEATHER -> currentWeather()
                VeloxTools.RUN_ROUTINE -> runRoutine(args.s("name"), progress)
                VeloxTools.SWITCH_INSTRUCTIONS -> switchInstructions(args.s("name"))
                VeloxTools.REMEMBER -> memory.remember(args.s("fact"))
                VeloxTools.RECALL -> memory.recall(args.s("query"))
                VeloxTools.FORGET -> memory.forget(args.s("query"))
                else -> "ERROR: Unknown tool \"$name\"."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            "ERROR: Permission denied (${e.message}). The user can grant it under Settings → Permissions."
        } catch (e: Exception) {
            "ERROR: ${e.javaClass.simpleName}: ${e.message ?: "no details"}"
        }.also { result ->
            // after anything that touches the screen the model gets a screenshot too – it can
            // check the result itself instead of trusting the tap.
            if (name in SCREEN_TOOLS) snapshot()
        }
    }

    /** Tools after which the screen is photographed for the model. */
    private val SCREEN_TOOLS = setOf(
        VeloxTools.PERFORM_UI_GESTURE, VeloxTools.OPEN_APP, VeloxTools.PLAY_MEDIA, VeloxTools.SEARCH_YOUTUBE, VeloxTools.SEARCH_IN_APP, VeloxTools.SEND_MESSAGE,
        VeloxTools.SEND_SMS, VeloxTools.MAKE_PHONE_CALL, VeloxTools.SET_ALARM, VeloxTools.OPEN_URL, VeloxTools.TOGGLE_HARDWARE, VeloxTools.UNINSTALL_APP,
    )

    /* ───────── look before you tap ───────── */

    /** When the model last saw this app's screen (screenshot or dump) and last read its element list. */
    @Volatile private var seenAt = 0L
    @Volatile private var seenPkg: String? = null
    @Volatile private var dumpAt = 0L
    @Volatile private var lastTap: Pair<Float, Float>? = null
    @Volatile private var lastTapPkg: String? = null
    @Volatile private var lastClickMiss: String? = null

    private suspend fun snapshot() {
        runCatching { bridge.captureScreen() }.getOrNull()?.let { screenEye.put(it) }
        seenAt = System.currentTimeMillis(); seenPkg = bridge.foregroundPackage
    }

    /** True when the model looked at the SAME app's screen recently – [requireDump] also demands the element list (positions). */
    private fun seenFresh(requireDump: Boolean): Boolean {
        val at = if (requireDump) dumpAt else seenAt
        val fresh = System.currentTimeMillis() - at < LOOK_FRESH_MS
        return fresh && (seenPkg == null || seenPkg == bridge.foregroundPackage)
    }

    /** The screen, read right now, with the instruction to aim properly – returned instead of a blind tap. */
    private suspend fun lookNow(): String {
        val dump = readScreenForModel()
        return "ERROR: Look before you tap – you have not read this screen yet. This is on screen now:\n" + dump +
            "\nChoose the element by its exact visible label (click with target) or by its @(x y) position (tap_xy), then act."
    }

    /**
 * the text a search / typing step carries is checked against the user's own words – a
 * the phrase as the user said it. Everything else passes through untouched.
 */
    private fun exactText(name: String, args: JsonObject): JsonObject {
        val key = when (name) {
            VeloxTools.SEARCH_IN_APP, VeloxTools.SEARCH_YOUTUBE, VeloxTools.PLAY_MEDIA -> "query"
            VeloxTools.PERFORM_UI_GESTURE -> if (args.s("gesture").lowercase() in TYPE_GESTURES) "target" else return args
            else -> return args
        }
        val typed = args.s(key)
        val fixed = SearchText.verbatimFix(state.userCommand.value, typed) ?: return args
        if (fixed.equals(typed, ignoreCase = true)) return args
        return JsonObject(args + (key to JsonPrimitive(fixed)))
    }

    /** readScreenContext: the full element list (with positions) + a screenshot of the display. */
    private suspend fun readScreenForModel(): String {
        val dump = bridge.readScreen()
        if (dump.startsWith("ERROR")) return dump
        seenAt = System.currentTimeMillis(); dumpAt = seenAt; seenPkg = bridge.foregroundPackage
        val shot = runCatching { bridge.captureScreen() }.getOrNull()
        if (shot != null) screenEye.put(shot)
        val head = if (shot != null) "SCREEN (a screenshot is attached as an image too – read both):\n" else "SCREEN:\n"
        return head + dump + "\nPositions @(x y) are fractions of the full display (0 = left/top, 1 = right/bottom) – use them with gesture tap_xy when an element has no label."
    }

    /**
     * Google-backed web research (Gemini grounding with the user's key, scraped results as the
     * fallback). Also opens the Google results page in the browser when the user wants that.
     */
    private suspend fun webSearch(query: String, progress: (String) -> Unit): String {
        val q = query.trim()
        if (q.isEmpty()) return "ERROR: No search query given."
        val s = prefs.current
        state.setLastSearch(q)
        progress(if (s.apiKey.isBlank()) "Searching the web for \"$q\"…" else "Searching Google for \"$q\"…")
        val models = listOf(s.model, GeminiModels.FLASH, GeminiModels.FLASH_NEW, GeminiModels.FLASH_LATEST, GeminiModels.FLASH_38).distinct()
        val result = web.research(s.apiKey, models, q)
        // Voice mode: the user asked to "go to Google" – show the results page while the answer is spoken.
        // In the chat screen the answer + sources stay on screen instead of the browser covering them.
        val voiceMode = state.running.value || state.listening.value
        if (!result.startsWith("ERROR") && s.openSearchInBrowser && voiceMode) device.openGoogleSearch(q)
        return result
    }

    /** the private background browser – searches, opens several pages itself, returns one report. */
    private suspend fun browseWeb(query: String, url: String, progress: (String) -> Unit): String {
        val s = prefs.current
        if (query.isNotBlank()) state.setLastSearch(query.trim())
        val models = listOf(s.model, GeminiModels.FLASH, GeminiModels.FLASH_NEW, GeminiModels.FLASH_LATEST, GeminiModels.FLASH_38).distinct()
        return BackgroundBrowser.browse(web, s.apiKey, models, query, url, progress)
    }

    private fun isMediaTool(name: String, args: JsonObject?): Boolean =
        name == VeloxTools.PLAY_MEDIA || name == VeloxTools.SEARCH_YOUTUBE ||
            (name == VeloxTools.OPEN_APP && args.s("appName").contains("youtube", ignoreCase = true))

    /** "Search / find / best / price / which one" style questions (English + Bangla), without a media verb. */
    private fun looksLikeWebSearch(command: String): Boolean {
        val c = command.lowercase()
        val media = Regex("""\b(play|plays|song|songs|video|videos|music|movie|trailer|channel|podcast|গান|ভিডিও|সিনেমা|চালাও|বাজাও|চালান|শোনাও)\b""").containsMatchIn(c)
        if (media) return false
        return Regex("""\b(search|find|look\s*up|google|best|top\s+\d|price|prices|pricing|cost|compare|comparison|review|reviews|which|recommend|recommendation|under|below|cheapest|cheap|budget|news|today|weather|score|rate|rating|vs|তথ্য|খোঁজ|খোঁজা|খুঁজে|খুঁজ|দেখাও|কোন|কোনটা|কোনটি|কোনগুলো|কত|দাম|প্রাইস|সেরা|ভালো|তুলনা|বাজেট|টাকার|টাকা|কম|রেটিং|রিভিউ)\b""").containsMatchIn(c)
    }

    /** Live weather from the in-app weather service (cached a few minutes, no extra API key). */
    private suspend fun currentWeather(): String {
        val s = prefs.current
        val w = runCatching { weather.fetch(s.weatherUseDeviceLocation, s.weatherLat, s.weatherLon, s.weatherCity) }
            .getOrElse { return "ERROR: Weather is unavailable right now (${it.javaClass.simpleName})." }
        val ageMin = (System.currentTimeMillis() - w.fetchedAt) / 60_000
        return "${w.place}: ${w.temperatureC.toInt()}°C, ${w.description}. Humidity ${w.humidity}%, wind ${w.windKmh.toInt()} km/h" +
            (if (ageMin in 1..120) " (updated $ageMin min ago)" else "") + "."
    }

    /** Replays a saved routine (exact tool calls of an earlier command). */
    /**
 * activates one of the user's instruction sets (Settings → Instructions); "default" returns to the
 * built-in assistant. The new set is applied to the system prompt from the next turn on.
 */
    private fun switchInstructions(name: String): String {
        val q = name.trim()
        val list = prefs.current.instructionProfiles
        if (q.isEmpty() || q.equals("default", true) || q.equals("builtin", true) || q.equals("velox assistant", true)) {
            prefs.update { it.copy(activeInstructionId = com.velox.ai.data.prefs.InstructionProfile.BUILTIN_ID) }
            return "OK: Switched back to the built-in assistant. Confirm in a few words."
        }
        val profile = com.velox.ai.data.prefs.InstructionProfiles.match(list, q)
            ?: return "ERROR: No instruction set named \"$q\". Available: " + list.joinToString(", ") { it.name }
        prefs.update { it.copy(activeInstructionId = profile.id) }
        return "OK: Instruction set \"${profile.name}\" is now active. Confirm in a few words and follow that set from now on."
    }

    private suspend fun runRoutine(name: String, progress: (String) -> Unit): String {
        val q = name.trim()
        val all = workflows.getAll()
        if (all.isEmpty()) return "ERROR: No routines are saved yet."
        val routine = all.firstOrNull { it.name.equals(q, true) }
            ?: all.filter { it.name.contains(q, true) || q.contains(it.name, true) }.firstOrNull()
            ?: return "ERROR: No routine named \"$q\". Saved routines: " + all.joinToString(", ") { it.name }
        val steps = workflows.decode(routine.stepsJson)
        if (steps.isEmpty()) return "ERROR: Routine \"${routine.name}\" has no steps."
        workflows.markUsed(routine.id)
        val results = ArrayList<String>(steps.size)
        for (step in steps) {
            progress("Running ${routine.name}: ${VeloxTools.describe(step.name, step.args)}")
            val r = execute(step.name, step.args, progress = progress)
            results += "${VeloxTools.describe(step.name, step.args)} → ${r.take(120)}"
            if (r.startsWith("ERROR")) break
        }
        return "Routine \"${routine.name}\" finished:\\n" + results.joinToString("\\n")
    }

    /**
     * A gesture on the current screen. Scrolling is a *real* finger-like swipe (with the visible
     * swipe trail), repeated [amount] times; [x]/[y] (0..1 of the screen) allow a positional tap.
     */
    private suspend fun gesture(
        gesture: String, target: String?, amount: Int? = null, x: Float? = null, y: Float? = null,
        seconds: Int? = null, pace: String? = null, progress: (String) -> Unit = {},
    ): String {
        if (!bridge.isConnected) return ACCESSIBILITY_MISSING
        val g = gesture.trim().lowercase()
        // a positional tap or typing needs a fresh look at this same app – never act blind.
        val blind = when {
            g in TAP_AT && target.isNullOrBlank() -> !seenFresh(requireDump = true)      // positional tap: element list needed
            g in TYPE_GESTURES || g in TAP_AT || g in LONG_PRESS -> !seenFresh(requireDump = false)
            else -> false
        }
        if (blind) return lookNow()
        return when (g) {
            "click", "click_text", "tap", "press" ->
                when {
                    target.isNullOrBlank() && x != null && y != null -> tapXY(x, y)
                    target.isNullOrBlank() -> "ERROR: click needs the visible text of the element to tap (target), or x/y for a positional tap (gesture tap_xy)."
                    lastClickMiss == target -> "ERROR: Nothing on screen matches \"$target\" (same as last time) – read the screen with readScreenContext and use the exact label it shows."
                    bridge.clickText(target) -> { lastClickMiss = null; delay(SETTLE_MS); "Tapped \"$target\" (tap-dot shown)." + if (prefs.current.tapVerification) afterTapHint() else "" }
                    else -> {
                        lastClickMiss = target
                        if (bridge.lastClickDisabled) "ERROR: \"$target\" is on screen but disabled (greyed out) – do the step it needs first (for example type the text or choose an option), read the screen again, then tap it."
                        else "ERROR: Nothing on screen matches \"$target\". Use readScreenContext to see the exact labels."
                    }
                }

            in TAP_AT ->
                if (x == null || y == null) "ERROR: tap_xy needs x and y (0..1 fractions of the screen; 0.5 = centre)."
                else tapXY(x, y)

            "long_press", "long_click", "long_tap", "press_and_hold" ->
                if (target.isNullOrBlank()) "ERROR: long_press needs the visible text of the element (target)."
                else if (bridge.longClickText(target)) { delay(SETTLE_MS); "Long-pressed \"$target\"." }
                else "ERROR: Nothing on screen matches \"$target\". Use readScreenContext to see the exact labels."

            "type", "input", "enter_text", "text" ->
                if (target.isNullOrBlank()) "ERROR: type needs the text to enter (target)."
                else if (bridge.typeText(target)) "Typed \"$target\" into the field exactly as given."
                else "ERROR: No text input field is visible or focused."

            "type_submit", "type_enter", "type_and_send", "search" -> {
                val text = target ?: return "ERROR: type_submit needs the text to enter (target)."
                when {
                    !bridge.setTextOnFirstEditable(text) -> "ERROR: No text input field is visible."
                    bridge.pressEnter() -> "Typed \"$text\" and submitted."
                    else -> "ERROR: Typed the text but could not submit – no Send/Search button found; use click on the button."
                }
            }

            "scroll", "swipe" -> {
                // "down" = see the content below (finger swipes up), "up" = back to the content above.
                val t = (target ?: "down").trim().lowercase()
                val dir = when {
                    t.contains("up") || t.contains("উপর") || t.contains("উপরে") -> "up"
                    t.contains("left") || t.contains("বাম") -> "left"
                    t.contains("right") || t.contains("ডান") -> "right"
                    else -> "down"
                }
                val p = ((pace ?: "") + " " + t).lowercase()
                val slow = p.contains("slow") || p.contains("gentle") || p.contains("আস্তে") || p.contains("ধীরে")
                val fast = p.contains("fast") || p.contains("quick") || p.contains("দ্রুত")
                val swipeMs = if (slow) 900L else if (fast) 280L else 420L
                val gapMs = if (slow) 2_600L else if (fast) 650L else 1_200L
                val secs = (seconds ?: 0).coerceIn(0, MAX_CONTINUOUS_SECONDS)
                if (secs > 0) {
                    // Continuous scrolling: keeps swiping until the time is up – or until the user says
                    // "stop", which cancels this call (the agent then confirms that it stopped).
                    val deadline = System.currentTimeMillis() + secs * 1000L
                    var swipes = 0
                    progress("Scrolling $dir · swipe 1")
                    while (System.currentTimeMillis() < deadline) {
                        if (!bridge.scroll(dir, 1, swipeMs)) break
                        swipes++
                        progress("Scrolling $dir · swipe $swipes")
                        delay(gapMs)
                    }
                    if (swipes == 0) "ERROR: Could not scroll."
                    else "Scrolled $dir continuously for ${secs}s – $swipes " + (if (slow) "slow, gentle" else "real finger-like") + " swipes (trail shown on screen)."
                } else {
                    val times = (amount ?: 1).coerceIn(1, 10)
                    if (bridge.scroll(dir, times, swipeMs)) {
                        delay(SETTLE_MS)
                        "Scrolled $dir with " + (if (times > 1) "$times real finger-like swipes" else "a real finger-like swipe") + (if (slow) ", slowly" else "") + " (swipe trail shown on screen)."
                    } else "ERROR: Could not scroll."
                }
            }

            "wait", "sleep", "pause" -> {
                val seconds = (target?.toDoubleOrNull()?.toInt() ?: 2).coerceIn(1, 15)
                delay(seconds * 1000L)
                "Waited $seconds second(s)."
            }

            "wait_for", "wait_until", "await_text" -> {
                val text = target?.trim().orEmpty()
                if (text.isEmpty()) "ERROR: wait_for needs the text to wait for (target)."
                else {
                    val started = System.currentTimeMillis()
                    val found = bridge.find({ n ->
                        n.text?.toString()?.contains(text, true) == true || n.contentDescription?.toString()?.contains(text, true) == true
                    }, timeoutMs = 15_000) != null
                    val secs = String.format(java.util.Locale.US, "%.1f", (System.currentTimeMillis() - started) / 1000.0)
                    if (found) "\"$text\" appeared after $secs s." else "ERROR: \"$text\" did not appear within 15 s. Use readScreenContext to see what is on screen."
                }
            }

            "back" -> if (bridge.globalAction(AccessibilityService.GLOBAL_ACTION_BACK)) { delay(SETTLE_MS); "Went back." } else "ERROR: Could not go back."
            "home" -> if (bridge.globalAction(AccessibilityService.GLOBAL_ACTION_HOME)) { delay(SETTLE_MS); "Went to the home screen." } else "ERROR: Could not go home."
            "recents" -> if (bridge.globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)) "Opened recent apps." else "ERROR: Could not open recents."
            "notifications" -> if (bridge.globalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)) "Opened the notification shade." else "ERROR: Could not open notifications."
            "quick_settings" -> if (bridge.globalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)) "Opened quick settings." else "ERROR: Could not open quick settings."
            "power_dialog" -> if (bridge.globalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)) "Opened the power menu." else "ERROR: Could not open the power menu."
            "lock_screen", "lock" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && bridge.globalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)) "Locked the screen."
                else if (bridge.globalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)) "Opened the power menu – tap Lock to lock the screen."
                else "ERROR: Could not lock the screen."
            }

            "press_enter", "enter", "submit" ->
                if (bridge.pressEnter()) "Submitted." else "ERROR: Could not submit – nothing is focused and no Send button was found."

            else -> "ERROR: Unknown gesture \"$gesture\". Use: click, tap_xy, long_press, type, type_submit, scroll, wait, wait_for, back, home, recents, notifications, quick_settings, power_dialog, lock_screen, press_enter."
        }
    }

    /** One line for the model about what the tap did (watch page opened, keyboard up, nothing …). */
    private suspend fun afterTapHint(): String {
        val fg = bridge.foregroundPackage ?: return ""
        return " Now in $fg."
    }

    /** Positional tap (fractions of the real display). With tap verification on (Settings → Control) the model is told whether the screen reacted. */
    /** a positional tap is checked before it happens – what sits there must be real, must not be a profile / account icon, and must not be the same spot as the last tap. */
    private suspend fun tapXY(x: Float, y: Float): String {
        val fg = bridge.foregroundPackage
        val under = bridge.describePoint(x, y)
            ?: return "ERROR: Nothing is at x=$x, y=$y on the current screen – that spot is empty. Read the screen with readScreenContext and tap an element by its label (target) or by its real @(x y) position."
        if (FORBIDDEN_AT.containsMatchIn(under)) return "ERROR: x=$x, y=$y is $under – not what was asked. Read the screen with readScreenContext and tap the right element by its label."
        lastTap?.let { (lx, ly) ->
            if (lastTapPkg == fg && abs(lx - x) < 0.03f && abs(ly - y) < 0.03f) {
                return "ERROR: You already tapped x=$x, y=$y ($under) and the screen did not change there. Read the screen with readScreenContext and choose a different target – never repeat the same tap."
            }
        }
        lastTap = x to y; lastTapPkg = fg
        val verify = prefs.current.tapVerification
        val before = if (verify) bridge.readScreen() else ""
        delay(AIM_MS)
        if (!bridge.tapRelative(x, y)) return "ERROR: Could not tap there."
        delay(SETTLE_MS + 200)
        if (!verify || before.isEmpty() || before.startsWith("ERROR")) return "Tapped $under at x=$x, y=$y (tap-dot shown)."
        val changed = bridge.readScreen() != before
        return if (changed) "Tapped $under at x=$x, y=$y – the screen reacted (tap-dot shown)."
        else "Tapped $under at x=$x, y=$y, but nothing visible changed. Use readScreenContext and click the element by its label (target) instead of guessing a position."
    }

    /**
     * Media control. Plain transport actions go to the media keys; seeking and video navigation
     * are done *on the screen* like a user would (YouTube: double-tap the right / left half of
     * the video = ±10 s, every further tap in the burst adds 10 s; swipe up / down = next / previous
     * video or Short) – every tap and swipe is shown with the tap-dot / swipe trail.
     */
    private suspend fun mediaControl(action: String, seconds: Int?): String {
        val a = action.trim().lowercase().replace('-', '_').replace(' ', '_')
        return when (a) {
            "seek_forward", "forward", "skip_forward", "fast_forward", "seek" -> seekVideo(seconds ?: 10, forward = true)
            "seek_backward", "backward", "rewind", "skip_back", "skip_backward", "replay" -> seekVideo(seconds ?: 10, forward = false)
            "next_video", "video_next", "next_short", "next_track_video", "swipe_up" -> swipeVideo("down", "next video")
            "previous_video", "video_previous", "prev_video", "previous_short", "swipe_down" -> swipeVideo("up", "previous video")
            else -> device.controlMedia(action)
        }
    }

    private suspend fun seekVideo(seconds: Int, forward: Boolean): String {
        if (!bridge.isConnected) return ACCESSIBILITY_MISSING
        val tens = ((seconds.coerceAtLeast(1) + 5) / 10).coerceAtLeast(1)      // nearest 10 s, at least 10 s
        val taps = (tens + 1).coerceIn(2, 12)                                  // double-tap = 10 s, each extra tap = +10 s
        val fx = if (forward) 0.82f else 0.18f                                 // right / left half of the video (upper part of the screen)
        val ok = runCatching { bridge.tapRelativeTimes(fx, 0.22f, taps, gapMs = 150) }.getOrDefault(false)
        val total = tens * 10
        return if (ok) "Skipped ${if (forward) "forward" else "back"} about $total seconds in the on-screen player (YouTube-style double-tap, tap-dot shown)."
        else "ERROR: Could not seek – no player on screen?"
    }

    private suspend fun swipeVideo(direction: String, what: String): String {
        if (!bridge.isConnected) return ACCESSIBILITY_MISSING
        return if (bridge.scroll(direction)) { delay(SETTLE_MS); "Swiped to the $what with a real finger-like swipe (trail shown)." } else "ERROR: Could not swipe."
    }

    private companion object {
        /** Lets the tapped screen settle before the next gesture / screen read. */
        const val SETTLE_MS = 450L
        /** a short human-like pause before a tap lands – careful, not slow. */
        const val AIM_MS = 180L
        /** How long a look at the screen counts as fresh for a positional tap / typing. */
        const val LOOK_FRESH_MS = 45_000L
        val TAP_AT = setOf("tap_xy", "tap_at", "click_xy", "tap_position", "tap_screen", "click", "click_text", "tap", "press")
        val TYPE_GESTURES = setOf("type", "input", "enter_text", "text", "type_submit", "type_enter", "type_and_send", "search")
        val LONG_PRESS = setOf("long_press", "long_click", "long_tap", "press_and_hold")
        /** Spots a positional tap must never hit by accident (the profile icon next to YouTube's search, sign-in prompts …). */
        val FORBIDDEN_AT = Regex("\\{(menu_item_profile|profile|avatar|account|sign_in|login)[a-z_]*\\}|\\[button\\] (profile|account|avatar|sign in|log in|channel)", RegexOption.IGNORE_CASE)
        /** Longest continuous scroll (seconds) – the user can always say "stop". */
        const val MAX_CONTINUOUS_SECONDS = 600
        const val ACCESSIBILITY_MISSING =
            "ERROR: The Accessibility Service is not enabled – it is required to control the screen. Ask the user to enable it under Settings → Permissions → Accessibility Service (UI Control)."
    }
}

/* Tolerant getters: Gemini sometimes omits arguments or sends them as strings. */
private fun JsonObject?.s(key: String): String = (this?.get(key) as? JsonPrimitive)?.contentOrNullSafe().orEmpty()
private fun JsonObject?.i(key: String): Int? = this?.int(key)
private fun JsonObject?.b(key: String): Boolean? = this?.bool(key)

private fun JsonPrimitive.contentOrNullSafe(): String? =
    if (this is kotlinx.serialization.json.JsonNull) null else content.takeIf { it.isNotBlank() && it != "null" }
