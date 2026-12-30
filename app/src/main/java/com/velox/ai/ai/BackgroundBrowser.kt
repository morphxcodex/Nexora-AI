package com.velox.ai.ai

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * the agent's own private browser, working silently in the background (no screen, no app, no tab on the display).
 *
 * `browseWeb(query)`: searches (Google grounding with the user's key, scraped results otherwise), opens the best
 * pages itself – several in parallel, from different sites – reads their text and hands the model one report to
 * summarise. `browseWeb(url)`: opens that one page and also returns its links, so the agent can "click" one by
 * calling `browseWeb(url = …)` again. It is read-only: it never logs in, fills forms, buys or downloads, and it
 * refuses local / private addresses. It does not run JavaScript – a page that needs it simply comes back empty and
 * the other pages and the Google digest carry the answer.
 */
object BackgroundBrowser {

    private const val MAX_PAGES = 4
    private const val PAGE_TIMEOUT_MS = 20_000L

    /** http(s) only, a real host name, and never this phone, its network or an IP literal. */
    fun isSafeUrl(raw: String): Boolean {
        val u = runCatching { java.net.URI(raw.trim()) }.getOrNull() ?: return false
        if (u.scheme?.lowercase() !in setOf("http", "https")) return false
        val host = u.host?.lowercase() ?: return false
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal") || host.contains(':')) return false
        if (Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host)) {
            val p = host.split('.').map { it.toInt() }
            if (p[0] == 10 || p[0] == 127 || p[0] == 0 || (p[0] == 169 && p[1] == 254) || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31)) return false
        }
        return host.contains('.')
    }

    fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull().orEmpty().ifBlank { url.take(40) }

    /** Safe, distinct urls – one per site first (several sources beat several pages of one site), then the rest. */
    fun pickUrls(candidates: List<String>, max: Int): List<String> {
        val safe = candidates.map { it.trim() }.filter { isSafeUrl(it) }.distinct()
        // Google's grounding redirect links all share one host – they are different pages, so they are not collapsed
        val key = { u: String -> hostOf(u).let { h -> if (h.contains("vertexaisearch")) u else h } }
        val firstPerSite = safe.distinctBy { key(it) }
        val rest = safe.filter { it !in firstPerSite }
        return (firstPerSite + rest).take(max)
    }

    suspend fun browse(
        web: WebSearch, apiKey: String, models: List<String>, query: String, url: String, progress: (String) -> Unit,
    ): String {
        val q = query.trim()
        val u = url.trim()
        if (u.isNotEmpty()) return openPage(u, progress)
        if (q.isEmpty()) return "ERROR: browseWeb needs a query to search for, or a url to open."

        progress("Browser: searching \"$q\"")
        val digest = if (apiKey.isNotBlank())
            runCatching { web.research(apiKey, models, q, readPages = false) }.getOrNull()?.takeIf { !it.startsWith("ERROR") }
        else null
        val hits = runCatching { web.scrape(q) }.getOrDefault(emptyList())
        val fromDigest = digest?.let { Regex("https?://[^\\s)\\]>\"]+").findAll(it).map { m -> m.value.trimEnd('.', ',', ';') }.toList() }.orEmpty()
        val picked = pickUrls(hits.map { it.url } + fromDigest, MAX_PAGES)
        if (picked.isEmpty() && digest == null) {
            return "ERROR: The browser could not load any search results (offline, or the search services blocked the request)." +
                if (apiKey.isBlank()) " A Gemini API key under Settings → Gemini API enables Google Search." else ""
        }

        val pages = coroutineScope {
            picked.mapIndexed { i, link ->
                async {
                    progress("Browser: reading page ${i + 1} of ${picked.size} – ${hostOf(link)}")
                    link to withTimeoutOrNull(PAGE_TIMEOUT_MS) { WebReader.fetchPage(link, 2800) }
                }
            }.awaitAll()
        }
        val readable = pages.filter { it.second != null }
        val today = SimpleDateFormat("d MMMM yyyy", Locale.ENGLISH).format(Date())

        return buildString {
            append("BROWSER REPORT for \"$q\" (private background browser, $today; ${readable.size} of ${picked.size} pages read).\n")
            if (digest != null) append("\nGOOGLE DIGEST:\n").append(digest.take(3500)).append('\n')
            readable.forEachIndexed { i, (link, page) ->
                page!!
                append("\nPAGE ${i + 1} – ${page.title.ifBlank { hostOf(link) }} (${hostOf(link)}) – $link\n")
                append(page.text).append('\n')
            }
            val unread = pages.filter { it.second == null }
            if (unread.isNotEmpty()) append("\n(Could not read, probably needs JavaScript or blocks bots: ${unread.joinToString { hostOf(it.first) }})\n")
            val links = readable.firstOrNull { it.second!!.links.isNotEmpty() }?.second?.links.orEmpty().take(6)
            if (links.isNotEmpty()) {
                append("\nLINKS you can open next with browseWeb(url):\n")
                links.forEach { (label, link) -> append("- $label – $link\n") }
            }
            if (readable.isEmpty() && digest == null) append("\nNo page could be read – say so plainly and offer to open the search in the browser.\n")
            append("\nAnswer from these sources only: combine them, say where they disagree or are old, name sites (never read out links).")
        }
    }

    private suspend fun openPage(url: String, progress: (String) -> Unit): String {
        val target = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        if (!isSafeUrl(target)) return "ERROR: The browser only opens public web addresses (http / https)."
        progress("Browser: opening ${hostOf(target)}")
        val page = withTimeoutOrNull(PAGE_TIMEOUT_MS) { WebReader.fetchPage(target, 5000) }
            ?: return "ERROR: The browser could not read ${hostOf(target)} (it may need JavaScript, block bots or be offline)."
        return buildString {
            append("BROWSER PAGE – ${page.title.ifBlank { hostOf(target) }} – $target\n")
            append(page.text).append('\n')
            if (page.links.isNotEmpty()) {
                append("\nLINKS on this page (open one with browseWeb(url)):\n")
                page.links.take(8).forEach { (label, link) -> append("- $label – $link\n") }
            }
        }
    }
}
