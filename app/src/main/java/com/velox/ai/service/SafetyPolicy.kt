package com.velox.ai.service

import com.velox.ai.ai.VeloxTools
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Decides which actions may never run without the user's explicit **double verification**:
 *
 *  1. calls / SMS / chat messages to emergency or short service numbers (999, 911, 112, police …);
 *  2. messages to *anyone* (WhatsApp, Messenger, SMS …) – nothing is sent unseen;
 *  3. anything destructive for the user or the phone – deleting, erasing, wiping, formatting,
 *     uninstalling, resetting or clearing data – either because the user asked for it or because
 *     a UI gesture targets a destructive control ("Delete", "Uninstall", "Factory reset" …).
 *
 * Every confirmation is **bilingual** (Bangla + English): [Sensitive] carries the card title, the
 * two-line question and the single-language line that is spoken aloud.
 *
 * Read-only tools never need confirmation.
 */
object SafetyPolicy {
    private val EMERGENCY_WORDS = listOf(
        "police", "fire brigade", "fire department", "ambulance", "emergency", "helpline", "hotline",
        "পুলিশ", "ফায়ার", "অ্যাম্বুলেন্স", "জরুরি", "হেল্পলাইন", "এম্বুলেন্স",
    )

    private val DESTRUCTIVE_WORDS = listOf(
        "delete", "remove all", "erase", "wipe", "format", "factory reset", "uninstall", "clear data",
        "clear all", "clear everything", "clear my", "clear the", "reset the phone", "reset my phone",
        "remove the app", "remove this app",
        "মুছে", "ডিলিট", "আনইনস্টল", "ফরম্যাট", "রিসেট", "ক্লিয়ার", "বাদ দাও", "ফেলে দাও", "মুছে ফেলো", "সরাও", "সরিয়ে দাও",
    )

    private val DESTRUCTIVE_TARGETS = listOf(
        "delete", "uninstall", "factory reset", "erase", "wipe", "format", "remove account", "clear data", "clear all",
        "remove app", "remove",
        "মুছে", "ডিলিট", "আনইনস্টল", "ফরম্যাট", "রিসেট", "ক্লিয়ার", "সরাও",
    )

    private val READ_ONLY = setOf(
        VeloxTools.READ_SCREEN_CONTEXT, VeloxTools.READ_NOTIFICATIONS, VeloxTools.GET_DEVICE_STATUS,
        VeloxTools.FIND_CONTACT, VeloxTools.RECALL, VeloxTools.GET_WEATHER, VeloxTools.READ_WEB_PAGE, VeloxTools.BROWSE_WEB,
        VeloxTools.COPY_TO_CLIPBOARD, VeloxTools.CONFIRM_ACTION, VeloxTools.MOVE_ASSISTANT, VeloxTools.SEARCH_IN_APP,
    )

    enum class Kind { CALL, MESSAGE, DELETE, UNINSTALL, TAP, GENERIC }

    /** A sensitive action that must be verified twice, with its bilingual texts. */
    class Sensitive(val kind: Kind, val subject: String, val userText: String) {
        private val bangla = looksBangla(userText)
        /** Whether the user wrote Bangla (→ Bangla is the first / spoken line). */
        val isBangla: Boolean get() = bangla

        /** Card / log title – "Bangla · English". */
        val title: String = when (kind) {
            Kind.CALL -> "জরুরি নম্বরে কল · Emergency call"
            Kind.MESSAGE -> "মেসেজ পাঠানো · Sending a message"
            Kind.DELETE -> "ডিলিট / মুছে ফেলা · Delete"
            Kind.UNINSTALL -> "অ্যাপ আনইনস্টল · Uninstall app"
            Kind.TAP -> "বিপজ্জনক বোতাম · Risky button"
            Kind.GENERIC -> "সংবেদনশীল কাজ · Sensitive action"
        }

        private val verbBn: String = when (kind) {
            Kind.CALL -> "\"$subject\" নম্বরে কল করতে"
            Kind.MESSAGE -> "\"$subject\"-কে মেসেজ পাঠাতে"
            Kind.DELETE -> "\"$subject\" করতে"
            Kind.UNINSTALL -> "\"$subject\" অ্যাপটি আনইনস্টল করতে"
            Kind.TAP -> "\"$subject\" বোতামে ট্যাপ করতে"
            Kind.GENERIC -> "এটি করতে: $subject"
        }
        private val verbEn: String = when (kind) {
            Kind.CALL -> "call $subject"
            Kind.MESSAGE -> "send a message to $subject"
            Kind.DELETE -> "\"$subject\""
            Kind.UNINSTALL -> "uninstall \"$subject\""
            Kind.TAP -> "tap \"$subject\""
            Kind.GENERIC -> subject
        }
        private val warningBn: String? = when (kind) {
            Kind.DELETE -> "মুছে ফেলা জিনিস ফেরানো যায় না।"
            Kind.UNINSTALL -> "অ্যাপের ডেটাও মুছে যেতে পারে।"
            Kind.TAP -> "এতে কিছু মুছে যেতে পারে।"
            else -> null
        }
        private val warningEn: String? = when (kind) {
            Kind.DELETE -> "Deleted things cannot be undone."
            Kind.UNINSTALL -> "The app's data may be removed too."
            Kind.TAP -> "This may delete something."
            else -> null
        }

        /** The two-line question for the card: user's language first, the other second. */
        fun question(stage: Int): String = spoken(stage) + "\n" + spoken(stage, forceBangla = !bangla)

        /** One short sentence in ONE language (what the voice says). */
        fun spoken(stage: Int, forceBangla: Boolean? = null): String {
            val bn = forceBangla ?: bangla
            return if (stage <= 1) {
                if (bn) "আপনি কি সত্যিই $verbBn চান?" + (warningBn?.let { " $it" } ?: "")
                else "Do you really want to $verbEn?" + (warningEn?.let { " $it" } ?: "")
            } else {
                if (bn) "শেষ যাচাই — একদম নিশ্চিত যে আপনি $verbBn চান? করতে হলে আবার \"হ্যাঁ\" বলুন।"
                else "Final check — are you absolutely sure you want to $verbEn? Say \"yes\" again to confirm."
            }
        }
    }

    fun digitsOf(contact: String): String = contact.filter { it.isDigit() }

    fun isSensitiveNumber(contact: String): Boolean {
        val d = digitsOf(contact)
        if (d.length in 3..4) return true                                  // 999, 911, 112, 333 …
        val lower = contact.lowercase()
        return EMERGENCY_WORDS.any { lower.contains(it) }
    }

    fun isDestructiveCommand(text: String): Boolean {
        val lower = text.lowercase()
        return DESTRUCTIVE_WORDS.any { lower.contains(it) }
    }

    /** True when [text] contains Bangla letters (U+0980–U+09FF). */
    fun looksBangla(text: String): Boolean = text.any { it in '\u0980'..'\u09FF' }

    /**
     * Returns the [Sensitive] description when [tool] with [args] in the context of the user's
     * command [userText] must be verified first, otherwise `null`.
     */
    fun needsConfirmation(tool: String, args: JsonObject?, userText: String): Sensitive? {
        if (tool in READ_ONLY) return null
        val contact = args.str("contact")
        when (tool) {
            VeloxTools.MAKE_PHONE_CALL -> if (isSensitiveNumber(contact)) return Sensitive(Kind.CALL, contact, userText)
            VeloxTools.SEND_SMS -> return Sensitive(Kind.MESSAGE, contact.ifBlank { "the contact" }, userText)
            VeloxTools.SEND_MESSAGE -> return Sensitive(Kind.MESSAGE, contact.ifBlank { args.str("app").ifBlank { "the contact" } }, userText)
            VeloxTools.UNINSTALL_APP -> return Sensitive(Kind.UNINSTALL, args.str("appName").ifBlank { "the app" }, userText)
        }
        if (tool == VeloxTools.PERFORM_UI_GESTURE) {
            val target = args.str("target").lowercase()
            DESTRUCTIVE_TARGETS.firstOrNull { target.contains(it) }?.let { return Sensitive(Kind.TAP, args.str("target").take(40), userText) }
        }
        if (tool == VeloxTools.FORGET) return Sensitive(Kind.DELETE, "forget memories \"${args.str("query").take(40)}\"", userText)
        if (isDestructiveCommand(userText)) return Sensitive(Kind.DELETE, userText.take(60), userText)
        return null
    }

    private fun JsonObject?.str(key: String): String = (this?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
