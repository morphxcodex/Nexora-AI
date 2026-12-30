package com.velox.ai.ai

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One organic search hit (title, link, snippet). */
data class SearchHit(val title: String, val url: String, val snippet: String)

/** Answer written by Gemini **with Google Search grounding** plus the pages it used. */
data class Grounded(val digest: String, val sources: List<SearchHit>, val queries: List<String>, val model: String)

/**
 * Web research for the agent – two engines behind one call:
 *
 *  1. **Gemini + Google Search grounding** (needs the user's API key): Google searches for the
 *     query, the model reads the results and writes a compact factual digest; the sources are
 *     returned too. This is the "real Google" path and the most accurate one.
 *  2. **Direct scraping** (no key): DuckDuckGo HTML → Bing result pages are fetched and parsed;
 *     the top pages are then read with [WebReader] so the chat model can summarise them.
 *
 * Used by the `webSearch` tool; the chat model turns the result into the final, tidy answer.
 */
@Singleton
class WebSearch @Inject constructor() {

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    /** model → grounding tool variants the API rejected with HTTP 400 (so we stop sending them). */
    private val rejectedVariants = ConcurrentHashMap<String, MutableSet<String>>()
    /** model → variant that worked (so the next search uses it straight away). */
    @Volatile private var workingVariant: Pair<String, String>? = null

    /** Short tool-result text for the chat model: grounded digest when possible, scraped hits otherwise. */
    suspend fun research(apiKey: String, models: List<String>, query: String, readPages: Boolean = true): String {
        val q = query.trim()
        if (q.isEmpty()) return "ERROR: No search query given."
        val today = SimpleDateFormat("d MMMM yyyy", Locale.ENGLISH).format(Date())
        if (apiKey.isNotBlank()) {
            val g = runCatching { grounded(apiKey, models, q, today) }.getOrNull()
            if (g != null) {
                val src = g.sources.filter { it.url.isNotBlank() }.distinctBy { it.url }.take(6)
                return buildString {
                    append("GOOGLE SEARCH RESULTS for \"$q\" (grounded, model ${g.model}, $today")
                    if (g.queries.isNotEmpty()) append("; searched: ${g.queries.take(3).joinToString(" | ") { "\"$it\"" }}")
                    append(").\n\n")
                    append(g.digest)
                    if (src.isNotEmpty()) {
                        append("\n\nSources:\n")
                        src.forEach { append("- ${it.title.ifBlank { it.url }} — ${it.url}\n") }
                    }
                }
            }
        }
        val hits = runCatching { scrape(q) }.getOrDefault(emptyList())
        if (hits.isEmpty()) {
            return "ERROR: No search results could be loaded (search services blocked the request or the phone is offline)." +
                if (apiKey.isBlank()) " Add a Gemini API key under Settings → Gemini API to enable Google Search grounding." else ""
        }
        val sb = StringBuilder()
        sb.append("WEB SEARCH RESULTS for \"$q\" ($today, scraped list – not yet verified):\n")
        hits.take(8).forEachIndexed { i, h -> sb.append("${i + 1}. ${h.title} — ${h.url}\n   ${h.snippet}\n") }
        if (readPages) {
            val pages = hits.filter { it.url.startsWith("http") }.take(2)
            pages.forEachIndexed { i, h ->
                val text = WebReader.read(h.url, 2200)
                sb.append("\nPAGE ${i + 1} (${h.title.ifBlank { h.url }} — ${h.url}):\n")
                sb.append(text.take(2400)).append('\n')
            }
        }
        return sb.toString()
    }

    /* ───────────────────────── Google Search grounding (Gemini) ───────────────────────── */

    private val variants = listOf("google_search", "google_search_retrieval")

    private suspend fun grounded(apiKey: String, models: List<String>, query: String, today: String): Grounded? {
        val prompt = buildString {
            append("Today's date is $today. Use Google Search to find CURRENT information about: \"$query\".\n")
            append("Write a compact factual digest in English (max 220 words) that directly answers the query with concrete names, numbers and prices exactly as the sources state them. ")
            append("For product / recommendation questions list 3–5 concrete options with their key strength and price. ")
            append("Prefer sources from this year. If sources disagree, say so. No greetings, no commentary, no questions – only the digest.")
        }
        val order = (listOfNotNull(workingVariant?.first) + models).distinct()
        for (model in order) {
            val id = model.removePrefix("models/")
            val tried = rejectedVariants[id].orEmpty()
            val variantOrder = (listOfNotNull(workingVariant?.takeIf { it.first == id }?.second) + variants).filter { it !in tried }.distinct()
            for (variant in variantOrder) {
                val body = buildGroundedBody(prompt, variant)
                val req = Request.Builder()
                    .url("$BASE_URL/models/$id:generateContent")
                    .header("x-goog-api-key", apiKey)
                    .post(body.toRequestBody(JSON))
                    .build()
                var resp = fetch(req) ?: continue
                if (resp.first == 429 || resp.first == 503) {            // busy: one short retry on the same model
                    kotlinx.coroutines.delay(2_000L)
                    resp = fetch(req) ?: continue
                }
                when {
                    resp.first == 200 -> {
                        val g = parseGrounded(resp.second, id) ?: continue
                        workingVariant = id to variant
                        return g
                    }
                    resp.first == 400 -> rejectedVariants.computeIfAbsent(id) { ConcurrentHashMap.newKeySet() }.add(variant)   // unsupported tool shape
                    resp.first == 404 || resp.first == 429 || resp.first == 503 -> break                                   // try the next model
                    else -> return null                                                                                     // 401/403 – key problem, scraping will not help either
                }
            }
        }
        return null
    }

    private fun buildGroundedBody(prompt: String, variant: String): String {
        val tool = if (variant == "google_search") """{"google_search":{}}""" else """{"google_search_retrieval":{"dynamic_threshold":0.3}}"""
        val body = kotlinx.serialization.json.buildJsonObject {
            put("contents", kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.buildJsonObject {
                    put("role", kotlinx.serialization.json.JsonPrimitive("user"))
                    put("parts", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.buildJsonObject { put("text", kotlinx.serialization.json.JsonPrimitive(prompt)) }) })
                })
            })
            put("tools", kotlinx.serialization.json.buildJsonArray { add(json.parseToJsonElement(tool)) })
            put("generationConfig", kotlinx.serialization.json.buildJsonObject {
                put("temperature", kotlinx.serialization.json.JsonPrimitive(0.2))
                put("maxOutputTokens", kotlinx.serialization.json.JsonPrimitive(2048))
            })
        }
        return json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), body)
    }

    private fun parseGrounded(body: String, model: String): Grounded? = runCatching {
        val cand = json.parseToJsonElement(body).jsonObject["candidates"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null
        val parts = cand["content"]?.jsonObject?.get("parts")?.jsonArray.orEmpty()
        val text = parts.filter { it.jsonObject["thought"]?.jsonPrimitive?.boolean != true }
            .mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.joinToString("").trim()
        if (text.isBlank()) return null
        val meta = cand["groundingMetadata"]?.jsonObject
        val sources = meta?.get("groundingChunks")?.jsonArray.orEmpty().mapNotNull { chunk ->
            chunk.jsonObject["web"]?.jsonObject?.let { w ->
                SearchHit(w["title"]?.jsonPrimitive?.contentOrNull.orEmpty(), w["uri"]?.jsonPrimitive?.contentOrNull.orEmpty(), "")
            }
        }
        val queries = meta?.get("webSearchQueries")?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
        Grounded(text, sources, queries, model)
    }.getOrNull()

    /* ───────────────────────── Scraped search (no key) ───────────────────────── */

    private val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    /** DuckDuckGo first, Bing as a second opinion; up to 8 distinct hits. */
    suspend fun scrape(query: String): List<SearchHit> = withContext(Dispatchers.IO) {
        val hits = ArrayList<SearchHit>()
        runCatching { hits += duckDuckGo(query) }
        if (hits.size < 4) runCatching {
            bing(query).forEach { h -> if (hits.none { it.url == h.url }) hits += h }
        }
        hits.filter { it.url.isNotBlank() && it.title.isNotBlank() }.distinctBy { it.url }.take(8)
    }

    private suspend fun duckDuckGo(query: String): List<SearchHit> {
        val out = ArrayList<SearchHit>()
        // lite endpoint (POST form)
        val lite = Request.Builder().url("https://lite.duckduckgo.com/lite/")
            .header("User-Agent", UA).header("Accept-Language", "en-US,en;q=0.9")
            .post(FormBody.Builder().add("q", query).add("kl", "us-en").build()).build()
        fetch(lite)?.takeIf { it.first == 200 }?.second?.let { html ->
            val titles = Regex("<a[^>]*class=['\"]result-link['\"][^>]*href=['\"]([^'\"]+)['\"][^>]*>(.*?)</a>", RegexOption.IGNORE_CASE).findAll(html).toList()
            val snippets = Regex("<td[^>]*class=['\"]result-snippet['\"][^>]*>(.*?)</td>", RegexOption.IGNORE_CASE).findAll(html).toList()
            titles.forEachIndexed { i, m -> out += SearchHit(WebReader.decode(strip(m.groupValues[2])), unwrapDdg(m.groupValues[1]), WebReader.decode(strip(snippets.getOrNull(i)?.groupValues?.get(1).orEmpty()))) }
        }
        if (out.size >= 4) return out
        // html endpoint (GET)
        val get = Request.Builder().url("https://html.duckduckgo.com/html/?q=${encode(query)}")
            .header("User-Agent", UA).header("Accept-Language", "en-US,en;q=0.9").get().build()
        fetch(get)?.takeIf { it.first == 200 }?.second?.let { html ->
            val titles = Regex("<a[^>]*class=['\"]result__a['\"][^>]*href=['\"]([^'\"]+)['\"][^>]*>(.*?)</a>", RegexOption.IGNORE_CASE).findAll(html).toList()
            val snippets = Regex("<a[^>]*class=['\"]result__snippet['\"][^>]*>(.*?)</a>", RegexOption.IGNORE_CASE).findAll(html).toList()
            titles.forEachIndexed { i, m ->
                val hit = SearchHit(WebReader.decode(strip(m.groupValues[2])), unwrapDdg(m.groupValues[1]), WebReader.decode(strip(snippets.getOrNull(i)?.groupValues?.get(1).orEmpty())))
                if (out.none { it.url == hit.url }) out += hit
            }
        }
        return out
    }

    private suspend fun bing(query: String): List<SearchHit> {
        val get = Request.Builder().url("https://www.bing.com/search?q=${encode(query)}&setlang=en&count=10")
            .header("User-Agent", UA).header("Accept-Language", "en-US,en;q=0.9").get().build()
        val html = fetch(get)?.takeIf { it.first == 200 }?.second ?: return emptyList()
        return Regex("<li class=\"b_algo\".*?</li>", RegexOption.DOT_MATCHES_ALL).findAll(html).mapNotNull { block ->
            val b = block.value
            val title = Regex("<h2[^>]*><a[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).find(b)?.groupValues?.get(1)
            val url = Regex("<cite[^>]*>(.*?)</cite>", RegexOption.DOT_MATCHES_ALL).find(b)?.groupValues?.get(1)?.let { strip(it).substringBefore(" ›") }
            val snippet = Regex("<p[^>]*>(.*?)</p>", RegexOption.DOT_MATCHES_ALL).find(b)?.groupValues?.get(1)
            if (title != null && url != null) SearchHit(WebReader.decode(strip(title)), url.trim(), WebReader.decode(strip(snippet.orEmpty()))) else null
        }.toList()
    }

    private fun unwrapDdg(href: String): String {
        val h = if (href.startsWith("//")) "https:$href" else href
        val uddg = h.toHttpUrlOrNull()?.queryParameter("uddg")
        return uddg?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) } ?: h
    }

    private fun strip(s: String) = Regex("<[^>]+>").replace(s, " ").replace(Regex("\\s+"), " ").trim()
    private fun encode(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /* ───────────────────────── HTTP plumbing ───────────────────────── */

    private suspend fun fetch(request: Request): Pair<Int, String>? = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (!cont.isCancelled) cont.resume(null) }
            override fun onResponse(call: Call, response: Response) {
                response.use { r -> if (!cont.isCancelled) cont.resume(r.code to r.body?.string().orEmpty()) }
            }
        })
    }

    private companion object {
        const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
