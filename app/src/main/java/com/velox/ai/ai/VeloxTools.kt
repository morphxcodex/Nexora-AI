package com.velox.ai.ai

import kotlinx.serialization.json.JsonObject

/**
 * The "hands" Velox exposes to Gemini. Gemini (the brain) picks one of these function
 * declarations; [ToolExecutor] runs the matching Kotlin code on-device and returns a
 * short textual result that is fed back to the model.
 */
object VeloxTools {
    const val OPEN_APP = "openApp"
    const val UNINSTALL_APP = "uninstallApp"
    const val SEND_MESSAGE = "sendMessage"
    const val TOGGLE_HARDWARE = "toggleHardware"
    const val PERFORM_UI_GESTURE = "performUIGesture"
    const val READ_SCREEN_CONTEXT = "readScreenContext"
    const val MAKE_PHONE_CALL = "makePhoneCall"
    const val SEND_SMS = "sendSms"
    const val SET_ALARM = "setAlarm"
    const val OPEN_URL = "openUrl"
    const val SEARCH_YOUTUBE = "searchYouTube"
    /** search inside an installed app the careful way – search icon, exact text, submit. */
    const val SEARCH_IN_APP = "searchInApp"
    const val GET_DEVICE_STATUS = "getDeviceStatus"
    const val READ_NOTIFICATIONS = "readNotifications"
    const val PLAY_MEDIA = "playMedia"
    const val CONTROL_MEDIA = "controlMedia"
    const val FIND_CONTACT = "findContact"
    const val COPY_TO_CLIPBOARD = "copyToClipboard"
    /** the floating face moves where the user wants it (corner / side / centre / hide / show). */
    const val MOVE_ASSISTANT = "moveAssistant"
    const val READ_WEB_PAGE = "readWebPage"
    const val WEB_SEARCH = "webSearch"
    const val BROWSE_WEB = "browseWeb"
    const val GET_WEATHER = "getWeather"
    const val RUN_ROUTINE = "runRoutine"
    const val SWITCH_INSTRUCTIONS = "switchInstructions"
    const val REMEMBER = "remember"
    const val RECALL = "recall"
    const val FORGET = "forget"
    const val CONFIRM_ACTION = "confirmAction"

    /** Declared exactly once and attached to every request. */
    val declarations: List<GeminiFunctionDeclaration> = listOf(
        fn(
            OPEN_APP,
            "Launch an installed application by its common name, e.g. WhatsApp, Messenger, YouTube, Chrome, Settings, Camera, bKash.",
            p("appName", "STRING", "Human readable app name."),
        ),
        fn(
            UNINSTALL_APP,
            "Uninstall an installed app by name (the user asked to remove/delete an app). The app asks the user for a bilingual double confirmation first, then Android's own uninstall sheet opens and the user taps Uninstall.",
            p("appName", "STRING", "Human readable app name, e.g. 'TikTok'."),
        ),
        fn(
            SEND_MESSAGE,
            "Open a messaging app (WhatsApp, Messenger, Telegram, SMS or any other installed chat app), find a contact by name and send a text message. Requires the Accessibility Service to be enabled.",
            p("app", "STRING", "Messaging app name, e.g. 'WhatsApp', 'Messenger', 'Telegram' or 'SMS'."),
            p("contact", "STRING", "Contact display name to search for, e.g. 'Arafat Rahman'."),
            p("message", "STRING", "Exact message text to send."),
        ),
        fn(
            TOGGLE_HARDWARE,
            "Turn a device feature on or off: flashlight, wifi, bluetooth, airplane_mode, dnd, auto_rotate, battery_saver, mobile_data. Some radios need the user to confirm in a system panel on newer Android versions – the result says so.",
            p("feature", "STRING", "One of: flashlight, wifi, bluetooth, airplane_mode, dnd, auto_rotate, battery_saver, mobile_data."),
            p("enable", "BOOLEAN", "true to turn on, false to turn off."),
        ),
        fn(
            PERFORM_UI_GESTURE,
            "Perform a UI gesture on whatever is currently on screen using the Accessibility Service – exactly like the user's own finger (a visible tap-dot / swipe trail is shown on the screen). Use this after openApp to navigate inside third-party apps: scrolling a feed (Facebook, YouTube, TikTok …), tapping buttons, typing.",
            p("gesture", "STRING", "One of: click, long_press, type, type_submit, scroll, tap_xy, wait, wait_for, back, home, recents, notifications, quick_settings, power_dialog, lock_screen, press_enter."),
            p("target", "STRING", "For click/long_press: the exact visible text or content-description of the element as shown on screen. For type: the text to enter – exactly as the user said it (same words, language and script, never translated, never shortened). For scroll: up or down (down = see the content below, up = back to the content above), left or right. For wait: seconds to wait. Optional otherwise.", required = false),
            p("amount", "NUMBER", "For scroll only: how many swipes (1 = one swipe ≈ one screen). Default 1, max 10. 'scroll a lot' = 3-5. For 'keep scrolling / scroll continuously / স্ক্রল করতে থাকো' use seconds instead.", required = false),
            p("seconds", "NUMBER", "For scroll only – continuous mode: keep swiping for this many seconds (e.g. 60, 120; max 600) with pauses between swipes. The user can say 'stop' / 'থামো' any time. 0 / omitted = a fixed number of swipes (amount).", required = false),
            p("pace", "STRING", "For scroll only: slow, normal or fast. 'slowly / gently / আস্তে আস্তে / ধীরে' = slow (long gentle swipes, longer pauses). Default normal.", required = false),
            p("x", "NUMBER", "For tap_xy only: horizontal position as a fraction of the screen, 0 = left edge, 1 = right edge (e.g. 0.5 = centre).", required = false),
            p("y", "NUMBER", "For tap_xy only: vertical position as a fraction of the screen, 0 = top, 1 = bottom (e.g. 0.25 = upper quarter).", required = false),
        ),
        fn(
            READ_SCREEN_CONTEXT,
            "Look at the current screen: every visible element with its label, type and position @(x y) (fractions of the full display), plus a screenshot. Use it before acting inside an app and after an action to check the result. Example: '- [button] Send @(.92 .86)'.",
        ),
        fn(
            MAKE_PHONE_CALL,
            "Open the phone dialer with a contact name or phone number. The user confirms the call on screen.",
            p("contact", "STRING", "Contact name or phone number."),
        ),
        fn(
            SEND_SMS,
            "Open the SMS app with a message prefilled for a contact name or number. The user presses send.",
            p("contact", "STRING", "Contact name or phone number."),
            p("message", "STRING", "Message text."),
        ),
        fn(
            SET_ALARM,
            "Create an alarm or start a timer using the device clock app.",
            p("kind", "STRING", "'alarm' or 'timer'."),
            p("hour", "INTEGER", "Hour of the alarm in 24h format (0-23). Use 0 for timers."),
            p("minute", "INTEGER", "Minute (0-59). For timers: length of the timer in minutes."),
            p("label", "STRING", "Alarm / timer label.", required = false),
        ),
        fn(
            OPEN_URL,
            "Open a URL (or website name) in the default browser.",
            p("url", "STRING", "URL or domain, e.g. 'wikipedia.org'."),
        ),
        fn(
            PLAY_MEDIA,
            "Play a song, artist, album or video right now. Use this whenever the user says 'play', 'put on' or 'গান চালাও'. The app does the whole YouTube flow itself and carefully: opens YouTube, taps the search icon (never the profile icon), types the title exactly as given, presses search, waits for the results, taps the best-matching OFFICIAL title and verifies the player started – do not tap anything in YouTube afterwards.",
            p("query", "STRING", "Song, artist, album or video to play – exactly the title the user said (original language / script), e.g. 'Arijit Singh' or 'Shape of You'. No words like play / song / official video."),
        ),
        fn(
            SEARCH_YOUTUBE,
            "Open YouTube search results for a query so the user can browse them (the app opens YouTube, taps the search icon, types the query exactly and submits it). This does NOT start playback – use playMedia for that.",
            p("query", "STRING", "Search query – exactly as the user said it (same words, language and script)."),
        ),
        fn(
            SEARCH_IN_APP,
            "Search inside an installed app (Telegram, YouTube, Facebook, Instagram, Chrome, Play Store …) the careful way: opens the app, taps its search icon, types the query EXACTLY as given (same words, language and script – never translated, never shortened) and submits it. Use for 'search X in Telegram', 'টেলিগ্রামে X খুঁজো', 'find the channel / group / page X', 'open the channel X'. The results stay on screen: then readScreenContext and click the row whose title matches exactly.",
            p("appName", "STRING", "App to search in, e.g. 'Telegram', 'YouTube', 'Facebook'."),
            p("query", "STRING", "The exact text to search for, verbatim from the user's words, e.g. 'Infinity Codex'."),
        ),
        fn(
            GET_DEVICE_STATUS,
            "Report battery level, charging state, Wi-Fi, Bluetooth, flashlight and Do Not Disturb state, current time and the app currently in the foreground.",
        ),
        fn(
            READ_NOTIFICATIONS,
            "List the most recent notifications (app, title, text). Requires Notification access.",
        ),
        fn(
            CONTROL_MEDIA,
            "Control the active music/video player (YouTube, YouTube Music, Spotify …): play, pause, play_pause, stop, next, previous, volume_up, volume_down, mute, seek_forward, seek_backward, next_video, previous_video. seek_forward / seek_backward skip N seconds in the on-screen video (YouTube-style double-tap, shown with the tap-dot); next_video / previous_video swipe the YouTube feed / Shorts with a real finger-like swipe.",
            p("action", "STRING", "One of: play, pause, play_pause, stop, next, previous, volume_up, volume_down, mute, seek_forward, seek_backward, next_video, previous_video."),
            p("seconds", "NUMBER", "For seek_forward / seek_backward: how many seconds to skip (e.g. 10, 20, 30). Default 10.", required = false),
        ),
        fn(
            FIND_CONTACT,
            "Look up the phone number(s) of a contact by name. Needs the Contacts permission.",
            p("name", "STRING", "Contact name or part of it."),
        ),
        fn(
            COPY_TO_CLIPBOARD,
            "Copy a text (link, code, note) to the clipboard.",
            p("text", "STRING", "Text to copy."),
        ),
        fn(
            MOVE_ASSISTANT,
            "Move the assistant's floating face on the screen. Use it when the user asks the face / mascot / ball to go to a corner or side, to move aside, to come to the centre, or to hide / show itself. Confirm in two or three words.",
            p("position", "STRING", "One of: top_left, top_right, bottom_left, bottom_right, left, right, top, bottom, centre, aside, hide, show."),
        ),
        fn(
            READ_WEB_PAGE,
            "Download a web page and return its readable text so you can summarize or answer questions about it. Returns roughly the first 6000 characters.",
            p("url", "STRING", "Full URL, e.g. 'https://en.wikipedia.org/wiki/Android'."),
        ),
        fn(
            WEB_SEARCH,
            "Search the WEB (Google) for current information and get a factual digest with sources: product prices and recommendations ('best phone under 20000 taka'), news, facts, weather events, sports results, how-to questions, translations of unknown terms, anything you do not know for sure. Use this for EVERY search / find / compare / price / 'which one' question. It does NOT play media – songs and videos are playMedia.",
            p("query", "STRING", "Search query in English, e.g. 'best mobile phone under 20000 taka Bangladesh 2026'."),
        ),
        fn(
            BROWSE_WEB,
            "Your own private BACKGROUND BROWSER: it searches the web, opens several result pages by itself (no screen, no app opens) and reads them, then returns what they say. Use it for news and 'what's new / latest / recent' questions, research, comparisons, and anything that needs more than one source – then give the user a tidy spoken summary. Pass query to search; or pass url to open ONE page and read it (the result also lists its links, so you can follow one by calling browseWeb again with that url). It is read-only: it never logs in, fills forms or buys, and it cannot run JavaScript. For one quick fact use webSearch.",
            p("query", "STRING", "What to research, in English, e.g. 'latest AI news this week'. Leave empty when url is given.", false),
            p("url", "STRING", "A page to open and read (use a link returned by an earlier browseWeb). Leave empty when searching.", false),
        ),
        fn(
            GET_WEATHER,
            "Current weather for the user's place (uses the app's weather service).",
        ),
        fn(
            RUN_ROUTINE,
            "Replay a routine the user saved earlier (an exact sequence of tool calls), e.g. 'Good morning'.",
            p("name", "STRING", "Routine name, e.g. 'Good morning'."),
        ),
        fn(
            SWITCH_INSTRUCTIONS,
            "Switch the active instruction set – a behaviour or skill profile the user installed under Settings → Instructions (e.g. 'Coder', 'Bangla tutor'). Use it when the user asks to change the mode, skill, behaviour or instructions, e.g. 'use the Coder instructions', 'বেসিক মোডে যাও'.",
            p("name", "STRING", "Name of the instruction set, e.g. 'Coder'. 'default' switches back to the built-in assistant.", required = false),
        ),
        fn(
            REMEMBER,
            "Store a durable fact about the user for future conversations – one short sentence (names of people, preferences, routines, dates, addresses). Use it whenever the user tells you something worth remembering.",
            p("fact", "STRING", "One short sentence, e.g. 'User's sister is named Nusrat'."),
        ),
        fn(
            RECALL,
            "List what you remember about the user (optionally only facts containing a keyword).",
            p("query", "STRING", "Optional keyword filter.", required = false),
        ),
        fn(
            FORGET,
            "Delete a remembered fact (by keyword) or all memories ('all').",
            p("query", "STRING", "Keyword of the fact to forget, or 'all'.", required = false),
        ),
        fn(
            CONFIRM_ACTION,
            "Answer a pending safety confirmation. Call this ONLY when a tool result said PENDING_CONFIRMATION and the user has clearly replied yes (answer=true) or no (answer=false).",
            p("answer", "BOOLEAN", "true = the user agreed, false = the user refused."),
        ),
    )

    /** One-line, human readable summary of a tool call – used for the execution log UI. */
    fun describe(name: String, args: JsonObject?): String = when (name) {
        OPEN_APP -> "Opening ${args?.str("appName") ?: "app"}"
        UNINSTALL_APP -> "Uninstalling ${args?.str("appName") ?: "app"}"
        SEND_MESSAGE -> "Sending to ${args?.str("contact") ?: "contact"} via ${args?.str("app") ?: "messaging app"}"
        TOGGLE_HARDWARE -> "Turning ${args?.str("feature") ?: "feature"} ${if (args?.bool("enable") == false) "off" else "on"}"
        PERFORM_UI_GESTURE -> gestureLabel(args?.str("gesture") ?: "click", args?.str("target")) +
            (args?.int("seconds")?.takeIf { it > 0 }?.let { " · ${it}s continuous" } ?: "") +
            (args?.int("amount")?.takeIf { it > 1 }?.let { " ×$it" } ?: "") +
            (args?.str("x")?.takeIf { it.isNotBlank() }?.let { " (x=${args?.str("x")}, y=${args?.str("y")})" } ?: "")
        READ_SCREEN_CONTEXT -> "Reading screen"
        MAKE_PHONE_CALL -> "Calling ${args?.str("contact") ?: "contact"}"
        SEND_SMS -> "Composing SMS for ${args?.str("contact") ?: "contact"}"
        SET_ALARM -> if (args?.str("kind") == "timer") "Starting ${args?.int("minute") ?: 0}-minute timer" else "Setting alarm ${pad(args?.int("hour"))}:${pad(args?.int("minute"))}"
        OPEN_URL -> "Opening ${args?.str("url") ?: "link"}"
        PLAY_MEDIA -> "Playing ${args?.str("query") ?: "media"}"
        SEARCH_YOUTUBE -> "Searching YouTube: ${args?.str("query") ?: ""}"
        SEARCH_IN_APP -> "Searching ${args?.str("query") ?: ""} in ${args?.str("appName") ?: "app"}"
        GET_DEVICE_STATUS -> "Checking device status"
        READ_NOTIFICATIONS -> "Reading notifications"
        CONTROL_MEDIA -> "Media: ${args?.str("action") ?: "action"}" + (args?.int("seconds")?.let { " ${it}s" } ?: "")
        FIND_CONTACT -> "Looking up ${args?.str("name") ?: "contact"}"
        COPY_TO_CLIPBOARD -> "Copying to clipboard"
        MOVE_ASSISTANT -> "Moving the face: ${args?.str("position") ?: ""}"
        READ_WEB_PAGE -> "Reading ${args?.str("url") ?: "page"}"
        WEB_SEARCH -> "Searching the web: ${args?.str("query") ?: ""}"
        BROWSE_WEB -> "Browsing: ${args?.str("url")?.takeIf { it.isNotBlank() } ?: args?.str("query") ?: ""}"
        GET_WEATHER -> "Checking the weather"
        RUN_ROUTINE -> "Running routine ${args?.str("name") ?: ""}"
        SWITCH_INSTRUCTIONS -> "Switching instructions: ${args?.str("name")?.ifBlank { "default" }}"
        REMEMBER -> "Remembering ${args?.str("fact")?.take(40) ?: "fact"}"
        RECALL -> "Recalling memories"
        FORGET -> "Forgetting ${args?.str("query") ?: "memories"}"
        CONFIRM_ACTION -> if (args?.bool("answer") == false) "Declining the pending action" else "Confirming the pending action"
        else -> "Running $name"
    }.trim()

    private fun gestureLabel(gesture: String, target: String?): String = when (gesture.lowercase()) {
        "click", "click_text", "tap" -> "Tapping \"${target ?: ""}\""
        "long_press", "long_click", "long_tap", "press_and_hold" -> "Long-pressing \"${target ?: ""}\""
        "type", "input", "enter_text" -> "Typing \"${target?.take(40) ?: ""}\""
        "type_submit", "type_enter", "type_and_send", "search" -> "Typing \"${target?.take(40) ?: ""}\" and submitting"
        "wait_for", "wait_until", "await_text" -> "Waiting for \"${target ?: ""}\""
        "quick_settings" -> "Opening quick settings"
        "power_dialog" -> "Opening the power menu"
        "lock_screen", "lock" -> "Locking the screen"
        "scroll", "swipe" -> "Scrolling ${target ?: "down"}"
        "back" -> "Going back"
        "home" -> "Going home"
        "recents" -> "Opening recent apps"
        "notifications" -> "Opening notifications"
        "press_enter", "submit" -> "Pressing enter"
        "wait", "sleep" -> "Waiting ${target ?: "2"}s"
        else -> "Gesture $gesture"
    }

    private fun pad(i: Int?) = (i ?: 0).toString().padStart(2, '0')

    /* ── tiny DSL for the declaration list ── */
    private class P(val name: String, val type: String, val description: String, val required: Boolean)

    private fun p(name: String, type: String, description: String, required: Boolean = true) =
        P(name, type, description, required)

    private fun fn(name: String, description: String, vararg params: P): GeminiFunctionDeclaration {
        val schema = if (params.isEmpty()) null else GeminiSchema(
            type = "OBJECT",
            properties = params.associate { it.name to GeminiSchema(type = it.type, description = it.description) },
            required = params.filter { it.required }.map { it.name },
        )
        return GeminiFunctionDeclaration(name, description, schema)
    }
}
