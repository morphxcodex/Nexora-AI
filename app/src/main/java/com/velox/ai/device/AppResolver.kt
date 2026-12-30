package com.velox.ai.device

import com.velox.ai.ai.Fuzzy

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves user-friendly app names ("WhatsApp", "messenger", "bKash", "yt") to package names
 * by matching installed launcher labels, with a curated alias table for ambiguous cases.
 */
@Singleton
class AppResolver @Inject constructor(@ApplicationContext private val context: Context) {

    private val pm: PackageManager get() = context.packageManager
    private val labelCache = ConcurrentHashMap<String, String>()

    private val launcherIntent: Intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    fun installedLaunchers(): List<ResolveInfo> =
        runCatching { pm.queryIntentActivities(launcherIntent, 0) }.getOrDefault(emptyList())

    fun resolve(query: String): String? {
        var q = query.trim().lowercase()
        for (suffix in listOf(" application", " app")) if (q.endsWith(suffix)) q = q.removeSuffix(suffix).trim()
        if (q.isEmpty()) return null

        ALIASES[q]?.let { if (isInstalled(it)) return it }

        val resolved = installedLaunchers()
        val byLabel = resolved.associate { it.activityInfo.packageName to label(it.activityInfo.packageName).lowercase() }
        byLabel.entries.firstOrNull { it.value == q }?.let { return it.key }
        byLabel.entries.firstOrNull { it.value.contains(q) || q.contains(it.value) }?.let { return it.key }
        ALIASES.entries
            .filter { it.key.contains(q) || q.contains(it.key) }
            .map { it.value }
            .firstOrNull { isInstalled(it) }
            ?.let { return it }

        // spelling mistakes and Banglish – "mesenger", "you tube", "instragram", "phonepay", "whatsap".
        if (q.length >= 4) {
            val options = byLabel.values + ALIASES.keys
            Fuzzy.best(q, options)?.let { m ->
                byLabel.entries.firstOrNull { it.value == m }?.let { return it.key }
                ALIASES[m]?.takeIf { isInstalled(it) }?.let { return it }
            }
        }

        // "open com.some.package" – raw package names are accepted too.
        if (q.startsWith("com.") || q.startsWith("org.") || q.startsWith("io.")) {
            if (isInstalled(q)) return q
        }
        return null
    }

    fun launch(pkg: String): Boolean {
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    fun isInstalled(pkg: String): Boolean =
        runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    /**
 * True when [text] is *nothing but* the name of an installed app – "YouTube", "facebook app",
 * acting on it (this is what made a half-heard "YouTube…" open the app).
 */
    fun isBareAppMention(text: String): Boolean {
        var q = text.trim().lowercase().trim('?', '!', '.', ',', '।')
        for (suffix in BARE_SUFFIXES) if (q.endsWith(suffix)) q = q.removeSuffix(suffix).trim()
        if (q.isEmpty() || q.split(Regex("\\s+")).size > 2) return false
        ALIASES[q]?.let { if (isInstalled(it)) return true }
        return installedLaunchers().any { label(it.activityInfo.packageName).lowercase() == q }
    }

    fun label(pkg: String): String = labelCache.getOrPut(pkg) {
        runCatching {
            @Suppress("DEPRECATION")
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))
    }

    companion object {
        /** Lower-cased aliases → package. Popular apps in Bangladesh are included. */
        val ALIASES: Map<String, String> = mapOf(
            "whatsapp" to "com.whatsapp", "wa" to "com.whatsapp", "whats app" to "com.whatsapp",
            "whatsapp business" to "com.whatsapp.w4b",
            "messenger" to "com.facebook.orca", "fb messenger" to "com.facebook.orca",
            "facebook messenger" to "com.facebook.orca",
            "facebook" to "com.facebook.katana", "fb" to "com.facebook.katana",
            "instagram" to "com.instagram.android", "insta" to "com.instagram.android",
            "threads" to "com.instagram.barcelona",
            "telegram" to "org.telegram.messenger",
            "youtube" to "com.google.android.youtube", "yt" to "com.google.android.youtube",
            "chrome" to "com.android.chrome", "browser" to "com.android.chrome",
            "gmail" to "com.google.android.gm", "maps" to "com.google.android.apps.maps",
            "drive" to "com.google.android.apps.docs", "docs" to "com.google.android.apps.docs",
            "photos" to "com.google.android.apps.photos", "google photos" to "com.google.android.apps.photos",
            "settings" to "com.android.settings", "phone settings" to "com.android.settings",
            "clock" to "com.google.android.deskclock", "calculator" to "com.google.android.calculator",
            "calendar" to "com.google.android.calendar", "contacts" to "com.google.android.contacts",
            "dialer" to "com.google.android.dialer", "phone" to "com.google.android.dialer",
            "messages" to "com.google.android.apps.messaging", "sms" to "com.google.android.apps.messaging",
            "play store" to "com.android.vending", "playstore" to "com.android.vending",
            "spotify" to "com.spotify.music", "tiktok" to "com.zhiliaoapp.musically",
            "snapchat" to "com.snapchat.android", "twitter" to "com.twitter.android", "x" to "com.twitter.android",
            "linkedin" to "com.linkedin.android", "discord" to "com.discord",
            "imo" to "com.imo.android.imoim", "viber" to "com.viber.voip",
            "signal" to "org.thoughtcrime.securesms",
            "bkash" to "com.bKash.customer", "nagad" to "com.kbdlite.nagad", "rocket" to "com.dbbl.android.main.consumer",
            "upay" to "com.ucb.mobilebanking", "chatgpt" to "com.openai.chatgpt",
            "gemini" to "com.google.android.apps.bard", "google" to "com.google.android.googlequicksearchbox",
            "camera" to "com.android.camera2", "files" to "com.google.android.apps.nbu.files",
            "notion" to "notion.id", "vscode" to "com.microsoft.vscode", "shazam" to "com.shazam.android",
            // Bangla names as the recogniser hears them
            "ইউটিউব" to "com.google.android.youtube", "ইউ টিউব" to "com.google.android.youtube",
            "ফেসবুক" to "com.facebook.katana", "মেসেঞ্জার" to "com.facebook.orca",
            "হোয়াটসঅ্যাপ" to "com.whatsapp", "হোয়াটসআপ" to "com.whatsapp", "হোয়াটস অ্যাপ" to "com.whatsapp",
            "ওয়াটসঅ্যাপ" to "com.whatsapp",
            "ইনস্টাগ্রাম" to "com.instagram.android", "টেলিগ্রাম" to "org.telegram.messenger",
            "বিকাশ" to "com.bKash.customer", "নগদ" to "com.kbdlite.nagad", "রকেট" to "com.dbbl.android.main.consumer",
            "উপায়" to "com.ucb.mobilebanking", "ইমো" to "com.imo.android.imoim", "ভাইবার" to "com.viber.voip",
            "ক্রোম" to "com.android.chrome", "জিমেইল" to "com.google.android.gm", "গুগল" to "com.google.android.googlequicksearchbox",
            "ক্যামেরা" to "com.android.camera2", "ক্যালকুলেটর" to "com.google.android.calculator",
            "ঘড়ি" to "com.google.android.deskclock", "ক্লক" to "com.google.android.deskclock",
            "সেটিংস" to "com.android.settings", "সেটিং" to "com.android.settings",
            "ফোন" to "com.android.dialer", "মেসেজ" to "com.google.android.apps.messaging",
            "ম্যাপ" to "com.google.android.apps.maps", "গুগল ম্যাপ" to "com.google.android.apps.maps",
            "ফটো" to "com.google.android.apps.photos", "ড্রাইভ" to "com.google.android.apps.docs",
            "স্পটিফাই" to "com.spotify.music", "টিকটক" to "com.zhiliaoapp.musically",
            "স্ন্যাপচ্যাট" to "com.snapchat.android", "চ্যাটজিপিটি" to "com.openai.chatgpt",
            "জেমিনি" to "com.google.android.apps.bard", "লিংকডইন" to "com.linkedin.android",
            "ডিসকর্ড" to "com.discord", "শাজাম" to "com.shazam.android", "নোশন" to "notion.id",
            "প্লে স্টোর" to "com.android.vending", "প্লেস্টোর" to "com.android.vending",
        )

        /** Trailing words that turn an app name into "the X app" – stripped before matching. */
        private val BARE_SUFFIXES = listOf(" application", " app", " apps", " অ্যাপ", " এপ", " অ্যাপ্স")
    }
}
