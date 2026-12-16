package io.github.sadami3066.sora.data.relay

import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.SuperCallerContext
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.logWarn
import io.github.sadami3066.sora.runtime.superagent.SuperOrchestrator
import java.io.File
import java.io.RandomAccessFile
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

class RemoteSuperServer(
    private val orchestrator: SuperOrchestrator,
    private val send: (JsonObject) -> Boolean,
    private val scope: CoroutineScope,
    private val isActiveHost: () -> Boolean,
    private val currentEpoch: () -> Long,
    private val onPrepareHandover: suspend (abortIfBusy: Boolean) -> Pair<Long, Long>,
    private val deviceLookup: (String) -> RelayDevice? = { null },
    private val onCancelHandover: suspend () -> Unit = {},
) {
    private val subLock = Any()
    private val mainSubscribers = ConcurrentHashMap<String, Subscriber>()
    private val uploadMutex = Mutex()
    private val activeUploads = HashMap<String, File>()
    private val seqCounter = AtomicLong(0L)
    private var mainBroadcastJob: Job? = null

    private data class Subscriber(
        val routeId: String,
        val deviceId: String,
    )

    init {
        startMainCollectors()
    }

    fun reset() {
        synchronized(subLock) {
            mainSubscribers.clear()
        }
        val staleUploads = synchronized(activeUploads) {
            val copy = activeUploads.values.toList()
            activeUploads.clear()
            copy
        }
        if (staleUploads.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                staleUploads.forEach { file ->
                    runCatching { file.delete() }
                    file.parentFile?.let { dir -> runCatching { if (dir.list()?.isEmpty() == true) dir.delete() } }
                }
            }
        }
    }

    fun notifyHostDemoted() {
        val event = buildSuperEvent("host_demoted", buildJsonObject { put("epoch", currentEpoch()) })
        broadcastMain(event)
        reset()
    }

    fun onPeerOffline(deviceId: String) {
        if (deviceId.isBlank()) return
        synchronized(subLock) {
            mainSubscribers.entries.removeIf { it.value.deviceId == deviceId }
        }
    }

    fun onRouteRejected(routeId: String) {
        if (routeId.isBlank()) return
        synchronized(subLock) {
            mainSubscribers.remove(routeId)
        }
    }

    suspend fun handle(frame: RelayServerFrame.Route) {
        try {
            val expectedEpoch = frame.params["expectedEpoch"]?.let { it as? JsonPrimitive }?.longOrNull
            val epoch = currentEpoch()
            if (frame.method == "super.cancel_handover") {
                if (expectedEpoch != null && epoch > 0L && expectedEpoch != epoch) {
                    reject(frame, "conflict", "super_host_changed: expected epoch $expectedEpoch, active $epoch")
                    return
                }
                onCancelHandover()
                respondOk(frame.id, buildJsonObject { put("ok", true) })
                return
            }
            if (!isActiveHost()) {
                reject(frame, "conflict", "super_host_changed")
                return
            }
            if (expectedEpoch != null && epoch > 0L && expectedEpoch != epoch) {
                reject(frame, "conflict", "super_host_changed: expected epoch $expectedEpoch, active $epoch")
                return
            }
            when (frame.method) {
                "super.state" -> handleState(frame)
                "super.subscribe" -> handleSubscribe(frame)
                "super.prompt" -> handlePrompt(frame)
                "super.abort" -> {
                    orchestrator.abortSuper()
                    respondOk(frame.id, buildJsonObject { put("ok", true) })
                }
                "super.compact" -> {
                    orchestrator.compactSuper()
                    respondOk(frame.id, buildStatePayload())
                }
                "super.reset" -> {
                    orchestrator.archiveAndResetSuper()
                    respondOk(frame.id, buildStatePayload())
                }
                "super.question" -> handleQuestion(frame)
                "super.models" -> handleModels(frame)
                "super.set_model" -> handleSetModel(frame)
                "super.set_thinking" -> handleSetThinking(frame)
                "super.team.list" -> handleTeamList(frame)
                "super.team.set" -> handleTeamSet(frame)
                "super.settings.get" -> handleSettingsGet(frame)
                "super.settings.set" -> handleSettingsSet(frame)
                "super.instructions.get" -> handleInstructionsGet(frame)
                "super.instructions.set" -> handleInstructionsSet(frame)
                "super.upload_attachment" -> handleUploadAttachment(frame)
                "super.artifact.read_chunk" -> handleArtifactReadChunk(frame)
                "super.prepare_handover" -> handlePrepareHandover(frame)
                "super.timers.list" -> handleTimersList(frame)
                "super.timers.save" -> handleTimersSave(frame)
                "super.timers.delete" -> handleTimersDelete(frame)
                "super.timers.toggle" -> handleTimersToggle(frame)
                "super.timers.run_now" -> handleTimersRunNow(frame)
                "super.bot.stop" -> handleBotStop(frame)
                "super.bot.question" -> handleBotQuestion(frame)
                "super.bot.inspect" -> handleBotInspect(frame)
                else -> reject(frame, "bad_request", "unknown method ${frame.method}")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (notFound: NoSuchElementException) {
            reject(frame, "not_found", notFound.message ?: "resource not found")
        } catch (illegal: IllegalArgumentException) {
            reject(frame, "bad_request", illegal.message ?: "invalid request")
        } catch (stateErr: IllegalStateException) {
            val code = if (stateErr.message == "super_busy") "conflict" else "internal"
            reject(frame, code, stateErr.message ?: "invalid state")
        } catch (error: Exception) {
            logWarn("RemoteSuperServer", "Failed to handle ${frame.method}", error)
            reject(frame, "internal", error.message ?: "super request failed")
        }
    }

    private suspend fun handleState(frame: RelayServerFrame.Route) {
        orchestrator.ensureStarted()
        respondOk(frame.id, buildStatePayload())
    }

    private suspend fun handleSubscribe(frame: RelayServerFrame.Route) {
        orchestrator.ensureStarted()
        synchronized(subLock) {
            mainSubscribers.entries.removeIf { it.value.deviceId == frame.from }
            mainSubscribers[frame.id] = Subscriber(routeId = frame.id, deviceId = frame.from)
        }
        respondOk(frame.id, buildStatePayload())
    }

    private suspend fun handlePrompt(frame: RelayServerFrame.Route) {
        val text = frame.params.str("text").orEmpty()
        val images = RelayFrames.parseImages(frame.params).map { ImagePart(data = it.data, mimeType = it.mimeType) }
        val steer = frame.params.bool("steer") ?: false
        val callerId = frame.from
        val knownDevice = deviceLookup(callerId)
        val callerName = knownDevice?.name?.takeIf { it.isNotBlank() } ?: callerId
        val callerPlatform = knownDevice?.platform?.takeIf { it.isNotBlank() } ?: "unknown"
        val caller = SuperCallerContext(deviceId = callerId, deviceName = callerName, platform = callerPlatform)
        orchestrator.ensureStarted()
        if (steer && orchestrator.threadState.value.busy) {
            orchestrator.steer(text, images, caller)
        } else {
            orchestrator.send(text, images, caller)
        }
        respondOk(frame.id, buildJsonObject { put("ok", true) })
    }

    private suspend fun handleQuestion(frame: RelayServerFrame.Route) {
        val requestId = frame.params.str("requestId")
            ?: throw IllegalArgumentException("requestId is required")
        val dismissed = frame.params.bool("dismissed") ?: false
        orchestrator.ensureStarted()
        if (dismissed) {
            orchestrator.cancelSuperQuestion(requestId)
        } else {
            val answers = SuperWireCodec.decodeAnswers(frame.params["answers"] as? JsonArray)
            orchestrator.answerSuperQuestion(requestId, answers)
        }
        respondOk(frame.id, buildJsonObject { put("ok", true) })
    }

    private suspend fun handleModels(frame: RelayServerFrame.Route) {
        val catalog = orchestrator.listSuperModels()
        respondOk(
            frame.id,
            if (catalog != null) SuperWireCodec.encodeModelCatalog(catalog) else buildJsonObject { put("providers", buildJsonArray {}) },
        )
    }

    private suspend fun handleSetModel(frame: RelayServerFrame.Route) {
        val providerId = frame.params.str("providerId") ?: throw IllegalArgumentException("providerId is required")
        val modelId = frame.params.str("modelId") ?: throw IllegalArgumentException("modelId is required")
        val thinking = SuperWireCodec.parseThinkingLevel(frame.params.str("thinkingLevel")) ?: ThinkingLevel.OFF
        orchestrator.changeSuperModel(providerId, modelId, thinking)
        respondOk(frame.id, buildJsonObject { put("ok", true) })
    }

    private suspend fun handleSetThinking(frame: RelayServerFrame.Route) {
        val thinking = SuperWireCodec.parseThinkingLevel(frame.params.str("thinkingLevel"))
            ?: throw IllegalArgumentException("invalid thinkingLevel")
        orchestrator.changeSuperThinking(thinking)
        respondOk(frame.id, buildJsonObject { put("ok", true) })
    }

    private suspend fun handleTeamList(frame: RelayServerFrame.Route) {
        orchestrator.ensureStarted()
        orchestrator.refreshBlueprints()
        respondOk(
            frame.id,
            buildJsonObject {
                put("blueprints", buildJsonArray { orchestrator.blueprints.value.forEach { add(SuperWireCodec.encodeBlueprint(it)) } })
            },
        )
    }

    private suspend fun handleTeamSet(frame: RelayServerFrame.Route) {
        val botRef = frame.params.str("botRef") ?: throw IllegalArgumentException("botRef is required")
        val enabled = frame.params.bool("enabled") ?: throw IllegalArgumentException("enabled is required")
        orchestrator.setBotEnabledInSuper(botRef, enabled)
        respondOk(
            frame.id,
            buildJsonObject {
                put("blueprints", buildJsonArray { orchestrator.blueprints.value.forEach { add(SuperWireCodec.encodeBlueprint(it)) } })
            },
        )
    }

    private suspend fun handleSettingsGet(frame: RelayServerFrame.Route) {
        val settings = orchestrator.readSuperSettings() ?: io.github.sadami3066.sora.runtime.SuperRuntimeSettings()
        respondOk(frame.id, buildJsonObject { put("settings", SuperWireCodec.encodeSettings(settings)) })
    }

    private suspend fun handleSettingsSet(frame: RelayServerFrame.Route) {
        val patchObj = frame.params["patch"] as? JsonObject
        val updated = if (patchObj != null) {
            val patch = SuperWireCodec.decodeSettingsPatch(patchObj)
            if (!patch.hasAnyField()) {
                throw IllegalArgumentException("settings patch must include at least one field")
            }
            orchestrator.patchSuperSettings(patch)
                ?: patch.applyTo(orchestrator.readSuperSettings() ?: io.github.sadami3066.sora.runtime.SuperRuntimeSettings())
        } else {
            val settingsObj = frame.params["settings"] as? JsonObject
                ?: throw IllegalArgumentException("settings or patch object is required")
            val decoded = SuperWireCodec.decodeSettings(settingsObj)
            orchestrator.updateSuperSettings(decoded) ?: decoded
        }
        respondOk(frame.id, buildJsonObject { put("settings", SuperWireCodec.encodeSettings(updated)) })
    }

    private suspend fun handleInstructionsGet(frame: RelayServerFrame.Route) {
        val content = orchestrator.readSuperInstructions()
        respondOk(frame.id, buildJsonObject { put("content", content) })
    }

    private suspend fun handleInstructionsSet(frame: RelayServerFrame.Route) {
        val content = (frame.params["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("content is required")
        orchestrator.writeSuperInstructions(content)
        respondOk(frame.id, buildJsonObject { put("ok", true) })
    }

    private suspend fun handleUploadAttachment(frame: RelayServerFrame.Route) {
        val transferId = frame.params.str("transferId") ?: throw IllegalArgumentException("transferId is required")
        require(SAFE_TRANSFER_ID_REGEX.matches(transferId)) { "invalid transferId" }
        val rawName = frame.params.str("name") ?: throw IllegalArgumentException("name is required")
        val safeName = RelayFrames.validateRelativeWorkspacePath(rawName, allowEmpty = false)
            .substringAfterLast('/')
            .ifBlank { "attachment" }
        val offset = frame.params.long("offset") ?: 0L
        require(offset >= 0L && offset <= RelayFrames.MAX_FILE_TRANSFER_BYTES) {
            "attachment offset out of bounds"
        }
        val eof = frame.params.bool("eof") ?: false
        val data = frame.params.str("data").orEmpty()
        val bytes = if (data.isEmpty()) ByteArray(0) else Base64.getDecoder().decode(data)
        require(bytes.size <= RelayFrames.MAX_FILE_CHUNK_BYTES) {
            "attachment chunk exceeds maximum size"
        }
        require(offset + bytes.size <= RelayFrames.MAX_FILE_TRANSFER_BYTES) {
            "attachment exceeds 50 MiB limit"
        }

        val target = withContext(Dispatchers.IO) {
            uploadMutex.withLock {
                val attachmentsRoot = File(orchestrator.routerWorkspaceDir(), "attachments").canonicalFile
                attachmentsRoot.mkdirs()
                val baseDir = File(attachmentsRoot, transferId).canonicalFile
                require(baseDir.toPath().startsWith(attachmentsRoot.toPath()) && baseDir != attachmentsRoot) {
                    "invalid attachment directory"
                }
                baseDir.mkdirs()
                val candidate = File(baseDir, safeName).canonicalFile
                require(candidate.toPath().startsWith(baseDir.toPath()) && candidate != baseDir) {
                    "invalid attachment path"
                }
                val file = synchronized(activeUploads) {
                    val existing = activeUploads[transferId]
                    if (existing != null) {
                        existing
                    } else {
                        require(activeUploads.size < MAX_ACTIVE_UPLOADS) {
                            "too many concurrent attachment uploads"
                        }
                        candidate.also { activeUploads[transferId] = it }
                    }
                }
                require(file.canonicalFile.toPath().startsWith(baseDir.toPath())) {
                    "attachment path escaped upload root"
                }
                RandomAccessFile(file, "rw").use { raf ->
                    if (offset == 0L) raf.setLength(0L)
                    raf.seek(offset)
                    if (bytes.isNotEmpty()) raf.write(bytes)
                }
                if (eof) {
                    synchronized(activeUploads) { activeUploads.remove(transferId) }
                }
                file
            }
        }
        respondOk(
            frame.id,
            buildJsonObject {
                put("path", target.absolutePath)
                put("size", target.length())
                put("eof", eof)
            },
        )
    }

    private suspend fun handleArtifactReadChunk(frame: RelayServerFrame.Route) {
        val ref = frame.params.str("ref") ?: throw IllegalArgumentException("ref is required")
        val offset = frame.params.long("offset") ?: 0L
        val length = (frame.params.int("length") ?: RelayFrames.MAX_FILE_CHUNK_BYTES)
            .coerceIn(1, RelayFrames.MAX_FILE_CHUNK_BYTES)
        val file = resolveSafeRemoteArtifactFile(ref)
            ?: throw NoSuchElementException("artifact:$ref")
        val (chunkBytes, totalSize, eof) = withContext(Dispatchers.IO) {
            val total = file.length()
            if (offset >= total) {
                Triple(ByteArray(0), total, true)
            } else {
                val toRead = minOf(length.toLong(), total - offset).toInt()
                val buf = ByteArray(toRead)
                val read = RandomAccessFile(file, "r").use { raf ->
                    raf.seek(offset)
                    raf.read(buf)
                }.coerceAtLeast(0)
                val actual = if (read == buf.size) buf else buf.copyOf(read)
                Triple(actual, total, offset + read >= total)
            }
        }
        respondOk(
            frame.id,
            buildJsonObject {
                put("name", file.name)
                put("size", totalSize)
                put("offset", offset)
                put("eof", eof)
                put("data", Base64.getEncoder().encodeToString(chunkBytes))
            },
        )
    }

    private suspend fun handlePrepareHandover(frame: RelayServerFrame.Route) {
        val abortIfBusy = frame.params.bool("abortIfBusy") ?: false
        val (epoch, revision) = onPrepareHandover(abortIfBusy)
        respondOk(
            frame.id,
            buildJsonObject {
                put("epoch", epoch)
                put("revision", revision)
            },
        )
    }

    private suspend fun handleBotStop(frame: RelayServerFrame.Route) {
        val botRef = frame.params.str("botRef") ?: throw IllegalArgumentException("botRef is required")
        orchestrator.stopDispatchedBot(botRef)
        respondOk(frame.id, buildJsonObject { put("ok", true) })
    }

    private suspend fun handleBotQuestion(frame: RelayServerFrame.Route) {
        val botRef = frame.params.str("botRef") ?: throw IllegalArgumentException("botRef is required")
        val requestId = frame.params.str("requestId") ?: throw IllegalArgumentException("requestId is required")
        val dismissed = frame.params.bool("dismissed") ?: false
        if (dismissed) {
            orchestrator.dismissBotQuestion(botRef, requestId)
        } else {
            val answers = SuperWireCodec.decodeAnswers(frame.params["answers"] as? JsonArray)
            orchestrator.answerBotQuestion(botRef, requestId, answers)
        }
        respondOk(frame.id, buildJsonObject { put("ok", true) })
    }

    private suspend fun handleBotInspect(frame: RelayServerFrame.Route) {
        val botRef = frame.params.str("botRef") ?: throw IllegalArgumentException("botRef is required")
        val tail = (frame.params.int("tail") ?: 30).coerceIn(1, 200)
        val result = orchestrator.inspectBot(botRef, tail)
            ?: throw NoSuchElementException("bot:$botRef")
        respondOk(frame.id, SuperWireCodec.encodeBotInspectResult(result))
    }

    private suspend fun handleTimersList(frame: RelayServerFrame.Route) {
        val timers = orchestrator.listSuperTimers()
        respondOk(
            frame.id,
            buildJsonObject {
                put("timers", buildJsonArray { timers.forEach { add(SuperWireCodec.encodeTimerItem(it)) } })
            },
        )
    }

    private suspend fun handleTimersSave(frame: RelayServerFrame.Route) {
        val id = frame.params.str("id")
        val timerObj = frame.params["timer"] as? JsonObject
            ?: throw IllegalArgumentException("timer object is required")
        val request = SuperWireCodec.decodeTimerSaveRequest(timerObj)
            ?: throw IllegalArgumentException("invalid timer payload")
        val saved = orchestrator.saveSuperTimer(id, request)
            ?: throw NoSuchElementException(id ?: "timer")
        respondOk(frame.id, buildJsonObject { put("timer", SuperWireCodec.encodeTimerItem(saved)) })
    }

    private suspend fun handleTimersToggle(frame: RelayServerFrame.Route) {
        val id = frame.params.str("id") ?: throw IllegalArgumentException("id is required")
        val enabled = frame.params.bool("enabled") ?: throw IllegalArgumentException("enabled is required")
        val saved = orchestrator.toggleSuperTimer(id, enabled)
            ?: throw NoSuchElementException("timer:$id")
        respondOk(frame.id, buildJsonObject { put("timer", SuperWireCodec.encodeTimerItem(saved)) })
    }

    private suspend fun handleTimersDelete(frame: RelayServerFrame.Route) {
        val id = frame.params.str("id") ?: throw IllegalArgumentException("id is required")
        val deleted = orchestrator.deleteSuperTimer(id)
        respondOk(frame.id, buildJsonObject { put("deleted", deleted) })
    }

    private suspend fun handleTimersRunNow(frame: RelayServerFrame.Route) {
        val id = frame.params.str("id") ?: throw IllegalArgumentException("id is required")
        val ok = orchestrator.runSuperTimerNow(id)
        if (!ok) {
            reject(frame, "not_found", "Timer not found or run failed: $id")
            return
        }
        respondOk(frame.id, buildJsonObject { put("ok", true) })
    }

    private fun startMainCollectors() {
        mainBroadcastJob?.cancel()
        mainBroadcastJob = scope.launch {
            launch {
                var pendingJob: Job? = null
                orchestrator.threadState.drop(1).collect { state ->
                    if (!isActiveHost() || mainSubscribers.isEmpty()) return@collect
                    if (state.busy) {
                        if (pendingJob?.isActive != true) {
                            pendingJob = launch {
                                delay(STREAM_COALESCE_MS)
                                if (isActiveHost() && mainSubscribers.isNotEmpty()) {
                                    broadcastMain(buildSuperEvent("thread_state", SuperWireCodec.encodeThreadState(orchestrator.threadState.value)))
                                }
                            }
                        }
                    } else {
                        pendingJob?.cancel()
                        broadcastMain(buildSuperEvent("thread_state", SuperWireCodec.encodeThreadState(state)))
                    }
                }
            }
            launch {
                orchestrator.activeDispatches.drop(1).collect { dispatches ->
                    if (!isActiveHost() || mainSubscribers.isEmpty()) return@collect
                    broadcastMain(
                        buildSuperEvent(
                            "active_dispatches",
                            buildJsonObject {
                                put("dispatches", buildJsonArray { dispatches.forEach { add(SuperWireCodec.encodeBotDispatchRecord(it)) } })
                            },
                        ),
                    )
                }
            }
            launch {
                orchestrator.pendingBotQuestions.drop(1).collect { questions ->
                    if (!isActiveHost() || mainSubscribers.isEmpty()) return@collect
                    broadcastMain(
                        buildSuperEvent(
                            "pending_bot_questions",
                            buildJsonObject {
                                put("questions", buildJsonArray { questions.forEach { add(SuperWireCodec.encodePendingQuestion(it)) } })
                            },
                        ),
                    )
                }
            }
            launch {
                orchestrator.dispatchProgress.collect { progress ->
                    if (!isActiveHost() || mainSubscribers.isEmpty()) return@collect
                    broadcastMain(
                        buildSuperEvent("dispatch_progress", SuperWireCodec.encodeDispatchProgressEvent(progress)),
                    )
                }
            }
            launch {
                orchestrator.blueprints.drop(1).collect { blueprints ->
                    if (!isActiveHost() || mainSubscribers.isEmpty()) return@collect
                    broadcastMain(
                        buildSuperEvent(
                            "blueprints",
                            buildJsonObject {
                                put("blueprints", buildJsonArray { blueprints.forEach { add(SuperWireCodec.encodeBlueprint(it)) } })
                            },
                        ),
                    )
                }
            }
            launch {
                orchestrator.cardsUpdated.collect { cards ->
                    if (!isActiveHost() || mainSubscribers.isEmpty()) return@collect
                    broadcastMain(
                        buildSuperEvent(
                            "cards",
                            buildJsonObject {
                                put("cards", buildJsonArray { cards.forEach { add(SuperWireCodec.encodeCardRef(it)) } })
                            },
                        ),
                    )
                }
            }
        }
    }

    private fun buildStatePayload(): JsonObject = buildJsonObject {
        put("epoch", currentEpoch())
        put("seq", seqCounter.get())
        put("threadState", SuperWireCodec.encodeThreadState(orchestrator.threadState.value))
        put(
            "activeDispatches",
            buildJsonArray { orchestrator.activeDispatches.value.forEach { add(SuperWireCodec.encodeBotDispatchRecord(it)) } },
        )
        put(
            "pendingBotQuestions",
            buildJsonArray { orchestrator.pendingBotQuestions.value.forEach { add(SuperWireCodec.encodePendingQuestion(it)) } },
        )
        put("blueprints", buildJsonArray { orchestrator.blueprints.value.forEach { add(SuperWireCodec.encodeBlueprint(it)) } })
        val cards = orchestrator.allCards()
        if (cards.isNotEmpty()) {
            put("cards", buildJsonArray { cards.forEach { add(SuperWireCodec.encodeCardRef(it)) } })
        }
    }

    private fun buildSuperEvent(kind: String, payload: JsonObject): JsonObject = buildJsonObject {
        put("type", "super_event")
        put("kind", kind)
        put("payload", payload)
    }

    private fun broadcastMain(event: JsonObject) {
        val subs = synchronized(subLock) { mainSubscribers.values.toList() }
        if (subs.isEmpty()) return
        val seq = seqCounter.incrementAndGet()
        subs.forEach { sub ->
            send(RelayFrames.routeEvent(sub.routeId, seq, event))
        }
    }

    private fun respondOk(routeId: String, result: JsonObject) {
        send(RelayFrames.routeOk(routeId, result))
    }

    private fun reject(frame: RelayServerFrame.Route, code: String, message: String) {
        send(RelayFrames.routeError(frame.id, code, message))
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotEmpty() }

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private suspend fun resolveSafeRemoteArtifactFile(refOrPath: String): File? {
        val cleaned = refOrPath.trim().trim('<', '>', '"', '\'')
        require(cleaned.isNotEmpty()) { "ref is required" }
        if (cleaned.startsWith(SuperRuntime.BOT_ARTIFACT_SCHEME)) {
            return orchestrator.resolveArtifactFile(cleaned)
        }
        val workspaceRoot = orchestrator.routerWorkspaceDir().canonicalFile
        val isAbsolute = PresentedFileSafety.resolveSafePresentedFile(cleaned, workspaceRoot.absolutePath) != null &&
            (cleaned.startsWith("/") || cleaned.startsWith("\\") || File(cleaned).isAbsolute)
        if (!isAbsolute) {
            val resolved = File(workspaceRoot, cleaned).canonicalFile
            val rootPath = workspaceRoot.toPath()
            val resolvedPath = resolved.toPath()
            require(resolvedPath.startsWith(rootPath) && resolvedPath != rootPath && PresentedFileSafety.isSafeCanonicalFile(resolved)) {
                "artifact path escapes workspace root"
            }
            return resolved.takeIf { it.isFile }
        }
        val safeCanon = PresentedFileSafety.resolveSafePresentedFile(cleaned, workspaceRoot.absolutePath)
            ?: throw IllegalArgumentException("artifact path is not allowed")
        val remoteCacheDir = File(workspaceRoot.parentFile ?: workspaceRoot, "remote-cache").canonicalFile
        val inRemoteCache = safeCanon.toPath().startsWith(remoteCacheDir.toPath())
        if (inRemoteCache || isPathPresentedInSuperThread(safeCanon, cleaned)) {
            return safeCanon.takeIf { it.isFile }
        }
        throw IllegalArgumentException("artifact path is not referenced in super session")
    }

    private fun isPathPresentedInSuperThread(canonTarget: File, rawCleaned: String): Boolean {
        val targetNorm = canonTarget.path.replace('\\', '/')
        val rawNorm = rawCleaned.replace('\\', '/')
        val messages = orchestrator.threadState.value.messages
        for (msg in messages) {
            for (step in msg.steps) {
                val tool = (step as? io.github.sadami3066.sora.runtime.AssistantStep.Tool)?.trace ?: continue
                if (tool.name != "present" || tool.output.isNullOrBlank()) continue
                val root = runCatching {
                    kotlinx.serialization.json.Json.parseToJsonElement(tool.output!!).let {
                        it as? kotlinx.serialization.json.JsonObject
                    }
                }.getOrNull() ?: continue
                val items = root["items"] as? kotlinx.serialization.json.JsonArray ?: continue
                for (el in items) {
                    val itemPath = ((el as? kotlinx.serialization.json.JsonObject)?.get("path") as? JsonPrimitive)
                        ?.contentOrNull?.trim()?.replace('\\', '/') ?: continue
                    if (itemPath == rawNorm || itemPath == targetNorm) return true
                    val itemCanon = runCatching { File(itemPath).canonicalFile.path.replace('\\', '/') }.getOrNull()
                    if (itemCanon == targetNorm) return true
                }
            }
        }
        return false
    }

    companion object {
        private const val STREAM_COALESCE_MS = 120L
        private const val MAX_ACTIVE_UPLOADS = 16
        private val SAFE_TRANSFER_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
    }
}
