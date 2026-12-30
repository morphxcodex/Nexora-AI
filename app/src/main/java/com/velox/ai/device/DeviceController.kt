package com.velox.ai.device

import com.velox.ai.ai.Fuzzy

import android.view.KeyEvent
import android.os.SystemClock
import android.media.AudioManager
import android.content.ClipboardManager
import android.content.ClipData
import android.Manifest
import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.AlarmClock
import kotlinx.coroutines.delay
import android.app.SearchManager
import android.provider.MediaStore
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.velox.ai.service.AccessibilityBridge
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Everything the agent can do through plain Android Intents / system APIs:
 * launching apps, URLs, dialer, SMS, alarms, hardware toggles and status.
 * Every function returns a short human-readable result string for Gemini.
 * Results starting with "ERROR:" are treated as failures by the orchestrator.
 */
@Singleton
class DeviceController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apps: AppResolver,
    private val bridge: AccessibilityBridge,
) {
    private val pm: PackageManager get() = context.packageManager
    private val appContext: Context get() = context.applicationContext

    @Volatile var torchOn: Boolean = false
        private set

    private val torchCallback = object : CameraManager.TorchCallback() {
        // API 31+ signature; on older releases the callback is simply never invoked.
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { torchOn = enabled }
        override fun onTorchModeUnavailable(cameraId: String) { torchOn = false }
    }

    init {
        runCatching { cameraManager()?.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper())) }
    }

    /* ───────────────────────────── apps & web ───────────────────────────── */

    /** Opens an app and – verifies on screen that it is really in the foreground (one retry). */
    suspend fun openApp(name: String): String {
        if (name.isBlank()) return err("No app name given.")
        val pkg = apps.resolve(name) ?: return err("No installed app matches \"$name\".")
        val label = apps.label(pkg)
        if (!apps.launch(pkg)) return err("Found $label but could not open it.")
        val hint = if (bridge.isConnected) "" else
            " Note: the Accessibility Service is off, so tapping/typing inside the app is not possible – tell the user to enable it under Settings → Permissions."
        if (bridge.isConnected) {
            val foreground = waitForForeground(pkg, 2_500)
            if (!foreground) {
                delay(400)
                if (!apps.launch(pkg) || !waitForForeground(pkg, 2_500)) {
                    return "ERROR: Tried to open $label twice but it did not come to the foreground (the screen shows ${bridge.foregroundPackage ?: "another app"})."
                }
                return ok("Opened $label (second attempt – the first one did not bring it up; it is in the foreground now).") + hint
            }
            return ok("Opened $label – it is on screen now.") + hint
        }
        return ok("Opened $label.") + hint
    }

    private suspend fun waitForForeground(pkg: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (bridge.foregroundPackage == pkg) return true
            delay(150)
        }
        return false
    }

    /**
     * Uninstall by name. The bilingual double confirmation has already happened (SafetyPolicy /
     * ConfirmationGate); here Android's own uninstall sheet is opened with `ACTION_DELETE` so the
     * user keeps the final say by tapping "Uninstall" (or "OK") in the system dialog.
     */
    fun uninstallApp(name: String): String {
        if (name.isBlank()) return err("No app name given.")
        val pkg = apps.resolve(name) ?: return err("No installed app matches \"$name\".")
        val label = apps.label(pkg)
        if (pkg == appContext.packageName) return err("I cannot uninstall myself.")
        return try {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(Intent.EXTRA_RETURN_RESULT, false)
            }
            appContext.startActivity(intent)
            ok("Opened the uninstall dialog for $label ($pkg). The user must tap Uninstall / OK in the system sheet – after that the app is gone.")
        } catch (e: ActivityNotFoundException) {
            err("$label cannot be uninstalled (it may be a system app).")
        } catch (e: Exception) {
            err("Could not open the uninstall dialog for $label: ${e.message}")
        }
    }

    /**
     * Starts playback of a song / artist / video right away: first through Android's standard
     * "play from search" intent (Google / YouTube Music / Spotify handle it), otherwise by opening
     * the YouTube results and tapping the first video through the Accessibility Service.
     */
    /**
     * Plays a song / video. YouTube is the reliable place for any title, so it is used whenever it is
     * installed (the generic media-search intent too often lands in a chooser or a silent music app).
     */
    suspend fun playMedia(query: String): String {
        val q = cleanMediaQuery(query)
        if (q.isEmpty()) return err("No song, artist or video given.")
        if (apps.isInstalled("com.google.android.youtube")) return playOnYouTube(q)
        val play = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(SearchManager.QUERY, q)
        if (play.resolveActivity(context.packageManager) != null && start(play)) return ok("Playing \"$q\".")
        return playOnYouTube(q)
    }

    /** "tumse mohabbat hai na song play" → "tumse mohabbat hai na": strips request words so the top hit is right. */
    fun cleanMediaQuery(q: String): String {
        var s = q.trim().replace(Regex("\\s+"), " ")
        s = s.replace(Regex("^(please |pls |ok |hey )?(play|put on|put|start|open|search|find|chalao|chala do|বাজাও|বাজাও|চালাও|শুনতে চাই|চালাও|দেখাও)\\s+", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\s*(official (music )?video|official|lyrics?|full (song|video)|hd|4k|song|songs|video|videos|gaana|gana|গান|টা|টি)\\b.*$", RegexOption.IGNORE_CASE), "")
        return s.trim().trim('?', '.', '!').ifBlank { q.trim() }
    }

    /* ───────────────────────────── media, contacts, clipboard ───────────────────────────── */

    /** Media keys (play/pause/next/…) and music volume – works with whatever player is active. */
    fun controlMedia(action: String): String {
        val am = context.getSystemService(AudioManager::class.java) ?: return err("No audio service available.")
        val a = action.trim().lowercase().replace('-', '_').replace(' ', '_')
        return when (a) {
            "play" -> { mediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY); ok("Playing media.") }
            "pause" -> { mediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE); ok("Paused media.") }
            "play_pause", "toggle", "resume" -> { mediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); ok("Toggled media playback.") }
            "stop" -> { mediaKey(am, KeyEvent.KEYCODE_MEDIA_STOP); ok("Stopped media.") }
            "next", "next_track", "skip" -> { mediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT); ok("Skipped to the next track.") }
            "previous", "prev", "previous_track", "back" -> { mediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS); ok("Went back to the previous track.") }
            "volume_up", "louder", "up" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); ok("Volume up.") }
            "volume_down", "quieter", "down" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); ok("Volume down.") }
            "mute", "unmute" -> {
                val mute = !am.isStreamMute(AudioManager.STREAM_MUSIC)
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                ok(if (mute) "Media muted." else "Media unmuted.")
            }
            else -> err("Unknown media action \"$action\". Use: play, pause, play_pause, stop, next, previous, volume_up, volume_down, mute.")
        }
    }

    private fun mediaKey(am: AudioManager, code: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        return runCatching {
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        }.isSuccess
    }

    /** Looks up phone numbers of a contact by (partial) name – needs the Contacts permission. */
    fun findContact(name: String): String {
        val q = name.trim()
        if (q.isEmpty()) return err("No contact name given.")
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return "ERROR: Contacts permission is missing – the user can grant it under Settings → Permissions."
        }
        val results = runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$q%"),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
            )?.use { c ->
                val out = LinkedHashSet<String>()
                while (c.moveToNext() && out.size < 8) {
                    val n = c.getString(0)?.trim().orEmpty()
                    val num = c.getString(1)?.trim().orEmpty()
                    if (n.isNotEmpty() && num.isNotEmpty()) out += "$n: $num"
                }
                out
            }.orEmpty()
        }.getOrDefault(emptySet())
        var list: Set<String> = results
        if (list.isEmpty()) fuzzyContactName(q)?.let { fixed -> list = contactRows("%$fixed%").map { "${'$'}{it.first}: ${'$'}{it.second}" }.toCollection(LinkedHashSet()) }
        if (list.isEmpty()) return err("No contact matches \"$q\".")
        return list.joinToString("\n")
    }

    private fun contactRows(like: String): List<Pair<String, String>> = runCatching {
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${'$'}{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf(like),
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC",
        )?.use { c ->
            val out = ArrayList<Pair<String, String>>()
            while (c.moveToNext() && out.size < 8) {
                val n = c.getString(0)?.trim().orEmpty()
                val num = c.getString(1)?.trim().orEmpty()
                if (n.isNotEmpty() && num.isNotEmpty()) out += n to num
            }
            out
        }.orEmpty()
    }.getOrDefault(emptyList())

    /** the contact whose name is closest to what was said (typos, Banglish, half-heard speech). */
    private fun fuzzyContactName(q: String): String? {
        if (!granted(Manifest.permission.READ_CONTACTS) || Fuzzy.normalize(q).length < 4) return null
        val names = runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME),
                null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC",
            )?.use { c -> LinkedHashSet<String>().also { out -> while (c.moveToNext() && out.size < 3000) c.getString(0)?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add) } }.orEmpty()
        }.getOrDefault(emptyList())
        return Fuzzy.best(q, names)
    }

    fun copyToClipboard(text: String): String {
        if (text.isBlank()) return err("Nothing to copy.")
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return err("No clipboard service available.")
        return runCatching { cm.setPrimaryClip(ClipData.newPlainText("NEXORA AI", text)); ok("Copied to the clipboard.") }
            .getOrElse { err("Could not copy (${it.javaClass.simpleName}).") }
    }

    /**
     * Opens the YouTube results for [q] and **starts the top video**: waits for the list, taps the
     * first video (retrying while the page loads, positional fallback last), skips a pre-roll ad or
     * a sign-in prompt and verifies that the watch page is up.
     */
    /**
 * plays a song / video the way a careful person does – open YouTube, tap the search icon
 * (never the profile icon), type the title exactly, press search, wait for the results, pick the
 * result whose title fits best ("official" preferred), tap it, then check that the player is
 * really running. Every step waits for the screen it expects; nothing is tapped blind and the
 * same tap is never repeated unchanged. The results deep-link stays as the fallback.
 */
    suspend fun playOnYouTube(q: String): String {
        val query = cleanMediaQuery(q)
        val pkg = "com.google.android.youtube"
        if (!apps.isInstalled(pkg)) return openUrl("https://www.youtube.com/results?search_query=${Uri.encode(query)}")
        if (!bridge.isConnected) {
            val url = "https://www.youtube.com/results?search_query=${Uri.encode(query)}"
            if (!start(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return err("Could not open YouTube.")
            delay(2500)
            return ok("Opened YouTube results for \"$query\". The Accessibility Service is off, so I could not start the video – the user can tap it, or enable the service under Settings → Permissions.")
        }
        // 1) open the app and make sure it is really in front
        if (!apps.launch(pkg)) return err("Could not open YouTube.")
        if (!waitForForeground(pkg, 3_000)) return err("YouTube did not come to the foreground.")
        delay(900)
        // 2) tap the search icon; if a video is open (no top bar) go back once and try again
        var searchOpen = bridge.openSearch()
        if (!searchOpen) { bridge.globalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); delay(800); searchOpen = bridge.openSearch() }
        if (!searchOpen) return openYouTubeResultsDeepLink(query, pkg)
        // 3) type the title exactly and submit (keyboard search / Enter, else the on-screen search button)
        if (!bridge.typeText(query)) return openYouTubeResultsDeepLink(query, pkg)
        delay(450)
        var submitted = bridge.pressEnter()
        if (!submitted) submitted = bridge.clickTextMatching(Regex("^(search|খুঁজুন)$", RegexOption.IGNORE_CASE), 1_200)
        if (!submitted) submitted = bridge.clickText(query, 1_500)      // the first suggestion is usually the exact query
        // 4) wait for the results list
        if (!bridge.waitForResults(2, 7_000) && !bridge.waitForResults(1, 2_000)) return openYouTubeResultsDeepLink(query, pkg)
        // 5) pick the best-matching title (official preferred) – one scroll-and-retry
        var picked = bridge.clickBestResult(query)
        if (picked == null) { bridge.scroll("down", 1); delay(900); picked = bridge.clickBestResult(query) }
        if (picked == null) return ok("Searched YouTube for \"$query\" – the results are on screen but none of the titles matched clearly, so the user can tap the right one.")
        // 6) skip a pre-roll ad / dismiss a sign-in or Premium prompt, then verify the player
        delay(1_600)
        bridge.dismissYouTubePrompt()
        bridge.clickTextMatching(Regex("^skip( ad| ads)?$", RegexOption.IGNORE_CASE), 600)
        if (!bridge.looksLikeYouTubePlayer()) {
            delay(900)
            bridge.dismissYouTubePrompt()
            bridge.clickTextMatching(Regex("^skip( ad| ads)?$", RegexOption.IGNORE_CASE), 600)
            if (!bridge.looksLikeYouTubePlayer() && bridge.clickBestResult(query) == null) {
                return ok("Opened the results for \"$query\" on YouTube, but the player did not start by itself – the user can tap the video.")
            }
            delay(1_600)
            bridge.dismissYouTubePrompt()
            bridge.clickTextMatching(Regex("^skip( ad| ads)?$", RegexOption.IGNORE_CASE), 600)
        }
        return ok("Playing \"$picked\" on YouTube (searched \"$query\").")
    }

    /** Fallback: YouTube's results page for [query] via deep link, then the best-matching title. */
    private suspend fun openYouTubeResultsDeepLink(query: String, pkg: String): String {
        val url = "https://www.youtube.com/results?search_query=${Uri.encode(query)}"
        if (!start(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return err("Could not open YouTube.")
        if (!bridge.waitForResults(2, 7_000) && !bridge.waitForResults(1, 2_500)) return ok("Opened YouTube results for \"$query\".")
        var picked = bridge.clickBestResult(query)
        if (picked == null) { bridge.scroll("down", 1); delay(900); picked = bridge.clickBestResult(query) }
        if (picked == null) return ok("Searched YouTube for \"$query\" – the results are on screen; the user can tap the right one.")
        delay(1_600)
        bridge.dismissYouTubePrompt()
        bridge.clickTextMatching(Regex("^skip( ad| ads)?$", RegexOption.IGNORE_CASE), 600)
        return ok("Playing \"$picked\" on YouTube (searched \"$query\").")
    }

    /**
 * searches inside any app the careful way – open it, tap its search icon, type the query
 * EXACTLY as given (same language and script), submit. The results stay on screen; the model
 * reads them (screenshot attached) and taps the right one by its exact label.
 */
    suspend fun searchInApp(appName: String, query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return err("No search text given.")
        val pkg = apps.resolve(appName) ?: return err("No installed app matches \"$appName\".")
        val label = apps.label(pkg)
        if (!bridge.isConnected) return err("The Accessibility Service is off – enable it under Settings → Permissions to search inside $label.")
        if (bridge.foregroundPackage != pkg) {
            if (!apps.launch(pkg)) return err("Found $label but could not open it.")
            waitForForeground(pkg, 2_500)
            delay(900)
        }
        var opened = bridge.openSearch()
        // already inside a chat / channel / thread → step back (up to three times) until the search button shows
        var backs = 0
        while (!opened && backs < 3) {
            bridge.globalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); delay(750)
            if (bridge.foregroundPackage != pkg) { apps.launch(pkg); waitForForeground(pkg, 2_500); delay(900) }
            opened = bridge.openSearch(); backs++
        }
        if (!opened) return "ERROR: Could not find a search button in $label. Use readScreenContext, tap the search field by its label or @(x y) position and type the text with performUIGesture."
        if (!bridge.typeText(q)) return "ERROR: $label's search field did not accept the text."
        delay(400)
        var submitted = bridge.pressEnter()
        if (!submitted) submitted = bridge.clickTextMatching(Regex("^(search|খুঁজুন|অনুসন্ধান|go|find)$", RegexOption.IGNORE_CASE), 1_200)
        if (!submitted) submitted = bridge.clickText(q, 1_200)
        delay(1_200)
        return ok("Typed \"$q\" into $label's search and submitted it. The results are on screen now (see the screenshot) – tap the right result by its EXACT label.")
    }

    fun openUrl(rawUrl: String): String {
        val url = rawUrl.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
        if (!url.substringAfter("://").contains('.')) return err("\"$rawUrl\" does not look like a web address.")
        return if (start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))) ok("Opened $url in the browser.") else err("No browser available.")
    }

    /** Opens the Google results page for [query] in the default browser (after a web search). */
    fun openGoogleSearch(query: String): Boolean {
        val url = "https://www.google.com/search?q=${Uri.encode(query)}"
        return start(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** YouTube search done in the app (search icon → exact text → submit) when possible, deep link otherwise. */
    suspend fun searchYouTube(query: String): String {
        val q = cleanMediaQuery(query)
        if (q.isBlank()) return err("No search query given.")
        val pkg = "com.google.android.youtube"
        if (bridge.isConnected && apps.isInstalled(pkg)) {
            if (bridge.foregroundPackage != pkg && apps.launch(pkg)) { waitForForeground(pkg, 2_500); delay(900) }
            var opened = bridge.openSearch()
            var backs = 0
            while (!opened && backs < 3) {
                bridge.globalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); delay(750)
                if (bridge.foregroundPackage != pkg) { apps.launch(pkg); waitForForeground(pkg, 2_500); delay(900) }
                opened = bridge.openSearch(); backs++
            }
            if (opened && bridge.typeText(q)) {
                delay(450)
                if (!bridge.pressEnter()) bridge.clickTextMatching(Regex("^(search|খুঁজুন)$", RegexOption.IGNORE_CASE), 1_200) || bridge.clickText(q, 1_200)
                bridge.waitForResults(2, 5_000)
                return ok("Searched YouTube for \"$q\" – the results are on screen (see the screenshot). Tap the one the user wants by its exact title.")
            }
        }
        val url = "https://www.youtube.com/results?search_query=${Uri.encode(q)}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (apps.isInstalled(pkg)) intent.setPackage(pkg)
        return if (start(intent)) ok("Searching YouTube for \"$q\".") else err("Could not open YouTube.")
    }

    /* ───────────────────────────── phone & SMS ───────────────────────────── */

    private val phoneRegex = Regex("^[+]?[\\d\\s()-]{6,}$")

    /** Opens the dialer (user confirms). Uses ACTION_CALL when the CALL_PHONE permission is granted. */
    fun makeCall(contactOrNumber: String): String {
        val target = contactOrNumber.trim()
        if (target.isEmpty()) return err("No contact or number given.")
        val number = if (phoneRegex.matches(target)) target else resolveContactNumber(target)
        val canCallDirectly = granted(Manifest.permission.CALL_PHONE)
        val action = if (canCallDirectly && number != null) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:${number ?: target}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (start(intent)) ok(if (action == Intent.ACTION_CALL) "Calling ${number ?: target}." else "Dialer opened for $target${number?.let { " ($it)" } ?: ""} – press call to confirm.")
        else err("No phone app available.")
    }

    fun composeSms(contactOrNumber: String, message: String): String {
        val target = contactOrNumber.trim()
        if (target.isEmpty()) return err("No recipient given.")
        val number = if (phoneRegex.matches(target)) target else resolveContactNumber(target)
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${number ?: target}"))
            .putExtra("sms_body", message)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (start(intent)) ok("SMS to $target drafted – press send.") else err("No SMS app available.")
    }

    fun setAlarm(kind: String, hour: Int, minute: Int, label: String?): String {
        val isTimer = kind.equals("timer", true)
        val cleanLabel = label?.takeIf { it.isNotBlank() }
        val intent = if (isTimer) {
            val minutes = minute.coerceIn(1, 24 * 60)
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, minutes * 60)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        } else {
            Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                .putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }
        cleanLabel?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        val summary = if (isTimer) "${minute.coerceIn(1, 24 * 60)}-minute timer" else "alarm at ${pad(hour)}:${pad(minute)}"
        return if (start(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) ok("Set $summary${cleanLabel?.let { " – $it" } ?: ""}.")
        else err("No clock app available to set ${if (isTimer) "a timer" else "an alarm"}.")
    }

    /* ───────────────────────────── hardware toggles ───────────────────────────── */

    fun toggleHardware(feature: String, enable: Boolean?): String {
        val f = feature.trim().lowercase().replace('-', '_').replace(' ', '_')
        val on = enable ?: when (f) {
            "flashlight", "torch", "flash" -> !torchOn
            "auto_rotate", "rotation" -> !autoRotateOn()
            else -> true
        }
        return when (f) {
            "flashlight", "torch", "flash" -> setFlashlight(on)
            "wifi", "wi_fi" -> setWifi(on)
            "bluetooth", "bt" -> setBluetooth(on)
            "airplane_mode", "airplane", "flight_mode" ->
                if (openSettings(Settings.ACTION_AIRPLANE_MODE_SETTINGS)) ok("Opened Airplane mode settings – Android requires the switch to be tapped manually.")
                else err("Could not open airplane mode settings.")
            "dnd", "do_not_disturb", "silent" -> setDnd(on)
            "auto_rotate", "rotation", "auto_rotation" -> setAutoRotate(on)
            "battery_saver", "power_saver" ->
                if (openSettings(Settings.ACTION_BATTERY_SAVER_SETTINGS)) ok("Opened Battery Saver settings – toggle it there.")
                else err("Could not open battery saver settings.")
            "mobile_data", "data" ->
                if (openSettings(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)) ok("Opened mobile network settings – toggle data there.")
                else err("Could not open network settings.")
            else -> err("Unknown feature \"$feature\". Supported: flashlight, wifi, bluetooth, airplane_mode, dnd, auto_rotate, battery_saver, mobile_data.")
        }
    }

    /* ── quick actions used by the floating face's buttons ── */
    fun toggleTorch(): Boolean = !setFlashlight(!torchOn).startsWith("ERROR")
    suspend fun lockScreen(): Boolean =
        Build.VERSION.SDK_INT >= 28 && bridge.globalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
    suspend fun openRecents(): Boolean = bridge.globalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)
    suspend fun openNotifications(): Boolean = bridge.globalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
    fun openCamera(): Boolean = start(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))

    private fun setFlashlight(on: Boolean): String {
        val cm = cameraManager() ?: return err("No camera service on this device.")
        val cameraId = flashCameraId(cm) ?: return err("This device has no flash unit.")
        return try {
            cm.setTorchMode(cameraId, on)
            ok("Flashlight turned ${if (on) "on" else "off"}.")
        } catch (e: SecurityException) {
            err("Camera permission is required to control the flashlight on this Android version.")
        } catch (e: Exception) {
            err("Flashlight unavailable: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun setWifi(on: Boolean): String {
        val wm = appContext.getSystemService(android.net.wifi.WifiManager::class.java) ?: return err("No Wi-Fi service.")
        return if (Build.VERSION.SDK_INT < 29) {
            @Suppress("DEPRECATION")
            wm.isWifiEnabled = on
            ok("Wi-Fi turned ${if (on) "on" else "off"}.")
        } else {
            // Android 10+ forbids third-party apps from toggling Wi-Fi silently → open the system panel.
            val panel = Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (start(panel)) ok("Opened the Wi-Fi panel – tap the switch to turn Wi-Fi ${if (on) "on" else "off"}.")
            else err("Could not open Wi-Fi settings.")
        }
    }

    @Suppress("DEPRECATION")
    private fun setBluetooth(on: Boolean): String {
        val adapter = appContext.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
            ?: return err("This device has no Bluetooth.")
        return try {
            if (Build.VERSION.SDK_INT <= 30) {
                val changed = if (on) adapter.enable() else adapter.disable()
                if (changed) ok("Bluetooth turned ${if (on) "on" else "off"}.") else err("Bluetooth adapter refused the request.")
            } else if (openSettings(Settings.ACTION_BLUETOOTH_SETTINGS)) {
                ok("Opened Bluetooth settings – Android 12+ requires the switch to be tapped manually.")
            } else err("Could not open Bluetooth settings.")
        } catch (e: SecurityException) {
            err("Bluetooth permission missing (BLUETOOTH_CONNECT).")
        }
    }

    private fun setDnd(on: Boolean): String {
        val nm = appContext.getSystemService(android.app.NotificationManager::class.java) ?: return err("No notification service.")
        return if (nm.isNotificationPolicyAccessGranted) {
            nm.setInterruptionFilter(if (on) android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY else android.app.NotificationManager.INTERRUPTION_FILTER_ALL)
            ok("Do Not Disturb turned ${if (on) "on" else "off"}.")
        } else if (openSettings(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) {
            ok("Opened Do Not Disturb access settings – allow NEXORA AI to change it.")
        } else err("Do Not Disturb access not granted.")
    }

    private fun setAutoRotate(on: Boolean): String {
        return if (Settings.System.canWrite(appContext)) {
            Settings.System.putInt(appContext.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0)
            ok("Auto-rotate turned ${if (on) "on" else "off"}.")
        } else {
            val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${appContext.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (start(intent)) ok("Opened 'Modify system settings' – allow NEXORA AI to change rotation.")
            else err("Modify system settings access not granted.")
        }
    }

    /* ───────────────────────────── status ───────────────────────────── */

    fun status(): String = buildString {
        val bm = appContext.getSystemService(BatteryManager::class.java)
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val charging = bm?.isCharging == true
        append("Battery: ").append(if (pct >= 0) "$pct%" else "unknown")
        if (charging) append(" (charging)")
        append('\n')
        append("Time: ").append(SimpleDateFormat("hh:mm a, EEE d MMM yyyy", Locale.getDefault()).format(Date())).append('\n')
        append("Wi-Fi: ").append(if (wifiEnabled()) "on" else "off").append('\n')
        append("Bluetooth: ").append(bluetoothState()).append('\n')
        append("Flashlight: ").append(if (torchOn) "on" else "off").append('\n')
        append("Do Not Disturb: ").append(if (dndOn()) "on" else "off").append('\n')
        append("Foreground app: ").append(foregroundLabel()).append('\n')
        append("Accessibility service: ").append(if (bridge.isConnected) "connected" else "NOT enabled")
    }

    private fun wifiEnabled(): Boolean = runCatching {
        appContext.getSystemService(android.net.wifi.WifiManager::class.java)?.isWifiEnabled == true
    }.getOrDefault(false)

    private fun bluetoothState(): String = runCatching {
        val adapter = appContext.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        when {
            adapter == null -> "unsupported"
            adapter.isEnabled -> "on"
            else -> "off"
        }
    }.getOrElse { if (it is SecurityException) "unknown (no permission)" else "unknown" }

    private fun dndOn(): Boolean = runCatching {
        val nm = appContext.getSystemService(android.app.NotificationManager::class.java)
        nm != null && nm.currentInterruptionFilter != android.app.NotificationManager.INTERRUPTION_FILTER_ALL
    }.getOrDefault(false)

    private fun autoRotateOn(): Boolean = runCatching {
        Settings.System.getInt(appContext.contentResolver, Settings.System.ACCELEROMETER_ROTATION) == 1
    }.getOrDefault(true)

    private fun foregroundLabel(): String =
        bridge.foregroundPackage?.let { pkg -> runCatching { apps.label(pkg) }.getOrDefault(pkg) } ?: "unknown"

    /* ───────────────────────────── helpers ───────────────────────────── */

    /** Looks up a phone number by contact name (needs READ_CONTACTS; returns null otherwise). */
    fun resolveContactNumber(name: String): String? {
        if (!granted(Manifest.permission.READ_CONTACTS)) return null
        return try {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%${name.trim()}%"),
                null,
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                ?: fuzzyContactName(name)?.let { fixed ->
                    appContext.contentResolver.query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                        "${'$'}{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                        arrayOf("%$fixed%"),
                        null,
                    )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                }
        } catch (e: SecurityException) {
            null
        }
    }

    private fun cameraManager(): CameraManager? = appContext.getSystemService(CameraManager::class.java)

    /** Id of the first camera that has a flash unit (normally the back camera). */
    private fun flashCameraId(cm: CameraManager): String? = runCatching {
        cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }.getOrNull()

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    private fun start(intent: Intent): Boolean = try {
        appContext.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }

    private fun openSettings(action: String): Boolean =
        start(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) ||
            start(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun ok(msg: String) = msg
    private fun err(msg: String) = "ERROR: $msg"
    private fun pad(i: Int) = i.toString().padStart(2, '0')

    @Suppress("unused")
    private fun batterySaver(): Boolean =
        appContext.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true

    @Suppress("unused")
    private fun alarmManager() = appContext.getSystemService(AlarmManager::class.java)
}
