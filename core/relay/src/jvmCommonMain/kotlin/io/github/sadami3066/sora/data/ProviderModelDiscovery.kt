package io.github.sadami3066.sora.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.round
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer

data class DiscoveredModel(
    val id: String,
    val name: String? = null,
    val contextWindow: Long? = null,
    val maxTokens: Long? = null,
    val supportsImages: Boolean? = null,
    val reasoning: Boolean? = null,
    val cost: CustomProviderModelCost? = null,
)

private val CONTEXT_FIELDS = listOf(
    "context_window",
    "context_length",
    "contextWindow",
    "inputTokenLimit",
    "input_token_limit",
    "max_context_length",
)

private val MAX_TOKENS_FIELDS = listOf(
    "max_output_tokens",
    "max_completion_tokens",
    "outputTokenLimit",
    "output_token_limit",
    "maxTokens",
    "max_tokens",
)

private val REASONING_ID_REGEX = Regex(
    """(^|[-_/.:])(o1|o3|o4|r1|qwq|reasoner|thinking)($|[-_/.:])""",
    RegexOption.IGNORE_CASE,
)

private val discoveryJson = Json { ignoreUnknownKeys = true }

fun <T> mergeDiscoveredModels(
    existing: List<T>,
    discovered: List<DiscoveredModel>,
    idOf: (T) -> String,
    create: (DiscoveredModel) -> T,
): List<T> {
    val remaining = existing.toMutableList()
    val merged = ArrayList<T>(existing.size + discovered.size)
    val seen = HashSet<String>()
    discovered.forEach { model ->
        val id = model.id.trim()
        if (id.isEmpty() || !seen.add(id)) return@forEach
        val kept = remaining.firstOrNull { item -> idOf(item).trim() == id }
        if (kept != null) {
            remaining.remove(kept)
            merged += kept
        } else {
            merged += create(model)
        }
    }
    merged += remaining
    return merged
}

object ProviderModelDiscovery {
    const val MAX_RESPONSE_BYTES = 2L * 1024L * 1024L
    const val MAX_REDIRECTS = 3

    private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun buildModelsUrl(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/')
        return if (clean.endsWith("/models", ignoreCase = true)) clean else "$clean/models"
    }

    suspend fun fetch(
        baseUrl: String,
        apiKey: String,
        protocol: CustomProviderProtocol,
        headers: Map<String, String> = emptyMap(),
        authHeader: Boolean = false,
        httpClient: OkHttpClient? = null,
    ): Result<List<DiscoveredModel>> = fetch(
        baseUrl = baseUrl,
        apiKey = apiKey,
        protocol = protocol.value,
        headers = headers,
        authHeader = authHeader,
        httpClient = httpClient,
    )

    suspend fun fetch(
        baseUrl: String,
        apiKey: String,
        protocol: String,
        headers: Map<String, String> = emptyMap(),
        authHeader: Boolean = false,
        httpClient: OkHttpClient? = null,
    ): Result<List<DiscoveredModel>> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = buildModelsUrl(baseUrl)
            val parsedUrl = endpoint.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid http(s) base URL")
            if ((parsedUrl.scheme != "http" && parsedUrl.scheme != "https") ||
                parsedUrl.username.isNotEmpty() ||
                parsedUrl.password.isNotEmpty()
            ) {
                throw IllegalArgumentException("Invalid http(s) base URL")
            }

            var currentUrl = parsedUrl
            val client = httpClient ?: defaultClient
            var redirects = 0
            while (true) {
                val builder = Request.Builder()
                    .url(currentUrl)
                    .get()
                    .header("Accept", "application/json")

                val appliedHeaderNames = HashSet<String>()
                headers.forEach { (rawKey, rawVal) ->
                    val k = rawKey.trim()
                    val v = rawVal.trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        builder.header(k, v)
                        appliedHeaderNames.add(k.lowercase())
                    }
                }

                val cleanKey = apiKey.trim()
                if (cleanKey.isNotEmpty()) {
                    when {
                        authHeader -> {
                            if ("authorization" !in appliedHeaderNames) {
                                builder.header("Authorization", "Bearer $cleanKey")
                            }
                        }
                        protocol == CustomProviderProtocol.AnthropicMessages.value -> {
                            if ("x-api-key" !in appliedHeaderNames) {
                                builder.header("x-api-key", cleanKey)
                            }
                            if ("anthropic-version" !in appliedHeaderNames) {
                                builder.header("anthropic-version", "2023-06-01")
                            }
                        }
                        protocol == CustomProviderProtocol.GoogleGenerativeAi.value -> {
                            if ("x-goog-api-key" !in appliedHeaderNames) {
                                builder.header("x-goog-api-key", cleanKey)
                            }
                        }
                        else -> {
                            if ("authorization" !in appliedHeaderNames) {
                                builder.header("Authorization", "Bearer $cleanKey")
                            }
                        }
                    }
                }

                var redirectTarget: okhttp3.HttpUrl? = null
                val models: List<DiscoveredModel>? = client.newCall(builder.build()).execute().use { resp ->
                    if (resp.code in REDIRECT_STATUS_CODES) {
                        val location = resp.header("Location")?.trim().orEmpty()
                        if (location.isEmpty()) {
                            throw IOException("HTTP ${resp.code} redirect without Location header")
                        }
                        if (redirects >= MAX_REDIRECTS) {
                            throw IOException("Too many redirects (>$MAX_REDIRECTS)")
                        }
                        val nextUrl = currentUrl.resolve(location)
                            ?: throw IOException("Blocked unsafe redirect to '$location'")
                        val portAllowed = nextUrl.port == currentUrl.port ||
                            (currentUrl.scheme == "http" && currentUrl.port == 80 && nextUrl.scheme == "https" && nextUrl.port == 443)
                        if ((nextUrl.scheme != "http" && nextUrl.scheme != "https") ||
                            (currentUrl.scheme == "https" && nextUrl.scheme == "http") ||
                            !nextUrl.host.equals(currentUrl.host, ignoreCase = true) ||
                            nextUrl.username.isNotEmpty() ||
                            nextUrl.password.isNotEmpty() ||
                            !portAllowed
                        ) {
                            throw IOException("Blocked unsafe redirect to '${nextUrl.host}'")
                        }
                        redirectTarget = nextUrl
                        return@use null
                    }
                    val source = resp.body.source()
                    val capped = Buffer()
                    var total = 0L
                    while (true) {
                        val read = source.read(capped, 8192L)
                        if (read < 0L) break
                        total += read
                        if (total > MAX_RESPONSE_BYTES) {
                            throw IOException("Models response exceeded 2 MB limit")
                        }
                    }
                    val raw = capped.readUtf8()
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code} from ${currentUrl.host}${raw.take(160).trim().let { if (it.isNotEmpty()) ": $it" else "" }}")
                    }
                    parseModels(raw)
                }
                if (redirectTarget != null) {
                    redirects += 1
                    currentUrl = redirectTarget
                    continue
                }
                return@runCatching models.orEmpty()
            }
            @Suppress("UNREACHABLE_CODE")
            emptyList()
        }
    }

    fun parseModels(body: String): List<DiscoveredModel> = runCatching {
        val parsed = discoveryJson.parseToJsonElement(body)
        val arr = when (parsed) {
            is JsonObject -> (parsed["data"] as? JsonArray) ?: (parsed["models"] as? JsonArray)
            is JsonArray -> parsed
            else -> null
        } ?: return@runCatching emptyList()

        arr.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { id ->
                    DiscoveredModel(
                        id = id,
                        name = id,
                        reasoning = REASONING_ID_REGEX.containsMatchIn(id).takeIf { it },
                    )
                }
                is JsonObject -> parseModelObject(el)
                else -> null
            }
        }.distinctBy { it.id }.sortedBy { it.id }
    }.getOrDefault(emptyList())

    private fun parseModelObject(item: JsonObject): DiscoveredModel? {
        val explicitId = item.stringValue("id")
        val fallbackNameId = if ("id" !in item) {
            item.stringValue("name")
                ?.takeIf { it.startsWith("models/") }
                ?.removePrefix("models/")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val id = explicitId ?: fallbackNameId ?: return null
        val displayName = if (explicitId != null) {
            item.stringValue("name")
                ?: item.stringValue("display_name")
                ?: item.stringValue("displayName")
        } else {
            item.stringValue("displayName") ?: item.stringValue("display_name")
        }

        val topProvider = item["top_provider"] as? JsonObject
        val contextWindow = firstPositiveLong(item, CONTEXT_FIELDS)
            ?: topProvider?.positiveLong("context_length")
        val maxTokens = firstPositiveLong(item, MAX_TOKENS_FIELDS)
            ?: topProvider?.positiveLong("max_completion_tokens")

        return DiscoveredModel(
            id = id,
            name = displayName,
            contextWindow = contextWindow,
            maxTokens = maxTokens,
            supportsImages = parseImageSupport(item),
            reasoning = parseReasoningSupport(item, id),
            cost = parsePricing(item["pricing"] as? JsonObject),
        )
    }

    private fun parseImageSupport(item: JsonObject): Boolean? {
        val modalities = (item["input_modalities"] as? JsonArray)
            ?: ((item["architecture"] as? JsonObject)?.get("input_modalities") as? JsonArray)
        if (modalities != null) {
            return modalities.any {
                (it as? JsonPrimitive)?.contentOrNull?.trim().equals("image", ignoreCase = true)
            }
        }
        (item["capabilities"] as? JsonObject)?.boolValue("vision")?.let { return it }
        item.boolValue("supports_vision")?.let { return it }
        item.boolValue("supports_images")?.let { return it }
        item.boolValue("vision")?.let { return it }
        return null
    }

    private fun parseReasoningSupport(item: JsonObject, id: String): Boolean? {
        item.boolValue("reasoning")?.let { return it }
        item.boolValue("thinking")?.let { return it }
        val capabilities = item["capabilities"] as? JsonObject
        capabilities?.boolValue("reasoning")?.let { return it }
        capabilities?.boolValue("thinking")?.let { return it }
        val supportedParams = item["supported_parameters"] as? JsonArray
        if (supportedParams != null) {
            val hasReasoningParam = supportedParams.any {
                val p = (it as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
                p == "reasoning" || p == "include_reasoning"
            }
            return if (hasReasoningParam) true else null
        }
        return REASONING_ID_REGEX.containsMatchIn(id).takeIf { it }
    }

    private fun parsePricing(pricing: JsonObject?): CustomProviderModelCost? {
        if (pricing == null) return null
        val input = pricing.perTokenToPerMillion("prompt") ?: pricing.perTokenToPerMillion("input") ?: 0.0
        val output = pricing.perTokenToPerMillion("completion") ?: pricing.perTokenToPerMillion("output") ?: 0.0
        val cacheRead = pricing.perTokenToPerMillion("input_cache_read") ?: pricing.perTokenToPerMillion("cache_read") ?: 0.0
        val cacheWrite = pricing.perTokenToPerMillion("input_cache_write") ?: pricing.perTokenToPerMillion("cache_write") ?: 0.0
        val cost = CustomProviderModelCost(
            input = input,
            output = output,
            cacheRead = cacheRead,
            cacheWrite = cacheWrite,
        )
        return cost.takeIf { !it.isZero() }
    }

    private fun JsonObject.stringValue(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.boolValue(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.positiveLong(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }

    private fun firstPositiveLong(item: JsonObject, keys: List<String>): Long? =
        keys.firstNotNullOfOrNull { key -> item.positiveLong(key) }

    private fun JsonObject.perTokenToPerMillion(key: String): Double? {
        val prim = this[key] as? JsonPrimitive ?: return null
        val raw = prim.doubleOrNull ?: prim.contentOrNull?.trim()?.toDoubleOrNull() ?: return null
        if (!raw.isFinite() || raw < 0.0) return null
        val scaled = raw * 1_000_000.0
        return round(scaled * 1_000_000.0) / 1_000_000.0
    }
}
