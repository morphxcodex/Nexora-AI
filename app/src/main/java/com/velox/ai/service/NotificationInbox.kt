package com.velox.ai.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.ArrayDeque

/**
 * Volatile in-memory list of recent notifications (never persisted) that the agent can read
 * when the user asks "what did I miss?".
 */
object NotificationInbox {
    data class Snapshot(val key: String, val app: String, val title: String, val text: String, val time: Long)

    private val items = ArrayDeque<Snapshot>()
    private const val MAX = 50

    @Volatile var listenerConnected: Boolean = false

    @Synchronized
    fun add(snapshot: Snapshot) {
        items.removeAll { it.key == snapshot.key }
        items.addFirst(snapshot)
        while (items.size > MAX) items.removeLast()
    }

    @Synchronized
    fun recent(n: Int): List<Snapshot> = items.take(n)

    @Synchronized
    fun clear() = items.clear()

    fun summary(): String {
        if (!listenerConnected) {
            return "ERROR: Notification access is not granted. Ask the user to enable 'Notification Listener' under Settings → Permissions."
        }
        val list = recent(10)
        if (list.isEmpty()) return "No recent notifications."
        return buildString {
            append("Recent notifications (newest first):\n")
            list.forEach { append("• ").append(it.app).append(": ").append(it.title.ifBlank { "(no title)" }) 
                if (it.text.isNotBlank()) append(" – ").append(it.text.take(120))
                append('\n') }
        }
    }
}

/** Minimal listener: stores title/text of posted notifications for the READ_NOTIFICATIONS tool. */
class VeloxNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationInbox.listenerConnected = true
    }

    override fun onListenerDisconnected() {
        NotificationInbox.listenerConnected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) return
        if (sbn.isOngoing) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_TEXT) ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val label = runCatching {
            @Suppress("DEPRECATION")
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName.substringAfterLast('.'))
        NotificationInbox.add(
            NotificationInbox.Snapshot(
                key = "${sbn.key}:${sbn.postTime}",
                app = label,
                title = title,
                text = text,
                time = sbn.postTime,
            )
        )
    }
}
