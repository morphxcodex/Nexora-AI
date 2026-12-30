package com.velox.ai.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Fetches a web page and turns it into plain text the model can read ("what does this article
 * say?"). HTML is stripped (scripts, styles, navigation markup), entities are decoded and the
 * result is capped so it fits into a tool response.
 */
object WebReader {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** Returns readable text (max ~[maxChars]) or an "ERROR: …" sentence. Blocking – call from IO. */
    suspend fun read(rawUrl: String, maxChars: Int = 6000): String = withContext(Dispatchers.IO) {
        val url = rawUrl.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
        if (!url.substringAfter("://").contains('.')) return@withContext "ERROR: \"$rawUrl\" does not look like a web address."
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel) NEXORAAI/1.3")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en, bn;q=0.8")
            .build()
        runCatching {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching "ERROR: The page answered HTTP ${resp.code}."
                val type = resp.header("Content-Type").orEmpty()
                if (type.contains("pdf")) return@runCatching "ERROR: That is a PDF – open it in the browser with openUrl instead."
                if (type.startsWith("image/")) return@runCatching "ERROR: That is an image, not a text page."
                val body = resp.body?.string()?.take(500_000) ?: return@runCatching "ERROR: The page is empty."
                val text = toText(body)
                if (text.isBlank()) return@runCatching "ERROR: The page has no readable text (it may need JavaScript)."
                val title = Regex("<title[^>]*>(.*?)</title>", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.trim()?.let { decode(it) }
                val head = title?.let { "Title: $it\n" }.orEmpty()
                val clipped = text.take(maxChars)
                head + clipped + if (text.length > maxChars) "\n…[truncated, ${text.length - maxChars} more characters]" else ""
            }
        }.getOrElse { e -> "ERROR: Could not load the page (${e.javaClass.simpleName}: ${e.message ?: "no details"})." }
    }

    /** One page for the background browser: title, readable text and the links worth following (label to url). */
    data class WebPage(val title: String, val text: String, val links: List<Pair<String, String>>)

    /** Like [read] but structured and quiet: `null` when the page cannot be loaded or has no text. Blocking – IO. */
    suspend fun fetchPage(rawUrl: String, maxChars: Int = 3000): WebPage? = withContext(Dispatchers.IO) {
        val url = rawUrl.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel) NEXORAAI/1.3")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en, bn;q=0.8")
            .build()
        runCatching {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val type = resp.header("Content-Type").orEmpty()
                if (type.contains("pdf") || type.startsWith("image/") || type.startsWith("video/") || type.startsWith("audio/")) return@runCatching null
                val body = resp.body?.string()?.take(500_000) ?: return@runCatching null
                val text = toText(body)
                if (text.isBlank()) return@runCatching null
                val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(body)?.groupValues?.get(1)?.let { decode(it).replace(Regex("\\s+"), " ").trim() }.orEmpty()
                WebPage(title, text.take(maxChars), extractLinks(body, resp.request.url.toString()))
            }
        }.getOrNull()
    }

    /** The meaningful links of a page (label, absolute url): no anchors, scripts, mail / phone links or one-word menu items. */
    fun extractLinks(html: String, baseUrl: String, max: Int = 8): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        val anchor = Regex("<a\\s[^>]*?href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (m in anchor.findAll(html)) {
            val href = m.groupValues[1].trim()
            if (href.startsWith("#") || href.startsWith("javascript:", true) || href.startsWith("mailto:", true) || href.startsWith("tel:", true)) continue
            val abs = runCatching { java.net.URI(baseUrl).resolve(href).toString() }.getOrNull() ?: continue
            if (!abs.startsWith("http")) continue
            val label = decode(Regex("<[^>]+>").replace(m.groupValues[2], " ")).replace(Regex("\\s+"), " ").trim()
            if (label.length < 15 || label.length > 140) continue
            if (abs.substringBefore('#') == baseUrl.substringBefore('#')) continue
            out.putIfAbsent(abs, label)
            if (out.size >= max) break
        }
        return out.entries.map { it.value to it.key }
    }

    /** HTML → text: drop scripts/styles, turn block tags into line breaks, strip tags, decode entities. */
    fun toText(html: String): String {
        var s = html
        s = Regex("(?is)<(script|style|noscript|svg|iframe|template)[^>]*>.*?</\\1>").replace(s, " ")
        s = Regex("(?s)<!--.*?-->").replace(s, " ")
        s = Regex("(?i)<(br|hr)\\s*/?>").replace(s, "\n")
        s = Regex("(?i)</?(p|div|section|article|header|footer|nav|aside|main|ul|ol|li|h[1-6]|tr|td|th|table|blockquote|pre|dd|dt|dl|figure|figcaption)[^>]*>").replace(s, "\n")
        s = Regex("<[^>]+>").replace(s, " ")
        s = decode(s)
        return s.lines().map { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }.filter { it.isNotEmpty() || false }
            .joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private val entities = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "mdash" to "—", "ndash" to "–", "hellip" to "…", "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“",
        "copy" to "©", "reg" to "®", "trade" to "™", "middot" to "·", "bull" to "•", "deg" to "°", "euro" to "€", "pound" to "£", "yen" to "¥", "times" to "×",
    )

    fun decode(s: String): String {
        var out = s
        for ((k, v) in entities) out = out.replace("&$k;", v)
        out = Regex("&#(\\d{1,7});").replace(out) { m -> m.groupValues[1].toIntOrNull()?.let { code -> String(Character.toChars(code)) } ?: m.value }
        out = Regex("&#x([0-9a-fA-F]{1,6});").replace(out) { m -> m.groupValues[1].toIntOrNull(16)?.let { code -> String(Character.toChars(code)) } ?: m.value }
        return out
    }
}
