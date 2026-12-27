package io.github.sadami3066.sora.data

import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.sdk.ai.ModelInputModality
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CustomProviderStoreAndDiscoveryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file: File
        get() = File(folder.root, "models.json")

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun preservesUnmanagedProvidersAndUnknownKeysLosslessly() = runTest {
        file.writeText(
            """
            {
              "customRootFlag": true,
              "providers": {
                "openai": {
                  "baseUrl": "https://proxy.example.com/v1",
                  "modelOverrides": {
                    "gpt-5": {"contextWindow": 256000}
                  }
                },
                "custom-keep": {
                  "name": "Keep Me",
                  "api": "openai-completions",
                  "baseUrl": "https://keep.example.com/v1",
                  "apiKey": "sk-keep",
                  "oauth": "custom-oauth",
                  "models": [
                    {
                      "id": "m1",
                      "name": "Model 1",
                      "promptCache": {"ttl": 300},
                      "cost": {
                        "input": 1.0,
                        "output": 2.0,
                        "cacheRead": 0.1,
                        "cacheWrite": 0.2,
                        "tiers": [{"inputTokensAbove": 100000, "input": 2.0, "output": 4.0, "cacheRead": 0.2, "cacheWrite": 0.4}]
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        )

        val store = CustomProviderStore(file)
        val loaded = store.entries.value.single()
        assertEquals("custom-keep", loaded.id)
        assertEquals(CustomProviderModelCost(1.0, 2.0, 0.1, 0.2), loaded.models.single().cost)

        // Updating managed entry preserves root key, unmanaged builtin override, unknown provider key, and model tiers/promptCache
        store.saveEntry(loaded.copy(name = "Keep Me Updated", models = listOf(loaded.models.single().copy(supportsImages = true))))
        val afterUpdate = json.parseToJsonElement(file.readText()).jsonObject
        assertTrue(afterUpdate["customRootFlag"]!!.jsonPrimitive.boolean)
        val providers = afterUpdate["providers"]!!.jsonObject
        assertTrue("openai" in providers)
        val keepObj = providers["custom-keep"]!!.jsonObject
        assertEquals("Keep Me Updated", keepObj["name"]!!.jsonPrimitive.content)
        assertEquals("custom-oauth", keepObj["oauth"]!!.jsonPrimitive.content)
        val m1 = keepObj["models"]!!.jsonArray.single().jsonObject
        assertTrue(m1["promptCache"]!!.jsonObject.containsKey("ttl"))
        assertTrue(m1["cost"]!!.jsonObject.containsKey("tiers"))

        // Adding another entry and deleting it leaves unmanaged entry untouched
        store.saveEntry(
            CustomProviderEntry(
                id = "custom-temp",
                name = "Temp",
                api = CustomProviderProtocol.GoogleGenerativeAi.value,
                baseUrl = "https://generativelanguage.googleapis.com/v1beta",
                apiKey = "",
                models = listOf(CustomProviderModel(id = "gemini-2.5-pro", name = "Gemini 2.5 Pro")),
            ),
        )
        store.delete("custom-temp")
        val afterDelete = json.parseToJsonElement(file.readText()).jsonObject["providers"]!!.jsonObject
        assertTrue("openai" in afterDelete)
        assertTrue("custom-keep" in afterDelete)
        assertFalse("custom-temp" in afterDelete)
    }

    @Test
    fun supportsKeylessProviderAndSuppressesAuthHeaderWhenKeyBlank() = runTest {
        val entry = CustomProviderEntry(
            id = "custom-local",
            name = "Ollama Local",
            api = CustomProviderProtocol.OpenAiCompletions.value,
            baseUrl = "http://127.0.0.1:11434/v1",
            apiKey = "",
            headers = mapOf("X-Local-App" to "Sora"),
            authHeader = true,
            compat = buildJsonObject { put("supportsDeveloperRole", false) },
            models = listOf(
                CustomProviderModel(
                    id = "qwen3-coder",
                    name = "Qwen3 Coder",
                    contextWindow = 65_536,
                    maxTokens = 8_192,
                    supportsImages = false,
                    reasoning = true,
                    thinkingLevels = setOf(ThinkingLevel.OFF, ThinkingLevel.HIGH),
                    api = CustomProviderProtocol.MistralConversations.value,
                    baseUrl = "http://127.0.0.1:11434/alt/v1",
                    cost = CustomProviderModelCost(input = 0.5, output = 1.5, cacheRead = 0.1, cacheWrite = 0.2),
                    headers = mapOf("X-Model-Header" to "1"),
                    compat = buildJsonObject { put("thinkingFormat", "qwen") },
                ),
            ),
        )

        val store = CustomProviderStore(file)
        store.saveEntry(entry)

        val rawText = file.readText()
        val rawProvider = json.parseToJsonElement(rawText).jsonObject["providers"]!!.jsonObject["custom-local"]!!.jsonObject
        assertEquals("", rawProvider["apiKey"]!!.jsonPrimitive.content)

        val reloaded = CustomProviderStore(file).entries.value.single()
        assertEquals("", reloaded.apiKey)
        assertEquals(mapOf("X-Local-App" to "Sora"), reloaded.headers)
        assertTrue(reloaded.authHeader)
        assertEquals(false, reloaded.compat?.get("supportsDeveloperRole")?.jsonPrimitive?.boolean)
        val m = reloaded.models.single()
        assertEquals("mistral-conversations", m.api)
        assertEquals("http://127.0.0.1:11434/alt/v1", m.baseUrl)
        assertEquals(0.5, m.cost!!.input, 0.0001)
        assertEquals(mapOf("X-Model-Header" to "1"), m.headers)
        assertEquals("qwen", m.compat?.get("thinkingFormat")?.jsonPrimitive?.content)

        val sdkConfig = reloaded.toProviderConfig()
        assertEquals("", sdkConfig.apiKey)
        assertFalse(sdkConfig.authHeader)
        assertEquals(mapOf("X-Local-App" to "Sora"), sdkConfig.headers)
        assertEquals(listOf(ModelInputModality.Text), sdkConfig.models.single().input)
        assertEquals(1.5, sdkConfig.models.single().cost!!.output, 0.0001)
        assertEquals("mistral-conversations", sdkConfig.models.single().api)
        assertEquals("http://127.0.0.1:11434/alt/v1", sdkConfig.models.single().baseUrl)
        assertEquals("qwen", (sdkConfig.models.single().compat as JsonObject)["thinkingFormat"]?.jsonPrimitive?.content)
    }

    @Test
    fun discoveryHandlesMultipleFormatsReasoningHeuristicAndPricing() {
        assertEquals("https://api.example.com/v1/models", ProviderModelDiscovery.buildModelsUrl("https://api.example.com/v1"))
        assertEquals("https://api.example.com/v1/models", ProviderModelDiscovery.buildModelsUrl("https://api.example.com/v1/models/"))

        val openRouterBody = """
            {
              "data": [
                {
                  "id": "openai/o3-mini",
                  "name": "OpenAI o3-mini",
                  "context_length": 200000,
                  "top_provider": {"max_completion_tokens": 100000},
                  "architecture": {"input_modalities": ["text", "image"]},
                  "supported_parameters": ["tools", "reasoning"],
                  "pricing": {"prompt": "0.0000011", "completion": "0.0000044", "input_cache_read": "0.00000055"}
                },
                {
                  "id": "vendor/pro1-chat",
                  "name": "Pro1 Chat",
                  "supported_parameters": ["tools"]
                },
                {
                  "id": "coder1-base"
                },
                {
                  "id": "deepseek-r1"
                }
              ]
            }
        """.trimIndent()
        val parsed = ProviderModelDiscovery.parseModels(openRouterBody).associateBy { it.id }
        val o3 = parsed.getValue("openai/o3-mini")
        assertEquals(200_000L, o3.contextWindow)
        assertEquals(100_000L, o3.maxTokens)
        assertEquals(true, o3.supportsImages)
        assertEquals(true, o3.reasoning)
        val cost = checkNotNull(o3.cost)
        assertEquals(1.1, cost.input, 0.0001)
        assertEquals(4.4, cost.output, 0.0001)
        assertEquals(0.55, cost.cacheRead, 0.0001)

        assertNull(parsed.getValue("vendor/pro1-chat").reasoning)
        assertNull(parsed.getValue("coder1-base").reasoning)
        assertEquals(true, parsed.getValue("deepseek-r1").reasoning)

        val geminiBody = """
            {
              "models": [
                {
                  "name": "models/gemini-2.5-pro",
                  "displayName": "Gemini 2.5 Pro",
                  "inputTokenLimit": 1048576,
                  "outputTokenLimit": 65536
                }
              ]
            }
        """.trimIndent()
        val gemini = ProviderModelDiscovery.parseModels(geminiBody).single()
        assertEquals("gemini-2.5-pro", gemini.id)
        assertEquals("Gemini 2.5 Pro", gemini.name)
        assertEquals(1_048_576L, gemini.contextWindow)
        assertEquals(65_536L, gemini.maxTokens)

        val rawListBody = """["plain-alpha", {"id": "plain-beta", "capabilities": {"thinking": true, "vision": true}}]"""
        val rawList = ProviderModelDiscovery.parseModels(rawListBody).associateBy { it.id }
        assertNull(rawList.getValue("plain-alpha").reasoning)
        assertEquals(true, rawList.getValue("plain-beta").reasoning)
        assertEquals(true, rawList.getValue("plain-beta").supportsImages)

        val merged = mergeDiscoveredModels(
            existing = listOf("openai/o3-mini", "manual-only"),
            discovered = parsed.values.toList(),
            idOf = { it },
            create = { "new:${it.id}" },
        )
        assertTrue(merged.contains("openai/o3-mini"))
        assertTrue(merged.contains("manual-only"))
        assertTrue(merged.contains("new:deepseek-r1"))
    }

    @Test
    fun deduplicatesDuplicateModelIdsPreservingFirstOccurrence() = runTest {
        val store = CustomProviderStore(file)
        store.saveEntry(
            CustomProviderEntry(
                id = "custom-dup",
                name = "Dup",
                api = CustomProviderProtocol.OpenAiCompletions.value,
                baseUrl = "https://example.com/v1",
                apiKey = "",
                models = listOf(
                    CustomProviderModel(id = "m1", name = "First"),
                    CustomProviderModel(id = "m2", name = "Second"),
                    CustomProviderModel(id = "m1", name = "Duplicate"),
                ),
            ),
        )
        val saved = store.entries.value.single()
        assertEquals(listOf("m1", "m2"), saved.models.map { it.id })
        assertEquals("First", saved.models.first().name)
    }

    @Test
    fun discoveryFollowsSameHostRedirectAndBlocksCrossHostOrPortChange() = runTest {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        try {
            server.createContext("/same-host/v1/models") { ex ->
                ex.responseHeaders.add("Location", "/target/v1/models")
                ex.sendResponseHeaders(301, -1)
                ex.close()
            }
            server.createContext("/target/v1/models") { ex ->
                val body = """{"data":[{"id":"redir-ok"}]}""".toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/cross-host/v1/models") { ex ->
                ex.responseHeaders.add("Location", "http://localhost:$port/target/v1/models")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.createContext("/port-change/v1/models") { ex ->
                ex.responseHeaders.add("Location", "http://127.0.0.1:${port + 1}/target/v1/models")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.start()

            val ok = ProviderModelDiscovery.fetch(
                baseUrl = "http://127.0.0.1:$port/same-host/v1",
                apiKey = "sk-test",
                protocol = CustomProviderProtocol.OpenAiCompletions,
            )
            assertTrue("Expected same-host redirect to succeed: $ok", ok.isSuccess)
            assertEquals(listOf("redir-ok"), ok.getOrThrow().map { it.id })

            val crossHost = ProviderModelDiscovery.fetch(
                baseUrl = "http://127.0.0.1:$port/cross-host/v1",
                apiKey = "sk-test",
                protocol = CustomProviderProtocol.OpenAiCompletions,
            )
            assertTrue(crossHost.isFailure)
            assertTrue(crossHost.exceptionOrNull()?.message?.contains("redirect", ignoreCase = true) == true)

            val portChange = ProviderModelDiscovery.fetch(
                baseUrl = "http://127.0.0.1:$port/port-change/v1",
                apiKey = "sk-test",
                protocol = CustomProviderProtocol.OpenAiCompletions,
            )
            assertTrue(portChange.isFailure)
            assertTrue(portChange.exceptionOrNull()?.message?.contains("redirect", ignoreCase = true) == true)
        } finally {
            server.stop(0)
        }
    }
}
