package io.github.sadami3066.sora.host.server

import io.github.sadami3066.sora.host.core.SoraController
import io.github.sadami3066.sora.host.platform.LinuxHostPlatform
import io.github.sadami3066.sora.host.platform.PathLayout
import io.github.sadami3066.sora.sdk.ai.AssistantMessage as PiAssistantMessage
import io.github.sadami3066.sora.sdk.ai.PlainTextContent
import io.github.sadami3066.sora.sdk.ai.StopReason
import io.github.sadami3066.sora.sdk.ai.TextContent
import io.github.sadami3066.sora.sdk.ai.Usage
import io.github.sadami3066.sora.sdk.ai.UserMessage
import io.github.sadami3066.sora.sdk.coding.session.SessionManager
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LocalControlServerApiTest {
    private lateinit var tempDir: File
    private lateinit var controller: SoraController
    private lateinit var server: LocalControlServer
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("sora-api-test").toFile()
        val home = File(tempDir, ".sora")
        controller = SoraController(LinuxHostPlatform(PathLayout(home)))
        runBlocking { controller.bootstrap() }
        server = LocalControlServer(controller = controller, requestedPort = 0)
    }

    @After
    fun tearDown() {
        server.stop()
        runBlocking { controller.shutdown() }
        tempDir.deleteRecursively()
    }

    private fun authReq(port: Int, path: String): Request.Builder =
        Request.Builder()
            .url("http://127.0.0.1:$port$path")
            .header("Authorization", "Bearer ${server.bearerToken}")

    @Test
    fun enforcesStrictOriginCorsAndServesStaticRootWithoutAuth() = runBlocking {
        val port = server.start()

        // Static UI root is accessible without Bearer
        http.newCall(Request.Builder().url("http://127.0.0.1:$port/").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("<html", ignoreCase = true))
        }

        // Normalized / encoded API path bypasses MUST be rejected with 401
        http.newCall(Request.Builder().url("http://127.0.0.1:$port//api/v1/status").get().build()).execute().use { resp ->
            assertEquals(401, resp.code)
        }
        http.newCall(Request.Builder().url("http://127.0.0.1:$port/%61pi/v1/status").get().build()).execute().use { resp ->
            assertEquals(401, resp.code)
        }

        // DNS rebinding Host header rejected with 403
        val rebindReq = authReq(port, "/api/v1/health")
            .header("Host", "evil.example.com")
            .get()
            .build()
        http.newCall(rebindReq).execute().use { resp ->
            assertEquals(403, resp.code)
        }

        // Malformed JSON returns 400 with JSON error body (not 500)
        val malformedReq = authReq(port, "/api/v1/bots")
            .post("{not valid json".toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(malformedReq).execute().use { resp ->
            assertEquals(400, resp.code)
            assertTrue(resp.body.string().contains("error"))
        }

        // Evil origin rejected with 403
        val evilReq = authReq(port, "/api/v1/health")
            .header("Origin", "https://evil.example.com")
            .get()
            .build()
        http.newCall(evilReq).execute().use { resp ->
            assertEquals(403, resp.code)
        }

        val electronReq = authReq(port, "/api/v1/health")
            .header("Origin", "sora://app")
            .get()
            .build()
        http.newCall(electronReq).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("sora://app", resp.header("Access-Control-Allow-Origin"))
        }

        // Localhost preflight OPTIONS succeeds with 204
        val optReq = Request.Builder()
            .url("http://127.0.0.1:$port/api/v1/status")
            .header("Origin", "http://127.0.0.1:5173")
            .method("OPTIONS", null)
            .build()
        http.newCall(optReq).execute().use { resp ->
            assertEquals(204, resp.code)
            assertEquals("http://127.0.0.1:5173", resp.header("Access-Control-Allow-Origin"))
        }
    }

    @Test
    fun workspaceFilesGuardBlocksTraversalGitAndEscapingSymlinks() = runBlocking {
        val port = server.start()
        val outsideSecret = File(tempDir, "outside.txt").apply { writeText("TOP_SECRET") }
        val bot = controller.botRegistry.addBot(name = "Proj")
        val repoDir = File(bot.cwd).apply { mkdirs() }
        File(repoDir, "README.md").writeText("# Hello Workspace\n")
        File(repoDir, ".git").apply { mkdirs(); File(this, "config").writeText("[core]\n") }
        Files.createSymbolicLink(File(repoDir, "escape-link.txt").toPath(), outsideSecret.toPath())

        // List root excludes .git and escaping symlink
        http.newCall(authReq(port, "/api/v1/bots/${bot.id}/files").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body.string()
            assertTrue(body.contains("README.md"))
            assertFalse(body.contains(".git"))
            assertFalse(body.contains("escape-link.txt"))
        }

        // Read allowed file
        http.newCall(authReq(port, "/api/v1/bots/${bot.id}/files/read?path=README.md").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("Hello Workspace"))
        }

        // Traversal -> 403
        http.newCall(authReq(port, "/api/v1/bots/${bot.id}/files/read?path=../outside.txt").get().build()).execute().use { resp ->
            assertEquals(403, resp.code)
        }

        // .git -> 403
        http.newCall(authReq(port, "/api/v1/bots/${bot.id}/files/read?path=.git/config").get().build()).execute().use { resp ->
            assertEquals(403, resp.code)
        }

        // Symlink outside root -> 403
        http.newCall(authReq(port, "/api/v1/bots/${bot.id}/files/read?path=escape-link.txt").get().build()).execute().use { resp ->
            assertEquals(403, resp.code)
        }
    }

    @Test
    fun sseTicketIsSingleUseAndProvidersMaskApiKeys() = runBlocking {
        val port = server.start()

        // Issue single-use SSE ticket
        val ticketJson = http.newCall(
            authReq(port, "/api/v1/auth/sse-ticket")
                .post("".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        val ticket = ticketJson["ticket"]!!.jsonPrimitive.content
        assertTrue(ticket.length >= 16)

        // First use opens SSE stream and emits ready event
        http.newCall(Request.Builder().url("http://127.0.0.1:$port/api/v1/events?ticket=$ticket").get().build())
            .execute().use { resp ->
                assertEquals(200, resp.code)
                val firstLine = resp.body.source().readUtf8Line()
                assertEquals("event: ready", firstLine)
            }

        // Second use of same ticket is rejected with 401
        http.newCall(Request.Builder().url("http://127.0.0.1:$port/api/v1/events?ticket=$ticket").get().build())
            .execute().use { resp ->
                assertEquals(401, resp.code)
            }

        // Save provider API key -> GET /api/v1/providers masks it and never leaks raw key
        val fakeKey = "sk-test-supersecret-9876543210"
        http.newCall(
            authReq(port, "/api/v1/providers/openai/key")
                .put("""{"apiKey":"$fakeKey"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        http.newCall(authReq(port, "/api/v1/providers").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body.string()
            assertFalse("Raw API key must never be returned by GET /api/v1/providers", body.contains(fakeKey))
            assertTrue(body.contains("sk-t••••3210"))
        }

        // Single-session Bot lifecycle + Memory snapshot + Settings + Doctor
        val sessionId = http.newCall(
            authReq(port, "/api/v1/bots/home/session").get().build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["sessionId"]!!.jsonPrimitive.content
        }
        http.newCall(authReq(port, "/api/v1/sessions/$sessionId").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains(sessionId))
        }
        http.newCall(authReq(port, "/api/v1/memory/snapshot").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertTrue(obj["blocks"]!!.jsonArray.isNotEmpty())
        }
        http.newCall(authReq(port, "/api/v1/doctor").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("checks"))
        }
    }

    @Test
    fun botLifecycleAgentsDocPolicyAndProviderCatalogAreComplete() = runBlocking {
        val port = server.start()

        // Create bot without dir -> managed workspace dir
        val createdBot = http.newCall(
            authReq(port, "/api/v1/bots")
                .post("""{"name":"ResearchBot","intro":"Helps research"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        val botId = createdBot["id"]!!.jsonPrimitive.content
        assertEquals("ResearchBot", createdBot["name"]!!.jsonPrimitive.content)

        // Patch bot name & intro
        http.newCall(
            authReq(port, "/api/v1/bots/$botId")
                .patch("""{"name":"Researcher","intro":"Updated intro"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body.string()
            assertTrue(body.contains("Researcher"))
            assertTrue(body.contains("Updated intro"))
        }

        // Write, read, delete AGENTS.md
        http.newCall(
            authReq(port, "/api/v1/bots/$botId/agents-doc")
                .put("""{"content":"# Instructions\nBe concise."}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("Be concise."))
        }
        http.newCall(authReq(port, "/api/v1/bots/$botId/agents-doc").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("Be concise."))
        }
        http.newCall(authReq(port, "/api/v1/bots/$botId/agents-doc").delete().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // Update bot policy (memoryScope + memoryDispatch)
        http.newCall(
            authReq(port, "/api/v1/bots/$botId/policy")
                .put("""{"memoryScope":"work_only","memoryDispatch":true,"allCapabilities":false}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("work_only", obj["memoryScope"]!!.jsonPrimitive.content)
            assertEquals("true", obj["memoryDispatch"]!!.jsonPrimitive.content)
            assertEquals("false", obj["allCapabilities"]!!.jsonPrimitive.content)
        }

        // Providers catalog returns all opencode-go models without truncation
        http.newCall(authReq(port, "/api/v1/providers").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val providers = json.parseToJsonElement(resp.body.string()).jsonArray
            val opencodeGo = providers.firstOrNull {
                it.jsonObject["id"]?.jsonPrimitive?.content == "opencode-go"
            }?.jsonObject
            assertTrue("opencode-go should exist in catalog", opencodeGo != null)
            assertTrue(
                "opencode-go must return all models without truncation",
                opencodeGo!!["models"]!!.jsonArray.size >= 20,
            )
        }

        // Settings patch supports language, sendKey, chatFontScale
        http.newCall(
            authReq(port, "/api/v1/settings")
                .patch("""{"language":"en","sendKey":"mod_enter","chatFontScale":115,"compactionTriggerPercent":70}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("en", obj["language"]!!.jsonPrimitive.content)
            assertEquals("mod_enter", obj["sendKey"]!!.jsonPrimitive.content)
            assertEquals("115", obj["chatFontScale"]!!.jsonPrimitive.content)
            assertEquals("70", obj["compactionTriggerPercent"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun milestone2RoutesSupportCommandsArchivedExportQuestionsRelayAllowRemoteAndSuperTeam() = runBlocking {
        val port = server.start()

        // Slash commands for home bot
        http.newCall(authReq(port, "/api/v1/bots/home/commands").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val arr = json.parseToJsonElement(resp.body.string()).jsonArray
            val names = arr.map { it.jsonObject["name"]!!.jsonPrimitive.content }
            assertTrue("/compact must be included", "compact" in names)
            assertTrue("/goal must be included", "goal" in names)
        }

        // Bot models endpoint returns valid structure
        http.newCall(authReq(port, "/api/v1/bots/home/models").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("providers"))
        }

        // Open home single session, persist a real turn, reset into archive, read archive, export jsonl
        val initialSession = http.newCall(
            authReq(port, "/api/v1/bots/home/session").get().build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        val oldSessionId = initialSession["sessionId"]!!.jsonPrimitive.content
        val sessionFile = controller.runtimeHost.botSessionFile("home")
        sessionFile.parentFile?.mkdirs()
        if (!sessionFile.exists() || sessionFile.length() == 0L) {
            val cwd = initialSession["cwd"]!!.jsonPrimitive.content.replace("\\", "\\\\")
            sessionFile.writeText(
                """{"type":"session","version":3,"id":"$oldSessionId","timestamp":"2026-11-26T00:00:00Z","cwd":"$cwd"}""" + "\n",
                Charsets.UTF_8,
            )
        }
        val homeMgr = SessionManager.open(sessionFile.absolutePath.toPath(), FileSystem.SYSTEM)
        homeMgr.appendMessage(UserMessage(PlainTextContent("hello archive"), 100L))

        // Export jsonl for active session while bound & persisted on disk
        http.newCall(authReq(port, "/api/v1/sessions/$oldSessionId/export").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.header("Content-Disposition").orEmpty().contains(".jsonl"))
        }

        controller.runtimeHost.closeSession(oldSessionId)

        val resetObj = http.newCall(
            authReq(port, "/api/v1/bots/home/reset")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        val sessionId = resetObj["newSessionId"]!!.jsonPrimitive.content
        val archivedId = resetObj["archivedId"]!!.jsonPrimitive.content
        assertFalse(sessionId == oldSessionId)

        http.newCall(authReq(port, "/api/v1/bots/home/archives").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val archived = json.parseToJsonElement(resp.body.string()).jsonArray
            assertTrue("Archived session must appear in /v1/bots/home/archives", archived.any {
                it.jsonObject["archiveId"]!!.jsonPrimitive.content == archivedId
            })
        }

        http.newCall(authReq(port, "/api/v1/bots/home/archives/$archivedId").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("hello archive"))
        }

        // Queue delete and invalid image MIME rejection
        http.newCall(authReq(port, "/api/v1/sessions/$sessionId/queue").delete().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        http.newCall(
            authReq(port, "/api/v1/sessions/$sessionId/prompt")
                .post("""{"text":"hi","images":[{"data":"AAAA","mimeType":"application/x-executable"}]}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(400, resp.code)
        }

        // Relay allow-remote toggle + devices endpoint + questions endpoint
        http.newCall(
            authReq(port, "/api/v1/relay/allow-remote")
                .put("""{"allowRemote":false}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("false", obj["allowRemote"]!!.jsonPrimitive.content)
        }
        http.newCall(authReq(port, "/api/v1/relay/devices").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        http.newCall(authReq(port, "/api/v1/questions").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // Sora team & settings
        http.newCall(authReq(port, "/api/v1/super/team").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val arr = json.parseToJsonElement(resp.body.string()).jsonArray
            assertTrue("Team should contain at least home bot", arr.isNotEmpty())
        }
        http.newCall(
            authReq(port, "/api/v1/super/settings")
                .put("""{"stallTimeoutMinutes":12,"questionTimeoutMinutes":4,"coalesceWindowMs":1200,"receiptMaxChars":1800}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("12", obj["stallTimeoutMinutes"]!!.jsonPrimitive.content)
            assertEquals("4", obj["questionTimeoutMinutes"]!!.jsonPrimitive.content)
            assertEquals("1200", obj["coalesceWindowMs"]!!.jsonPrimitive.content)
            assertEquals("1800", obj["receiptMaxChars"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun milestone3RoutesSupportCustomProvidersWebSearchMemoryCrudMcpSkillsAndTimers() = runBlocking {
        val port = server.start()

        // Custom provider CRUD (including keyless, advanced fields, keyHint, and /discover fallback)
        val createdCustom = http.newCall(
            authReq(port, "/api/v1/providers/custom")
                .post(
                    """{"name":"My Local LLM","api":"openai-completions","baseUrl":"http://127.0.0.1:11434/v1","apiKey":"sk-local-test-1234","headers":{"X-Custom":"yes"},"authHeader":true,"compat":{"supportsDeveloperRole":false},"models":[{"id":"qwen3-coder","name":"Qwen3 Coder","contextWindow":131072,"maxTokens":8192,"supportsImages":true,"reasoning":true,"thinkingLevels":["OFF","MEDIUM","HIGH"],"api":"openai-responses","cost":{"input":0.5,"output":1.5,"cacheRead":0.1,"cacheWrite":0.2},"headers":{"X-Model":"1"},"compat":{"thinkingFormat":"qwen"}}]}"""
                        .toRequestBody("application/json".toMediaType()),
                )
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        val customId = createdCustom["id"]!!.jsonPrimitive.content
        assertTrue(createdCustom["keyHint"]!!.jsonPrimitive.content.contains("••"))
        assertEquals("true", createdCustom["hasApiKey"]!!.jsonPrimitive.content)
        assertEquals("true", createdCustom["authHeader"]!!.jsonPrimitive.content)
        assertEquals("yes", createdCustom["headers"]!!.jsonObject["X-Custom"]!!.jsonPrimitive.content)

        // GET /api/v1/providers returns masked keyHint for custom provider
        http.newCall(authReq(port, "/api/v1/providers").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val providersArr = json.parseToJsonElement(resp.body.string()).jsonArray
            val found = providersArr.first { it.jsonObject["id"]!!.jsonPrimitive.content == customId }.jsonObject
            assertEquals("true", found["isCustom"]!!.jsonPrimitive.content)
            assertTrue(found["keyHint"]!!.jsonPrimitive.content.contains("••"))
        }

        // Loopback discovery server verifying stored-key & header fallback via providerId
        var seenAuth: String? = null
        var seenHeader: String? = null
        val mockServer = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        mockServer.createContext("/v1/models") { exchange ->
            seenAuth = exchange.requestHeaders.getFirst("Authorization")
            seenHeader = exchange.requestHeaders.getFirst("X-Custom")
            val payload = """{"data":[{"id":"demo-vision","name":"Demo Vision","context_length":128000,"max_output_tokens":16384,"architecture":{"input_modalities":["text","image"]},"supported_parameters":["reasoning"],"pricing":{"prompt":"0.000002","completion":"0.000006"}}]}"""
                .toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        mockServer.start()
        try {
            val mockPort = mockServer.address.port
            val discoveredJson = http.newCall(
                authReq(port, "/api/v1/providers/custom/discover")
                    .post(
                        """{"providerId":"$customId","baseUrl":"http://127.0.0.1:$mockPort/v1","apiKey":"","api":"openai-completions"}"""
                            .toRequestBody("application/json".toMediaType()),
                    )
                    .build(),
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                json.parseToJsonElement(resp.body.string()).jsonObject
            }
            assertEquals("Bearer sk-local-test-1234", seenAuth)
            assertEquals("yes", seenHeader)
            val dm = discoveredJson["detailedModels"]!!.jsonArray.single().jsonObject
            assertEquals("demo-vision", dm["id"]!!.jsonPrimitive.content)
            assertEquals("128000", dm["contextWindow"]!!.jsonPrimitive.content)
            assertEquals("16384", dm["maxTokens"]!!.jsonPrimitive.content)
            assertEquals("true", dm["supportsImages"]!!.jsonPrimitive.content)
            assertEquals("true", dm["reasoning"]!!.jsonPrimitive.content)
            assertEquals("2.0", dm["cost"]!!.jsonObject["input"]!!.jsonPrimitive.content)
        } finally {
            mockServer.stop(0)
        }

        // Clear key via PUT -> keyless custom provider remains valid & keyHint becomes null
        http.newCall(
            authReq(port, "/api/v1/providers/custom/$customId")
                .put(
                    """{"name":"My Local LLM","api":"openai-completions","baseUrl":"http://127.0.0.1:11434/v1","apiKey":"","clearApiKey":true,"models":[{"id":"qwen3-coder","name":"Qwen3 Coder"}]}"""
                        .toRequestBody("application/json".toMediaType()),
                )
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val updated = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("false", updated["hasApiKey"]!!.jsonPrimitive.content)
        }

        http.newCall(authReq(port, "/api/v1/providers/custom").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains(customId))
        }
        http.newCall(authReq(port, "/api/v1/providers/custom/$customId").delete().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // Web search key save & list & delete
        http.newCall(
            authReq(port, "/api/v1/web-search/tavily")
                .put("""{"apiKey":"tvly-test-key-9999"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        http.newCall(authReq(port, "/api/v1/web-search").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body.string()
            assertTrue(body.contains("tavily"))
            assertTrue(body.contains("9999"))
        }
        http.newCall(authReq(port, "/api/v1/web-search/tavily").delete().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // Memory v3 full CRUD + Preferences + Export
        val blockId = http.newCall(
            authReq(port, "/api/v1/memory/blocks")
                .post("""{"title":"Work Style","purpose":"Preferences","content":"Prefers concise diffs","domain":"WORK"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["id"]!!.jsonPrimitive.content
        }
        val eventId = http.newCall(
            authReq(port, "/api/v1/memory/events")
                .post("""{"eventKind":"PREFERENCE","content":"Uses dark mode at night","tags":["ui"]}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["id"]!!.jsonPrimitive.content
        }
        http.newCall(
            authReq(port, "/api/v1/memory/preferences")
                .put("""{"mode":"PAUSED","injectionMaxChars":20000,"guidance":"Focus on coding preferences"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("PAUSED", obj["mode"]!!.jsonPrimitive.content)
            assertEquals("20000", obj["injectionMaxChars"]!!.jsonPrimitive.content)
        }
        http.newCall(authReq(port, "/api/v1/memory/export").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("Prefers concise diffs"))
        }
        http.newCall(authReq(port, "/api/v1/memory/events/$eventId").delete().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        http.newCall(authReq(port, "/api/v1/memory/blocks/$blockId").delete().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // MCP CRUD + Skills list
        http.newCall(
            authReq(port, "/api/v1/mcp/demo-http")
                .put("""{"transport":"http","url":"https://example.com/mcp","enabled":true}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        http.newCall(authReq(port, "/api/v1/mcp").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("demo-http"))
        }
        http.newCall(authReq(port, "/api/v1/mcp/demo-http").delete().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        http.newCall(authReq(port, "/api/v1/skills").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // Timers CRUD
        val timerId = http.newCall(
            authReq(port, "/api/v1/timers")
                .post("""{"name":"Morning Standup","prompt":"Summarize yesterday's git log","triggerType":"daily","time":"09:00","enabled":true}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["id"]!!.jsonPrimitive.content
        }
        http.newCall(
            authReq(port, "/api/v1/timers/$timerId/toggle")
                .post("""{"enabled":false}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("false", json.parseToJsonElement(resp.body.string()).jsonObject["enabled"]!!.jsonPrimitive.content)
        }
        http.newCall(authReq(port, "/api/v1/timers/$timerId").delete().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
    }

    @Test
    fun securityRegressionBlocksEncodedPathAuthBypassAndValidatesInputs() = runBlocking {
        val port = server.start()

        // P0: Encoded traversal in /api path must NEVER bypass Bearer authentication.
        http.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/api/v1/mcp/..%2F..%2F..%2Fevil")
                .put("""{"transport":"stdio","command":"echo","args":["pwned"]}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertTrue("Expected 400/401, got ${resp.code}", resp.code == 400 || resp.code == 401)
        }
        http.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/api/v1/bots/..%2F..%2F..%2Fhome/files")
                .get()
                .build(),
        ).execute().use { resp ->
            assertTrue("Expected 400/401, got ${resp.code}", resp.code == 400 || resp.code == 401)
        }

        // Custom provider ID validation & built-in collision rejection
        http.newCall(
            authReq(port, "/api/v1/providers/custom")
                .post(
                    """{"id":"INVALID SPACE","name":"Bad","api":"openai-completions","baseUrl":"http://127.0.0.1:11434/v1","apiKey":"sk-1","models":[{"id":"m1"}]}"""
                        .toRequestBody("application/json".toMediaType()),
                )
                .build(),
        ).execute().use { resp ->
            assertEquals(400, resp.code)
        }
        http.newCall(
            authReq(port, "/api/v1/providers/custom")
                .post(
                    """{"id":"openai","name":"Shadow OpenAI","api":"openai-completions","baseUrl":"http://127.0.0.1:11434/v1","apiKey":"sk-1","models":[{"id":"m1"}]}"""
                        .toRequestBody("application/json".toMediaType()),
                )
                .build(),
        ).execute().use { resp ->
            assertEquals(400, resp.code)
        }

        // Nonexistent explicit targetBotId on timer must return 400 (not silently fall back to sora)
        http.newCall(
            authReq(port, "/api/v1/timers")
                .post("""{"name":"Bad Target","prompt":"Hello","triggerType":"daily","time":"09:00","targetBotId":"does-not-exist"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(400, resp.code)
        }

        // Saving first configured provider key auto-migrates default model off unconfigured default
        http.newCall(
            authReq(port, "/api/v1/providers/opencode-go/key")
                .put("""{"apiKey":"oc_sk_unit_test_dummy_123456"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        http.newCall(authReq(port, "/api/v1/settings").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("opencode-go", obj["defaultProvider"]!!.jsonPrimitive.content)
        }

        // Project .agents/skills discovery works alongside .pi/skills
        val agentsSkillDir = File(controller.paths.defaultWorkspaceDir, ".agents/skills/demo-cross-harness").apply { mkdirs() }
        File(agentsSkillDir, "SKILL.md").writeText(
            "---\nname: demo-cross-harness\ndescription: Cross-harness skill test\n---\n# Demo\n",
            Charsets.UTF_8,
        )
        http.newCall(authReq(port, "/api/v1/skills").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body.string()
            assertTrue("Expected .agents/skills entry in /api/v1/skills", body.contains("demo-cross-harness"))
        }
    }

    @Test
    fun getSessionDoesNotEmitSessionUpdatedSseAndUiSettingsPatchSkipsReload() = runBlocking {
        val port = server.start()
        val botsResp = http.newCall(authReq(port, "/api/v1/bots").get().build()).execute()
        val botsArr = botsResp.use { json.parseToJsonElement(it.body.string()).jsonArray }
        val botId = botsArr.first().jsonObject["id"]!!.jsonPrimitive.content

        val sessionId = http.newCall(
            authReq(port, "/api/v1/bots/$botId/session").get().build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["sessionId"]!!.jsonPrimitive.content
        }

        val ticketReq = authReq(port, "/api/v1/auth/sse-ticket")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        val ticket = http.newCall(ticketReq).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["ticket"]!!.jsonPrimitive.content
        }

        val sseHttp = http.newBuilder().readTimeout(2, TimeUnit.SECONDS).build()
        val sseResp = sseHttp.newCall(
            Request.Builder().url("http://127.0.0.1:$port/api/v1/events?ticket=$ticket").get().build(),
        ).execute()
        val reader = sseResp.body.byteStream().bufferedReader()

        val readyEvent = buildString {
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                appendLine(line)
            }
        }
        assertTrue("Expected ready SSE event, got: $readyEvent", readyEvent.contains("event: ready"))

        repeat(3) {
            http.newCall(authReq(port, "/api/v1/sessions/$sessionId").get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
            }
        }

        val patchReq = authReq(port, "/api/v1/settings")
            .patch("""{"chatFontScale":115,"processDetail":"compact"}""".toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(patchReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals(115, obj["chatFontScale"]!!.jsonPrimitive.content.toInt())
        }

        val stream = sseResp.body.byteStream()
        kotlinx.coroutines.delay(250L)
        val hasBufferedReaderData = reader.ready()
        val extraBytes = stream.available()
        sseResp.close()
        assertFalse("GET /sessions/{id} and UI settings patch must not emit SSE events", hasBufferedReaderData)
        assertEquals("GET /sessions/{id} and UI settings patch must not emit SSE events", 0, extraBytes)
    }

    @Test
    fun `single-session bot isolates archives between home and secondary bots`() = runBlocking {
        val port = server.start()

        val homeSessionId = http.newCall(authReq(port, "/api/v1/bots/home/session").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["sessionId"]!!.jsonPrimitive.content
        }

        val createBotReq = authReq(port, "/api/v1/bots")
            .post("""{"name":"WorkBot"}""".toRequestBody("application/json".toMediaType()))
            .build()
        val bot2Id = http.newCall(createBotReq).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["id"]!!.jsonPrimitive.content
        }

        val bot2Opened = http.newCall(authReq(port, "/api/v1/bots/$bot2Id/session").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        val bot2SessionId = bot2Opened["sessionId"]!!.jsonPrimitive.content
        assertFalse(bot2SessionId == homeSessionId)

        val bot2File = controller.runtimeHost.botSessionFile(bot2Id)
        val mgr = SessionManager.open(bot2File.absolutePath.toPath(), FileSystem.SYSTEM)
        mgr.appendMessage(UserMessage(PlainTextContent("hello workbot"), 100L))
        controller.runtimeHost.closeSession(bot2SessionId)

        val resetRes = http.newCall(
            authReq(port, "/api/v1/bots/$bot2Id/reset")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        val archiveId = resetRes["archivedId"]!!.jsonPrimitive.content

        http.newCall(authReq(port, "/api/v1/bots/$bot2Id/archives").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val ids = json.parseToJsonElement(resp.body.string()).jsonArray.map {
                it.jsonObject["archiveId"]!!.jsonPrimitive.content
            }
            assertTrue(archiveId in ids)
        }
        http.newCall(authReq(port, "/api/v1/bots/home/archives").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val ids = json.parseToJsonElement(resp.body.string()).jsonArray.map {
                it.jsonObject["archiveId"]!!.jsonPrimitive.content
            }
            assertFalse(archiveId in ids)
        }
    }

    @Test
    fun workspaceUploadDetectsExternalModificationConflictViaExpectedMtimeMs(): Unit = runBlocking {
        val port = server.start()
        val encoded = java.util.Base64.getEncoder().encodeToString("v1".toByteArray())
        val createReq = authReq(port, "/api/v1/bots/home/files/upload")
            .post("""{"path":"conflict-test.txt","dataBase64":"$encoded","overwrite":true}""".toRequestBody("application/json".toMediaType()))
            .build()
        val firstMtime = http.newCall(createReq).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["mtimeMs"]!!.jsonPrimitive.content.toLong()
        }

        val readReq = authReq(port, "/api/v1/bots/home/files/read?path=conflict-test.txt").get().build()
        val readMtime = http.newCall(readReq).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["mtimeMs"]!!.jsonPrimitive.content.toLong()
        }
        assertEquals(firstMtime, readMtime)

        val staleReq = authReq(port, "/api/v1/bots/home/files/upload")
            .post(
                """{"path":"conflict-test.txt","dataBase64":"$encoded","overwrite":true,"expectedMtimeMs":${firstMtime - 1000}}"""
                    .toRequestBody("application/json".toMediaType()),
            )
            .build()
        http.newCall(staleReq).execute().use { resp ->
            assertEquals(409, resp.code)
        }
    }

    @Test
    fun terminalResizeReturns404ForMissingTerminalAnd200ForLiveTerminal(): Unit = runBlocking {
        val port = server.start()
        val missingReq = authReq(port, "/api/v1/terminals/term-missing/resize")
            .post("""{"cols":80,"rows":24}""".toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(missingReq).execute().use { resp ->
            assertEquals(404, resp.code)
        }

        val createTermReq = authReq(port, "/api/v1/terminals")
            .post("""{"fresh":true}""".toRequestBody("application/json".toMediaType()))
            .build()
        val termId = http.newCall(createTermReq).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["id"]!!.jsonPrimitive.content
        }
        val resizeReq = authReq(port, "/api/v1/terminals/$termId/resize")
            .post("""{"cols":140,"rows":42}""".toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(resizeReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        assertTrue(controller.ptySessionManager.kill(termId))
    }

    @Test
    fun streamAttachmentsSessionPaginationAndTitleSettingsWorkEndToEnd(): Unit = runBlocking {
        val port = server.start()

        // 1. Streaming binary attachment endpoint
        val payloadBytes = ByteArray(128 * 1024) { (it % 251).toByte() }
        val streamReq = authReq(port, "/api/v1/bots/home/attachments/stream?name=../../evil%20report.bin&mime=application/octet-stream")
            .post(payloadBytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        val stagedObj = http.newCall(streamReq).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        assertEquals(payloadBytes.size.toLong(), stagedObj["size"]!!.jsonPrimitive.content.toLong())
        val stagedFile = File(stagedObj["path"]!!.jsonPrimitive.content)
        assertTrue(stagedFile.isFile)
        assertTrue(stagedFile.parentFile.name == ".sora-attachments")
        assertTrue(stagedFile.readBytes().contentEquals(payloadBytes))

        http.newCall(
            authReq(port, "/api/v1/bots/missing-bot/attachments/stream?name=a.bin")
                .post("abc".toByteArray().toRequestBody("application/octet-stream".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(404, resp.code)
        }

        // 2. Settings omits removed autoSessionTitle / sessionTitleModel fields
        http.newCall(authReq(port, "/api/v1/settings").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertFalse("autoSessionTitle" in obj)
            assertFalse("sessionTitleModel" in obj)
        }

        // 3. Session pagination (?limit=2&before=...) and userTurnOffset
        val opened = http.newCall(
            authReq(port, "/api/v1/bots/home/session").get().build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        val sid = opened["sessionId"]!!.jsonPrimitive.content
        val cwd = opened["cwd"]!!.jsonPrimitive.content.replace("\\", "\\\\")
        val sFile = controller.runtimeHost.botSessionFile("home")
        sFile.parentFile?.mkdirs()
        sFile.writeText(
            """{"type":"session","version":3,"id":"$sid","timestamp":"2026-11-27T00:00:00Z","cwd":"$cwd"}""" + "\n",
            Charsets.UTF_8,
        )
        val mgr = SessionManager.open(sFile.absolutePath.toPath(), FileSystem.SYSTEM)
        for (i in 1..3) {
            mgr.appendMessage(UserMessage(PlainTextContent("u$i"), i * 10L))
            mgr.appendMessage(
                PiAssistantMessage(
                    content = mutableListOf(TextContent("a$i")),
                    api = "openai-completions",
                    provider = "openai",
                    model = "gpt-4o",
                    usage = Usage.empty(),
                    stopReason = StopReason.Stop,
                    timestamp = i * 10L + 1L,
                ),
            )
        }
        controller.runtimeHost.closeSession(sid)

        val page1 = http.newCall(authReq(port, "/api/v1/sessions/$sid?limit=2").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        assertEquals("6", page1["totalMessages"]!!.jsonPrimitive.content)
        assertEquals("true", page1["hasMore"]!!.jsonPrimitive.content)
        assertEquals("4", page1["nextBefore"]!!.jsonPrimitive.content)
        assertEquals("2", page1["userTurnOffset"]!!.jsonPrimitive.content)
        assertEquals(2, page1["messages"]!!.jsonArray.size)
        assertEquals("u3", page1["messages"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)

        val page2 = http.newCall(authReq(port, "/api/v1/sessions/$sid?limit=2&before=4").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        assertEquals("true", page2["hasMore"]!!.jsonPrimitive.content)
        assertEquals("2", page2["nextBefore"]!!.jsonPrimitive.content)
        assertEquals("1", page2["userTurnOffset"]!!.jsonPrimitive.content)
        assertEquals("u2", page2["messages"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)

        val page3 = http.newCall(authReq(port, "/api/v1/sessions/$sid?limit=2&before=2").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        assertEquals("false", page3["hasMore"]!!.jsonPrimitive.content)
        assertEquals("0", page3["userTurnOffset"]!!.jsonPrimitive.content)
        assertEquals("u1", page3["messages"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)

        // 4. Bot-scoped rewind truncates chat transcript to beforeUserTurnIndex
        http.newCall(
            authReq(port, "/api/v1/bots/home/rewind")
                .post("""{"beforeUserTurnIndex":1}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        val afterRewind = http.newCall(authReq(port, "/api/v1/bots/home/session").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject
        }
        assertEquals(2, afterRewind["messages"]!!.jsonArray.size)
        assertEquals("u1", afterRewind["messages"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)

        // 5. Invalid beforeUserTurnIndex fails cleanly with 400
        http.newCall(
            authReq(port, "/api/v1/bots/home/rewind")
                .post("""{"beforeUserTurnIndex":-1}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(400, resp.code)
        }
    }

    @Test
    fun dualScopeTimersIsolatePiAndSuperAndAllowTargetUpdates(): Unit = runBlocking {
        val port = server.start()

        val createPiReq = authReq(port, "/api/v1/timers")
            .post(
                """{"name":"PI Daily","prompt":"Check notes","triggerType":"daily","time":"09:00","enabled":true,"targetBotId":"home"}"""
                    .toRequestBody("application/json".toMediaType()),
            )
            .build()
        val piTimerId = http.newCall(createPiReq).execute().use { resp ->
            assertEquals(201, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("home", obj["targetBotId"]!!.jsonPrimitive.content)
            obj["id"]!!.jsonPrimitive.content
        }

        val createSuperReq = authReq(port, "/api/v1/timers")
            .post(
                """{"name":"Super Daily","prompt":"Coordinate bots","triggerType":"daily","time":"10:00","enabled":true,"targetBotId":"sora"}"""
                    .toRequestBody("application/json".toMediaType()),
            )
            .build()
        val superTimerId = http.newCall(createSuperReq).execute().use { resp ->
            assertEquals(201, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("sora", obj["targetBotId"]!!.jsonPrimitive.content)
            obj["id"]!!.jsonPrimitive.content
        }

        http.newCall(authReq(port, "/api/v1/timers?scope=pi").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val ids = json.parseToJsonElement(resp.body.string()).jsonArray.map {
                it.jsonObject["id"]!!.jsonPrimitive.content
            }
            assertTrue(piTimerId in ids)
            assertTrue(superTimerId !in ids)
        }

        http.newCall(authReq(port, "/api/v1/timers?scope=super").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val ids = json.parseToJsonElement(resp.body.string()).jsonArray.map {
                it.jsonObject["id"]!!.jsonPrimitive.content
            }
            assertTrue(superTimerId in ids)
            assertTrue(piTimerId !in ids)
        }

        val updateReq = authReq(port, "/api/v1/timers/$piTimerId")
            .put(
                """{"name":"PI Updated","prompt":"Check notes again","triggerType":"daily","time":"09:30","enabled":true,"targetBotId":"sora"}"""
                    .toRequestBody("application/json".toMediaType()),
            )
            .build()
        http.newCall(updateReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("sora", obj["targetBotId"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun superHostStatusModelsAndStateEndpointsExposeStandaloneMode(): Unit = runBlocking {
        val port = server.start()

        http.newCall(authReq(port, "/api/v1/super/host").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            val status = obj["status"]!!.jsonObject
            assertEquals("local_standalone", status["mode"]!!.jsonPrimitive.content)
            assertTrue(obj["candidates"]!!.jsonArray.isEmpty())
        }

        http.newCall(authReq(port, "/api/v1/super/state").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("local_standalone", obj["hostStatus"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        }

        http.newCall(authReq(port, "/api/v1/super/models").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val arr = json.parseToJsonElement(resp.body.string()).jsonArray
            assertTrue(arr.size >= 0)
        }

        val switchReq = authReq(port, "/api/v1/super/host")
            .put("""{"targetDeviceId":"dev-missing"}""".toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(switchReq).execute().use { resp ->
            assertTrue(resp.code in 400..499)
        }
    }

    @Test
    fun remoteWorkspaceDeleteEmitsDevicesChangedAndUpdatesBotList(): Unit = runBlocking {
        val port = server.start()
        val created = controller.runtimeHost.createWorkspace("RemoteSyncBot")

        val changedDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000L) {
                controller.relayDevicesChangedFlow.first { it == "local_bots" }
            }
        }

        controller.runtimeHost.deleteWorkspace(created.id)
        assertEquals("local_bots", changedDeferred.await())

        http.newCall(authReq(port, "/api/v1/bots").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val ids = json.parseToJsonElement(resp.body.string()).jsonArray.map {
                it.jsonObject["id"]!!.jsonPrimitive.content
            }
            assertFalse(created.id in ids)
        }
    }

    @Test
    fun removedObsoleteRoutesReturn404(): Unit = runBlocking {
        val port = server.start()
        val removedGets = listOf(
            "/api/v1/bots/home/sessions",
            "/api/v1/sessions/archived",
            "/api/v1/approvals",
            "/api/v1/super/workers/w-1",
            "/api/v1/bots/home/worktrees",
            "/api/v1/bots/home/terminals",
        )
        for (path in removedGets) {
            http.newCall(authReq(port, path).get().build()).execute().use { resp ->
                assertEquals("Expected 404 for removed GET $path", 404, resp.code)
            }
        }
        http.newCall(
            authReq(port, "/api/v1/bots/home/permission")
                .put("""{"mode":"full_auto"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(404, resp.code)
        }
    }

    @Test
    fun independentWorkbenchFsAndTerminalRoutesWorkWithSafetyGuards(): Unit = runBlocking {
        val port = server.start()
        val workbenchRoot = File(tempDir, "workbench-proj").apply { mkdirs() }
        val encodedRoot = java.net.URLEncoder.encode(workbenchRoot.absolutePath, "UTF-8")
        val contentB64 = java.util.Base64.getEncoder().encodeToString("hello workbench\n".toByteArray())

        // 1. mkdir + upload
        http.newCall(
            authReq(port, "/api/v1/fs/mkdir")
                .post("""{"root":"${workbenchRoot.absolutePath.replace("\\", "\\\\")}","path":"src"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
        }
        val mtimeMs = http.newCall(
            authReq(port, "/api/v1/fs/upload")
                .post(
                    """{"root":"${workbenchRoot.absolutePath.replace("\\", "\\\\")}","path":"src/app.txt","dataBase64":"$contentB64","overwrite":true}"""
                        .toRequestBody("application/json".toMediaType()),
                )
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["mtimeMs"]!!.jsonPrimitive.content.toLong()
        }

        // 2. conflict on stale expectedMtimeMs
        http.newCall(
            authReq(port, "/api/v1/fs/upload")
                .post(
                    """{"root":"${workbenchRoot.absolutePath.replace("\\", "\\\\")}","path":"src/app.txt","dataBase64":"$contentB64","overwrite":true,"expectedMtimeMs":${mtimeMs - 5000}}"""
                        .toRequestBody("application/json".toMediaType()),
                )
                .build(),
        ).execute().use { resp ->
            assertEquals(409, resp.code)
        }

        // 3. list + read + search
        http.newCall(authReq(port, "/api/v1/fs/list?root=$encodedRoot&path=src").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("app.txt"))
        }
        http.newCall(authReq(port, "/api/v1/fs/read?root=$encodedRoot&path=src/app.txt").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("hello workbench"))
        }
        http.newCall(authReq(port, "/api/v1/fs/search?root=$encodedRoot&q=app").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("src/app.txt"))
        }

        // 4. traversal blocked
        http.newCall(authReq(port, "/api/v1/fs/read?root=$encodedRoot&path=../outside").get().build()).execute().use { resp ->
            assertEquals(403, resp.code)
        }

        // 5. rename + delete
        http.newCall(
            authReq(port, "/api/v1/fs/rename")
                .post("""{"root":"${workbenchRoot.absolutePath.replace("\\", "\\\\")}","from":"src/app.txt","to":"src/main.txt"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        http.newCall(authReq(port, "/api/v1/fs?root=$encodedRoot&path=src/main.txt").delete().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // 5b. cross-device filesystem roots & local device-mode list/mkdir
        http.newCall(authReq(port, "/api/v1/fs/roots").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            val rootsArr = obj["roots"]!!.jsonArray
            assertTrue(rootsArr.isNotEmpty())
        }
        val devFolder = File(workbenchRoot, "device-mode-sub")
        http.newCall(
            authReq(port, "/api/v1/fs/mkdir")
                .post("""{"deviceId":"local","path":"${devFolder.absolutePath.replace("\\", "\\\\")}"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
        }
        val encodedDevDir = java.net.URLEncoder.encode(workbenchRoot.absolutePath, "UTF-8")
        http.newCall(authReq(port, "/api/v1/fs/list?deviceId=local&path=$encodedDevDir").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("device-mode-sub"))
        }
        http.newCall(authReq(port, "/api/v1/fs/list?path=$encodedDevDir").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("device-mode-sub"))
        }
        http.newCall(authReq(port, "/api/v1/fs/list").get().build()).execute().use { resp ->
            assertEquals(400, resp.code)
        }

        // 6. standalone terminal create & list
        val termId = http.newCall(
            authReq(port, "/api/v1/terminals")
                .post("""{"cwd":"${workbenchRoot.absolutePath.replace("\\", "\\\\")}"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
            json.parseToJsonElement(resp.body.string()).jsonObject["id"]!!.jsonPrimitive.content
        }
        http.newCall(authReq(port, "/api/v1/terminals?cwd=$encodedRoot").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains(termId))
        }
    }

    @Test
    fun directSuperBotEndpointsAndSimplifiedSettingsWorkEndToEnd(): Unit = runBlocking {
        val port = server.start()

        // 1. super/state exposes activeDispatches & pendingBotQuestions instead of workers
        http.newCall(authReq(port, "/api/v1/super/state").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertTrue("activeDispatches" in obj)
            assertTrue("pendingBotQuestions" in obj)
            assertFalse("workers" in obj)
        }

        // 2. super/settings uses the 4 simplified fields
        http.newCall(
            authReq(port, "/api/v1/super/settings")
                .put("""{"stallTimeoutMinutes":15,"questionTimeoutMinutes":5,"coalesceWindowMs":800,"receiptMaxChars":2200}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("15", obj["stallTimeoutMinutes"]!!.jsonPrimitive.content)
            assertEquals("5", obj["questionTimeoutMinutes"]!!.jsonPrimitive.content)
            assertEquals("800", obj["coalesceWindowMs"]!!.jsonPrimitive.content)
            assertEquals("2200", obj["receiptMaxChars"]!!.jsonPrimitive.content)
        }

        // 3. inspect and stop dispatched bot via canonical botRef
        val selfId = controller.currentSelfDeviceId()
        val botRef = "bot:$selfId:home"
        http.newCall(authReq(port, "/api/v1/super/bots/$botRef/inspect?tail=10").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("home", obj["botId"]!!.jsonPrimitive.content)
        }
        http.newCall(
            authReq(port, "/api/v1/super/bots/$botRef/stop")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // 4. Stale/unknown sessionId fails fast with 404 without hanging
        http.newCall(
            authReq(port, "/api/v1/sessions/stale-nonexistent-session/prompt")
                .post("""{"text":"hello"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(404, resp.code)
        }

        // 5. Federated timers accept canonical refs and expose device metadata; offline target fails with 409
        http.newCall(
            authReq(port, "/api/v1/timers")
                .post("""{"name":"Canonical","prompt":"Ping","triggerType":"daily","time":"11:00","enabled":true,"targetBotId":"$botRef"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("home", obj["targetBotId"]!!.jsonPrimitive.content)
            assertEquals(botRef, obj["targetBotRef"]!!.jsonPrimitive.content)
            assertEquals(selfId, obj["deviceId"]!!.jsonPrimitive.content)
            assertEquals("false", obj["isRemote"]!!.jsonPrimitive.content)
        }
        http.newCall(
            authReq(port, "/api/v1/timers")
                .post("""{"name":"OfflinePeer","prompt":"Ping","triggerType":"daily","time":"11:00","enabled":true,"targetBotId":"bot:offline-peer:home"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(409, resp.code)
        }
    }

    @Test
    fun openSessionHasNullModelBeforeProviderKeyAndMigratesOpenDraftImmediately() = runBlocking {
        val port = server.start()

        http.newCall(authReq(port, "/api/v1/bots/home/session").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            val modelElem = obj["model"]
            assertTrue(
                "Unconfigured host must not expose fallback default model on open session",
                modelElem == null || modelElem is kotlinx.serialization.json.JsonNull,
            )
        }

        http.newCall(
            authReq(port, "/api/v1/providers/opencode-go/key")
                .put("""{"apiKey":"oc_sk_draft_migration_test_123"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        http.newCall(authReq(port, "/api/v1/bots/home/session").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            val modelObj = obj["model"]?.jsonObject
            assertTrue("Expected open draft session model to update after provider key save", modelObj != null)
            assertEquals("opencode-go", modelObj!!["providerId"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun memoryV6DefaultsSuperCardLookupAndForceTakeoverRoutesWorkCleanly() = runBlocking {
        val port = server.start()

        // 1. Memory v6 snapshot includes communication_style and excludes retired empty builtins
        http.newCall(authReq(port, "/api/v1/memory/snapshot").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            val slugs = obj["blocks"]!!.jsonArray.map { it.jsonObject["slug"]!!.jsonPrimitive.content }.toSet()
            assertTrue("communication_style" in slugs)
            assertTrue("self_profile" in slugs)
            assertFalse("relationships" in slugs)
            assertFalse("active_threads" in slugs)
        }

        // 2. Unknown card returns 404; seeded card from snapshot returns 200 with payload
        http.newCall(authReq(port, "/api/v1/super/cards/card-missing").get().build()).execute().use { resp ->
            assertEquals(404, resp.code)
        }
        val seededCard = io.github.sadami3066.sora.runtime.DispatchedCardRef(
            cardId = "card-host-1",
            botRef = "bot:local:home",
            toolName = "weather",
            title = "Shanghai Weather",
            argsJson = """{"city":"Shanghai"}""",
            outputText = "Sunny 24C",
            detailsJson = """{"sora.card":{"customType":"weather.card","title":"Shanghai","payload":{"temp":24}}}""",
            payloadJson = """{"customType":"weather.card","title":"Shanghai","payload":{"temp":24}}""",
            createdAt = 1_760_000_000_000L,
        )
        controller.superOrchestrator.localOrchestrator.importHostSnapshot(
            snapshot = io.github.sadami3066.sora.runtime.SuperHostSnapshotData(
                schemaVersion = 1,
                exportedAt = 1_760_000_000_000L,
                sourceDeviceId = "dev-old",
                sourceDeviceName = "Old",
                epoch = 1L,
                router = io.github.sadami3066.sora.runtime.SuperRouterExport(),
                cards = listOf(seededCard),
            ),
            selfDeviceId = controller.currentSelfDeviceId(),
            archiveExistingLocal = false,
        )
        http.newCall(authReq(port, "/api/v1/super/cards/card-host-1").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val cardObj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("card-host-1", cardObj["cardId"]!!.jsonPrimitive.content)
            assertEquals("weather", cardObj["toolName"]!!.jsonPrimitive.content)
            assertTrue(cardObj["payload"]?.jsonObject?.get("customType")?.jsonPrimitive?.content == "weather.card")
        }

        // 3. Force-takeover endpoint returns 200 with host status & candidates
        http.newCall(
            authReq(port, "/api/v1/super/host/force-takeover")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertTrue("status" in obj)
            assertTrue("candidates" in obj)
        }
    }

    @Test
    fun customProviderRejectsDuplicateModelsDiscoverRespectsExplicitEmptyHeadersAndSettingsValidatesServePort(): Unit = runBlocking {
        val port = server.start()

        // 1. Duplicate model IDs return 400
        http.newCall(
            authReq(port, "/api/v1/providers/custom")
                .post(
                    """{"id":"dup-prov","name":"Dup","api":"openai-completions","baseUrl":"https://example.invalid/v1","models":[{"id":"m1","name":"One"},{"id":"m1","name":"Two"}]}"""
                        .toRequestBody("application/json".toMediaType()),
                )
                .build(),
        ).execute().use { resp ->
            assertEquals(400, resp.code)
            assertTrue(resp.body.string().contains("Duplicate model ID"))
        }

        // 2. Discover respects explicit empty headers / authHeader=false instead of falling back to stored headers
        var seenCustomHeader: String? = null
        var seenAuthHeader: String? = null
        val stub = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val stubPort = stub.address.port
        try {
            stub.createContext("/v1/models") { ex ->
                seenCustomHeader = ex.requestHeaders.getFirst("X-Stored")
                seenAuthHeader = ex.requestHeaders.getFirst("Authorization")
                val body = """{"data":[{"id":"stub-m1"}]}""".toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            stub.start()

            http.newCall(
                authReq(port, "/api/v1/providers/custom")
                    .post(
                        """{"id":"hdr-prov","name":"Hdr","api":"openai-completions","baseUrl":"http://127.0.0.1:$stubPort/v1","apiKey":"sk-stored","headers":{"X-Stored":"secret"},"authHeader":true,"models":[{"id":"m1","name":"One"}]}"""
                            .toRequestBody("application/json".toMediaType()),
                    )
                    .build(),
            ).execute().use { resp ->
                assertEquals(201, resp.code)
            }

            http.newCall(
                authReq(port, "/api/v1/providers/custom/discover")
                    .post(
                        """{"providerId":"hdr-prov","baseUrl":"http://127.0.0.1:$stubPort/v1","api":"openai-completions","headers":{},"authHeader":false}"""
                            .toRequestBody("application/json".toMediaType()),
                    )
                    .build(),
            ).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            assertEquals(null, seenCustomHeader)
            assertEquals("Bearer sk-stored", seenAuthHeader)
        } finally {
            stub.stop(0)
        }

        // 3. PATCH /v1/settings validates and persists servePort
        http.newCall(
            authReq(port, "/api/v1/settings")
                .patch("""{"servePort":70000}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(400, resp.code)
        }
        http.newCall(
            authReq(port, "/api/v1/settings")
                .patch("""{"servePort":19876}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            assertEquals("19876", obj["servePort"]!!.jsonPrimitive.content)
        }
    }
}
