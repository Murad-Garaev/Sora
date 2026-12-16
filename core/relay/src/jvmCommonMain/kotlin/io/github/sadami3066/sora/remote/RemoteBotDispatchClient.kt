package io.github.sadami3066.sora.remote

import io.github.sadami3066.sora.data.relay.HistoryWireCodec
import io.github.sadami3066.sora.data.relay.RelayFrames
import io.github.sadami3066.sora.data.relay.RemoteCallOutcome
import io.github.sadami3066.sora.data.relay.RouteImagePart
import io.github.sadami3066.sora.data.relay.SuperWireCodec
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchMilestone
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotDispatchStatus
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.DispatchedArtifactRef
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.SessionUsage
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.logWarn
import io.github.sadami3066.sora.runtime.superagent.RemoteBotDispatchGateway
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

class RemoteBotDispatchClient(
    private val transport: RemoteAgentTransport,
    private val remoteFileClient: RemoteFileClient,
    private val remoteArtifactClient: RemoteArtifactClient,
    private val artifactCacheDir: File,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) : RemoteBotDispatchGateway {

    private data class TrackedRoute(
        val routeId: String,
        val dispatchId: String,
        val deviceId: String,
        val botId: String,
        val botRef: String,
        val botName: String,
    )

    private val _progressEvents = MutableSharedFlow<BotDispatchProgressEvent>(extraBufferCapacity = 256)
    override val progressEvents: SharedFlow<BotDispatchProgressEvent> = _progressEvents.asSharedFlow()

    private val _milestones = MutableSharedFlow<BotDispatchMilestone>(extraBufferCapacity = 128)
    override val milestones: SharedFlow<BotDispatchMilestone> = _milestones.asSharedFlow()

    private val _deviceLinkEvents = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 64)
    override val deviceLinkEvents: Flow<Pair<String, Boolean>> = _deviceLinkEvents.asSharedFlow()

    private val activeRoutes = ConcurrentHashMap<String, TrackedRoute>()
    private val resumeRoutes = ConcurrentHashMap<String, TrackedRoute>()
    private val trackedDispatches = ConcurrentHashMap<String, BotDispatchRecord>()
    private val settledMilestones = ConcurrentHashMap.newKeySet<String>()
    private val lastResumeDeltaProgressMs = ConcurrentHashMap<String, Long>()

    init {
        scope.launch {
            transport.remoteEvents.collect { event ->
                handleRemoteEvent(event.routeId, event.event)
            }
        }
        scope.launch {
            transport.streamClosures.collect { closure ->
                when (closure) {
                    is RemoteStreamClosed.PeerOffline -> markDeviceOffline(closure.deviceId)
                    is RemoteStreamClosed.PeerReconnected -> {
                        markDeviceOnline(closure.deviceId)
                        val affected = trackedDispatches.values.filter { it.deviceId == closure.deviceId }
                        if (affected.isNotEmpty()) {
                            launch { reattachActiveDispatches(affected) }
                        }
                    }
                    is RemoteStreamClosed.RouteRejected -> {
                        val route = activeRoutes.remove(closure.routeId) ?: resumeRoutes.remove(closure.routeId)
                        if (route != null && !settledMilestones.contains(route.dispatchId)) {
                            trackedDispatches[route.dispatchId]?.let { rec ->
                                launch { checkDispatchState(rec) }
                            }
                        }
                    }
                    RemoteStreamClosed.TransportDisconnected -> {
                        activeRoutes.clear()
                        resumeRoutes.clear()
                        val affectedDevices = trackedDispatches.values.map { it.deviceId }.distinct()
                        affectedDevices.forEach { devId -> markDeviceOffline(devId) }
                    }
                }
            }
        }
    }

    override suspend fun dispatch(
        blueprint: BotBlueprint,
        dispatchId: String,
        message: String,
        images: List<ImagePart>,
        attachmentPaths: List<String>,
    ): BotDispatchRecord {
        settledMilestones.remove(dispatchId)
        val wireImages = RelayFrames.imagesArray(images.map { RouteImagePart(it.data, it.mimeType) })
        val params = buildJsonObject {
            put("botId", blueprint.botId)
            put("dispatchId", dispatchId)
            put("text", message)
            if (wireImages.isNotEmpty()) put("images", wireImages)
        }
        var assignedRouteId: String? = null
        val outcome = transport.callWithOutcome(
            to = blueprint.deviceId,
            method = "bot.dispatch",
            params = params,
            timeoutMillis = DISPATCH_CALL_TIMEOUT_MS,
            onRouteId = { rid ->
                assignedRouteId = rid
                activeRoutes[rid] = TrackedRoute(
                    routeId = rid,
                    dispatchId = dispatchId,
                    deviceId = blueprint.deviceId,
                    botId = blueprint.botId,
                    botRef = blueprint.ref,
                    botName = blueprint.name,
                )
            },
        )
        return when (outcome) {
            is RemoteCallOutcome.Ok -> {
                val queued = (outcome.result?.get("queued") as? JsonPrimitive)?.booleanOrNull == true
                val now = clock()
                val record = BotDispatchRecord(
                    dispatchId = dispatchId,
                    botRef = blueprint.ref,
                    botId = blueprint.botId,
                    botName = blueprint.name,
                    botAvatar = blueprint.avatar,
                    deviceId = blueprint.deviceId,
                    deviceName = blueprint.deviceName,
                    status = if (queued) BotDispatchStatus.QUEUED else BotDispatchStatus.RUNNING,
                    promptPreview = message.take(MAX_PROMPT_PREVIEW),
                    startedAt = now,
                    updatedAt = now,
                    lastProgressAt = now,
                )
                trackedDispatches[dispatchId] = record
                record
            }
            is RemoteCallOutcome.Failed -> {
                assignedRouteId?.let { activeRoutes.remove(it) }
                throw IllegalStateException(outcome.error.message)
            }
        }
    }

    override suspend fun steer(blueprint: BotBlueprint, message: String) {
        val params = buildJsonObject {
            put("botId", blueprint.botId)
            put("text", message)
        }
        when (val outcome = transport.callWithOutcome(blueprint.deviceId, "bot.steer", params)) {
            is RemoteCallOutcome.Ok -> Unit
            is RemoteCallOutcome.Failed -> throw IllegalStateException(outcome.error.message)
        }
    }

    override suspend fun stop(blueprint: BotBlueprint) {
        val params = buildJsonObject {
            put("botId", blueprint.botId)
            put("cancelQueuedDispatches", true)
        }
        when (val outcome = transport.callWithOutcome(blueprint.deviceId, "bot.abort", params)) {
            is RemoteCallOutcome.Ok -> Unit
            is RemoteCallOutcome.Failed -> throw IllegalStateException(outcome.error.message)
        }
    }

    override suspend fun inspect(blueprint: BotBlueprint, tail: Int): BotInspectResult {
        val clampedTail = tail.coerceIn(1, 200)
        val params = buildJsonObject {
            put("botId", blueprint.botId)
            put("tail", clampedTail)
        }
        val result = when (val outcome = transport.callWithOutcome(blueprint.deviceId, "bot.history", params)) {
            is RemoteCallOutcome.Ok -> outcome.result ?: JsonObject(emptyMap())
            is RemoteCallOutcome.Failed -> throw IllegalStateException(outcome.error.message)
        }
        val structured = (result["structuredMessages"] as? JsonArray)
            ?: (result["messages"] as? JsonArray)
        val messages = HistoryWireCodec.decodeMessages(structured)
        val busy = (result["busy"] as? JsonPrimitive)?.booleanOrNull == true
        val activeStepText = (result["activeStepText"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val pendingQuestion = (result["pendingQuestion"] as? JsonObject)?.let(SuperWireCodec::decodePendingQuestion)
        val usage = (result["usage"] as? JsonObject)?.let(::decodeUsage)
        val activeDispatch = trackedDispatches.values.firstOrNull {
            it.deviceId == blueprint.deviceId && it.botId == blueprint.botId
        }
        return BotInspectResult(
            botRef = blueprint.ref,
            botId = blueprint.botId,
            botName = blueprint.name,
            deviceId = blueprint.deviceId,
            busy = busy,
            activeStepText = activeStepText,
            historyMessages = messages,
            pendingQuestion = pendingQuestion,
            usage = usage,
            activeDispatch = activeDispatch,
        )
    }

    override suspend fun compact(blueprint: BotBlueprint) {
        val params = buildJsonObject { put("botId", blueprint.botId) }
        when (val outcome = transport.callWithOutcome(blueprint.deviceId, "bot.compact", params, timeoutMillis = COMPACT_TIMEOUT_MS)) {
            is RemoteCallOutcome.Ok -> Unit
            is RemoteCallOutcome.Failed -> throw IllegalStateException(outcome.error.message)
        }
    }

    override suspend fun answerQuestion(
        blueprint: BotBlueprint,
        requestId: String,
        answers: List<QuestionAnswer>,
        bySuper: Boolean,
    ) {
        val params = buildJsonObject {
            put("botId", blueprint.botId)
            put("approvalId", requestId)
            put("answers", RelayFrames.questionAnswersArray(answers))
        }
        when (val outcome = transport.callWithOutcome(blueprint.deviceId, "bot.approval", params)) {
            is RemoteCallOutcome.Ok -> Unit
            is RemoteCallOutcome.Failed -> throw IllegalStateException(outcome.error.message)
        }
    }

    override suspend fun dismissQuestion(
        blueprint: BotBlueprint,
        requestId: String,
        bySuper: Boolean,
    ) {
        val params = buildJsonObject {
            put("botId", blueprint.botId)
            put("approvalId", requestId)
            put("dismissed", true)
        }
        when (val outcome = transport.callWithOutcome(blueprint.deviceId, "bot.approval", params)) {
            is RemoteCallOutcome.Ok -> Unit
            is RemoteCallOutcome.Failed -> throw IllegalStateException(outcome.error.message)
        }
    }

    override suspend fun stageInputFile(
        deviceId: String,
        botId: String,
        relativePath: String,
        file: File,
    ): String? {
        if (!file.isFile) return null
        val cleanRel = RelayFrames.validateRelativeWorkspacePath(relativePath, allowEmpty = false)
        return withContext(Dispatchers.IO) {
            val outcome = file.inputStream().use { input ->
                remoteFileClient.uploadFromStream(
                    deviceId = deviceId,
                    botId = botId,
                    remotePath = cleanRel,
                    inputStream = input,
                    totalBytes = file.length(),
                    overwrite = true,
                )
            }
            when (outcome) {
                is RemoteFileResult.Ok -> cleanRel
                is RemoteFileResult.Error -> null
            }
        }
    }

    override suspend fun resolveArtifactFile(artifact: DispatchedArtifactRef): File? {
        val parsedRef = SuperRuntime.parseCanonicalBotRef(artifact.botRef)
        val deviceId = artifact.remoteDeviceId?.takeIf { it.isNotBlank() } ?: parsedRef?.first ?: return null
        val botId = artifact.remoteBotId?.takeIf { it.isNotBlank() } ?: parsedRef?.second ?: return null
        val artifactId = artifact.remoteArtifactId?.takeIf { it.isNotBlank() } ?: artifact.artifactId
        if (deviceId == SuperRuntime.DEFAULT_LOCAL_DEVICE_ID) {
            val localFile = File(artifact.path)
            if (localFile.isFile) return localFile
        }
        return when (
            val outcome = RemotePresentFetcher.fetch(
                deviceId = deviceId,
                remoteBotId = botId,
                workspaceRoot = artifactCacheDir,
                artifactId = artifactId,
                path = artifact.path,
                name = artifact.name,
                expectedSize = artifact.sizeBytes,
                remoteArtifactClient = remoteArtifactClient,
                remoteFileClient = remoteFileClient,
            )
        ) {
            is RemoteArtifactResult.Ok -> outcome.file
            else -> null
        }
    }

    override suspend fun reattachActiveDispatches(dispatches: List<BotDispatchRecord>) {
        for (record in dispatches) {
            if (settledMilestones.contains(record.dispatchId)) continue
            trackedDispatches[record.dispatchId] = record
            checkDispatchState(record)
        }
    }

    override fun markDeviceOffline(deviceId: String) {
        var matched = false
        trackedDispatches.forEach { (id, rec) ->
            if (rec.deviceId == deviceId) {
                matched = true
                trackedDispatches[id] = rec.copy(linkOffline = true, updatedAt = clock())
            }
        }
        if (matched) {
            _deviceLinkEvents.tryEmit(deviceId to true)
        }
    }

    override fun markDeviceOnline(deviceId: String) {
        var matched = false
        trackedDispatches.forEach { (id, rec) ->
            if (rec.deviceId == deviceId && rec.linkOffline) {
                matched = true
                trackedDispatches[id] = rec.copy(linkOffline = false, updatedAt = clock())
            }
        }
        if (matched) {
            _deviceLinkEvents.tryEmit(deviceId to false)
        }
    }

    override suspend fun probeDispatchState(record: BotDispatchRecord) {
        trackedDispatches.putIfAbsent(record.dispatchId, record)
        checkDispatchState(record)
    }

    override suspend fun setBotEnabledInSuper(blueprint: BotBlueprint, enabled: Boolean) {
        val params = buildJsonObject {
            put("botId", blueprint.botId)
            put("enabledInSuper", enabled)
        }
        when (val outcome = transport.callWithOutcome(blueprint.deviceId, "bot.manage.update", params)) {
            is RemoteCallOutcome.Ok -> Unit
            is RemoteCallOutcome.Failed -> {
                logWarn(
                    "RemoteBotDispatchClient",
                    "Failed to sync enabledInSuper=$enabled for ${blueprint.ref}: ${outcome.error.message}",
                )
            }
        }
    }

    private suspend fun checkDispatchState(record: BotDispatchRecord) {
        if (settledMilestones.contains(record.dispatchId)) return
        if (record.deviceId !in transport.onlineDevices.value) return
        val outcome = runCatching {
            transport.callWithOutcome(
                to = record.deviceId,
                method = "bot.state",
                params = buildJsonObject {
                    put("botId", record.botId)
                    put("dispatchId", record.dispatchId)
                },
            )
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            return
        }
        if (outcome is RemoteCallOutcome.Failed) {
            if (outcome.error.code in ORPHAN_ERROR_CODES) {
                emitTerminalMilestone(
                    TrackedRoute(
                        routeId = "",
                        dispatchId = record.dispatchId,
                        deviceId = record.deviceId,
                        botId = record.botId,
                        botRef = record.botRef,
                        botName = record.botName,
                    ),
                    "failed",
                    buildJsonObject {
                        put("error", outcome.error.message.ifBlank { "Remote bot or session no longer exists" })
                        put("timestamp", clock())
                    },
                )
            }
            return
        }
        val res = (outcome as? RemoteCallOutcome.Ok)?.result ?: return
        val resultObj = res["dispatchResult"] as? JsonObject
        if (resultObj != null) {
            val kind = (resultObj["kind"] as? JsonPrimitive)?.contentOrNull ?: return
            val payload = resultObj["payload"] as? JsonObject ?: JsonObject(emptyMap())
            emitTerminalMilestone(
                TrackedRoute(
                    routeId = "",
                    dispatchId = record.dispatchId,
                    deviceId = record.deviceId,
                    botId = record.botId,
                    botRef = record.botRef,
                    botName = record.botName,
                ),
                kind,
                payload,
            )
            return
        }
        val dispatchActive = (res["dispatchActive"] as? JsonPrimitive)?.booleanOrNull == true
        val busy = (res["busy"] as? JsonPrimitive)?.booleanOrNull == true
        if (dispatchActive || busy) {
            attachResumeWatch(record)
            val activeStepText = (res["activeStepText"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val isProgress = !activeStepText.isNullOrBlank() && activeStepText != record.activeStepText
            if (isProgress) {
                trackedDispatches[record.dispatchId]?.let { prev ->
                    trackedDispatches[record.dispatchId] = prev.copy(
                        activeStepText = activeStepText,
                        updatedAt = clock(),
                        lastProgressAt = clock(),
                    )
                }
            }
            _progressEvents.tryEmit(
                BotDispatchProgressEvent.StatusChanged(
                    botRef = record.botRef,
                    dispatchId = record.dispatchId,
                    status = record.status,
                    activeStepText = activeStepText,
                    isProgress = isProgress,
                ),
            )
        } else {
            // Remote bot is idle and has no active/recent result for this dispatchId -> clean up orphan dispatch.
            emitTerminalMilestone(
                TrackedRoute(
                    routeId = "",
                    dispatchId = record.dispatchId,
                    deviceId = record.deviceId,
                    botId = record.botId,
                    botRef = record.botRef,
                    botName = record.botName,
                ),
                "failed",
                buildJsonObject {
                    put("error", "Remote dispatch is no longer running on target device")
                    put("timestamp", clock())
                },
            )
        }
    }

    private suspend fun attachResumeWatch(record: BotDispatchRecord) {
        if (resumeRoutes.values.any { it.dispatchId == record.dispatchId }) return
        var routeId: String? = null
        val outcome = transport.callWithOutcome(
            to = record.deviceId,
            method = "bot.resume",
            params = buildJsonObject {
                put("botId", record.botId)
                put("sessionId", "__active__")
                put("tail", true)
            },
            onRouteId = { rid ->
                routeId = rid
                resumeRoutes[rid] = TrackedRoute(
                    routeId = rid,
                    dispatchId = record.dispatchId,
                    deviceId = record.deviceId,
                    botId = record.botId,
                    botRef = record.botRef,
                    botName = record.botName,
                )
            },
        )
        if (outcome is RemoteCallOutcome.Failed) {
            routeId?.let { resumeRoutes.remove(it) }
        } else {
            val busy = ((outcome as? RemoteCallOutcome.Ok)?.result?.get("busy") as? JsonPrimitive)?.booleanOrNull == true
            if (!busy) {
                routeId?.let { resumeRoutes.remove(it) }
                checkDispatchStateAfterResume(record)
            }
        }
    }

    private suspend fun checkDispatchStateAfterResume(record: BotDispatchRecord) {
        if (settledMilestones.contains(record.dispatchId)) return
        val outcome = transport.callWithOutcome(
            to = record.deviceId,
            method = "bot.state",
            params = buildJsonObject {
                put("botId", record.botId)
                put("dispatchId", record.dispatchId)
            },
        )
        if (outcome is RemoteCallOutcome.Failed) {
            if (outcome.error.code in ORPHAN_ERROR_CODES) {
                emitTerminalMilestone(
                    TrackedRoute(
                        routeId = "",
                        dispatchId = record.dispatchId,
                        deviceId = record.deviceId,
                        botId = record.botId,
                        botRef = record.botRef,
                        botName = record.botName,
                    ),
                    "failed",
                    buildJsonObject {
                        put("error", outcome.error.message.ifBlank { "Remote bot or session no longer exists" })
                        put("timestamp", clock())
                    },
                )
            }
            return
        }
        val res = (outcome as? RemoteCallOutcome.Ok)?.result ?: return
        val resultObj = res["dispatchResult"] as? JsonObject
        if (resultObj != null) {
            val kind = (resultObj["kind"] as? JsonPrimitive)?.contentOrNull ?: return
            val payload = resultObj["payload"] as? JsonObject ?: JsonObject(emptyMap())
            emitTerminalMilestone(
                TrackedRoute(
                    routeId = "",
                    dispatchId = record.dispatchId,
                    deviceId = record.deviceId,
                    botId = record.botId,
                    botRef = record.botRef,
                    botName = record.botName,
                ),
                kind,
                payload,
            )
            return
        }
        val dispatchActive = (res["dispatchActive"] as? JsonPrimitive)?.booleanOrNull == true
        val busy = (res["busy"] as? JsonPrimitive)?.booleanOrNull == true
        if (!dispatchActive && !busy) {
            emitTerminalMilestone(
                TrackedRoute(
                    routeId = "",
                    dispatchId = record.dispatchId,
                    deviceId = record.deviceId,
                    botId = record.botId,
                    botRef = record.botRef,
                    botName = record.botName,
                ),
                "failed",
                buildJsonObject {
                    put("error", "Remote dispatch is no longer running on target device")
                    put("timestamp", clock())
                },
            )
        }
    }

    private fun handleRemoteEvent(routeId: String, event: JsonObject) {
        val type = (event["type"] as? JsonPrimitive)?.contentOrNull ?: return
        val active = activeRoutes[routeId]
        val resume = resumeRoutes[routeId]
        if (active == null && resume == null) return

        if (type == "agent_settled") {
            activeRoutes.remove(routeId)
            val settledResume = resumeRoutes.remove(routeId)
            if (settledResume != null && !settledMilestones.contains(settledResume.dispatchId)) {
                trackedDispatches[settledResume.dispatchId]?.let { rec ->
                    scope.launch { checkDispatchStateAfterResume(rec) }
                }
            }
            return
        }

        if (active != null && type == "dispatch_event") {
            val eventDispatchId = (event["dispatchId"] as? JsonPrimitive)?.contentOrNull
            if (eventDispatchId != null && eventDispatchId != active.dispatchId) return
            val kind = (event["kind"] as? JsonPrimitive)?.contentOrNull ?: return
            val payload = event["payload"] as? JsonObject ?: JsonObject(emptyMap())
            when (kind) {
                "status" -> {
                    val status = (payload["status"] as? JsonPrimitive)?.contentOrNull
                        ?.let { runCatching { BotDispatchStatus.valueOf(it) }.getOrNull() }
                        ?: BotDispatchStatus.RUNNING
                    val activeStepText = (payload["activeStepText"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    var isProgress = true
                    trackedDispatches[active.dispatchId]?.let { prev ->
                        isProgress = status != prev.status ||
                            (!activeStepText.isNullOrBlank() && activeStepText != prev.activeStepText)
                        trackedDispatches[active.dispatchId] = prev.copy(
                            status = status,
                            activeStepText = activeStepText ?: prev.activeStepText,
                            updatedAt = clock(),
                            lastProgressAt = if (isProgress) clock() else prev.lastProgressAt,
                        )
                    }
                    _progressEvents.tryEmit(
                        BotDispatchProgressEvent.StatusChanged(
                            botRef = active.botRef,
                            dispatchId = active.dispatchId,
                            status = status,
                            activeStepText = activeStepText,
                            isProgress = isProgress,
                        ),
                    )
                }
                "question_requested" -> {
                    val question = (payload["question"] as? JsonObject)?.let(SuperWireCodec::decodePendingQuestion) ?: return
                    trackedDispatches[active.dispatchId]?.let { prev ->
                        trackedDispatches[active.dispatchId] = prev.copy(
                            status = BotDispatchStatus.WAITING_INPUT,
                            pendingQuestion = question,
                            updatedAt = clock(),
                            lastProgressAt = clock(),
                        )
                    }
                    _progressEvents.tryEmit(
                        BotDispatchProgressEvent.ApprovalRequested(
                            botRef = active.botRef,
                            dispatchId = active.dispatchId,
                            question = question,
                        ),
                    )
                }
                "question_resolved" -> {
                    val requestId = (payload["requestId"] as? JsonPrimitive)?.contentOrNull ?: return
                    trackedDispatches[active.dispatchId]?.let { prev ->
                        trackedDispatches[active.dispatchId] = prev.copy(
                            status = BotDispatchStatus.RUNNING,
                            pendingQuestion = null,
                            updatedAt = clock(),
                            lastProgressAt = clock(),
                        )
                    }
                    _progressEvents.tryEmit(
                        BotDispatchProgressEvent.ApprovalResolved(
                            botRef = active.botRef,
                            dispatchId = active.dispatchId,
                            requestId = requestId,
                        ),
                    )
                }
                "completed", "failed", "aborted" -> {
                    emitTerminalMilestone(active, kind, payload)
                }
            }
            return
        }

        if (resume != null) {
            val now = clock()
            when (type) {
                "agent_start" -> {
                    emitResumeProgress(resume, stepText = null, now = now)
                }
                "text_delta", "reasoning_delta" -> {
                    val lastAt = lastResumeDeltaProgressMs[resume.dispatchId] ?: 0L
                    if (now - lastAt >= RESUME_DELTA_PROGRESS_THROTTLE_MS) {
                        lastResumeDeltaProgressMs[resume.dispatchId] = now
                        emitResumeProgress(resume, stepText = null, now = now)
                    }
                }
                "tool_call" -> {
                    val name = (event["name"] as? JsonPrimitive)?.contentOrNull ?: return
                    lastResumeDeltaProgressMs[resume.dispatchId] = now
                    emitResumeProgress(resume, stepText = "Running $name", now = now)
                }
                "tool_result" -> {
                    val name = (event["toolName"] as? JsonPrimitive)?.contentOrNull
                        ?: (event["name"] as? JsonPrimitive)?.contentOrNull
                    lastResumeDeltaProgressMs[resume.dispatchId] = now
                    emitResumeProgress(
                        resume,
                        stepText = name?.let { "Completed $it" },
                        now = now,
                    )
                }
                "approval_request" -> {
                    val approvalId = (event["approvalId"] as? JsonPrimitive)?.contentOrNull ?: return
                    val resolved = (event["resolved"] as? JsonPrimitive)?.booleanOrNull == true
                    if (resolved) {
                        _progressEvents.tryEmit(
                            BotDispatchProgressEvent.ApprovalResolved(
                                botRef = resume.botRef,
                                dispatchId = resume.dispatchId,
                                requestId = approvalId,
                            ),
                        )
                    } else {
                        val questions = RelayFrames.parseQuestions(event["questions"])
                        val toolCallId = (event["toolCallId"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        val pq = io.github.sadami3066.sora.runtime.PendingQuestion(
                            requestId = approvalId,
                            sessionId = "",
                            toolCallId = toolCallId,
                            questions = questions,
                        )
                        _progressEvents.tryEmit(
                            BotDispatchProgressEvent.ApprovalRequested(
                                botRef = resume.botRef,
                                dispatchId = resume.dispatchId,
                                question = pq,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun emitResumeProgress(route: TrackedRoute, stepText: String?, now: Long) {
        trackedDispatches[route.dispatchId]?.let { prev ->
            trackedDispatches[route.dispatchId] = prev.copy(
                status = BotDispatchStatus.RUNNING,
                activeStepText = stepText ?: prev.activeStepText,
                updatedAt = now,
                lastProgressAt = now,
            )
        }
        _progressEvents.tryEmit(
            BotDispatchProgressEvent.StatusChanged(
                botRef = route.botRef,
                dispatchId = route.dispatchId,
                status = BotDispatchStatus.RUNNING,
                activeStepText = stepText,
                isProgress = true,
            ),
        )
    }

    private fun emitTerminalMilestone(
        route: TrackedRoute,
        kind: String,
        payload: JsonObject,
    ) {
        if (!settledMilestones.add(route.dispatchId)) return
        trackedDispatches.remove(route.dispatchId)
        lastResumeDeltaProgressMs.remove(route.dispatchId)
        val ts = (payload["timestamp"] as? JsonPrimitive)?.longOrNull ?: clock()
        val artifacts = (payload["artifacts"] as? JsonArray)
            ?.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val parsed = SuperWireCodec.decodeArtifactRef(obj) ?: return@mapNotNull null
                if (parsed.remoteDeviceId.isNullOrBlank()) {
                    parsed.copy(
                        remoteDeviceId = route.deviceId,
                        remoteBotId = parsed.remoteBotId ?: route.botId,
                    )
                } else {
                    parsed
                }
            }
            .orEmpty()
        val cards = (payload["cards"] as? JsonArray)
            ?.mapNotNull { el -> (el as? JsonObject)?.let(SuperWireCodec::decodeCardRef) }
            .orEmpty()
        val milestone: BotDispatchMilestone = when (kind) {
            "completed" -> BotDispatchMilestone.Completed(
                dispatchId = route.dispatchId,
                botRef = route.botRef,
                botName = route.botName,
                summary = (payload["summary"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                artifacts = artifacts,
                cards = cards,
                timestamp = ts,
            )
            "aborted" -> BotDispatchMilestone.Aborted(
                dispatchId = route.dispatchId,
                botRef = route.botRef,
                botName = route.botName,
                timestamp = ts,
            )
            else -> BotDispatchMilestone.Failed(
                dispatchId = route.dispatchId,
                botRef = route.botRef,
                botName = route.botName,
                error = (payload["error"] as? JsonPrimitive)?.contentOrNull
                    ?: (payload["summary"] as? JsonPrimitive)?.contentOrNull
                    ?: "Dispatch failed",
                artifacts = artifacts,
                cards = cards,
                timestamp = ts,
            )
        }
        _milestones.tryEmit(milestone)
    }

    private fun decodeUsage(obj: JsonObject): SessionUsage = SessionUsage(
        contextTokens = (obj["contextTokens"] as? JsonPrimitive)?.longOrNull ?: 0L,
        contextWindow = (obj["contextWindow"] as? JsonPrimitive)?.longOrNull ?: 0L,
        inputTokens = (obj["inputTokens"] as? JsonPrimitive)?.longOrNull ?: 0L,
        outputTokens = (obj["outputTokens"] as? JsonPrimitive)?.longOrNull ?: 0L,
        cacheReadTokens = (obj["cacheReadTokens"] as? JsonPrimitive)?.longOrNull ?: 0L,
        cacheWriteTokens = (obj["cacheWriteTokens"] as? JsonPrimitive)?.longOrNull ?: 0L,
        cost = (obj["cost"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
    )

    private companion object {
        private const val DISPATCH_CALL_TIMEOUT_MS = 20_000L
        private const val COMPACT_TIMEOUT_MS = 60_000L
        private const val RESUME_DELTA_PROGRESS_THROTTLE_MS = 5_000L
        private const val MAX_PROMPT_PREVIEW = 180
        private val ORPHAN_ERROR_CODES = setOf("bot_not_found", "session_not_found", "not_found")
    }
}
