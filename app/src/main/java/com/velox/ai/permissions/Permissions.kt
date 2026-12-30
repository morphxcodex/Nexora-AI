package com.velox.ai.permissions

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.velox.ai.service.VeloxAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

enum class PermissionGroup(val label: String, val blurb: String) {
    ESSENTIAL("Essential", "Required for voice control"),
    AUTOMATION("Automation", "Required to control apps and the device"),
    ADVANCED("Advanced", "Optional capabilities"),
}

enum class PermissionStatus { GRANTED, REQUIRED }

sealed class PermissionItem(
    val id: String,
    val title: String,
    val description: String,
    val group: PermissionGroup,
) {
    abstract val optional: Boolean

    /** Dangerous permissions requested with the runtime dialog. */
    class Runtime(
        id: String, title: String, description: String, group: PermissionGroup,
        val permissions: (sdk: Int) -> List<String>,
        override val optional: Boolean = false,
    ) : PermissionItem(id, title, description, group)

    /** Special access granted through a system settings screen. */
    class Special(
        id: String, title: String, description: String, group: PermissionGroup,
        val check: (Context) -> Boolean,
        val grantIntent: (Context) -> Intent,
        override val optional: Boolean = false,
    ) : PermissionItem(id, title, description, group)
}

/** Every Android permission NEXORA AI can use – nothing hidden. Users enable what they want. */
object PermissionCatalog {

    val all: List<PermissionItem> = listOf(
        PermissionItem.Runtime(
            id = "microphone", title = "Microphone", group = PermissionGroup.ESSENTIAL,
            description = "Listen to voice commands and show the audio-reactive orb.",
            permissions = { listOf(Manifest.permission.RECORD_AUDIO) },
        ),
        PermissionItem.Runtime(
            id = "notifications", title = "Notifications", group = PermissionGroup.ESSENTIAL,
            description = "Show the low-profile 'agent is active' notification while running in the background.",
            optional = true,
            permissions = { sdk -> if (sdk >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList() },
        ),
        PermissionItem.Special(
            id = "accessibility", title = "Accessibility Service (UI Control)", group = PermissionGroup.AUTOMATION,
            description = "Read screen elements, tap, scroll and type inside other apps (WhatsApp, Messenger, Settings…).",
            check = ::isAccessibilityEnabled,
            grantIntent = { Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS) },
        ),
        PermissionItem.Special(
            id = "overlay", title = "Display Over Other Apps (Overlay)", group = PermissionGroup.AUTOMATION,
            description = "Show the floating Stop / kill-switch button while the agent controls the screen.",
            check = { Settings.canDrawOverlays(it) },
            grantIntent = { Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${it.packageName}")) },
        ),
        PermissionItem.Runtime(
            id = "contacts", title = "Contacts & Call Logs", group = PermissionGroup.AUTOMATION,
            description = "Resolve contact names (\"call Arafat\") to phone numbers.",
            permissions = { listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG) },
        ),
        PermissionItem.Runtime(
            id = "phone_sms", title = "Phone & SMS", group = PermissionGroup.AUTOMATION,
            description = "Place calls, open the dialer and draft SMS messages.",
            permissions = {
                listOf(
                    Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE,
                    Manifest.permission.SEND_SMS, Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS,
                )
            },
        ),
        PermissionItem.Runtime(
            id = "camera", title = "Camera & Flashlight", group = PermissionGroup.AUTOMATION,
            description = "Toggle the flashlight (newer Android versions require the camera permission for this).",
            optional = true,
            permissions = { listOf(Manifest.permission.CAMERA) },
        ),
        PermissionItem.Runtime(
            id = "media", title = "Storage / Media Access", group = PermissionGroup.ADVANCED,
            description = "Attach images from your gallery to chat messages.",
            optional = true,
            permissions = { sdk ->
                if (sdk >= 33) listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
                else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            },
        ),
        PermissionItem.Runtime(
            id = "location", title = "Location (weather)", group = PermissionGroup.ADVANCED,
            description = "Show local weather on the Home card. Optional – a default city is used otherwise.",
            optional = true,
            permissions = { listOf(Manifest.permission.ACCESS_COARSE_LOCATION) },
        ),
        PermissionItem.Special(
            id = "battery", title = "Battery Optimisation Ignore", group = PermissionGroup.AUTOMATION,
            description = "Keep the background agent alive when the screen is off (recommended on Xiaomi/Oppo/Vivo/Samsung).",
            check = { it.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(it.packageName) == true },
            grantIntent = { Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${it.packageName}")) },
        ),
        PermissionItem.Special(
            id = "notification_listener", title = "Notification Listener", group = PermissionGroup.ADVANCED,
            description = "Let the agent read recent notifications when you ask (\"what did I miss?\").",
            optional = true,
            check = { NotificationManagerCompat.getEnabledListenerPackages(it).contains(it.packageName) },
            grantIntent = { Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) },
        ),
        PermissionItem.Special(
            id = "dnd", title = "Do Not Disturb Access", group = PermissionGroup.ADVANCED,
            description = "Toggle Do Not Disturb by voice.",
            optional = true,
            check = { it.getSystemService(android.app.NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true },
            grantIntent = { Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) },
        ),
        PermissionItem.Special(
            id = "system_settings", title = "Modify System Settings", group = PermissionGroup.ADVANCED,
            description = "Toggle auto-rotate and similar system switches.",
            optional = true,
            check = { Settings.System.canWrite(it) },
            grantIntent = { Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${it.packageName}")) },
        ),
    )

    fun isAccessibilityEnabled(context: Context): Boolean {
        val expected = ComponentName(context, VeloxAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        val globallyOn = Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
        return globallyOn && enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
    }
}

@Singleton
class PermissionManager @Inject constructor(@ApplicationContext private val context: Context) {

    fun status(item: PermissionItem): PermissionStatus = when (item) {
        is PermissionItem.Runtime -> {
            val perms = item.permissions(Build.VERSION.SDK_INT)
            if (perms.isEmpty() || perms.all { granted(it) }) PermissionStatus.GRANTED else PermissionStatus.REQUIRED
        }
        is PermissionItem.Special ->
            if (runCatching { item.check(context) }.getOrDefault(false)) PermissionStatus.GRANTED else PermissionStatus.REQUIRED
    }

    fun snapshot(): Map<String, PermissionStatus> = PermissionCatalog.all.associate { it.id to status(it) }

    /** Runtime permissions to request for [item] (empty for special-access items). */
    fun runtimePermissions(item: PermissionItem): List<String> =
        (item as? PermissionItem.Runtime)?.permissions(Build.VERSION.SDK_INT).orEmpty()

    fun grantIntent(item: PermissionItem): Intent? = (item as? PermissionItem.Special)?.let { runCatching { it.grantIntent(context) }.getOrNull() }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
