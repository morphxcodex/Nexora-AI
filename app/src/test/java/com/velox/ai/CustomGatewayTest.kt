package com.velox.ai

import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import com.velox.ai.ai.CustomGateway
import com.velox.ai.ai.GatewayException
import com.velox.ai.ai.GeminiContent
import com.velox.ai.ai.GeminiFunctionCall
import com.velox.ai.ai.GeminiFunctionResponse
import com.velox.ai.ai.GeminiFunctionDeclaration
import com.velox.ai.ai.GeminiPart
import com.velox.ai.ai.GeminiRequest
import com.velox.ai.ai.GeminiSchema
import com.velox.ai.ai.GeminiTool
import com.velox.ai.ai.buildSystemPrompt
import com.velox.ai.ai.friendlyError
import com.velox.ai.ai.personalisationBlock
import com.velox.ai.data.prefs.GatewayMode
import com.velox.ai.data.prefs.InstructionProfile
import com.velox.ai.data.prefs.InstructionProfiles
import com.velox.ai.data.prefs.UserSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder

/**
 * the custom gateway, instruction sets and personalisation are pure JVM logic, so they are
 * exercised here against a tiny local HTTP server: OpenAI streaming / tool calls, Gemini relay,
 * ?text= URL, JSON template, bearer + extra headers, error mapping, profile codec and prompt build.
 */
class CustomGatewayTest {

    private lateinit var server: MiniServer
    private val gateway = CustomGateway()
    private val json = Json { prettyPrint = false }

    /** What the fake endpoint received – asserted by each test. */
    private var gotPath: String = ""
    private var gotQuery: String = ""
    private var gotMethod: String = ""
    private var gotBody: String = ""
    private var gotHeaders: Map<String, String> = emptyMap()

    @Before fun startServer() {
        server = MiniServer()
        server.handler = { method, path, query, headers, body ->
            gotMethod = method; gotPath = path; gotQuery = query; gotHeaders = headers; gotBody = body
            responder(body)                      // (content type, body, status)
        }
        server.start()
    }

    @After fun stopServer() { server.stop() }

    /** (content type, body, status) chosen per test. */
    private var responder: (String) -> Triple<String, String, Int> = { Triple("text/plain", "OK", 200) }

    private fun base() = "http://127.0.0.1:${server.port}"

    private fun settings(mode: String, url: String = base(), bearer: String = "", headers: String = "", body: String = "", path: String = "", method: String = "GET", apiKey: String = "") =
        UserSettings(gatewayEnabled = true, gatewayMode = mode, gatewayUrl = url, gatewayModel = "test-model", gatewayBearer = bearer, gatewayHeaders = headers, gatewayBody = body, gatewayResponsePath = path, gatewayMethod = method, apiKey = apiKey)

    private val tools = listOf(
        GeminiFunctionDeclaration("openApp", "Launch an app", GeminiSchema(type = "OBJECT", properties = mapOf("appName" to GeminiSchema(type = "STRING", description = "App name")), required = listOf("appName"))),
    )

    private fun request() = GeminiRequest(
        systemInstruction = GeminiContent("system", listOf(GeminiPart(text = "You are a test assistant."))),
        contents = listOf(GeminiContent("user", listOf(GeminiPart(text = "open Facebook")))),
        tools = listOf(GeminiTool(tools)),
    )

    private fun text(r: com.velox.ai.ai.GeminiResponse) = r.candidates?.firstOrNull()?.content?.parts.orEmpty().mapNotNull { it.text }.joinToString("")
    private fun call(r: com.velox.ai.ai.GeminiResponse) = r.candidates?.firstOrNull()?.content?.parts.orEmpty().firstOrNull { it.functionCall != null }?.functionCall

    /* ───────── OpenAI-compatible ───────── */

    @Test fun openAi_streamingText_bearerAndExtraHeaders() = runBlocking {
        responder = { Triple("text/event-stream", "data: {\"choices\":[{\"delta\":{\"content\":\"Hello\"}}]}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\" there\"}}]}\n\ndata: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n", 200) }
        val seen = ArrayList<String>()
        val r = gateway.complete(settings(GatewayMode.OPENAI, url = base() + "/v1/chat/completions", bearer = "sk-test", headers = "X-Extra: 1\napi-key: abc"), request()) { seen += it }
        assertEquals("Hello there", text(r))
        assertEquals("Hello there", seen.last())
        assertEquals("/v1/chat/completions", gotPath)
        assertEquals("Bearer sk-test", gotHeaders["authorization"])
        assertEquals("1", gotHeaders["x-extra"])
        assertEquals("abc", gotHeaders["api-key"])
        val body = json.parseToJsonElement(gotBody).jsonObject
        assertEquals("test-model", body["model"]!!.jsonPrimitive.content)
        assertEquals("true", body["stream"]!!.jsonPrimitive.content)
        val messages = body["messages"]!!.jsonArray
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("user", messages[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("openApp", body["tools"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test fun openAi_nativeToolCalls_nonStreamingJson() = runBlocking {
        responder = { Triple("application/json", "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"openApp\",\"arguments\":\"{\\\"appName\\\":\\\"Facebook\\\"}\"}}]}}]}", 200) }
        val r = gateway.complete(settings(GatewayMode.OPENAI), request())
        val c = call(r)
        assertNotNull("expected a function call", c)
        assertEquals("openApp", c!!.name)
        assertEquals("Facebook", (c.args as JsonObject)["appName"]!!.jsonPrimitive.content)
    }

    @Test fun openAi_streamedToolCallFragments_areJoined() = runBlocking {
        responder = {
            Triple("text/event-stream",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_9\",\"function\":{\"name\":\"openApp\",\"arguments\":\"\"}}]}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"appName\\\":\"}}]}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"YouTube\\\"}\"}}]}}]}\n\n" +
                    "data: [DONE]\n\n", 200)
        }
        val r = gateway.complete(settings(GatewayMode.OPENAI), request())
        assertEquals("openApp", call(r)?.name)
        assertEquals("YouTube", (call(r)?.args as JsonObject)["appName"]!!.jsonPrimitive.content)
    }

    @Test fun openAi_rejectsTools_fallsBackToTextProtocol() = runBlocking {
        var n = 0
        responder = { body ->
            n++
            if (json.parseToJsonElement(body).jsonObject.containsKey("tools")) Triple("application/json", "{\"error\":{\"message\":\"tools are not supported by this model\"}}", 400)
            else Triple("application/json", "{\"choices\":[{\"message\":{\"content\":\"{\\\"tool\\\":\\\"openApp\\\",\\\"args\\\":{\\\"appName\\\":\\\"Facebook\\\"}}\"}}]}", 200)
        }
        val r = gateway.complete(settings(GatewayMode.OPENAI), request())
        assertEquals(2, n)
        assertEquals("openApp", call(r)?.name)
        assertTrue("second attempt carries the text protocol", json.parseToJsonElement(gotBody).jsonObject["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content.contains("Tool calling (text protocol)"))
    }

    /* ───────── Gemini-compatible relay ───────── */

    @Test fun geminiRelay_addsGenerateContentPath_andGoogKey() = runBlocking {
        responder = { Triple("application/json", "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"Gemini relay ok\"}]},\"finishReason\":\"STOP\"}]}", 200) }
        val r = gateway.complete(settings(GatewayMode.GEMINI, url = base() + "/v1beta", apiKey = "gkey"), request())
        assertEquals("Gemini relay ok", text(r))
        assertEquals("/v1beta/models/test-model:generateContent", gotPath)
        assertEquals("gkey", gotHeaders["x-goog-api-key"])
        assertTrue(gotBody.contains("\"systemInstruction\""))
    }

    /* ───────── ?text= URL ───────── */

    @Test fun queryUrl_get_instructionsInQuery_plainTextReply() = runBlocking {
        responder = { Triple("text/plain", "Hi from mysite", 200) }
        val r = gateway.complete(settings(GatewayMode.QUERY, url = base() + "/chat?text={text}&user=me"), request())
        assertEquals("Hi from mysite", text(r))
        assertEquals("GET", gotMethod)
        val q = URLDecoder.decode(gotQuery, "UTF-8")
        assertTrue(q.contains("[Instructions]"))
        assertTrue(q.contains("You are a test assistant."))
        assertTrue(q.contains("User: open Facebook"))
        assertTrue(q.endsWith("Assistant:&user=me"))
    }

    @Test fun queryUrl_post_sendsFormField() = runBlocking {
        responder = { Triple("application/json", "{\"reply\":\"OK from POST\"}", 200) }
        val r = gateway.complete(settings(GatewayMode.QUERY, url = base() + "/chat", method = "POST"), request())
        assertEquals("OK from POST", text(r))
        assertEquals("POST", gotMethod)
        assertTrue(gotBody.contains("text=%5BInstructions%5D"))
    }

    /* ───────── JSON template ───────── */

    @Test fun jsonTemplate_placeholders_andAutoReplyPath() = runBlocking {
        responder = { Triple("application/json", "{\"answer\":\"OK from JSON\"}", 200) }
        val template = """{"model":"{model}","messages":[{"role":"user","content":"{text}"}]}"""
        val r = gateway.complete(settings(GatewayMode.JSON, url = base() + "/api/ask", body = template, headers = "Authorization: Bearer tok"), request())
        assertEquals("OK from JSON", text(r))
        val body = json.parseToJsonElement(gotBody).jsonObject
        assertEquals("test-model", body["model"]!!.jsonPrimitive.content)
        assertTrue(body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content.contains("[Conversation]"))
        assertEquals("Bearer tok", gotHeaders["authorization"])
    }

    @Test fun customResponsePath_isFollowed() = runBlocking {
        responder = { Triple("application/json", "{\"data\":{\"answer\":\"Path works\"}}", 200) }
        val r = gateway.complete(settings(GatewayMode.JSON, url = base() + "/api/ask", path = "data.answer"), request())
        assertEquals("Path works", text(r))
    }

    @Test fun textProtocolToolCall_withCodeFence() = runBlocking {
        responder = { Triple("text/plain", "```json\n{\"tool\":\"openApp\",\"args\":{\"appName\":\"YouTube\"}}\n```", 200) }
        val r = gateway.complete(settings(GatewayMode.QUERY, url = base() + "/chat?text={text}"), request())
        assertEquals("openApp", call(r)?.name)
        assertEquals("YouTube", (call(r)?.args as JsonObject)["appName"]!!.jsonPrimitive.content)
    }

    @Test fun plainJsonAnswer_isNotMistakenForAToolCall() {
        assertNull(gateway.extractToolCalls("{\"title\":\"Shopping list\",\"items\":[\"milk\"]}"))
        assertNull(gateway.extractToolCalls("Facebook is open now."))
        assertNotNull(gateway.extractToolCalls("[{\"tool\":\"openApp\",\"args\":{\"appName\":\"Facebook\"}},{\"name\":\"readScreenContext\",\"arguments\":\"{}\"}]"))
    }

    /* ───────── reply text extraction ───────── */

    @Test fun extractText_knowsTheCommonShapes() {
        assertEquals("OpenAI text", gateway.extractText("{\"choices\":[{\"message\":{\"content\":\"OpenAI text\"}}]}", ""))
        assertEquals("Gemini text", gateway.extractText("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Gemini \"},{\"text\":\"text\"}]}}]}", ""))
        assertEquals("Reply text", gateway.extractText("{\"reply\":\"Reply text\"}", ""))
        assertEquals("Array content", gateway.extractText("{\"content\":[{\"type\":\"text\",\"text\":\"Array content\"}]}", ""))
        assertEquals("Plain body", gateway.extractText("Plain body", ""))
        assertEquals("Deep", gateway.extractText("{\"a\":{\"b\":[0,{\"t\":\"Deep\"}]}}", "a.b.1.t"))
    }

    /* ───────── errors ───────── */

    @Test fun httpErrors_becomeFriendlySentences() = runBlocking {
        responder = { Triple("application/json", "{\"error\":\"bad token\"}", 401) }
        try {
            gateway.complete(settings(GatewayMode.OPENAI), request())
            fail("expected GatewayException")
        } catch (e: GatewayException) {
            assertEquals(401, e.code)
            assertTrue(e.message!!.startsWith("Custom gateway HTTP 401"))
            assertEquals("Your custom gateway rejected the request (wrong token or headers). Check them under Settings → Custom gateway.", friendlyError(e.message!!))
        }
        responder = { Triple("text/html", "<h1>Not here</h1>", 404) }
        try { gateway.ping(settings(GatewayMode.QUERY, url = base() + "/nope?text={text}")); fail("expected GatewayException") }
        catch (e: GatewayException) { assertTrue(friendlyError(e.message!!).contains("address was not found")) }
    }

    @Test fun malformedUrl_isReportedNotCrashed() = runBlocking {
        try { gateway.ping(settings(GatewayMode.QUERY, url = "not a url at all ?text={text}")); fail("expected GatewayException") }
        catch (e: GatewayException) { assertTrue(e.message!!.contains("valid URL")) }
    }

    /* ───────── instruction sets & personalisation ───────── */

    @Test fun instructionProfiles_codecAndMatching() {
        assertEquals(listOf(InstructionProfile.BUILTIN), InstructionProfiles.decode(null))
        assertEquals(listOf(InstructionProfile.BUILTIN), InstructionProfiles.decode("garbage"))
        val custom = InstructionProfile(InstructionProfile.newId(), "Coder", "Answer precisely.")
        val roundTrip = InstructionProfiles.decode(InstructionProfiles.encode(listOf(InstructionProfile.BUILTIN, custom)))
        assertEquals(2, roundTrip.size)
        assertEquals("Coder", roundTrip[1].name)
        assertTrue(roundTrip[0].builtin)
        assertEquals("Coder", InstructionProfiles.match(roundTrip, "coder")?.name)
        assertEquals("Coder", InstructionProfiles.match(roundTrip, "use the coder instructions")?.name)
        assertNull(InstructionProfiles.match(roundTrip, "nothing"))
        assertEquals(InstructionProfile.BUILTIN_ID, InstructionProfiles.activeId(roundTrip, "missing-id"))
        assertEquals(custom.id, InstructionProfiles.activeId(roundTrip, custom.id))
    }

    @Test fun systemPrompt_includesActiveSetAndPersonalisation_onlyWhenGiven() {
        val plain = UserSettings()
        val base = buildSystemPrompt(plain, "- User likes tea")
        assertTrue(base.contains("## What you know about the user (from memory)"))
        assertTrue(base.contains("- User likes tea"))
        assertTrue("no leftover placeholders", !base.contains("{memoryBlock}") && !base.contains("{assistantName}") && !base.contains("{languageRule}") && !base.contains("{userName}"))
        assertTrue(!base.contains("Active instruction set"))
        assertTrue(!base.contains("About the user (personalisation"))
        val custom = InstructionProfile(InstructionProfile.newId(), "Coder", "Answer precisely: name the exact function.")
        val s2 = plain.copy(instructionProfiles = listOf(InstructionProfile.BUILTIN, custom), activeInstructionId = custom.id, userName = "Riad", personalSkills = "Call me ভাই")
        val p2 = buildSystemPrompt(s2)
        assertTrue(p2.contains("## Active instruction set: Coder"))
        assertTrue(p2.contains("Answer precisely: name the exact function."))
        assertTrue(p2.contains("- The user's name is Riad"))
        assertTrue(p2.contains("Call me ভাই"))
        assertTrue(p2.contains(", and the user's name is Riad"))
        assertEquals("", personalisationBlock(plain))
        assertTrue(personalisationBlock(s2).startsWith("\n## About the user (personalisation – always apply)"))
        assertTrue("switchInstructions tool is documented", p2.contains("switchInstructions"))
        assertTrue("Bangla app mapping is documented", p2.contains("ফেসবুক → Facebook"))
    }

    /* ───────── tool round trips through the gateway ───────── */

    @Test fun openAi_toolRoundTrip_sendsToolCallsAndResults() = runBlocking {
        responder = { Triple("application/json", "{\"choices\":[{\"message\":{\"content\":\"Facebook opened.\"}}]}", 200) }
        val req = GeminiRequest(
            systemInstruction = GeminiContent("system", listOf(GeminiPart(text = "sys"))),
            contents = listOf(
                GeminiContent("user", listOf(GeminiPart(text = "open Facebook"))),
                GeminiContent("model", listOf(GeminiPart(functionCall = GeminiFunctionCall("openApp", buildJsonObject { put("appName", "Facebook") }, id = "call_1")))),
                GeminiContent("user", listOf(GeminiPart(functionResponse = GeminiFunctionResponse("openApp", buildJsonObject { put("result", "OK: Facebook opened") }, id = "call_1")))),
            ),
            tools = listOf(GeminiTool(tools)),
        )
        val r = gateway.complete(settings(GatewayMode.OPENAI), req)
        assertEquals("Facebook opened.", text(r))
        val messages = json.parseToJsonElement(gotBody).jsonObject["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("system", "user", "assistant", "tool"), messages.map { it["role"]!!.jsonPrimitive.content })
        val tc = messages[2]["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("call_1", tc["id"]!!.jsonPrimitive.content)
        assertEquals("openApp", tc["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("Facebook", json.parseToJsonElement(tc["function"]!!.jsonObject["arguments"]!!.jsonPrimitive.content).jsonObject["appName"]!!.jsonPrimitive.content)
        assertEquals("call_1", messages[3]["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("OK: Facebook opened", messages[3]["content"]!!.jsonPrimitive.content)
    }

    @Test fun flatten_includesToolProtocolAndResults_andIsLimited() {
        val history = listOf(
            GeminiContent("user", listOf(GeminiPart(text = "scroll"))),
            GeminiContent("model", listOf(GeminiPart(functionCall = GeminiFunctionCall("performUIGesture", buildJsonObject { put("gesture", "scroll") })))),
            GeminiContent("user", listOf(GeminiPart(functionResponse = GeminiFunctionResponse("performUIGesture", buildJsonObject { put("result", "Scrolling done") })))),
        )
        val flat = gateway.flatten("SYS" + gateway.toolProtocol(tools), history)
        assertTrue(flat.startsWith("[Instructions]\nSYS"))
        assertTrue(flat.contains("Tool calling (text protocol)"))
        assertTrue(flat.contains("\"tool\":\"performUIGesture\""))
        assertTrue(flat.contains("Tool result (performUIGesture): Scrolling done"))
        assertTrue(flat.endsWith("Assistant:"))
        val longHistory = (1..400).map { GeminiContent(if (it % 2 == 0) "model" else "user", listOf(GeminiPart(text = "turn $it " + "x".repeat(40)))) }
        val limited = gateway.flatten("SYS", longHistory)
        assertTrue("kept short: ${limited.length}", limited.length <= 6100)
        assertTrue(limited.contains("older turns omitted"))
        assertTrue(limited.contains("turn 400"))
        assertTrue(limited.endsWith("Assistant:"))
    }

    @Test fun gatewayActive_followsModeAndUrl() {
        val off = UserSettings()
        assertTrue(!off.gatewayActive)
        assertTrue(off.copy(gatewayEnabled = true).gatewayActive)                     // OpenAI default works without a URL
        assertTrue(!off.copy(gatewayEnabled = true, gatewayMode = GatewayMode.QUERY).gatewayActive)
        assertTrue(off.copy(gatewayEnabled = true, gatewayMode = GatewayMode.QUERY, gatewayUrl = "https://x/y?text={text}").gatewayActive)
    }
}

/**
 * Smallest possible HTTP/1.1 server on a ServerSocket (android.jar has no com.sun.net.httpserver):
 * reads one request (head + Content-Length body), asks [handler] for (content type, body, status), answers with Connection: close.
 */
private class MiniServer {
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort
    var handler: (method: String, path: String, query: String, headers: Map<String, String>, body: String) -> Triple<String, String, Int> =
        { _, _, _, _, _ -> Triple("text/plain", "OK", 200) }
    private val thread = Thread { loop() }.apply { isDaemon = true }

    fun start() { thread.start() }
    fun stop() { runCatching { socket.close() } }

    private fun loop() {
        while (!socket.isClosed) {
            val c = try { socket.accept() } catch (e: Exception) { break }
            runCatching { c.use { handle(it) } }
        }
    }

    private fun handle(c: Socket) {
        val input = BufferedInputStream(c.getInputStream())
        val head = StringBuilder()
        var tail = ""
        while (true) {
            val b = input.read()
            if (b < 0) return
            val ch = b.toChar()
            head.append(ch)
            tail = (tail + ch).takeLast(4)
            if (tail == "\r\n\r\n") break
        }
        val lines = head.toString().split("\r\n")
        val req = lines[0].split(" ")
        val method = req[0]
        val target = req.getOrElse(1) { "/" }
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) { val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val bodyBytes = ByteArray(len)
        var read = 0
        while (read < len) { val n = input.read(bodyBytes, read, len - read); if (n < 0) break; read += n }
        val qAt = target.indexOf('?')
        val path = if (qAt >= 0) target.substring(0, qAt) else target
        val query = if (qAt >= 0) target.substring(qAt + 1) else ""
        val (contentType, body, status) = handler(method, path, query, headers, String(bodyBytes, 0, read))
        val payload = body.toByteArray()
        val out = c.getOutputStream()
        out.write("HTTP/1.1 $status X\r\nContent-Type: $contentType\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(payload)
        out.flush()
    }
}
