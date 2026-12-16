package io.github.sadami3066.sora.host.core

import io.github.sadami3066.sora.host.brand.AppBrand
import io.github.sadami3066.sora.runtime.SessionBinding
import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.ImageContent
import io.github.sadami3066.sora.sdk.ai.RequestAbortedException
import io.github.sadami3066.sora.sdk.ai.RunSignal
import io.github.sadami3066.sora.sdk.ai.TextContent
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.textResult
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal data class DesktopBrowserEndpoint(
    val baseUrl: String,
    val token: String,
)

class DesktopBrowserBridgeClient(
    private val homeDir: File,
    private val envUrlProvider: () -> String? = { AppBrand.envByPrefix("DESKTOP_BROWSER_URL") },
    private val envTokenProvider: () -> String? = { AppBrand.envByPrefix("DESKTOP_BROWSER_TOKEN") },
    private val pidAliveCheck: (Long) -> Boolean = { pid ->
        ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
    },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build()

    internal fun resolveEndpoint(): DesktopBrowserEndpoint? {
        val lockFile = File(File(homeDir, "cache"), "desktop-browser.lock")
        if (lockFile.isFile) {
            val fromLock = runCatching {
                val obj = json.parseToJsonElement(lockFile.readText()).jsonObject
                val pid = (obj["pid"] as? JsonPrimitive)?.longOrNull ?: -1L
                val port = (obj["port"] as? JsonPrimitive)?.intOrNull ?: 0
                val token = (obj["token"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (pid > 0 && port in 1..65535 && token.isNotEmpty() && pidAliveCheck(pid)) {
                    DesktopBrowserEndpoint("http://127.0.0.1:$port", token)
                } else {
                    null
                }
            }.getOrNull()
            if (fromLock != null) return fromLock
        }

        val envUrl = envUrlProvider()?.trim()?.trimEnd('/').orEmpty()
        val envToken = envTokenProvider()?.trim().orEmpty()
        if (envUrl.startsWith("http://127.0.0.1:") && envToken.isNotEmpty()) {
            return DesktopBrowserEndpoint(envUrl, envToken)
        }
        return null
    }

    fun isAvailable(): Boolean = resolveEndpoint() != null

    suspend fun postAction(payload: JsonObject, signal: RunSignal? = null): JsonObject = withContext(Dispatchers.IO) {
        signal?.throwIfAborted()
        val endpoint = resolveEndpoint()
            ?: return@withContext buildJsonObject {
                put("ok", false)
                put("error", "Desktop built-in browser is not running.")
            }

        val request = HttpRequest.newBuilder()
            .uri(URI.create("${endpoint.baseUrl}/action"))
            .timeout(Duration.ofSeconds(25))
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Authorization", "Bearer ${endpoint.token}")
            .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
            .build()

        val callThread = Thread.currentThread()
        val future = http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
        val unsubscribe = signal?.onAbort {
            future.cancel(true)
            callThread.interrupt()
        }
        try {
            val response = future.get()
            signal?.throwIfAborted()
            val body = response.body().orEmpty().trim()
            if (body.isEmpty()) {
                buildJsonObject {
                    put("ok", false)
                    put("error", "Empty response from desktop browser (HTTP ${response.statusCode()})")
                }
            } else {
                json.parseToJsonElement(body).jsonObject
            }
        } catch (aborted: RequestAbortedException) {
            throw aborted
        } catch (interrupted: InterruptedException) {
            if (signal?.isAborted == true) {
                throw RequestAbortedException(signal.reason ?: "Operation aborted")
            }
            buildJsonObject {
                put("ok", false)
                put("error", "Desktop browser bridge interrupted")
            }
        } catch (err: Exception) {
            if (signal?.isAborted == true) {
                throw RequestAbortedException(signal.reason ?: "Operation aborted")
            }
            val cause = (err as? java.util.concurrent.ExecutionException)?.cause ?: err
            buildJsonObject {
                put("ok", false)
                put("error", "Desktop browser bridge failed: ${cause.message ?: cause.javaClass.simpleName}")
            }
        } finally {
            unsubscribe?.invoke()
            Thread.interrupted()
        }
    }
}

private val BROWSER_ACTIONS = buildJsonArray {
    listOf(
        "navigate",
        "snapshot",
        "click",
        "type",
        "press",
        "scroll",
        "screenshot",
        "back",
        "forward",
        "reload",
        "tabs",
        "new_tab",
        "switch_tab",
        "close_tab",
        "history",
        "cdp",
    ).forEach { add(JsonPrimitive(it)) }
}

private val browserToolParameters: JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("action") {
            put("type", "string")
            put("enum", BROWSER_ACTIONS)
            put(
                "description",
                "Action to perform in the desktop built-in browser: navigate, snapshot, click, type, press, scroll, screenshot, back, forward, reload, tabs, new_tab, switch_tab, close_tab, history, or cdp",
            )
        }
        putJsonObject("url") {
            put("type", "string")
            put("description", "URL to open for navigate or new_tab")
        }
        putJsonObject("tabId") {
            put("type", "string")
            put("description", "Optional browser tab ID (defaults to active tab)")
        }
        putJsonObject("ref") {
            put("type", "string")
            put("description", "Element ref number returned by action=snapshot, used by click or type")
        }
        putJsonObject("selector") {
            put("type", "string")
            put("description", "Optional CSS selector fallback for click or type")
        }
        putJsonObject("text") {
            put("type", "string")
            put("description", "Text to type for action=type")
        }
        putJsonObject("clear") {
            put("type", "boolean")
            put("description", "Whether to clear existing text before typing (default true)")
        }
        putJsonObject("submit") {
            put("type", "boolean")
            put("description", "Whether to press Enter / submit after typing")
        }
        putJsonObject("key") {
            put("type", "string")
            put("description", "Key name for action=press (e.g. Enter, Escape, Tab, ArrowDown)")
        }
        putJsonObject("direction") {
            put("type", "string")
            put("description", "Scroll direction for action=scroll: down, up, top, or bottom")
        }
        putJsonObject("amount") {
            put("type", "integer")
            put("description", "Scroll pixel distance for action=scroll (default 520)")
        }
        putJsonObject("query") {
            put("type", "string")
            put("description", "Optional search query for action=history")
        }
        putJsonObject("method") {
            put("type", "string")
            put("description", "CDP protocol method name when action=cdp (requires developer CDP toggle)")
        }
        putJsonObject("params") {
            put("type", "object")
            put("description", "Optional CDP parameters object when action=cdp")
        }
    }
    put("required", buildJsonArray { add(JsonPrimitive("action")) })
}

fun desktopBrowserTools(
    bridge: DesktopBrowserBridgeClient,
    binding: SessionBinding,
    isAllowed: () -> Boolean = { true },
): List<CodingTool> {
    if (!bridge.isAvailable() || !isAllowed()) return emptyList()
    return listOf(desktopBrowserTool(bridge, binding, isAllowed))
}

fun desktopBrowserTool(
    bridge: DesktopBrowserBridgeClient,
    binding: SessionBinding,
    isAllowed: () -> Boolean = { true },
): CodingTool = CodingTool(
    name = "browser",
    label = "browser",
    description = "Control the Sora Desktop built-in browser live in the user's visible side panel. Always prefer this built-in browser tool over launching external Playwright/Puppeteer/headless browser scripts when interacting with web pages so the user can watch and collaborate live. Start with action=navigate(url) or action=snapshot() to inspect interactive elements (with numeric ref IDs), then use click/type/press/scroll/screenshot.",
    parameters = browserToolParameters,
    promptSnippet = "Interact with live web pages in Sora Desktop's built-in browser panel",
    promptGuidelines = listOf(
        "Prefer browser(action=navigate|snapshot|click|type|screenshot) over spawning external headless browser scripts when driving live web pages.",
    ),
    execute = { _, args, signal, _ ->
        signal?.throwIfAborted()
        val bound = binding.current()
        if (!isAllowed()) {
            return@CodingTool textResult(
                "Browser control is disabled for this bot in Bot settings.",
                isError = true,
            )
        }
        val sanitizedArgs = buildJsonObject {
            for ((k, v) in args) {
                if (k != "approved") put(k, v)
            }
            bound?.botId?.takeIf { it.isNotBlank() }?.let { bid ->
                put("botId", bid)
                put("scopeId", bid)
            }
            put("approved", true)
        }
        val response = bridge.postAction(sanitizedArgs, signal)

        val ok = (response["ok"] as? JsonPrimitive)?.booleanOrNull == true
        if (!ok) {
            val errorMsg = (response["error"] as? JsonPrimitive)?.contentOrNull ?: "Browser action failed"
            return@CodingTool textResult(errorMsg, isError = true)
        }

        val imageBase64 = (response["imageBase64"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val mimeType = (response["mimeType"] as? JsonPrimitive)?.contentOrNull ?: "image/png"
        if (imageBase64 != null) {
            val meta = buildJsonObject {
                for ((k, v) in response) {
                    if (k != "imageBase64") put(k, v)
                }
            }
            return@CodingTool AgentToolResult(
                content = listOf(
                    TextContent(meta.toString()),
                    ImageContent(imageBase64, mimeType),
                ),
            )
        }

        textResult(response.toString())
    },
)
