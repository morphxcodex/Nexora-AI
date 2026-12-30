package com.velox.ai.device

import com.velox.ai.ai.Fuzzy

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import com.velox.ai.service.AccessibilityBridge
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton

fun splitContactNames(raw: String): List<String> =
    raw.split(" / ", " | ", "|").map { it.trim() }.filter { it.isNotEmpty() }.distinct().ifEmpty { listOf(raw.trim()) }

/**
 * Cross-app messaging automation ("Go to Messenger and send 'Hello' to Arafat Rahman").
 *
 * Flow for every supported app: open → search contact → open chat → fill message → tap Send.
 * Heuristics rely on stable resource ids where known (WhatsApp) and on visible labels elsewhere.
 * Each sub-step reports through [progress] so the UI log reads like
 * "Opening Messenger → Searching Arafat Rahman → Typing → Sending".
 */
@Singleton
class MessagingAutomation @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apps: AppResolver,
    private val device: DeviceController,
    private val bridge: AccessibilityBridge,
) {
    suspend fun sendMessage(app: String, contact: String, message: String, progress: (String) -> Unit): String {
        if (contact.isBlank() || message.isBlank()) return "ERROR: sendMessage needs both a contact and a message."
        val appName = app.trim()

        if (appName.equals("sms", true) || appName.equals("messages", true) || appName.equals("text message", true)) {
            return sms(contact, message, progress)
        }
        val pkg = apps.resolve(appName) ?: return "ERROR: No installed messaging app matches \"$appName\"."
        val label = apps.label(pkg)
        progress("Opening $label")
        if (!apps.launch(pkg)) return "ERROR: Could not open $label."
        if (!bridge.isConnected) {
            return "ERROR: Opened $label, but the Accessibility Service is off, so I cannot search the contact, type or press Send. " +
                "Tell the user to enable it under Settings → Permissions → Accessibility Service (UI Control) and to repeat the command."
        }
        delay(2500)
        drivenPkg = pkg

        var result = ""
        for ((index, name) in splitContactNames(contact).withIndex()) {
            if (index > 0) progress("Trying the other spelling: $name")
            result = when {
                pkg.contains("whatsapp") -> whatsapp(name, message, progress)
                pkg.contains("orca") -> messenger(name, message, progress)
                pkg.contains("telegram") -> telegram(name, message, progress)
                else -> generic(label, name, message, progress)
            }
            // only "person not found" is retried with the other spelling – anything else is final
            val notFound = result.startsWith("ERROR: No ") && result.contains("matched")
            if (!notFound) return result
        }
        return result
    }

    /** Package of the app being driven – lets [withBackRetry] bring it back if a Back press leaves it. */
    @Volatile private var drivenPkg: String = ""

    /**
     * Runs [block]; when it fails (typically because a chat, a thread, a profile or a keyboard is open instead of the
     * chat list) presses Back – up to three times, one step out each – and tries again after every press. If a Back
     * press leaves the app, the app is opened again.
     */
    private suspend fun withBackRetry(block: suspend () -> Boolean): Boolean {
        if (block()) return true
        repeat(3) {
            bridge.globalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            delay(750)
            if (drivenPkg.isNotEmpty() && bridge.foregroundPackage != drivenPkg) { apps.launch(drivenPkg); delay(2000) }
            if (block()) return true
        }
        return false
    }

    /* ───────────────────────── WhatsApp ───────────────────────── */
    private suspend fun whatsapp(contact: String, message: String, progress: (String) -> Unit): String {
        progress("Searching for $contact")
        val search = withBackRetry { bridge.click({ n ->
            val id = n.viewIdResourceName.orEmpty()
            id.endsWith(":id/search") || (n.isClickable && n.contentDescription?.toString()?.equals("Search", true) == true)
        }, 3000) }
        if (!search) return "ERROR: Could not find WhatsApp's search button – make sure WhatsApp is showing the chat list."
        delay(700)
        if (!bridge.typeText(contact)) return "ERROR: WhatsApp's search field did not appear."
        delay(1600)
        val found = bridge.click({ n ->
            !n.isEditable && contactRow(n, contact)
        }, 3000)
        if (!found) return "ERROR: No WhatsApp chat matched \"$contact\"."
        progress("Chat opened – typing message")
        delay(1200)
        if (!bridge.setTextOnFirstEditable(message)) return "ERROR: Could not find WhatsApp's message field."
        delay(500)
        progress("Sending")
        // the Send button is pressed AND verified (composer empty again) – click, tap, Enter as fallbacks.
        val sent = bridge.pressSend()
        return if (sent.startsWith("Sent")) "$sent Message to $contact on WhatsApp: \"$message\"." else "$sent (WhatsApp, $contact)"
    }

    /* ───────────────────────── Facebook Messenger ───────────────────────── */
    private suspend fun messenger(contact: String, message: String, progress: (String) -> Unit): String {
        progress("Searching for $contact")
        val search = withBackRetry { bridge.click({ n ->
            n.isClickable && (
                n.contentDescription?.toString()?.equals("Search", true) == true ||
                    n.text?.toString()?.equals("Search", true) == true ||
                    n.viewIdResourceName?.endsWith(":id/search_icon") == true
                )
        }, 3000) }
        if (!search) return "ERROR: Could not find Messenger's search button – make sure Messenger is on the Chats tab."
        delay(700)
        if (!bridge.typeText(contact)) return "ERROR: Messenger's search field did not appear."
        delay(1800)
        val found = bridge.click({ n ->
            !n.isEditable && contactRow(n, contact)
        }, 3000)
        if (!found) return "ERROR: No Messenger contact matched \"$contact\"."
        progress("Chat opened – typing message")
        delay(1200)
        if (!bridge.setTextOnFirstEditable(message)) return "ERROR: Could not find Messenger's message field."
        delay(500)
        progress("Sending")
        val sent = bridge.pressSend()
        return if (sent.startsWith("Sent")) "$sent Message to $contact on Messenger: \"$message\"." else "$sent (Messenger, $contact)"
    }

    /* ───────────────────────── Telegram ───────────────────────── */
    private suspend fun telegram(contact: String, message: String, progress: (String) -> Unit): String {
        progress("Searching for $contact")
        // the search icon by its label / id (never the profile icon next to it); older path as fallback.
        val search = withBackRetry { bridge.openSearch() || bridge.click({ n ->
            n.isClickable && (
                n.contentDescription?.toString()?.equals("Search", true) == true ||
                    n.text?.toString()?.equals("Search", true) == true ||
                    n.viewIdResourceName?.contains("search", true) == true
                )
        }, 3000) }
        if (!search) return "ERROR: Could not find Telegram's search button."
        delay(700)
        if (!bridge.typeText(contact)) return "ERROR: Telegram's search field did not appear."
        delay(1800)
        val found = bridge.click({ n -> !n.isEditable && contactRow(n, contact) }, 3000)
        if (!found) return "ERROR: No Telegram chat matched \"$contact\"."
        progress("Chat opened – typing message")
        delay(1200)
        if (!bridge.setTextOnFirstEditable(message)) return "ERROR: Could not find Telegram's message field."
        delay(500)
        progress("Sending")
        val sent = bridge.pressSend()
        return if (sent.startsWith("Sent")) "$sent Message to $contact on Telegram: \"$message\"." else "$sent (Telegram, $contact)"
    }

    /* ───────────────────────── Any other chat app ───────────────────────── */
    private suspend fun generic(label: String, contact: String, message: String, progress: (String) -> Unit): String {
        progress("Looking for $contact in $label")
        // Try a search box first, otherwise look for the contact directly on screen.
        val hasSearch = bridge.click({ n ->
            n.isClickable && (
                n.contentDescription?.contains("search", true) == true ||
                    n.text?.contains("search", true) == true ||
                    n.viewIdResourceName?.contains("search", true) == true
                )
        }, 1500)
        if (hasSearch) {
            delay(600)
            bridge.typeText(contact)
            delay(1500)
        }
        val found = bridge.click({ n ->
            !n.isEditable && contactRow(n, contact)
        }, 3500)
        if (!found) return "ERROR: Could not find \"$contact\" in $label. Open the chat manually and ask me again, or use readScreenContext."
        progress("Typing message")
        delay(1000)
        if (!bridge.setTextOnFirstEditable(message)) return "ERROR: Could not find a message field in $label."
        delay(500)
        progress("Sending")
        val sent = bridge.pressSend()
        return if (sent.startsWith("Sent")) "$sent Message to $contact on $label: \"$message\"." else "$sent ($label, $contact)"
    }

    /* ───────────────────────── SMS ───────────────────────── */
    /** the chat row for [contact] – exact, partial or a near match (typos / half-heard names). */
    private fun contactRow(n: AccessibilityNodeInfo, contact: String): Boolean =
        listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).any { Fuzzy.matches(it, contact) }

    private suspend fun sms(contact: String, message: String, progress: (String) -> Unit): String {
        progress("Composing SMS")
        val names = splitContactNames(contact)
        val number = names.firstNotNullOfOrNull { device.resolveContactNumber(it) }
        val contact = names.first()
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${number ?: contact}"))
            .putExtra("sms_body", message)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { context.startActivity(intent); true }.getOrDefault(false)
        if (!opened) return "ERROR: No SMS app available."
        if (!bridge.isConnected) return "SMS to $contact drafted – press Send."
        delay(2200)
        progress("Sending")
        val sent = bridge.pressSend()
        return if (sent.startsWith("Sent")) "$sent SMS to $contact: \"$message\"." else "SMS to $contact is drafted but not sent – $sent"
    }
}
