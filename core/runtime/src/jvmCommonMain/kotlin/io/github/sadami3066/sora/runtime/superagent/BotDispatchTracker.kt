package io.github.sadami3066.sora.runtime.superagent

import io.github.sadami3066.sora.runtime.AtomicFileIo
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotDispatchStatus
import io.github.sadami3066.sora.runtime.DispatchedArtifactRef
import io.github.sadami3066.sora.runtime.DispatchedCardRef
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.QuestionOption
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperRuntimeSettings
import io.github.sadami3066.sora.runtime.UserQuestion
import io.github.sadami3066.sora.runtime.logWarn
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Lightweight JSON-backed state store for Sora's active Bot dispatches,
 * per-Bot Super visibility overrides (default enabled), settings, and
 * in-memory artifact/card references for `present(items=[...])`.
 */
class BotDispatchTracker(
    private val superDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val initialized = AtomicBoolean(false)

    private val dispatchesFile = File(superDir, "dispatches.json")
    private val whitelistFile = File(superDir, "whitelist.json")
    private val settingsFile = File(superDir, "settings.json")

    private val _activeDispatches = MutableStateFlow<List<BotDispatchRecord>>(emptyList())
    val activeDispatches: StateFlow<List<BotDispatchRecord>> = _activeDispatches.asStateFlow()

    private val _whitelist = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val whitelist: StateFlow<Map<String, Boolean>> = _whitelist.asStateFlow()

    private val _settings = MutableStateFlow(SuperRuntimeSettings())
    val settings: StateFlow<SuperRuntimeSettings> = _settings.asStateFlow()

    private val artifactCache = ConcurrentHashMap<String, DispatchedArtifactRef>()
    private val cardCache = ConcurrentHashMap<String, DispatchedCardRef>()
    private val recentlyRemovedDispatchIds = ArrayDeque<String>()

    suspend fun ensure() = withContext(ioDispatcher) {
        if (initialized.get()) return@withContext
        mutex.withLock {
            if (initialized.get()) return@withLock
            superDir.mkdirs()
            _dispatchesLoaded()
            _whitelist.value = readWhitelistLocked()
            _settings.value = readSettingsLocked()
            initialized.set(true)
        }
    }

    private fun _dispatchesLoaded() {
        val loaded = readDispatchesLocked()
        _activeDispatches.value = loaded.sortedByDescending { it.updatedAt }
    }

    fun activeDispatchForBot(botRef: String): BotDispatchRecord? {
        val matches = _activeDispatches.value.filter { it.botRef == botRef }
        return matches.firstOrNull { it.status != BotDispatchStatus.QUEUED } ?: matches.firstOrNull()
    }

    fun activeDispatchById(dispatchId: String): BotDispatchRecord? =
        _activeDispatches.value.firstOrNull { it.dispatchId == dispatchId }

    fun isBotEnabled(botRef: String, selfDeviceId: String): Boolean {
        val canonical = SuperRuntime.toCanonicalBotRef(botRef, selfDeviceId)
        val map = _whitelist.value
        return map[canonical] ?: map[botRef] ?: true
    }

    fun currentWhitelist(): Map<String, Boolean> = _whitelist.value

    suspend fun setBotEnabled(botRef: String, enabled: Boolean, selfDeviceId: String) = withContext(ioDispatcher) {
        ensure()
        val canonical = SuperRuntime.toCanonicalBotRef(botRef, selfDeviceId)
        mutex.withLock {
            val next = _whitelist.value.toMutableMap()
            next[canonical] = enabled
            _whitelist.value = next
            writeWhitelistLocked(next)
        }
    }

    suspend fun replaceWhitelist(nextMap: Map<String, Boolean>) = withContext(ioDispatcher) {
        ensure()
        mutex.withLock {
            val copy = nextMap.toMap()
            _whitelist.value = copy
            writeWhitelistLocked(copy)
        }
    }

    suspend fun migrateCanonicalIdentity(newDeviceId: String) = withContext(ioDispatcher) {
        ensure()
        val targetDevice = newDeviceId.trim().ifEmpty { return@withContext }
        mutex.withLock {
            val migratedWhitelist = LinkedHashMap<String, Boolean>()
            _whitelist.value.forEach { (raw, enabled) ->
                migratedWhitelist[SuperRuntime.toCanonicalBotRef(raw, targetDevice)] = enabled
            }
            _whitelist.value = migratedWhitelist
            writeWhitelistLocked(migratedWhitelist)

            val migratedDispatches = _activeDispatches.value.map { record ->
                val resolvedDevice = if (record.deviceId == SuperRuntime.DEFAULT_LOCAL_DEVICE_ID) targetDevice else record.deviceId
                val canonicalRef = SuperRuntime.canonicalBotRef(resolvedDevice, record.botId)
                record.copy(botRef = canonicalRef, deviceId = resolvedDevice)
            }
            _activeDispatches.value = migratedDispatches
            writeDispatchesLocked(migratedDispatches)
        }
    }

    suspend fun upsertDispatch(record: BotDispatchRecord) = withContext(ioDispatcher) {
        ensure()
        mutex.withLock {
            if (record.dispatchId in recentlyRemovedDispatchIds) {
                return@withLock
            }
            val current = _activeDispatches.value.toMutableList()
            val idx = current.indexOfFirst { it.dispatchId == record.dispatchId }
            if (idx >= 0) {
                current[idx] = record
            } else {
                current += record
            }
            val sorted = current.sortedByDescending { it.updatedAt }
            _activeDispatches.value = sorted
            writeDispatchesLocked(sorted)
        }
    }

    suspend fun updateDispatchById(
        dispatchId: String,
        transform: (BotDispatchRecord) -> BotDispatchRecord,
    ): BotDispatchRecord? = withContext(ioDispatcher) {
        ensure()
        mutex.withLock {
            val current = _activeDispatches.value.toMutableList()
            val idx = current.indexOfFirst { it.dispatchId == dispatchId }
            if (idx < 0) return@withLock null
            val updated = transform(current[idx])
            current[idx] = updated
            val sorted = current.sortedByDescending { it.updatedAt }
            _activeDispatches.value = sorted
            writeDispatchesLocked(sorted)
            updated
        }
    }

    suspend fun updateDispatch(botRef: String, transform: (BotDispatchRecord) -> BotDispatchRecord): BotDispatchRecord? =
        withContext(ioDispatcher) {
            ensure()
            mutex.withLock {
                val current = _activeDispatches.value.toMutableList()
                val idx = current.indexOfFirst { it.botRef == botRef && it.status != BotDispatchStatus.QUEUED }
                    .takeIf { it >= 0 }
                    ?: current.indexOfFirst { it.botRef == botRef }
                if (idx < 0) return@withLock null
                val updated = transform(current[idx])
                current[idx] = updated
                val sorted = current.sortedByDescending { it.updatedAt }
                _activeDispatches.value = sorted
                writeDispatchesLocked(sorted)
                updated
            }
        }

    suspend fun removeDispatch(botRef: String, expectedDispatchId: String? = null): BotDispatchRecord? =
        withContext(ioDispatcher) {
            ensure()
            mutex.withLock {
                val current = _activeDispatches.value.toMutableList()
                if (expectedDispatchId != null) {
                    recordRecentlyRemovedLocked(expectedDispatchId)
                    val idx = current.indexOfFirst { it.dispatchId == expectedDispatchId }
                    if (idx < 0) return@withLock null
                    val removed = current.removeAt(idx)
                    _activeDispatches.value = current
                    writeDispatchesLocked(current)
                    return@withLock removed
                }
                val matching = current.filter { it.botRef == botRef }
                if (matching.isEmpty()) return@withLock null
                matching.forEach { recordRecentlyRemovedLocked(it.dispatchId) }
                current.removeAll { it.botRef == botRef }
                _activeDispatches.value = current
                writeDispatchesLocked(current)
                matching.first()
            }
        }

    suspend fun clearAllDispatches() = withContext(ioDispatcher) {
        ensure()
        mutex.withLock {
            _activeDispatches.value.forEach { recordRecentlyRemovedLocked(it.dispatchId) }
            _activeDispatches.value = emptyList()
            writeDispatchesLocked(emptyList())
        }
    }

    suspend fun pruneRemovedDevice(deviceId: String) = withContext(ioDispatcher) {
        val cleanId = deviceId.trim()
        if (cleanId.isEmpty()) return@withContext
        ensure()
        val prefix = "bot:$cleanId:"
        mutex.withLock {
            val currentWhitelist = _whitelist.value
            val nextWhitelist = currentWhitelist.filterKeys { !it.startsWith(prefix) }
            if (nextWhitelist.size != currentWhitelist.size) {
                _whitelist.value = nextWhitelist
                writeWhitelistLocked(nextWhitelist)
            }
            val currentDispatches = _activeDispatches.value
            val removed = currentDispatches.filter { it.deviceId == cleanId || it.botRef.startsWith(prefix) }
            if (removed.isNotEmpty()) {
                removed.forEach { recordRecentlyRemovedLocked(it.dispatchId) }
                val nextDispatches = currentDispatches.filterNot { it.deviceId == cleanId || it.botRef.startsWith(prefix) }
                _activeDispatches.value = nextDispatches
                writeDispatchesLocked(nextDispatches)
            }
        }
        artifactCache.entries.removeIf { it.value.remoteDeviceId == cleanId || it.value.botRef.startsWith(prefix) }
        cardCache.entries.removeIf { it.value.botRef.startsWith(prefix) }
    }

    private fun recordRecentlyRemovedLocked(dispatchId: String) {
        val clean = dispatchId.trim()
        if (clean.isEmpty()) return
        recentlyRemovedDispatchIds.remove(clean)
        recentlyRemovedDispatchIds.addLast(clean)
        while (recentlyRemovedDispatchIds.size > MAX_RECENTLY_REMOVED_DISPATCHES) {
            recentlyRemovedDispatchIds.removeFirst()
        }
    }

    suspend fun setDeviceLinkOffline(deviceId: String, offline: Boolean) = withContext(ioDispatcher) {
        ensure()
        mutex.withLock {
            val current = _activeDispatches.value
            if (current.none { it.deviceId == deviceId && it.linkOffline != offline }) return@withLock
            val updated = current.map { record ->
                if (record.deviceId == deviceId) record.copy(linkOffline = offline) else record
            }
            _activeDispatches.value = updated
            writeDispatchesLocked(updated)
        }
    }

    fun recordArtifactsAndCards(
        artifacts: List<DispatchedArtifactRef>,
        cards: List<DispatchedCardRef>,
    ) {
        artifacts.forEach { art ->
            artifactCache[artifactKey(art.botRef, art.artifactId)] = art
            artifactCache[art.artifactId] = art
        }
        cards.forEach { card ->
            cardCache[card.cardId] = card
        }
    }

    fun findArtifact(botRef: String, artifactId: String): DispatchedArtifactRef? =
        artifactCache[artifactKey(botRef, artifactId)] ?: artifactCache[artifactId]

    fun findArtifactById(artifactId: String): DispatchedArtifactRef? = artifactCache[artifactId]

    fun cardById(cardId: String): DispatchedCardRef? = cardCache[cardId]

    fun allCards(): List<DispatchedCardRef> = cardCache.values.sortedBy { it.createdAt }

    fun putCards(cards: List<DispatchedCardRef>) {
        if (cards.isEmpty()) return
        cards.forEach { card ->
            cardCache[card.cardId] = card
        }
        val excess = cardCache.size - MAX_CACHED_CARDS
        if (excess > 0) {
            cardCache.values.sortedBy { it.createdAt }.take(excess).forEach { old ->
                cardCache.remove(old.cardId)
            }
        }
    }

    suspend fun readSettings(): SuperRuntimeSettings {
        ensure()
        return _settings.value
    }

    suspend fun updateSettings(settings: SuperRuntimeSettings): SuperRuntimeSettings = withContext(ioDispatcher) {
        ensure()
        val normalized = settings.normalized()
        mutex.withLock {
            _settings.value = normalized
            writeSettingsLocked(normalized)
        }
        normalized
    }

    private fun artifactKey(botRef: String, artifactId: String): String = "$botRef/$artifactId"

    private fun readDispatchesLocked(): List<BotDispatchRecord> {
        if (!dispatchesFile.isFile) return emptyList()
        return runCatching {
            val arr = JSON.parseToJsonElement(dispatchesFile.readText()) as? JsonArray ?: return emptyList()
            arr.mapNotNull { (it as? JsonObject)?.let(::decodeDispatch) }
        }.onFailure { err ->
            logWarn(TAG, "Failed reading dispatches.json", err)
        }.getOrDefault(emptyList())
    }

    private fun writeDispatchesLocked(list: List<BotDispatchRecord>) {
        val arr = buildJsonArray { list.forEach { add(encodeDispatch(it)) } }
        AtomicFileIo.writeTextAtomicallySync(dispatchesFile, arr.toString())
    }

    private fun readWhitelistLocked(): Map<String, Boolean> {
        if (!whitelistFile.isFile) return emptyMap()
        return runCatching {
            val obj = JSON.parseToJsonElement(whitelistFile.readText()) as? JsonObject ?: return emptyMap()
            buildMap {
                obj.forEach { (key, value) ->
                    (value as? JsonPrimitive)?.booleanOrNull?.let { put(key, it) }
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun writeWhitelistLocked(map: Map<String, Boolean>) {
        val obj = buildJsonObject {
            map.forEach { (k, v) -> put(k, v) }
        }
        AtomicFileIo.writeTextAtomicallySync(whitelistFile, obj.toString())
    }

    private fun readSettingsLocked(): SuperRuntimeSettings {
        if (!settingsFile.isFile) return SuperRuntimeSettings()
        return runCatching {
            val obj = JSON.parseToJsonElement(settingsFile.readText()) as? JsonObject ?: return SuperRuntimeSettings()
            SuperRuntimeSettings(
                stallTimeoutMs = (obj["stallTimeoutMs"] as? JsonPrimitive)?.longOrNull ?: 10 * 60_000L,
                questionTimeoutMs = (obj["questionTimeoutMs"] as? JsonPrimitive)?.longOrNull ?: 3 * 60_000L,
                coalesceWindowMs = (obj["coalesceWindowMs"] as? JsonPrimitive)?.longOrNull ?: 1_500L,
                receiptMaxChars = (obj["receiptMaxChars"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 1_500,
            ).normalized()
        }.getOrDefault(SuperRuntimeSettings())
    }

    private fun writeSettingsLocked(settings: SuperRuntimeSettings) {
        val obj = buildJsonObject {
            put("stallTimeoutMs", settings.stallTimeoutMs)
            put("questionTimeoutMs", settings.questionTimeoutMs)
            put("coalesceWindowMs", settings.coalesceWindowMs)
            put("receiptMaxChars", settings.receiptMaxChars)
        }
        AtomicFileIo.writeTextAtomicallySync(settingsFile, obj.toString())
    }

    private fun encodeDispatch(record: BotDispatchRecord): JsonObject = buildJsonObject {
        put("dispatchId", record.dispatchId)
        put("botRef", record.botRef)
        put("botId", record.botId)
        put("botName", record.botName)
        record.botAvatar?.let { put("botAvatar", it) }
        put("deviceId", record.deviceId)
        put("deviceName", record.deviceName)
        put("status", record.status.name)
        put("promptPreview", record.promptPreview)
        record.activeStepText?.let { put("activeStepText", it) }
        record.pendingQuestion?.let { put("pendingQuestion", encodeQuestion(it)) }
        put("startedAt", record.startedAt)
        put("updatedAt", record.updatedAt)
        put("lastProgressAt", record.lastProgressAt)
        put("linkOffline", record.linkOffline)
    }

    private fun decodeDispatch(obj: JsonObject): BotDispatchRecord? {
        val dispatchId = obj.str("dispatchId") ?: return null
        val botRef = obj.str("botRef") ?: return null
        val botId = obj.str("botId") ?: return null
        val status = obj.str("status")?.let { raw ->
            BotDispatchStatus.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
        } ?: BotDispatchStatus.RUNNING
        return BotDispatchRecord(
            dispatchId = dispatchId,
            botRef = botRef,
            botId = botId,
            botName = obj.str("botName") ?: botId,
            botAvatar = obj.str("botAvatar"),
            deviceId = obj.str("deviceId") ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
            deviceName = obj.str("deviceName").orEmpty(),
            status = status,
            promptPreview = obj.str("promptPreview").orEmpty(),
            activeStepText = obj.str("activeStepText"),
            pendingQuestion = (obj["pendingQuestion"] as? JsonObject)?.let(::decodeQuestion),
            startedAt = (obj["startedAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
            updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
            lastProgressAt = (obj["lastProgressAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
            linkOffline = (obj["linkOffline"] as? JsonPrimitive)?.booleanOrNull ?: false,
        )
    }

    private fun encodeQuestion(q: PendingQuestion): JsonObject = buildJsonObject {
        put("requestId", q.requestId)
        put("sessionId", q.sessionId)
        put("toolCallId", q.toolCallId)
        putJsonArray("questions") {
            q.questions.forEach { item ->
                add(buildJsonObject {
                    put("id", item.id)
                    item.header?.let { put("header", it) }
                    put("question", item.question)
                    put("multiSelect", item.multiSelect)
                    putJsonArray("options") {
                        item.options.forEach { opt ->
                            add(buildJsonObject {
                                put("label", opt.label)
                                opt.description?.let { put("description", it) }
                            })
                        }
                    }
                })
            }
        }
    }

    private fun decodeQuestion(obj: JsonObject): PendingQuestion? {
        val requestId = obj.str("requestId") ?: return null
        val sessionId = obj.str("sessionId").orEmpty()
        val toolCallId = obj.str("toolCallId").orEmpty()
        val questions = (obj["questions"] as? JsonArray).orEmpty().mapNotNull { el ->
            val qObj = el as? JsonObject ?: return@mapNotNull null
            val id = qObj.str("id") ?: return@mapNotNull null
            val question = qObj.str("question") ?: return@mapNotNull null
            val options = (qObj["options"] as? JsonArray).orEmpty().mapNotNull { optEl ->
                val oObj = optEl as? JsonObject ?: return@mapNotNull null
                val label = oObj.str("label") ?: return@mapNotNull null
                QuestionOption(label = label, description = oObj.str("description"))
            }
            UserQuestion(
                id = id,
                header = qObj.str("header"),
                question = question,
                options = options,
                multiSelect = (qObj["multiSelect"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
        }
        return PendingQuestion(
            requestId = requestId,
            sessionId = sessionId,
            toolCallId = toolCallId,
            questions = questions,
        )
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        private const val TAG = "BotDispatchTracker"
        private const val MAX_RECENTLY_REMOVED_DISPATCHES = 256
        private const val MAX_CACHED_CARDS = 200
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
