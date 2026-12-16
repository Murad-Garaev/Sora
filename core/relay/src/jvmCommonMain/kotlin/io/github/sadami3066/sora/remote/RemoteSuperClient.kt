package io.github.sadami3066.sora.remote

import io.github.sadami3066.sora.data.relay.RelayFrames
import io.github.sadami3066.sora.data.relay.RemoteCallError
import io.github.sadami3066.sora.data.relay.RemoteCallOutcome
import io.github.sadami3066.sora.data.relay.RouteImagePart
import io.github.sadami3066.sora.data.relay.SuperWireCodec
import io.github.sadami3066.sora.runtime.AssistantMessage
import io.github.sadami3066.sora.runtime.AssistantRole
import io.github.sadami3066.sora.runtime.AssistantStep
import io.github.sadami3066.sora.runtime.AtomicFileIo
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.DispatchedCardRef
import io.github.sadami3066.sora.runtime.HistoryMapper
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.MessageStatus
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.RunStatus
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SuperCallerContext
import io.github.sadami3066.sora.runtime.SuperHostSnapshotData
import io.github.sadami3066.sora.runtime.SuperModelCatalog
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperRuntimeSettings
import io.github.sadami3066.sora.runtime.SuperSettingsPatch
import io.github.sadami3066.sora.runtime.SuperThreadState
import io.github.sadami3066.sora.runtime.SuperTimerItem
import io.github.sadami3066.sora.runtime.SuperTimerSaveRequest
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.ToolActivityStatus
import io.github.sadami3066.sora.runtime.invocationKey
import io.github.sadami3066.sora.runtime.logWarn
import io.github.sadami3066.sora.runtime.superagent.SuperThreadEngine
import io.github.sadami3066.sora.sdk.coding.session.SessionManager
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okio.FileSystem
import okio.Path.Companion.toPath

class RemoteSuperClient(
    private val transport: RemoteAgentTransport,
    private val cacheDir: File,
    private val scope: CoroutineScope,
    private val selfCallerProvider: () -> SuperCallerContext? = { null },
    private val onHostConflict: () -> Unit = {},
) : SuperRuntime {
    private val cacheFile = File(cacheDir, "remote_cache.json")
    private val artifactCacheDir = File(cacheDir, "remote_artifacts")

    private val _threadState = MutableStateFlow(SuperThreadState())
    override val threadState: StateFlow<SuperThreadState> = _threadState.asStateFlow()

    private val _activeDispatches = MutableStateFlow<List<BotDispatchRecord>>(emptyList())
    override val activeDispatches: StateFlow<List<BotDispatchRecord>> = _activeDispatches.asStateFlow()

    private val _blueprints = MutableStateFlow<List<BotBlueprint>>(emptyList())
    override val blueprints: StateFlow<List<BotBlueprint>> = _blueprints.asStateFlow()

    private val _pendingBotQuestions = MutableStateFlow<List<PendingQuestion>>(emptyList())
    override val pendingBotQuestions: StateFlow<List<PendingQuestion>> = _pendingBotQuestions.asStateFlow()

    private val _dispatchProgress = MutableSharedFlow<BotDispatchProgressEvent>(extraBufferCapacity = 128)
    override val dispatchProgress: SharedFlow<BotDispatchProgressEvent> = _dispatchProgress.asSharedFlow()

    private val _superThreadEvents = MutableSharedFlow<RuntimeEvent>(extraBufferCapacity = 128)
    override val superThreadEvents: SharedFlow<RuntimeEvent> = _superThreadEvents.asSharedFlow()

    private val _lastSyncedAt = MutableStateFlow<Long?>(null)
    val lastSyncedAt: StateFlow<Long?> = _lastSyncedAt.asStateFlow()

    private val cardCache = ConcurrentHashMap<String, DispatchedCardRef>()
    private val connectMutex = Mutex()
    private val cacheSaveMutex = Mutex()

    @Volatile
    private var activeHostDeviceId: String? = null

    @Volatile
    private var activeEpoch: Long = 0L

    @Volatile
    private var mainSubscribeRouteId: String? = null

    private var cachePersistJob: Job? = null
    private var cachedModels: SuperModelCatalog? = null

    init {
        loadDiskCacheAsync()
        scope.launch {
            transport.remoteEvents.collect { evt ->
                handleRemoteEvent(evt.routeId, evt.event)
            }
        }
        scope.launch {
            transport.streamClosures.collect { closed ->
                when (closed) {
                    RemoteStreamClosed.TransportDisconnected -> {
                        mainSubscribeRouteId = null
                    }
                    is RemoteStreamClosed.PeerOffline -> {
                        if (closed.deviceId == activeHostDeviceId) {
                            mainSubscribeRouteId = null
                        }
                    }
                    is RemoteStreamClosed.PeerReconnected -> {
                        if (closed.deviceId == activeHostDeviceId) {
                            mainSubscribeRouteId = null
                            val epoch = activeEpoch
                            scope.launch { runCatching { connect(closed.deviceId, epoch) } }
                        }
                    }
                    is RemoteStreamClosed.RouteRejected -> {
                        if (closed.routeId == mainSubscribeRouteId) {
                            mainSubscribeRouteId = null
                            if (closed.code == "conflict") onHostConflict()
                        }
                    }
                }
            }
        }
    }

    suspend fun connect(hostDeviceId: String, epoch: Long): Boolean = connectMutex.withLock {
        val switchingHost = activeHostDeviceId != hostDeviceId || activeEpoch != epoch
        activeHostDeviceId = hostDeviceId
        activeEpoch = epoch
        if (switchingHost) {
            mainSubscribeRouteId = null
            cachedModels = null
        }
        val params = buildJsonObject {
            put("afterSeq", 0L)
            if (epoch > 0L) put("expectedEpoch", epoch)
        }
        var assignedRouteId: String? = null
        val outcome = transport.callWithOutcome(
            to = hostDeviceId,
            method = "super.subscribe",
            params = params,
            timeoutMillis = CALL_TIMEOUT_MS,
            onRouteId = { rid -> assignedRouteId = rid },
        )
        when (outcome) {
            is RemoteCallOutcome.Ok -> {
                mainSubscribeRouteId = assignedRouteId
                outcome.result?.let(::applyFullStatePayload)
                true
            }
            is RemoteCallOutcome.Failed -> {
                if (outcome.error.code == "conflict") {
                    onHostConflict()
                }
                false
            }
        }
    }

    fun disconnectLiveOnly() {
        mainSubscribeRouteId = null
    }

    fun clearHostBinding() {
        activeHostDeviceId = null
        activeEpoch = 0L
        cachedModels = null
        _pendingBotQuestions.value = emptyList()
        _threadState.update { prev ->
            prev.copy(
                busy = false,
                streamingText = "",
                streamingReasoning = "",
                activeToolText = null,
            )
        }
        disconnectLiveOnly()
    }

    fun resetAllCachedState() {
        clearHostBinding()
        cachePersistJob?.cancel()
        cachePersistJob = null
        _threadState.value = SuperThreadState()
        _activeDispatches.value = emptyList()
        _blueprints.value = emptyList()
        cardCache.clear()
        _lastSyncedAt.value = null
        scope.launch(Dispatchers.IO) {
            runCatching { cacheFile.delete() }
        }
    }

    suspend fun applyOfflineSnapshotFallback(snapshot: SuperHostSnapshotData, updatedAt: Long) {
        val currentSynced = _lastSyncedAt.value ?: 0L
        if (_threadState.value.messages.isNotEmpty() && currentSynced >= updatedAt) return
        val messages = parseReadOnlyJsonl(snapshot.router.sessionJsonl)
        _threadState.update { prev ->
            prev.copy(
                messages = messages,
                busy = false,
                streamingText = "",
                streamingReasoning = "",
                activeToolText = null,
                providerId = snapshot.router.modelPreference?.providerId ?: prev.providerId,
                modelId = snapshot.router.modelPreference?.modelId ?: prev.modelId,
                modelLabel = snapshot.router.modelPreference?.modelId ?: prev.modelLabel,
                thinkingLevel = snapshot.router.modelPreference?.thinkingLevel ?: prev.thinkingLevel,
                ready = true,
                error = null,
            )
        }
        if (snapshot.blueprints.isNotEmpty()) {
            _blueprints.value = snapshot.blueprints
        }
        snapshot.cards.forEach { card ->
            cardCache[card.cardId] = card
        }
        _lastSyncedAt.value = updatedAt.takeIf { it > 0L } ?: snapshot.exportedAt
        scheduleDiskCachePersist()
    }

    override fun bindTimerHandler() = Unit

    override suspend fun ensureStarted() {
        val hostId = activeHostDeviceId ?: return
        if (mainSubscribeRouteId == null) {
            connect(hostId, activeEpoch)
        }
    }

    override suspend fun send(text: String, images: List<ImagePart>) {
        send(text, images, selfCallerProvider())
    }

    override suspend fun send(text: String, images: List<ImagePart>, caller: SuperCallerContext?) {
        val resolvedCaller = caller ?: selfCallerProvider()
        callHost(
            method = "super.prompt",
            params = buildJsonObject {
                put("text", text)
                put("steer", false)
                if (images.isNotEmpty()) {
                    put("images", RelayFrames.imagesArray(images.map { RouteImagePart(it.data, it.mimeType) }))
                }
                resolvedCaller?.let { c ->
                    put("callerDeviceId", c.deviceId)
                    put("callerDeviceName", c.deviceName)
                    put("callerPlatform", c.platform)
                }
            },
        )
    }

    override suspend fun steer(text: String, images: List<ImagePart>) {
        steer(text, images, selfCallerProvider())
    }

    override suspend fun steer(text: String, images: List<ImagePart>, caller: SuperCallerContext?) {
        val resolvedCaller = caller ?: selfCallerProvider()
        callHost(
            method = "super.prompt",
            params = buildJsonObject {
                put("text", text)
                put("steer", true)
                if (images.isNotEmpty()) {
                    put("images", RelayFrames.imagesArray(images.map { RouteImagePart(it.data, it.mimeType) }))
                }
                resolvedCaller?.let { c ->
                    put("callerDeviceId", c.deviceId)
                    put("callerDeviceName", c.deviceName)
                    put("callerPlatform", c.platform)
                }
            },
        )
    }

    override fun abortSuper() {
        scope.launch {
            runCatching { callHost("super.abort", buildJsonObject {}) }
        }
    }

    override suspend fun compactSuper() {
        val res = callHost("super.compact", buildJsonObject {}, timeoutMs = 120_000L)
        if (res != null) applyFullStatePayload(res)
    }

    override suspend fun archiveAndResetSuper() {
        val res = callHost("super.reset", buildJsonObject {}, timeoutMs = 30_000L)
        if (res != null) applyFullStatePayload(res)
    }

    override suspend fun answerSuperQuestion(requestId: String, answers: List<QuestionAnswer>) {
        callHost(
            "super.question",
            buildJsonObject {
                put("requestId", requestId)
                put("answers", SuperWireCodec.encodeAnswers(answers))
            },
        )
    }

    override suspend fun cancelSuperQuestion(requestId: String) {
        callHost(
            "super.question",
            buildJsonObject {
                put("requestId", requestId)
                put("dismissed", true)
            },
        )
    }

    override suspend fun answerBotQuestion(botRef: String, requestId: String, answers: List<QuestionAnswer>) {
        callHost(
            "super.bot.question",
            buildJsonObject {
                put("botRef", botRef)
                put("requestId", requestId)
                put("answers", SuperWireCodec.encodeAnswers(answers))
            },
        )
    }

    override suspend fun dismissBotQuestion(botRef: String, requestId: String) {
        callHost(
            "super.bot.question",
            buildJsonObject {
                put("botRef", botRef)
                put("requestId", requestId)
                put("dismissed", true)
            },
        )
    }

    override suspend fun stopDispatchedBot(botRef: String) {
        callHost("super.bot.stop", buildJsonObject { put("botRef", botRef) })
    }

    override suspend fun inspectBot(botRef: String, tail: Int): BotInspectResult? {
        val res = callHost(
            "super.bot.inspect",
            buildJsonObject {
                put("botRef", botRef)
                put("tail", tail.coerceIn(1, 200))
            },
        ) ?: return null
        return SuperWireCodec.decodeBotInspectResult(res)
    }

    override suspend fun setBotEnabledInSuper(botRef: String, enabled: Boolean) {
        val res = callHost(
            "super.team.set",
            buildJsonObject {
                put("botRef", botRef)
                put("enabled", enabled)
            },
        )
        (res?.get("blueprints") as? JsonArray)?.let { arr ->
            _blueprints.value = arr.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeBlueprint) }
            scheduleDiskCachePersist()
        }
    }

    override suspend fun refreshBlueprints() {
        val res = runCatching { callHost("super.team.list", buildJsonObject {}) }.getOrNull() ?: return
        (res["blueprints"] as? JsonArray)?.let { arr ->
            _blueprints.value = arr.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeBlueprint) }
            scheduleDiskCachePersist()
        }
    }

    override suspend fun changeSuperModel(providerId: String, modelId: String, thinkingLevel: ThinkingLevel) {
        callHost(
            "super.set_model",
            buildJsonObject {
                put("providerId", providerId)
                put("modelId", modelId)
                put("thinkingLevel", thinkingLevel.name)
            },
        )
    }

    override suspend fun changeSuperThinking(thinkingLevel: ThinkingLevel) {
        callHost(
            "super.set_thinking",
            buildJsonObject {
                put("thinkingLevel", thinkingLevel.name)
            },
        )
    }

    override suspend fun listSuperModels(): SuperModelCatalog? {
        val res = runCatching { callHost("super.models", buildJsonObject {}) }.getOrNull() ?: return cachedModels
        return SuperWireCodec.decodeModelCatalog(res).also { cachedModels = it }
    }

    override suspend fun readSuperSettings(): SuperRuntimeSettings? {
        val res = callHost("super.settings.get", buildJsonObject {}) ?: return null
        val obj = res["settings"] as? JsonObject ?: return null
        return SuperWireCodec.decodeSettings(obj)
    }

    override suspend fun updateSuperSettings(settings: SuperRuntimeSettings): SuperRuntimeSettings? {
        val res = callHost(
            "super.settings.set",
            buildJsonObject { put("settings", SuperWireCodec.encodeSettings(settings)) },
        ) ?: return null
        val obj = res["settings"] as? JsonObject ?: return settings
        return SuperWireCodec.decodeSettings(obj)
    }

    override suspend fun patchSuperSettings(patch: SuperSettingsPatch): SuperRuntimeSettings? {
        val res = callHost(
            "super.settings.set",
            buildJsonObject { put("patch", SuperWireCodec.encodeSettingsPatch(patch)) },
        ) ?: return null
        val obj = res["settings"] as? JsonObject ?: return null
        return SuperWireCodec.decodeSettings(obj)
    }

    override suspend fun listSuperTimers(): List<SuperTimerItem> {
        val res = callHost("super.timers.list", buildJsonObject {}) ?: return emptyList()
        return (res["timers"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeTimerItem) }
            .orEmpty()
    }

    override suspend fun saveSuperTimer(id: String?, request: SuperTimerSaveRequest): SuperTimerItem? {
        val res = callHost(
            "super.timers.save",
            buildJsonObject {
                id?.trim()?.takeIf { it.isNotEmpty() }?.let { put("id", it) }
                put("timer", SuperWireCodec.encodeTimerSaveRequest(request))
            },
        ) ?: return null
        val obj = res["timer"] as? JsonObject ?: return null
        return SuperWireCodec.decodeTimerItem(obj)
    }

    override suspend fun toggleSuperTimer(id: String, enabled: Boolean): SuperTimerItem? {
        val res = callHost(
            "super.timers.toggle",
            buildJsonObject {
                put("id", id)
                put("enabled", enabled)
            },
        ) ?: return null
        val obj = res["timer"] as? JsonObject ?: return null
        return SuperWireCodec.decodeTimerItem(obj)
    }

    override suspend fun deleteSuperTimer(id: String): Boolean {
        val res = callHost("super.timers.delete", buildJsonObject { put("id", id) }) ?: return false
        return (res["deleted"] as? JsonPrimitive)?.booleanOrNull == true
    }

    override suspend fun runSuperTimerNow(id: String): Boolean {
        callHost("super.timers.run_now", buildJsonObject { put("id", id) })
        return true
    }

    override suspend fun readSuperInstructions(): String? {
        val res = callHost("super.instructions.get", buildJsonObject {}) ?: return null
        return (res["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    override suspend fun writeSuperInstructions(content: String) {
        callHost("super.instructions.set", buildJsonObject { put("content", content) })
    }

    override suspend fun stageClientAttachment(name: String, file: File): String? {
        if (!file.isFile) return null
        val transferId = "att-" + UUID.randomUUID().toString().replace("-", "").take(12)
        val safeName = name.substringAfterLast('/').substringAfterLast('\\').ifBlank { file.name }.ifBlank { "file" }
        val total = file.length()
        if (total > MAX_CLIENT_ATTACHMENT_BYTES) {
            throw IllegalArgumentException("Attachment exceeds 20 MiB limit")
        }
        val chunkSize = 180 * 1024
        return withContext(Dispatchers.IO) {
            var remotePath: String? = null
            if (total == 0L) {
                val res = callHost(
                    "super.upload_attachment",
                    buildJsonObject {
                        put("transferId", transferId)
                        put("name", safeName)
                        put("offset", 0L)
                        put("eof", true)
                        put("data", "")
                    },
                )
                remotePath = (res?.get("path") as? JsonPrimitive)?.contentOrNull
            } else {
                FileInputStream(file).use { input ->
                    val buf = ByteArray(chunkSize)
                    var offset = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        val slice = if (read == buf.size) buf else buf.copyOf(read)
                        val eof = offset + read >= total
                        val res = callHost(
                            "super.upload_attachment",
                            buildJsonObject {
                                put("transferId", transferId)
                                put("name", safeName)
                                put("offset", offset)
                                put("eof", eof)
                                put("data", Base64.getEncoder().encodeToString(slice))
                            },
                            timeoutMs = 30_000L,
                        )
                        remotePath = (res?.get("path") as? JsonPrimitive)?.contentOrNull
                        offset += read
                    }
                }
            }
            remotePath
        }
    }

    override suspend fun resolveArtifactFile(refOrPath: String): File? {
        val clean = refOrPath.trim().trim('<', '>', '"', '\'')
        if (clean.isEmpty()) return null
        val localDirect = File(clean)
        if (!clean.startsWith(SuperRuntime.BOT_ARTIFACT_SCHEME) && localDirect.isFile) {
            return localDirect
        }
        val key = sha256Short(clean)
        artifactCacheDir.mkdirs()
        val existing = artifactCacheDir.listFiles()?.firstOrNull { it.name.startsWith("${key}_") && it.isFile }
        if (existing != null) return existing
        if (activeHostDeviceId == null) return null

        return withContext(Dispatchers.IO) {
            runCatching {
                var offset = 0L
                var targetFile: File? = null
                var tmpFile: File? = null
                var output: FileOutputStream? = null
                try {
                    while (true) {
                        val res = callHost(
                            "super.artifact.read_chunk",
                            buildJsonObject {
                                put("ref", clean)
                                put("offset", offset)
                                put("length", 180 * 1024)
                            },
                            timeoutMs = 30_000L,
                        ) ?: break
                        val fileName = ((res["name"] as? JsonPrimitive)?.contentOrNull ?: "artifact")
                            .replace(Regex("[^A-Za-z0-9._-]"), "_")
                            .take(64)
                        if (targetFile == null) {
                            targetFile = File(artifactCacheDir, "${key}_$fileName")
                            tmpFile = File(artifactCacheDir, "${key}_$fileName.tmp")
                            output = FileOutputStream(tmpFile)
                        }
                        val b64 = (res["data"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        val bytes = if (b64.isEmpty()) ByteArray(0) else Base64.getDecoder().decode(b64)
                        if (bytes.isNotEmpty()) {
                            output?.write(bytes)
                            offset += bytes.size
                        }
                        val eof = (res["eof"] as? JsonPrimitive)?.booleanOrNull ?: true
                        if (eof || bytes.isEmpty()) break
                    }
                } finally {
                    runCatching { output?.close() }
                }
                val finalFile = targetFile
                val staged = tmpFile
                if (finalFile != null && staged != null && staged.isFile) {
                    if (!staged.renameTo(finalFile)) {
                        staged.copyTo(finalFile, overwrite = true)
                        staged.delete()
                    }
                    finalFile
                } else {
                    staged?.delete()
                    null
                }
            }.getOrNull()
        }
    }

    override fun cardById(cardId: String): DispatchedCardRef? = cardCache[cardId]

    override fun allCards(): List<DispatchedCardRef> = cardCache.values.sortedBy { it.createdAt }

    override fun dismissError() {
        _threadState.update { it.copy(error = null) }
    }

    private suspend fun callHost(
        method: String,
        params: JsonObject,
        timeoutMs: Long = CALL_TIMEOUT_MS,
    ): JsonObject? {
        val hostId = activeHostDeviceId ?: throw IllegalStateException("Super host is offline")
        val withEpoch = buildJsonObject {
            params.forEach { (k, v) -> put(k, v) }
            if (activeEpoch > 0L) put("expectedEpoch", activeEpoch)
        }
        return when (val outcome = transport.callWithOutcome(hostId, method, withEpoch, timeoutMs)) {
            is RemoteCallOutcome.Ok -> outcome.result
            is RemoteCallOutcome.Failed -> {
                if (outcome.error.code == "conflict" && outcome.error.message.contains("super_host_changed")) {
                    onHostConflict()
                }
                throw RemoteSuperCallException(outcome.error)
            }
        }
    }

    private fun handleRemoteEvent(routeId: String, event: JsonObject) {
        val type = (event["type"] as? JsonPrimitive)?.contentOrNull
        if (type != "super_event") return
        val kind = (event["kind"] as? JsonPrimitive)?.contentOrNull ?: return
        val payload = event["payload"] as? JsonObject ?: JsonObject(emptyMap())
        if (routeId != mainSubscribeRouteId) return
        when (kind) {
            "thread_state" -> {
                val prev = _threadState.value
                val next = SuperWireCodec.decodeThreadState(payload)
                _threadState.value = next
                emitThreadTransitionEvents(prev, next)
                _lastSyncedAt.value = System.currentTimeMillis()
                scheduleDiskCachePersist()
            }
            "active_dispatches" -> {
                val list = (payload["dispatches"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeBotDispatchRecord) }
                    .orEmpty()
                _activeDispatches.value = list
                _lastSyncedAt.value = System.currentTimeMillis()
                scheduleDiskCachePersist()
            }
            "pending_bot_questions" -> {
                val list = (payload["questions"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodePendingQuestion) }
                    .orEmpty()
                _pendingBotQuestions.value = list
            }
            "dispatch_progress" -> {
                SuperWireCodec.decodeDispatchProgressEvent(payload)?.let { progress ->
                    _dispatchProgress.tryEmit(progress)
                }
            }
            "blueprints" -> {
                val list = (payload["blueprints"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeBlueprint) }
                    .orEmpty()
                _blueprints.value = list
                scheduleDiskCachePersist()
            }
            "cards" -> {
                val cards = (payload["cards"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeCardRef) }
                    .orEmpty()
                cards.forEach { card -> cardCache[card.cardId] = card }
                scheduleDiskCachePersist()
            }
            "host_demoted" -> {
                mainSubscribeRouteId = null
                onHostConflict()
            }
        }
    }

    private fun applyFullStatePayload(result: JsonObject) {
        val prevThread = _threadState.value
        (result["threadState"] as? JsonObject)?.let {
            val nextThread = SuperWireCodec.decodeThreadState(it)
            _threadState.value = nextThread
            emitThreadTransitionEvents(prevThread, nextThread)
        }
        (result["activeDispatches"] as? JsonArray)?.let { arr ->
            _activeDispatches.value = arr.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeBotDispatchRecord) }
        }
        (result["pendingBotQuestions"] as? JsonArray)?.let { arr ->
            _pendingBotQuestions.value = arr.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodePendingQuestion) }
        }
        (result["blueprints"] as? JsonArray)?.let { arr ->
            _blueprints.value = arr.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeBlueprint) }
        }
        (result["cards"] as? JsonArray)?.let { arr ->
            arr.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeCardRef) }
                .forEach { card -> cardCache[card.cardId] = card }
        }
        _lastSyncedAt.value = System.currentTimeMillis()
        scheduleDiskCachePersist()
    }

    private fun emitThreadTransitionEvents(prev: SuperThreadState, next: SuperThreadState) {
        val runId = "remote-${activeEpoch}"
        if (!prev.busy && next.busy) {
            _superThreadEvents.tryEmit(RuntimeEvent.RunStarted(runId = runId, startedAt = System.currentTimeMillis()))
        }
        if (next.busy && next.streamingReasoning.length > prev.streamingReasoning.length &&
            next.streamingReasoning.startsWith(prev.streamingReasoning)
        ) {
            _superThreadEvents.tryEmit(
                RuntimeEvent.ReasoningDelta(
                    runId = runId,
                    text = next.streamingReasoning.substring(prev.streamingReasoning.length),
                ),
            )
        }
        if (next.busy && next.streamingText.length > prev.streamingText.length &&
            next.streamingText.startsWith(prev.streamingText)
        ) {
            _superThreadEvents.tryEmit(
                RuntimeEvent.TextDelta(
                    runId = runId,
                    text = next.streamingText.substring(prev.streamingText.length),
                ),
            )
        }
        val prevTools = prev.streamingSteps.filterIsInstance<AssistantStep.Tool>()
            .associateBy { it.trace.invocationKey }
        val nextTools = next.streamingSteps.filterIsInstance<AssistantStep.Tool>()
        for (step in nextTools) {
            val trace = step.trace
            val key = trace.invocationKey
            val prevTrace = prevTools[key]?.trace
            if (prevTrace == null) {
                _superThreadEvents.tryEmit(
                    RuntimeEvent.ToolStarted(
                        runId = runId,
                        callId = key,
                        name = trace.name,
                        arguments = trace.arguments,
                        startedAt = trace.startedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        rawArguments = trace.rawArguments,
                    ),
                )
            }
            if ((trace.status == ToolActivityStatus.DONE || trace.status == ToolActivityStatus.FAILED) &&
                (prevTrace == null || prevTrace.status == ToolActivityStatus.RUNNING)
            ) {
                _superThreadEvents.tryEmit(
                    RuntimeEvent.ToolFinished(
                        runId = runId,
                        callId = key,
                        name = trace.name,
                        result = trace.output.orEmpty(),
                        isError = trace.status == ToolActivityStatus.FAILED,
                        durationMs = trace.durationMs,
                        payload = trace.resultPayload,
                        details = trace.resultDetails,
                    ),
                )
            }
        }
        if (prev.busy && !next.busy) {
            val err = next.error?.takeIf { it.isNotBlank() }
            if (err != null) {
                _superThreadEvents.tryEmit(RuntimeEvent.RunFailed(runId = runId, message = err))
            } else {
                val lastAssistant = next.messages.lastOrNull { it.role == AssistantRole.ASSISTANT }
                _superThreadEvents.tryEmit(
                    RuntimeEvent.RunFinished(
                        runId = runId,
                        text = lastAssistant?.text.orEmpty(),
                        status = RunStatus.DONE,
                        finishedAt = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    private fun loadDiskCacheAsync() {
        scope.launch(Dispatchers.IO) {
            if (!cacheFile.isFile) return@launch
            runCatching {
                val obj = JSON.parseToJsonElement(cacheFile.readText(Charsets.UTF_8)).jsonObject
                if (_threadState.value.messages.isEmpty()) {
                    (obj["threadState"] as? JsonObject)?.let {
                        val decoded = SuperWireCodec.decodeThreadState(it)
                        _threadState.value = decoded.copy(busy = false, streamingText = "", streamingReasoning = "")
                    }
                    (obj["activeDispatches"] as? JsonArray)?.let { arr ->
                        _activeDispatches.value = arr.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeBotDispatchRecord) }
                    }
                    (obj["blueprints"] as? JsonArray)?.let { arr ->
                        _blueprints.value = arr.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeBlueprint) }
                    }
                    (obj["cards"] as? JsonArray)?.let { arr ->
                        arr.mapNotNull { (it as? JsonObject)?.let(SuperWireCodec::decodeCardRef) }
                            .forEach { card -> cardCache[card.cardId] = card }
                    }
                    _lastSyncedAt.value = (obj["savedAt"] as? JsonPrimitive)?.longOrNull
                }
            }.onFailure { err ->
                logWarn("RemoteSuperClient", "Failed to read cached Super state", err)
            }
        }
    }

    private fun scheduleDiskCachePersist() {
        cachePersistJob?.cancel()
        cachePersistJob = scope.launch(Dispatchers.IO) {
            delay(1_000L)
            cacheSaveMutex.withLock {
                runCatching {
                    cacheDir.mkdirs()
                    val cardsSnapshot = allCards()
                    val payload = buildJsonObject {
                        put("savedAt", _lastSyncedAt.value ?: System.currentTimeMillis())
                        put("threadState", SuperWireCodec.encodeThreadState(_threadState.value))
                        put(
                            "activeDispatches",
                            buildJsonArray { _activeDispatches.value.forEach { add(SuperWireCodec.encodeBotDispatchRecord(it)) } },
                        )
                        put("blueprints", buildJsonArray { _blueprints.value.forEach { add(SuperWireCodec.encodeBlueprint(it)) } })
                        if (cardsSnapshot.isNotEmpty()) {
                            put("cards", buildJsonArray { cardsSnapshot.forEach { add(SuperWireCodec.encodeCardRef(it)) } })
                        }
                    }
                    val tmp = File(cacheDir, "remote_cache.json.tmp")
                    tmp.writeText(payload.toString(), Charsets.UTF_8)
                    if (!tmp.renameTo(cacheFile)) {
                        cacheFile.writeText(payload.toString(), Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
        }
    }

    private suspend fun parseReadOnlyJsonl(jsonl: String): List<AssistantMessage> {
        if (jsonl.isBlank()) return emptyList()
        val mapped = withContext(Dispatchers.IO) {
            try {
                cacheDir.mkdirs()
                val tmp = File(cacheDir, "readonly_snapshot_${System.nanoTime()}.jsonl")
                try {
                    AtomicFileIo.writeTextAtomicallySync(tmp, jsonl)
                    val manager = SessionManager.open(tmp.absolutePath.toPath(), FileSystem.SYSTEM)
                    try {
                        val entries = manager.getBranch()
                        HistoryMapper.mapEntries(entries, settleUnfinishedTools = true)
                    } finally {
                        runCatching { manager.close() }
                    }
                } finally {
                    runCatching { tmp.delete() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
        if (!mapped.isNullOrEmpty()) {
            return SuperThreadEngine.sanitizeHistory(mapped)
        }
        val out = mutableListOf<AssistantMessage>()
        var nextId = 1L
        for (line in jsonl.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val entry = runCatching { JSON.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: continue
            if ((entry["type"] as? JsonPrimitive)?.contentOrNull != "message") continue
            val msgObj = entry["message"] as? JsonObject ?: continue
            val roleStr = (msgObj["role"] as? JsonPrimitive)?.contentOrNull ?: continue
            val role = when (roleStr) {
                "user" -> AssistantRole.USER
                "assistant" -> AssistantRole.ASSISTANT
                else -> continue
            }
            val text = extractMessageText(msgObj["content"]).trim()
            if (text.isEmpty()) continue
            val ts = (msgObj["timestamp"] as? JsonPrimitive)?.longOrNull
                ?: (entry["timestamp"] as? JsonPrimitive)?.longOrNull
                ?: 0L
            out += AssistantMessage(
                id = nextId++,
                role = role,
                text = text,
                status = MessageStatus.DONE,
                startedAt = ts,
            )
        }
        return SuperThreadEngine.sanitizeHistory(out)
    }

    private fun extractMessageText(element: kotlinx.serialization.json.JsonElement?): String {
        if (element is JsonPrimitive && element.isString) return element.content
        if (element is JsonArray) {
            return element.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                if ((obj["type"] as? JsonPrimitive)?.contentOrNull == "text") {
                    (obj["text"] as? JsonPrimitive)?.contentOrNull
                } else {
                    null
                }
            }.joinToString("\n")
        }
        return ""
    }

    private fun sha256Short(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val CALL_TIMEOUT_MS = 20_000L
        private const val MAX_CLIENT_ATTACHMENT_BYTES = 20L * 1024L * 1024L
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}

class RemoteSuperCallException(val error: RemoteCallError) : Exception(error.message)
