package io.github.sadami3066.sora.data

import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.sdk.ai.ModelInputModality
import io.github.sadami3066.sora.sdk.coding.models.CustomModelConfig
import io.github.sadami3066.sora.sdk.coding.models.CustomModelCost
import io.github.sadami3066.sora.sdk.coding.models.CustomProviderConfig
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

enum class CustomProviderProtocol(val value: String) {
    OpenAiCompletions("openai-completions"),
    OpenAiResponses("openai-responses"),
    AnthropicMessages("anthropic-messages"),
    GoogleGenerativeAi("google-generative-ai"),
    MistralConversations("mistral-conversations"),
    ;

    companion object {
        val ALL_SDK_CHAT_APIS: Set<String> = setOf(
            "openai-completions",
            "openai-responses",
            "openai-codex-responses",
            "azure-openai-responses",
            "anthropic-messages",
            "google-generative-ai",
            "google-vertex",
            "mistral-conversations",
            "bedrock-converse-stream",
            "pi-messages",
        )

        fun fromValue(value: String): CustomProviderProtocol? = entries.firstOrNull { it.value == value }

        fun isSupportedApi(value: String): Boolean = value.trim() in ALL_SDK_CHAT_APIS
    }
}

data class CustomProviderModelCost(
    val input: Double = 0.0,
    val output: Double = 0.0,
    val cacheRead: Double = 0.0,
    val cacheWrite: Double = 0.0,
) {
    fun isZero(): Boolean = input == 0.0 && output == 0.0 && cacheRead == 0.0 && cacheWrite == 0.0
}

data class CustomProviderModel(
    val id: String,
    val name: String,
    val contextWindow: Long? = null,
    val maxTokens: Long? = null,
    val supportsImages: Boolean = false,
    val reasoning: Boolean = false,
    val thinkingLevels: Set<ThinkingLevel> = emptySet(),
    val api: String? = null,
    val baseUrl: String? = null,
    val cost: CustomProviderModelCost? = null,
    val headers: Map<String, String> = emptyMap(),
    val compat: JsonObject? = null,
)

data class CustomProviderEntry(
    val id: String,
    val name: String,
    val api: String,
    val baseUrl: String,
    val apiKey: String = "",
    val models: List<CustomProviderModel>,
    val headers: Map<String, String> = emptyMap(),
    val authHeader: Boolean = false,
    val compat: JsonObject? = null,
)

private const val SDK_MINIMAL_LEVEL = "minimal"

private val SDK_DEFAULT_THINKING_LEVELS = setOf(
    ThinkingLevel.OFF,
    ThinkingLevel.LOW,
    ThinkingLevel.MEDIUM,
    ThinkingLevel.HIGH,
)

fun customThinkingLevelMap(levels: Set<ThinkingLevel>): Map<String, String?> = buildMap<String, String?> {
    if (ThinkingLevel.OFF !in levels) put(ThinkingLevel.OFF.name.lowercase(), null)
    put(SDK_MINIMAL_LEVEL, null)
    ThinkingLevel.entries.forEach { level ->
        if (level == ThinkingLevel.OFF) return@forEach
        val name = level.name.lowercase()
        put(name, if (level in levels) name else null)
    }
}

class CustomProviderStore(private val file: File) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val state = MutableStateFlow(readFromDisk())

    val entries: StateFlow<List<CustomProviderEntry>> = state.asStateFlow()

    suspend fun reload(): List<CustomProviderEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val reloaded = readFromDisk()
            state.value = reloaded
            reloaded
        }
    }

    suspend fun save(entries: List<CustomProviderEntry>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val rawRoot = readRawRoot()
            val rawProviders = (rawRoot?.get("providers") as? JsonObject).orEmpty()
            val unmanaged = LinkedHashMap<String, JsonElement>()
            for ((id, el) in rawProviders) {
                val managed = (el as? JsonObject)?.let { normalize(entry(id, it)) } != null
                if (!managed) unmanaged[id] = el
            }
            val next = entries.mapNotNull(::normalize)
            val providersOut = LinkedHashMap<String, JsonElement>()
            for ((id, el) in unmanaged) {
                providersOut[id] = el
            }
            for (item in next) {
                providersOut[item.id] = encodeProvider(item, rawProviders[item.id] as? JsonObject)
            }
            writeRawRoot(rawRoot, JsonObject(providersOut))
            state.value = next
        }
    }

    suspend fun saveEntry(entry: CustomProviderEntry) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val normalized = normalize(entry) ?: return@withLock
            val rawRoot = readRawRoot()
            val rawProviders = (rawRoot?.get("providers") as? JsonObject).orEmpty()
            val providersOut = LinkedHashMap<String, JsonElement>(rawProviders)
            providersOut[normalized.id] = encodeProvider(normalized, rawProviders[normalized.id] as? JsonObject)
            writeRawRoot(rawRoot, JsonObject(providersOut))
            val current = readFromDisk(JsonObject(providersOut))
            state.value = current
        }
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val rawRoot = readRawRoot()
            val rawProviders = (rawRoot?.get("providers") as? JsonObject).orEmpty()
            val providersOut = LinkedHashMap<String, JsonElement>(rawProviders)
            providersOut.remove(id)
            writeRawRoot(rawRoot, JsonObject(providersOut))
            state.value = readFromDisk(JsonObject(providersOut))
        }
    }

    private fun readRawRoot(): JsonObject? {
        if (!file.isFile) return null
        return runCatching {
            json.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject
        }.getOrNull()
    }

    private fun readFromDisk(): List<CustomProviderEntry> {
        val root = readRawRoot() ?: return emptyList()
        val providers = root["providers"] as? JsonObject ?: return emptyList()
        return readFromDisk(providers)
    }

    private fun readFromDisk(providers: JsonObject): List<CustomProviderEntry> =
        providers.entries
            .mapNotNull { (id, element) -> (element as? JsonObject)?.let { entry(id, it) } }
            .mapNotNull(::normalize)
            .toList()

    private fun entry(id: String, item: JsonObject): CustomProviderEntry {
        val modelsElement = item["models"] as? JsonArray ?: JsonArray(emptyList())
        val models = buildList {
            for (element in modelsElement) {
                val modelObj = element as? JsonObject ?: continue
                val modelId = modelObj.text("id")?.trim().orEmpty()
                if (modelId.isEmpty()) continue
                add(model(modelId, modelObj))
            }
        }
        return CustomProviderEntry(
            id = id.trim(),
            name = item.text("name")?.trim().orEmpty(),
            api = item.text("api")?.trim().orEmpty(),
            baseUrl = item.text("baseUrl")?.trim().orEmpty(),
            apiKey = item.text("apiKey")?.trim().orEmpty(),
            models = models,
            headers = readStringMap(item["headers"] as? JsonObject),
            authHeader = (item["authHeader"] as? JsonPrimitive)?.booleanOrNull ?: false,
            compat = (item["compat"] as? JsonObject)?.takeIf { it.isNotEmpty() },
        )
    }

    private fun model(id: String, item: JsonObject): CustomProviderModel {
        val input = item["input"] as? JsonArray
        val supportsImages =
            input != null && input.any { (it as? JsonPrimitive)?.contentOrNull == "image" }
        val reasoning = (item["reasoning"] as? JsonPrimitive)?.booleanOrNull ?: false
        val thinkingLevels = if (reasoning) {
            thinkingLevelsFromMap(item["thinkingLevelMap"] as? JsonObject)
        } else {
            emptySet()
        }
        return CustomProviderModel(
            id = id,
            name = item.text("name")?.trim()?.ifBlank { id } ?: id,
            contextWindow = item.positiveLong("contextWindow"),
            maxTokens = item.positiveLong("maxTokens"),
            supportsImages = supportsImages,
            reasoning = reasoning && thinkingLevels.isNotEmpty(),
            thinkingLevels = thinkingLevels,
            api = item.text("api")?.trim()?.takeIf { it.isNotEmpty() },
            baseUrl = item.text("baseUrl")?.trim()?.takeIf { it.isNotEmpty() },
            cost = readCost(item["cost"] as? JsonObject),
            headers = readStringMap(item["headers"] as? JsonObject),
            compat = (item["compat"] as? JsonObject)?.takeIf { it.isNotEmpty() },
        )
    }

    private fun readStringMap(obj: JsonObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for ((k, v) in obj) {
            val cleanKey = k.trim()
            val cleanVal = (v as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (cleanKey.isNotEmpty() && cleanVal.isNotEmpty()) {
                result[cleanKey] = cleanVal
            }
        }
        return result
    }

    private fun readCost(obj: JsonObject?): CustomProviderModelCost? {
        if (obj == null) return null
        val cost = CustomProviderModelCost(
            input = obj.nonNegativeDouble("input"),
            output = obj.nonNegativeDouble("output"),
            cacheRead = obj.nonNegativeDouble("cacheRead"),
            cacheWrite = obj.nonNegativeDouble("cacheWrite"),
        )
        return cost.takeIf { !it.isZero() }
    }

    private fun JsonObject.nonNegativeDouble(key: String): Double {
        val v = (this[key] as? JsonPrimitive)?.doubleOrNull ?: return 0.0
        return if (v.isFinite() && v > 0.0) v else 0.0
    }

    private fun thinkingLevelsFromMap(levels: JsonObject?): Set<ThinkingLevel> {
        if (levels == null) return SDK_DEFAULT_THINKING_LEVELS
        return ThinkingLevel.entries.filterTo(LinkedHashSet()) { level ->
            val name = level.name.lowercase()
            if (name in levels) levels[name] !is JsonNull else level in SDK_DEFAULT_THINKING_LEVELS
        }
    }

    private fun JsonObject.positiveLong(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun encodeProvider(entry: CustomProviderEntry, previous: JsonObject?): JsonObject {
        val prevModelsById = ((previous?.get("models") as? JsonArray).orEmpty())
            .mapNotNull { it as? JsonObject }
            .mapNotNull { obj -> obj.text("id")?.trim()?.takeIf { it.isNotEmpty() }?.let { it to obj } }
            .toMap()

        val out = LinkedHashMap<String, JsonElement>()
        previous?.forEach { (k, v) ->
            if (k !in MANAGED_PROVIDER_KEYS) out[k] = v
        }
        out["name"] = JsonPrimitive(entry.name)
        out["api"] = JsonPrimitive(entry.api)
        out["baseUrl"] = JsonPrimitive(entry.baseUrl)
        out["apiKey"] = JsonPrimitive(entry.apiKey)
        if (entry.headers.isNotEmpty()) {
            out["headers"] = buildJsonObject {
                entry.headers.forEach { (k, v) -> put(k, v) }
            }
        }
        if (entry.authHeader) {
            out["authHeader"] = JsonPrimitive(true)
        }
        entry.compat?.takeIf { it.isNotEmpty() }?.let { out["compat"] = it }
        out["models"] = buildJsonArray {
            entry.models.forEach { model ->
                add(encodeModel(model, prevModelsById[model.id]))
            }
        }
        return JsonObject(out)
    }

    private fun encodeModel(model: CustomProviderModel, previous: JsonObject?): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        previous?.forEach { (k, v) ->
            if (k !in MANAGED_MODEL_KEYS) out[k] = v
        }
        out["id"] = JsonPrimitive(model.id)
        out["name"] = JsonPrimitive(model.name)
        model.api?.takeIf { it.isNotBlank() }?.let { out["api"] = JsonPrimitive(it) }
        model.baseUrl?.takeIf { it.isNotBlank() }?.let { out["baseUrl"] = JsonPrimitive(it) }
        model.contextWindow?.let { out["contextWindow"] = JsonPrimitive(it) }
        model.maxTokens?.let { out["maxTokens"] = JsonPrimitive(it) }
        out["input"] = buildJsonArray {
            add(JsonPrimitive("text"))
            if (model.supportsImages) add(JsonPrimitive("image"))
        }
        out["reasoning"] = JsonPrimitive(model.reasoning)
        if (model.reasoning) {
            out["thinkingLevelMap"] = buildJsonObject {
                customThinkingLevelMap(model.thinkingLevels)
                    .forEach { (level, value) ->
                        if (value == null) put(level, JsonNull) else put(level, value)
                    }
            }
        }
        val prevCost = previous?.get("cost") as? JsonObject
        val prevTiers = prevCost?.get("tiers")
        val effectiveCost = model.cost?.takeIf { !it.isZero() }
        if (effectiveCost != null || prevTiers != null) {
            val costOut = LinkedHashMap<String, JsonElement>()
            costOut["input"] = JsonPrimitive(effectiveCost?.input ?: 0.0)
            costOut["output"] = JsonPrimitive(effectiveCost?.output ?: 0.0)
            costOut["cacheRead"] = JsonPrimitive(effectiveCost?.cacheRead ?: 0.0)
            costOut["cacheWrite"] = JsonPrimitive(effectiveCost?.cacheWrite ?: 0.0)
            if (prevTiers != null) costOut["tiers"] = prevTiers
            out["cost"] = JsonObject(costOut)
        }
        if (model.headers.isNotEmpty()) {
            out["headers"] = buildJsonObject {
                model.headers.forEach { (k, v) -> put(k, v) }
            }
        }
        model.compat?.takeIf { it.isNotEmpty() }?.let { out["compat"] = it }
        return JsonObject(out)
    }

    private fun writeRawRoot(previousRoot: JsonObject?, providers: JsonObject) {
        val rootOut = LinkedHashMap<String, JsonElement>()
        previousRoot?.forEach { (k, v) ->
            if (k != "providers") rootOut[k] = v
        }
        rootOut["providers"] = providers
        val text = json.encodeToString(JsonObject.serializer(), JsonObject(rootOut))
        val parent = file.parentFile ?: File(".")
        parent.mkdirs()
        val tempPath = Files.createTempFile(parent.toPath(), ".${file.name}.", ".tmp")
        val temp = tempPath.toFile()
        try {
            temp.writeText(text, Charsets.UTF_8)
            try {
                Files.move(
                    tempPath,
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tempPath, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tempPath) }
        }
    }

    private fun sanitizeHeaders(raw: Map<String, String>): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        raw.forEach { (k, v) ->
            val ck = k.trim()
            val cv = v.trim()
            if (ck.isNotEmpty() && cv.isNotEmpty()) {
                out[ck] = cv
            }
        }
        return out
    }

    private fun sanitizeCost(cost: CustomProviderModelCost?): CustomProviderModelCost? {
        if (cost == null) return null
        val sanitized = CustomProviderModelCost(
            input = if (cost.input.isFinite() && cost.input > 0.0) cost.input else 0.0,
            output = if (cost.output.isFinite() && cost.output > 0.0) cost.output else 0.0,
            cacheRead = if (cost.cacheRead.isFinite() && cost.cacheRead > 0.0) cost.cacheRead else 0.0,
            cacheWrite = if (cost.cacheWrite.isFinite() && cost.cacheWrite > 0.0) cost.cacheWrite else 0.0,
        )
        return sanitized.takeIf { !it.isZero() }
    }

    private fun normalize(entry: CustomProviderEntry): CustomProviderEntry? {
        val id = entry.id.trim()
        val name = entry.name.trim()
        val api = entry.api.trim()
        val baseUrl = entry.baseUrl.trim()
        val apiKey = entry.apiKey.trim()
        if (!id.matches(PROVIDER_ID_REGEX)) return null
        if (name.isEmpty() || api.isEmpty() || baseUrl.isEmpty()) return null
        if (!CustomProviderProtocol.isSupportedApi(api)) return null
        if (!baseUrl.startsWith("https://") && !baseUrl.startsWith("http://")) return null
        val seenModelIds = HashSet<String>()
        val models = entry.models.mapNotNull { model ->
            val modelId = model.id.trim()
            if (modelId.isEmpty() || !seenModelIds.add(modelId)) {
                null
            } else {
                val reasoning = model.reasoning && model.thinkingLevels.isNotEmpty()
                val modelApi = model.api?.trim()?.takeIf { it.isNotEmpty() && CustomProviderProtocol.isSupportedApi(it) }
                val modelBaseUrl = model.baseUrl?.trim()?.takeIf {
                    it.startsWith("https://") || it.startsWith("http://")
                }
                CustomProviderModel(
                    id = modelId,
                    name = model.name.trim().ifBlank { modelId },
                    contextWindow = model.contextWindow?.takeIf { it > 0 },
                    maxTokens = model.maxTokens?.takeIf { it > 0 },
                    supportsImages = model.supportsImages,
                    reasoning = reasoning,
                    thinkingLevels = if (reasoning) model.thinkingLevels else emptySet(),
                    api = modelApi,
                    baseUrl = modelBaseUrl,
                    cost = sanitizeCost(model.cost),
                    headers = sanitizeHeaders(model.headers),
                    compat = model.compat?.takeIf { it.isNotEmpty() },
                )
            }
        }
        if (models.isEmpty()) return null
        return CustomProviderEntry(
            id = id,
            name = name,
            api = api,
            baseUrl = baseUrl,
            apiKey = apiKey,
            models = models,
            headers = sanitizeHeaders(entry.headers),
            authHeader = entry.authHeader,
            compat = entry.compat?.takeIf { it.isNotEmpty() },
        )
    }

    companion object {
        private val PROVIDER_ID_REGEX = Regex("[a-z0-9][a-z0-9._-]{0,63}")
        private val MANAGED_PROVIDER_KEYS = setOf(
            "name",
            "api",
            "baseUrl",
            "apiKey",
            "headers",
            "authHeader",
            "compat",
            "models",
        )
        private val MANAGED_MODEL_KEYS = setOf(
            "id",
            "name",
            "api",
            "baseUrl",
            "contextWindow",
            "maxTokens",
            "input",
            "reasoning",
            "thinkingLevelMap",
            "cost",
            "headers",
            "compat",
        )

        fun newId(): String = "custom-" + UUID.randomUUID().toString().replace("-", "").take(8)
    }
}

fun CustomProviderEntry.toProviderConfig(): CustomProviderConfig = CustomProviderConfig(
    id = id,
    name = name,
    baseUrl = baseUrl,
    api = api,
    apiKey = apiKey,
    headers = headers.takeIf { it.isNotEmpty() },
    authHeader = authHeader && apiKey.isNotBlank(),
    compat = compat?.takeIf { it.isNotEmpty() },
    models = models.map { model ->
        CustomModelConfig(
            id = model.id,
            name = model.name,
            api = model.api,
            baseUrl = model.baseUrl,
            contextWindow = model.contextWindow,
            maxTokens = model.maxTokens,
            reasoning = model.reasoning.takeIf { it },
            input = if (model.supportsImages) {
                listOf(ModelInputModality.Text, ModelInputModality.Image)
            } else {
                listOf(ModelInputModality.Text)
            },
            thinkingLevelMap = if (model.reasoning) customThinkingLevelMap(model.thinkingLevels) else null,
            cost = model.cost?.takeIf { !it.isZero() }?.let {
                CustomModelCost(
                    input = it.input,
                    output = it.output,
                    cacheRead = it.cacheRead,
                    cacheWrite = it.cacheWrite,
                )
            },
            headers = model.headers.takeIf { it.isNotEmpty() },
            compat = model.compat?.takeIf { it.isNotEmpty() },
        )
    },
)
