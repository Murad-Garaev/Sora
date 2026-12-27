package io.github.sadami3066.sora.host.server

import io.github.sadami3066.sora.data.CustomProviderEntry
import io.github.sadami3066.sora.data.CustomProviderModel
import io.github.sadami3066.sora.data.CustomProviderModelCost
import io.github.sadami3066.sora.data.CustomProviderProtocol
import io.github.sadami3066.sora.data.CustomProviderStore
import io.github.sadami3066.sora.data.ProviderModelDiscovery
import io.github.sadami3066.sora.data.WebSearchSettingsStore
import io.github.sadami3066.sora.host.core.SoraController
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.sdk.ai.auth.oauth.OAuthInteraction
import io.github.sadami3066.sora.sdk.ai.auth.oauth.OAuthSelectOption
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
data class CustomModelCostDto(
    val input: Double = 0.0,
    val output: Double = 0.0,
    val cacheRead: Double = 0.0,
    val cacheWrite: Double = 0.0,
)

@Serializable
data class CustomModelDto(
    val id: String,
    val name: String = "",
    val contextWindow: Long? = null,
    val maxTokens: Long? = null,
    val supportsImages: Boolean = false,
    val reasoning: Boolean = false,
    val thinkingLevels: List<String> = emptyList(),
    val api: String? = null,
    val baseUrl: String? = null,
    val cost: CustomModelCostDto? = null,
    val headers: Map<String, String> = emptyMap(),
    val compat: JsonObject? = null,
)

@Serializable
data class CustomProviderDto(
    val id: String,
    val name: String,
    val api: String,
    val baseUrl: String,
    val keyHint: String? = null,
    val hasApiKey: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val authHeader: Boolean = false,
    val compat: JsonObject? = null,
    val models: List<CustomModelDto> = emptyList(),
)

@Serializable
data class SaveCustomProviderRequest(
    val id: String? = null,
    val name: String,
    val api: String = CustomProviderProtocol.OpenAiCompletions.value,
    val baseUrl: String,
    val apiKey: String = "",
    val clearApiKey: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val authHeader: Boolean = false,
    val compat: JsonObject? = null,
    val models: List<CustomModelDto> = emptyList(),
)

@Serializable
data class DiscoverModelsRequest(
    val providerId: String? = null,
    val baseUrl: String = "",
    val apiKey: String = "",
    val api: String? = null,
    val headers: Map<String, String>? = null,
    val authHeader: Boolean? = null,
)

@Serializable
data class DiscoverModelsResponse(
    val models: List<String> = emptyList(),
    val detailedModels: List<CustomModelDto> = emptyList(),
)

@Serializable
data class OAuthSelectOptionDto(
    val id: String,
    val label: String,
    val description: String? = null,
)

@Serializable
data class OAuthFlowStatusDto(
    val providerId: String,
    val status: String,
    val url: String? = null,
    val instructions: String? = null,
    val message: String? = null,
    val promptLabel: String? = null,
    val promptPlaceholder: String? = null,
    val promptSecret: Boolean = false,
    val options: List<OAuthSelectOptionDto> = emptyList(),
    val error: String? = null,
)

@Serializable
data class OAuthSubmitRequest(
    val value: String,
)

@Serializable
data class WebSearchProviderDto(
    val id: String,
    val name: String,
    val configured: Boolean,
    val keyHint: String? = null,
)

private class ActiveOAuthAttempt(
    val providerId: String,
    var state: OAuthFlowStatusDto,
    var job: Job? = null,
    var pendingInput: CompletableDeferred<String>? = null,
    var updatedAtMs: Long = System.currentTimeMillis(),
)

private class ProviderOAuthSessionRegistry(
    private val controller: SoraController,
    private val serverScope: CoroutineScope,
) {
    private val lock = Any()
    private val attempts = HashMap<String, ActiveOAuthAttempt>()

    private fun evictStaleLocked(now: Long = System.currentTimeMillis()) {
        val it = attempts.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next().value
            val terminal = entry.state.status in TERMINAL_STATUSES
            if (terminal && now - entry.updatedAtMs > TERMINAL_TTL_MS) {
                it.remove()
            }
        }
    }

    private fun updateState(attempt: ActiveOAuthAttempt, transform: (OAuthFlowStatusDto) -> OAuthFlowStatusDto) {
        synchronized(lock) {
            if (attempts[attempt.providerId] !== attempt) return
            attempt.state = transform(attempt.state)
            attempt.updatedAtMs = System.currentTimeMillis()
        }
    }

    fun status(providerId: String): OAuthFlowStatusDto = synchronized(lock) {
        evictStaleLocked()
        attempts[providerId]?.state ?: OAuthFlowStatusDto(providerId = providerId, status = "idle")
    }

    fun start(providerId: String): OAuthFlowStatusDto {
        var prevJob: Job? = null
        var prevInput: CompletableDeferred<String>? = null
        val attempt = synchronized(lock) {
            evictStaleLocked()
            val prev = attempts.remove(providerId)
            prevJob = prev?.job
            prevInput = prev?.pendingInput
            val created = ActiveOAuthAttempt(
                providerId = providerId,
                state = OAuthFlowStatusDto(providerId = providerId, status = "starting"),
            )
            attempts[providerId] = created
            created
        }
        runCatching { prevInput?.cancel() }
        runCatching { prevJob?.cancel() }

        val interaction = object : OAuthInteraction {
            override suspend fun openUrl(url: String, instructions: String?) {
                updateState(attempt) {
                    it.copy(
                        status = "awaiting_browser",
                        url = url,
                        instructions = instructions,
                    )
                }
            }

            override suspend fun showMessage(message: String) {
                updateState(attempt) { it.copy(message = message) }
            }

            override suspend fun prompt(message: String, placeholder: String?, secret: Boolean): String {
                val deferred = CompletableDeferred<String>()
                synchronized(lock) {
                    if (attempts[providerId] !== attempt) throw CancellationException("OAuth flow replaced")
                    attempt.pendingInput = deferred
                    attempt.state = attempt.state.copy(
                        status = "awaiting_prompt",
                        promptLabel = message,
                        promptPlaceholder = placeholder,
                        promptSecret = secret,
                        options = emptyList(),
                    )
                    attempt.updatedAtMs = System.currentTimeMillis()
                }
                return try {
                    withTimeout(PROMPT_TIMEOUT_MS) { deferred.await() }
                } finally {
                    synchronized(lock) {
                        if (attempt.pendingInput === deferred) attempt.pendingInput = null
                    }
                }
            }

            override suspend fun select(message: String, options: List<OAuthSelectOption>): String {
                val deferred = CompletableDeferred<String>()
                synchronized(lock) {
                    if (attempts[providerId] !== attempt) throw CancellationException("OAuth flow replaced")
                    attempt.pendingInput = deferred
                    attempt.state = attempt.state.copy(
                        status = "awaiting_select",
                        promptLabel = message,
                        options = options.map { OAuthSelectOptionDto(id = it.id, label = it.label, description = it.description) },
                    )
                    attempt.updatedAtMs = System.currentTimeMillis()
                }
                return try {
                    withTimeout(PROMPT_TIMEOUT_MS) { deferred.await() }
                } finally {
                    synchronized(lock) {
                        if (attempt.pendingInput === deferred) attempt.pendingInput = null
                    }
                }
            }
        }

        val job = serverScope.launch {
            try {
                val result = controller.providerOAuthService.login(providerId, interaction)
                result.fold(
                    onSuccess = {
                        runCatching {
                            controller.reloadAll(preferredProviderId = providerId)
                        }
                        updateState(attempt) {
                            OAuthFlowStatusDto(providerId = providerId, status = "completed")
                        }
                    },
                    onFailure = { err ->
                        when (err) {
                            is TimeoutCancellationException -> updateState(attempt) {
                                OAuthFlowStatusDto(
                                    providerId = providerId,
                                    status = "failed",
                                    error = "OAuth login timed out waiting for confirmation.",
                                )
                            }
                            is CancellationException -> updateState(attempt) {
                                OAuthFlowStatusDto(providerId = providerId, status = "cancelled")
                            }
                            else -> updateState(attempt) {
                                OAuthFlowStatusDto(
                                    providerId = providerId,
                                    status = "failed",
                                    error = err.message ?: "OAuth login failed",
                                )
                            }
                        }
                    },
                )
            } catch (err: TimeoutCancellationException) {
                updateState(attempt) {
                    OAuthFlowStatusDto(
                        providerId = providerId,
                        status = "failed",
                        error = "OAuth login timed out waiting for confirmation.",
                    )
                }
            } catch (cancelled: CancellationException) {
                updateState(attempt) {
                    OAuthFlowStatusDto(providerId = providerId, status = "cancelled")
                }
                throw cancelled
            }
        }
        synchronized(lock) {
            if (attempts[providerId] === attempt) {
                attempt.job = job
            } else {
                job.cancel()
            }
            return attempt.state
        }
    }

    fun submit(providerId: String, value: String): Boolean {
        val deferred = synchronized(lock) {
            val attempt = attempts[providerId] ?: return false
            val pending = attempt.pendingInput ?: return false
            attempt.pendingInput = null
            attempt.state = attempt.state.copy(status = "working", promptLabel = null, options = emptyList())
            attempt.updatedAtMs = System.currentTimeMillis()
            pending
        }
        return deferred.complete(value)
    }

    fun cancel(providerId: String) {
        val prev = synchronized(lock) { attempts.remove(providerId) } ?: return
        runCatching { prev.pendingInput?.cancel() }
        runCatching { prev.job?.cancel() }
    }

    private companion object {
        const val PROMPT_TIMEOUT_MS = 10L * 60_000L
        const val TERMINAL_TTL_MS = 10L * 60_000L
        val TERMINAL_STATUSES = setOf("completed", "failed", "cancelled")
    }
}

private val CUSTOM_PROVIDER_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")

private object SafeDiscoverDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = Dns.SYSTEM.lookup(hostname)
        for (addr in addresses) {
            if (addr.isLinkLocalAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) {
                throw UnknownHostException("Blocked address for host '$hostname'")
            }
        }
        return addresses
    }
}

internal fun Route.installProviderExtensionRoutes(
    controller: SoraController,
    serverScope: CoroutineScope,
) {
    val oauthSessions = ProviderOAuthSessionRegistry(controller, serverScope)
    val discoverClient = controller.sharedHttpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(SafeDiscoverDns)
        .build()

    get("/v1/providers/custom") {
        val list = controller.customProviderStore.entries.value.map { it.toDto() }
        call.respond(list)
    }

    post("/v1/providers/custom") {
        val req = call.receive<SaveCustomProviderRequest>()
        val id = req.id?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: CustomProviderStore.newId()
        if (!CUSTOM_PROVIDER_ID_REGEX.matches(id)) {
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("Invalid custom provider ID '$id'. Use lowercase letters, digits, '.', '_' or '-'."),
            )
            return@post
        }
        val builtInIds = controller.providerCatalog.summaries
            .map { it.id.lowercase() }
            .toSet() - controller.customProviderStore.entries.value.map { it.id.lowercase() }.toSet()
        if (id in builtInIds) {
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("Provider ID '$id' conflicts with a built-in provider."),
            )
            return@post
        }
        if (controller.customProviderStore.entries.value.any { it.id.equals(id, ignoreCase = true) }) {
            call.respond(
                HttpStatusCode.Conflict,
                ApiErrorResponse("Custom provider '$id' already exists."),
            )
            return@post
        }
        findDuplicateModelId(req.models)?.let { dupId ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("Duplicate model ID '$dupId'."),
            )
            return@post
        }
        val entry = buildCustomProviderEntry(id = id, req = req, existingKey = null)
        if (entry == null) {
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("Invalid custom provider: name, http(s) baseUrl, protocol, and at least one model are required."),
            )
            return@post
        }
        controller.customProviderStore.saveEntry(entry)
        controller.reloadAll(preferredProviderId = entry.id)
        call.respond(HttpStatusCode.Created, entry.toDto())
    }

    put("/v1/providers/custom/{id}") {
        val id = call.parameters["id"].orEmpty().trim()
        val existing = controller.customProviderStore.entries.value.firstOrNull { it.id == id }
        if (existing == null) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Custom provider not found: $id"))
            return@put
        }
        val req = call.receive<SaveCustomProviderRequest>()
        findDuplicateModelId(req.models)?.let { dupId ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("Duplicate model ID '$dupId'."),
            )
            return@put
        }
        val entry = buildCustomProviderEntry(id = id, req = req, existingKey = existing.apiKey)
        if (entry == null) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Invalid custom provider configuration."))
            return@put
        }
        controller.customProviderStore.saveEntry(entry)
        controller.reloadAll()
        call.respond(entry.toDto())
    }

    delete("/v1/providers/custom/{id}") {
        val id = call.parameters["id"].orEmpty().trim()
        if (id.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Provider ID is required"))
            return@delete
        }
        controller.customProviderStore.delete(id)
        controller.reloadAll()
        call.respond(HealthResponse(ok = true))
    }

    post("/v1/providers/custom/discover") {
        val req = call.receive<DiscoverModelsRequest>()
        val existing = req.providerId?.trim()?.takeIf { it.isNotEmpty() }?.let { pid ->
            controller.customProviderStore.entries.value.firstOrNull { it.id == pid }
        }
        val effectiveBaseUrl = req.baseUrl.trim().ifEmpty { existing?.baseUrl.orEmpty() }
        if (effectiveBaseUrl.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Base URL is required"))
            return@post
        }
        val effectiveApi = req.api?.trim()?.takeIf { it.isNotEmpty() }
            ?: existing?.api
            ?: CustomProviderProtocol.OpenAiCompletions.value
        val effectiveKey = req.apiKey.trim().ifEmpty { existing?.apiKey.orEmpty() }
        val effectiveHeaders = req.headers ?: existing?.headers.orEmpty()
        val effectiveAuthHeader = req.authHeader ?: existing?.authHeader ?: false
        val res = ProviderModelDiscovery.fetch(
            baseUrl = effectiveBaseUrl,
            apiKey = effectiveKey,
            protocol = effectiveApi,
            headers = effectiveHeaders,
            authHeader = effectiveAuthHeader,
            httpClient = discoverClient,
        )
        res.fold(
            onSuccess = { discovered ->
                val detailed = discovered.map { m ->
                    val isReasoning = m.reasoning == true
                    CustomModelDto(
                        id = m.id,
                        name = m.name?.takeIf { it.isNotBlank() } ?: m.id,
                        contextWindow = m.contextWindow,
                        maxTokens = m.maxTokens,
                        supportsImages = m.supportsImages == true,
                        reasoning = isReasoning,
                        thinkingLevels = if (isReasoning) listOf("OFF", "LOW", "MEDIUM", "HIGH") else emptyList(),
                        cost = m.cost?.let {
                            CustomModelCostDto(
                                input = it.input,
                                output = it.output,
                                cacheRead = it.cacheRead,
                                cacheWrite = it.cacheWrite,
                            )
                        },
                    )
                }
                call.respond(
                    DiscoverModelsResponse(
                        models = detailed.map { it.id },
                        detailedModels = detailed,
                    ),
                )
            },
            onFailure = { err ->
                val status = if (err is IllegalArgumentException) HttpStatusCode.BadRequest else HttpStatusCode.BadGateway
                call.respond(status, ApiErrorResponse(err.message ?: "Failed to discover models"))
            },
        )
    }

    // ── Built-in Provider OAuth ──────────────────────────────────────────────
    post("/v1/providers/{providerId}/oauth/start") {
        val providerId = call.parameters["providerId"].orEmpty().trim()
        if (!controller.providerOAuthService.supports(providerId)) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Provider $providerId does not support OAuth"))
            return@post
        }
        call.respond(oauthSessions.start(providerId))
    }

    get("/v1/providers/{providerId}/oauth/status") {
        val providerId = call.parameters["providerId"].orEmpty().trim()
        call.respond(oauthSessions.status(providerId))
    }

    post("/v1/providers/{providerId}/oauth/submit") {
        val providerId = call.parameters["providerId"].orEmpty().trim()
        val req = call.receive<OAuthSubmitRequest>()
        if (!oauthSessions.submit(providerId, req.value)) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("No active OAuth prompt for $providerId"))
            return@post
        }
        call.respond(oauthSessions.status(providerId))
    }

    post("/v1/providers/{providerId}/oauth/cancel") {
        val providerId = call.parameters["providerId"].orEmpty().trim()
        oauthSessions.cancel(providerId)
        call.respond(HealthResponse(ok = true))
    }

    delete("/v1/providers/{providerId}/oauth") {
        val providerId = call.parameters["providerId"].orEmpty().trim()
        oauthSessions.cancel(providerId)
        controller.providerOAuthService.logout(providerId)
        controller.reloadAll()
        call.respond(HealthResponse(ok = true))
    }

    // ── Web Search API Keys ──────────────────────────────────────────────────
    get("/v1/web-search") {
        val saved = runCatching { controller.webSearchSettings.readAll() }.getOrDefault(emptyMap())
        val items = listOf(
            WebSearchSettingsStore.EXA to "Exa",
            WebSearchSettingsStore.TAVILY to "Tavily",
            WebSearchSettingsStore.BRAVE to "Brave Search",
            WebSearchSettingsStore.SERPER to "Serper",
        ).map { (id, label) ->
            val key = saved[id]
            WebSearchProviderDto(
                id = id,
                name = label,
                configured = !key.isNullOrBlank(),
                keyHint = maskApiKey(key),
            )
        }
        call.respond(items)
    }

    put("/v1/web-search/{providerId}") {
        val providerId = call.parameters["providerId"].orEmpty().trim().lowercase()
        val req = call.receive<SaveProviderKeyRequest>()
        if (providerId !in WebSearchSettingsStore.providers || req.apiKey.isBlank()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Invalid web search provider or empty API key"))
            return@put
        }
        controller.webSearchSettings.save(providerId, req.apiKey.trim())
        call.respond(HealthResponse(ok = true))
    }

    delete("/v1/web-search/{providerId}") {
        val providerId = call.parameters["providerId"].orEmpty().trim().lowercase()
        if (providerId !in WebSearchSettingsStore.providers) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Invalid web search provider"))
            return@delete
        }
        controller.webSearchSettings.save(providerId, null)
        call.respond(HealthResponse(ok = true))
    }
}

private fun CustomProviderEntry.toDto(): CustomProviderDto = CustomProviderDto(
    id = id,
    name = name,
    api = api,
    baseUrl = baseUrl,
    keyHint = maskApiKey(apiKey.takeIf { it.isNotBlank() }),
    hasApiKey = apiKey.isNotBlank(),
    headers = headers,
    authHeader = authHeader,
    compat = compat,
    models = models.map { m ->
        CustomModelDto(
            id = m.id,
            name = m.name,
            contextWindow = m.contextWindow,
            maxTokens = m.maxTokens,
            supportsImages = m.supportsImages,
            reasoning = m.reasoning,
            thinkingLevels = m.thinkingLevels.map { it.name },
            api = m.api,
            baseUrl = m.baseUrl,
            cost = m.cost?.takeIf { !it.isZero() }?.let {
                CustomModelCostDto(
                    input = it.input,
                    output = it.output,
                    cacheRead = it.cacheRead,
                    cacheWrite = it.cacheWrite,
                )
            },
            headers = m.headers,
            compat = m.compat,
        )
    },
)

private fun buildCustomProviderEntry(
    id: String,
    req: SaveCustomProviderRequest,
    existingKey: String?,
): CustomProviderEntry? {
    val cleanName = req.name.trim()
    val cleanApi = req.api.trim()
    val cleanUrl = req.baseUrl.trim()
    val cleanKey = when {
        req.clearApiKey -> ""
        req.apiKey.trim().isNotEmpty() -> req.apiKey.trim()
        else -> existingKey.orEmpty().trim()
    }
    if (!CUSTOM_PROVIDER_ID_REGEX.matches(id)) return null
    if (cleanName.isEmpty() || !CustomProviderProtocol.isSupportedApi(cleanApi)) return null
    val parsedUrl = cleanUrl.toHttpUrlOrNull() ?: return null
    if (parsedUrl.scheme != "http" && parsedUrl.scheme != "https") return null
    val models = req.models.mapNotNull { m ->
        val mid = m.id.trim()
        if (mid.isEmpty()) return@mapNotNull null
        val modelApi = m.api?.trim()?.takeIf { it.isNotEmpty() }
        if (modelApi != null && !CustomProviderProtocol.isSupportedApi(modelApi)) return null
        val modelBaseUrl = m.baseUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (modelBaseUrl != null) {
            val parsedModelUrl = modelBaseUrl.toHttpUrlOrNull() ?: return null
            if (parsedModelUrl.scheme != "http" && parsedModelUrl.scheme != "https") return null
        }
        val levels = m.thinkingLevels.mapNotNull { raw ->
            ThinkingLevel.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
        }.toSet()
        val effectiveLevels = if (m.reasoning && levels.isEmpty()) {
            setOf(ThinkingLevel.OFF, ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH)
        } else {
            levels
        }
        val cost = m.cost?.let { c ->
            CustomProviderModelCost(
                input = if (c.input.isFinite() && c.input > 0.0) c.input else 0.0,
                output = if (c.output.isFinite() && c.output > 0.0) c.output else 0.0,
                cacheRead = if (c.cacheRead.isFinite() && c.cacheRead > 0.0) c.cacheRead else 0.0,
                cacheWrite = if (c.cacheWrite.isFinite() && c.cacheWrite > 0.0) c.cacheWrite else 0.0,
            ).takeIf { !it.isZero() }
        }
        val modelHeaders = sanitizeRequestHeaders(m.headers)
        CustomProviderModel(
            id = mid,
            name = m.name.trim().ifBlank { mid },
            contextWindow = m.contextWindow?.takeIf { it > 0 },
            maxTokens = m.maxTokens?.takeIf { it > 0 },
            supportsImages = m.supportsImages,
            reasoning = m.reasoning && effectiveLevels.isNotEmpty(),
            thinkingLevels = if (m.reasoning) effectiveLevels else emptySet(),
            api = modelApi,
            baseUrl = modelBaseUrl,
            cost = cost,
            headers = modelHeaders,
            compat = m.compat?.takeIf { it.isNotEmpty() },
        )
    }
    if (models.isEmpty()) return null
    return CustomProviderEntry(
        id = id,
        name = cleanName,
        api = cleanApi,
        baseUrl = cleanUrl,
        apiKey = cleanKey,
        models = models,
        headers = sanitizeRequestHeaders(req.headers),
        authHeader = req.authHeader,
        compat = req.compat?.takeIf { it.isNotEmpty() },
    )
}

private fun findDuplicateModelId(models: List<CustomModelDto>): String? {
    val seen = HashSet<String>()
    for (m in models) {
        val mid = m.id.trim()
        if (mid.isNotEmpty() && !seen.add(mid)) return mid
    }
    return null
}

private fun sanitizeRequestHeaders(raw: Map<String, String>): Map<String, String> {
    if (raw.isEmpty()) return emptyMap()
    val out = LinkedHashMap<String, String>()
    raw.forEach { (k, v) ->
        val ck = k.trim()
        val cv = v.trim()
        if (ck.isNotEmpty() && cv.isNotEmpty()) out[ck] = cv
    }
    return out
}
