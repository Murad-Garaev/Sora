package io.github.sadami3066.sora.host.server

import io.github.sadami3066.sora.data.AGENT_DOC_MAX_BYTES
import io.github.sadami3066.sora.host.core.DoctorService
import io.github.sadami3066.sora.host.core.SoraController
import io.github.sadami3066.sora.host.platform.HostSecretEnv
import io.github.sadami3066.sora.remote.RemoteSuperCallException
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperSettingsPatch
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private fun io.github.sadami3066.sora.runtime.DispatchedCardRef.toPayloadElement(): kotlinx.serialization.json.JsonElement =
    runCatching { Json.parseToJsonElement(payloadJson) }.getOrNull() ?: buildJsonObject {
        put("cardId", cardId)
        put("botRef", botRef)
        put("toolName", toolName)
        title?.let { put("title", it) }
        if (outputText.isNotBlank()) put("outputText", outputText)
    }

internal fun Route.installSuperMemoryAndSettingsRoutes(
    controller: SoraController,
    serverScope: CoroutineScope,
    sseHub: SseEventHub? = null,
) {
    // ── Sora Orchestrator ────────────────────────────────────────────────
    get("/v1/super/state") {
        controller.superOrchestrator.ensureStarted()
        val state = controller.superOrchestrator.threadState.value
        val activeDispatches = controller.superOrchestrator.activeDispatches.value
        val pendingBotQuestions = controller.superOrchestrator.pendingBotQuestions.value
        val triggerPct = controller.settingsStore.current().compactionTriggerPercent
        val selfId = controller.currentSelfDeviceId()
        val cardsMap = controller.superOrchestrator.allCards().associate { card ->
            card.cardId to card.toPayloadElement()
        }
        call.respond(
            SuperStateResponse(
                busy = state.busy,
                ready = state.ready,
                providerId = state.providerId,
                modelId = state.modelId,
                modelLabel = state.modelLabel,
                thinkingLevel = state.thinkingLevel.name,
                thinkingLevels = state.thinkingLevels.map { it.name },
                usage = state.usage?.toDto(triggerPct),
                archivedCount = state.archivedCount,
                activeToolText = state.activeToolText,
                streamingText = state.streamingText,
                streamingReasoning = state.streamingReasoning,
                streamingSteps = state.streamingSteps.map { it.toDto() },
                presentedCards = cardsMap,
                error = state.error,
                pendingQuestion = state.pendingQuestion?.toDto(),
                messages = state.messages.map { it.toDto() },
                activeDispatches = activeDispatches.map { it.toDto(selfId) },
                pendingBotQuestions = pendingBotQuestions.map { it.toDto() },
                hostStatus = controller.superOrchestrator.hostStatus.value.toDto(),
            ),
        )
    }

    get("/v1/super/cards/{cardId}") {
        val cardId = call.parameters["cardId"].orEmpty().trim()
        if (cardId.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Missing cardId"))
            return@get
        }
        controller.superOrchestrator.ensureStarted()
        val card = controller.superOrchestrator.cardById(cardId)
        if (card == null) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Card not found: $cardId"))
            return@get
        }
        call.respond(
            DispatchedCardDto(
                cardId = card.cardId,
                botRef = card.botRef,
                toolName = card.toolName,
                title = card.title,
                payload = card.toPayloadElement(),
                outputText = card.outputText,
                createdAt = card.createdAt,
            ),
        )
    }

    get("/v1/super/host") {
        call.respond(
            SuperHostResponseDto(
                status = controller.superOrchestrator.hostStatus.value.toDto(),
                candidates = controller.superOrchestrator.candidateDevices.value.map { it.toDto() },
            ),
        )
    }

    put("/v1/super/host") {
        val req = call.receive<SwitchSuperHostRequest>()
        val target = req.targetDeviceId.trim()
        if (target.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("targetDeviceId is required"))
            return@put
        }
        when (val result = controller.superOrchestrator.switchSuperHost(target, abortIfBusy = req.abortIfBusy)) {
            is io.github.sadami3066.sora.runtime.SuperSwitchHostResult.Switched -> call.respond(
                SwitchSuperHostResponse(
                    ok = true,
                    hostDeviceId = result.hostDeviceId,
                    epoch = result.epoch,
                    modelFallbackNotice = result.modelFallbackNotice,
                ),
            )
            is io.github.sadami3066.sora.runtime.SuperSwitchHostResult.NeedsBusyConfirmation -> call.respond(
                SwitchSuperHostResponse(
                    ok = false,
                    needsBusyConfirmation = true,
                    busyHostName = result.hostDeviceName,
                    code = "super_busy",
                ),
            )
            is io.github.sadami3066.sora.runtime.SuperSwitchHostResult.Failed -> call.respond(
                HttpStatusCode.Conflict,
                SwitchSuperHostResponse(
                    ok = false,
                    error = result.message,
                    code = result.code,
                ),
            )
        }
    }

    post("/v1/super/host/retry") {
        controller.superOrchestrator.retryHostConnection()
        call.respond(
            SuperHostResponseDto(
                status = controller.superOrchestrator.hostStatus.value.toDto(),
                candidates = controller.superOrchestrator.candidateDevices.value.map { it.toDto() },
            ),
        )
    }

    post("/v1/super/host/force-takeover") {
        controller.superOrchestrator.forceTakeoverWithoutSnapshot()
        call.respond(
            SuperHostResponseDto(
                status = controller.superOrchestrator.hostStatus.value.toDto(),
                candidates = controller.superOrchestrator.candidateDevices.value.map { it.toDto() },
            ),
        )
    }

    post("/v1/super/host/dismiss-notice") {
        controller.superOrchestrator.dismissHostNotice()
        call.respond(HealthResponse(ok = true))
    }

    get("/v1/super/models") {
        val catalog = runCatching { controller.superOrchestrator.listSuperModels() }.getOrNull()
        val dtos = catalog?.providers?.map { p ->
            ProviderDto(
                id = p.id,
                name = p.name,
                baseUrl = p.baseUrl,
                supportsApiKey = p.supportsApiKey,
                hasOAuth = p.hasOAuth,
                configured = true,
                models = catalog.modelsByProvider[p.id].orEmpty().map { m ->
                    ModelOptionDto(
                        id = m.id,
                        displayName = m.displayName,
                        thinkingLevels = m.thinkingLevels.map { it.name },
                    )
                },
            )
        }.orEmpty()
        call.respond(dtos)
    }

    put("/v1/super/model") {
        val req = call.receive<SetModelRequest>()
        val hostMode = controller.superOrchestrator.hostStatus.value.mode
        if (hostMode == SuperHostMode.REMOTE_OFFLINE || hostMode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@put
        }
        val thinking = ThinkingLevel.entries.firstOrNull {
            it.name.equals(req.thinkingLevel.trim(), ignoreCase = true)
        } ?: ThinkingLevel.OFF
        controller.superOrchestrator.ensureStarted()
        try {
            controller.superOrchestrator.changeSuperModel(
                providerId = req.providerId.trim(),
                modelId = req.modelId.trim(),
                thinkingLevel = thinking,
            )
            call.respond(HealthResponse(ok = true))
        } catch (err: IllegalArgumentException) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse(err.message ?: "Invalid model"))
        } catch (err: RemoteSuperCallException) {
            call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
        } catch (err: IllegalStateException) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
        }
    }

    post("/v1/super/compact") {
        val hostMode = controller.superOrchestrator.hostStatus.value.mode
        if (hostMode == SuperHostMode.REMOTE_OFFLINE || hostMode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@post
        }
        controller.superOrchestrator.ensureStarted()
        try {
            controller.superOrchestrator.compactSuper()
            call.respond(CompactResponse(ok = true, status = "done"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: RemoteSuperCallException) {
            call.respond(
                HttpStatusCode.BadGateway,
                CompactResponse(ok = false, status = "failed", message = err.message ?: "Super host error"),
            )
        } catch (err: IllegalStateException) {
            call.respond(
                HttpStatusCode.Conflict,
                CompactResponse(ok = false, status = "failed", message = err.message ?: "Super host unavailable"),
            )
        } catch (err: Exception) {
            call.respond(
                HttpStatusCode.InternalServerError,
                CompactResponse(ok = false, status = "failed", message = err.message ?: "Super compaction failed"),
            )
        }
    }

    post("/v1/super/reset") {
        val hostMode = controller.superOrchestrator.hostStatus.value.mode
        if (hostMode == SuperHostMode.REMOTE_OFFLINE || hostMode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@post
        }
        controller.superOrchestrator.ensureStarted()
        try {
            controller.superOrchestrator.archiveAndResetSuper()
            call.respond(HealthResponse(ok = true))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: RemoteSuperCallException) {
            call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
        } catch (err: IllegalStateException) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
        } catch (err: Exception) {
            call.respond(HttpStatusCode.InternalServerError, ApiErrorResponse(err.message ?: "Failed to reset Super thread"))
        }
    }

    post("/v1/super/attachments") {
        val req = call.receive<StageAttachmentRequest>()
        val cleanName = sanitizeAttachmentFileName(req.name)
        val rawB64 = req.dataBase64.substringAfter("base64,", req.dataBase64).trim()
        val maxBytes = 20 * 1024 * 1024
        val maxEncodedLen = ((maxBytes + 2) / 3) * 4
        if (rawB64.length > maxEncodedLen) {
            call.respond(HttpStatusCode.PayloadTooLarge, ApiErrorResponse("Attachment exceeds 20 MB limit"))
            return@post
        }
        val decoded = try {
            if (rawB64.isEmpty()) ByteArray(0) else java.util.Base64.getDecoder().decode(rawB64)
        } catch (_: IllegalArgumentException) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Invalid base64 payload"))
            return@post
        }
        if (decoded.size > maxBytes) {
            call.respond(HttpStatusCode.PayloadTooLarge, ApiErrorResponse("Attachment exceeds 20 MB limit"))
            return@post
        }
        val mime = req.mimeType.trim().ifBlank { guessMimeForFileName(cleanName) }
        val kind = classifyAttachmentKind(mime, cleanName)
        val uniqueName = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID().toString().take(6)}-$cleanName"
        val relativePath = "attachments/$uniqueName"
        val mode = controller.superOrchestrator.hostStatus.value.mode
        if (mode == SuperHostMode.REMOTE_OFFLINE || mode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@post
        }
        if (mode == SuperHostMode.REMOTE_CLIENT) {
            val tmpDir = java.io.File(controller.paths.superDir, "tmp-attachments").apply { mkdirs() }
            val tmpFile = java.io.File(tmpDir, uniqueName)
            try {
                withContext(Dispatchers.IO) { tmpFile.writeBytes(decoded) }
                val remotePath = controller.superOrchestrator.stageClientAttachment(cleanName, tmpFile)
                if (remotePath.isNullOrBlank()) {
                    call.respond(HttpStatusCode.BadGateway, ApiErrorResponse("Failed to stage attachment on Super host"))
                    return@post
                }
                call.respond(
                    HttpStatusCode.Created,
                    StagedAttachmentDto(
                        id = uniqueName,
                        name = cleanName,
                        mime = mime,
                        size = decoded.size.toLong(),
                        path = remotePath,
                        relativePath = relativePath,
                        kind = kind,
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: IllegalArgumentException) {
                call.respond(HttpStatusCode.BadRequest, ApiErrorResponse(err.message ?: "Invalid attachment"))
            } catch (err: RemoteSuperCallException) {
                call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
            } catch (err: IllegalStateException) {
                call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
            } finally {
                runCatching { tmpFile.delete() }
            }
            return@post
        }
        val staged = withContext(Dispatchers.IO) {
            runCatching {
                val rootReal = controller.superRouterWorkspaceDir().toPath().toRealPath()
                val attachDir = rootReal.resolve("attachments").toFile().apply { mkdirs() }
                val attachDirReal = attachDir.toPath().toRealPath()
                require(attachDirReal.startsWith(rootReal)) { "Attachments directory escapes workspace root" }
                val targetPath = attachDirReal.resolve(uniqueName).normalize()
                require(targetPath.startsWith(attachDirReal)) { "Attachment path escapes attachments directory" }
                val targetFile = targetPath.toFile()
                targetFile.writeBytes(decoded)
                val finalReal = targetFile.toPath().toRealPath()
                require(finalReal.startsWith(rootReal)) {
                    runCatching { targetFile.delete() }
                    "Attachment target escapes workspace root"
                }
                StagedAttachmentDto(
                    id = uniqueName,
                    name = cleanName,
                    mime = mime,
                    size = decoded.size.toLong(),
                    path = finalReal.toString(),
                    relativePath = relativePath,
                    kind = kind,
                )
            }
        }
        staged.fold(
            onSuccess = { call.respond(HttpStatusCode.Created, it) },
            onFailure = { err ->
                call.respond(HttpStatusCode.BadRequest, ApiErrorResponse(err.message ?: "Failed to stage attachment"))
            },
        )
    }

    post("/v1/super/prompt") {
        val req = call.receive<PromptRequest>()
        val hostMode = controller.superOrchestrator.hostStatus.value.mode
        if (hostMode == SuperHostMode.REMOTE_OFFLINE || hostMode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@post
        }
        val text = req.text.trim()
        val images = try {
            req.images.toImageParts()
        } catch (err: IllegalArgumentException) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse(err.message ?: "Invalid image attachment"))
            return@post
        }
        if (text.isEmpty() && images.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Prompt text or image is required"))
            return@post
        }
        controller.superOrchestrator.ensureStarted()
        if (req.steer && controller.superOrchestrator.threadState.value.busy) {
            try {
                controller.superOrchestrator.steer(text, images)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: RemoteSuperCallException) {
                call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
                return@post
            } catch (err: IllegalStateException) {
                call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
                return@post
            }
        } else {
            controller.scope.launch {
                runCatching { controller.superOrchestrator.send(text, images) }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        sseHub?.publish(
                            "super_run_failed",
                            SseEventPayload(
                                type = "super_run_failed",
                                sessionId = io.github.sadami3066.sora.runtime.SuperRuntime.SUPER_THREAD_SESSION_ID,
                                text = err.message ?: err::class.simpleName ?: "Super turn failed",
                            ),
                        )
                    }
            }
        }
        call.respond(HttpStatusCode.Accepted, HealthResponse(ok = true))
    }

    post("/v1/super/abort") {
        controller.superOrchestrator.abortSuper()
        call.respond(HealthResponse(ok = true))
    }

    post("/v1/super/question/{requestId}/answer") {
        val requestId = call.parameters["requestId"].orEmpty().trim()
        val req = call.receive<AnswerQuestionRequest>()
        if (requestId.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Missing requestId"))
            return@post
        }
        val hostMode = controller.superOrchestrator.hostStatus.value.mode
        if (hostMode == SuperHostMode.REMOTE_OFFLINE || hostMode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@post
        }
        try {
            controller.superOrchestrator.ensureStarted()
            controller.superOrchestrator.answerSuperQuestion(requestId, req.answers.map { it.toDomain() })
            call.respond(HealthResponse(ok = true))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: RemoteSuperCallException) {
            call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
        } catch (err: IllegalStateException) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
        }
    }

    post("/v1/super/question/{requestId}/dismiss") {
        val requestId = call.parameters["requestId"].orEmpty().trim()
        if (requestId.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Missing requestId"))
            return@post
        }
        val hostMode = controller.superOrchestrator.hostStatus.value.mode
        if (hostMode == SuperHostMode.REMOTE_OFFLINE || hostMode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@post
        }
        try {
            controller.superOrchestrator.ensureStarted()
            controller.superOrchestrator.cancelSuperQuestion(requestId)
            call.respond(HealthResponse(ok = true))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: RemoteSuperCallException) {
            call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
        } catch (err: IllegalStateException) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
        }
    }

    get("/v1/super/team") {
        controller.superOrchestrator.ensureStarted()
        controller.superOrchestrator.refreshBlueprints()
        val selfId = controller.currentSelfDeviceId()
        call.respond(controller.superOrchestrator.blueprints.value.map { it.toTeamDto(selfId) })
    }

    put("/v1/super/team") {
        val req = call.receive<SetSuperTeamRequest>()
        val ref = req.botRef.trim()
        if (ref.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("botRef is required"))
            return@put
        }
        try {
            controller.superOrchestrator.ensureStarted()
            controller.superOrchestrator.setBotEnabledInSuper(ref, req.enabled)
            val selfId = controller.currentSelfDeviceId()
            call.respond(controller.superOrchestrator.blueprints.value.map { it.toTeamDto(selfId) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: RemoteSuperCallException) {
            call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
        } catch (err: IllegalStateException) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
        }
    }

    get("/v1/super/settings") {
        val mode = controller.superOrchestrator.hostStatus.value.mode
        if (mode == SuperHostMode.REMOTE_OFFLINE || mode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@get
        }
        if (mode == SuperHostMode.REMOTE_CLIENT) {
            try {
                val remote = controller.superOrchestrator.readSuperSettings()
                if (remote == null) {
                    call.respond(HttpStatusCode.BadGateway, ApiErrorResponse("Failed to load Super settings from host"))
                    return@get
                }
                call.respond(remote.toDto())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: RemoteSuperCallException) {
                call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
            } catch (err: IllegalStateException) {
                call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
            }
            return@get
        }
        call.respond(controller.settingsStore.current().superMode.toDto())
    }

    put("/v1/super/settings") {
        val req = call.receive<UpdateSuperSettingsRequest>()
        val mode = controller.superOrchestrator.hostStatus.value.mode
        if (mode == SuperHostMode.REMOTE_OFFLINE || mode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@put
        }
        val patch = SuperSettingsPatch(
            stallTimeoutMs = req.stallTimeoutMinutes?.coerceIn(0, 60)?.toLong()?.times(60_000L),
            questionTimeoutMs = req.questionTimeoutMinutes?.coerceIn(0, 180)?.toLong()?.times(60_000L),
            coalesceWindowMs = req.coalesceWindowMs?.coerceIn(0L, 10_000L),
            receiptMaxChars = req.receiptMaxChars?.coerceIn(500, 10_000),
        )
        if (!patch.hasAnyField()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("No settings fields provided"))
            return@put
        }
        if (mode == SuperHostMode.REMOTE_CLIENT) {
            try {
                val saved = controller.superOrchestrator.patchSuperSettings(patch)
                if (saved == null) {
                    call.respond(HttpStatusCode.BadGateway, ApiErrorResponse("Failed to update Super settings on host"))
                    return@put
                }
                call.respond(saved.toDto())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: RemoteSuperCallException) {
                call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
            } catch (err: IllegalStateException) {
                call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
            }
            return@put
        }
        if (mode == SuperHostMode.LOCAL_HOST || controller.isSuperOrchestratorInitialized) {
            val saved = controller.superOrchestrator.patchSuperSettings(patch)
            if (saved != null) {
                controller.notifySettingsChanged("super_settings")
                call.respond(saved.toDto())
                return@put
            }
        }
        val updated = controller.settingsStore.update { cur ->
            val sm = cur.superMode
            cur.copy(
                superMode = sm.copy(
                    stallTimeoutMinutes = req.stallTimeoutMinutes?.coerceIn(0, 60) ?: sm.stallTimeoutMinutes,
                    questionTimeoutMinutes = req.questionTimeoutMinutes?.coerceIn(0, 180) ?: sm.questionTimeoutMinutes,
                    coalesceWindowMs = req.coalesceWindowMs?.coerceIn(0L, 10_000L) ?: sm.coalesceWindowMs,
                    receiptMaxChars = req.receiptMaxChars?.coerceIn(500, 10_000) ?: sm.receiptMaxChars,
                ),
            )
        }
        if (controller.isSuperOrchestratorInitialized) {
            runCatching { controller.superOrchestrator.refreshBlueprints() }
        }
        controller.notifySettingsChanged("super_settings")
        call.respond(updated.superMode.toDto())
    }

    get("/v1/super/agents-doc") {
        val mode = controller.superOrchestrator.hostStatus.value.mode
        if (mode == SuperHostMode.REMOTE_OFFLINE || mode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@get
        }
        if (mode == SuperHostMode.REMOTE_CLIENT) {
            try {
                val content = controller.superOrchestrator.readSuperInstructions()
                if (content == null) {
                    call.respond(HttpStatusCode.BadGateway, ApiErrorResponse("Failed to load Super instructions from host"))
                    return@get
                }
                call.respond(AgentDocDto(exists = content.isNotBlank(), fileName = "AGENTS.md", content = content, isOverride = false))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: RemoteSuperCallException) {
                call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
            } catch (err: IllegalStateException) {
                call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
            }
            return@get
        }
        val dir = controller.superRouterWorkspaceDir()
        val doc = withContext(Dispatchers.IO) { controller.botRegistry.agentDocStore.read(dir.absolutePath) }
        if (doc == null) {
            call.respond(AgentDocDto(exists = false))
        } else {
            call.respond(
                AgentDocDto(
                    exists = true,
                    fileName = doc.fileName,
                    content = doc.content,
                    isOverride = doc.isOverride,
                ),
            )
        }
    }

    put("/v1/super/agents-doc") {
        val req = call.receive<SaveAgentDocRequest>()
        if (req.content.toByteArray(Charsets.UTF_8).size > AGENT_DOC_MAX_BYTES) {
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("Instructions exceed maximum size of ${AGENT_DOC_MAX_BYTES / 1024} KB."),
            )
            return@put
        }
        val mode = controller.superOrchestrator.hostStatus.value.mode
        if (mode == SuperHostMode.REMOTE_OFFLINE || mode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@put
        }
        if (mode == SuperHostMode.REMOTE_CLIENT) {
            try {
                controller.superOrchestrator.writeSuperInstructions(req.content)
                call.respond(AgentDocDto(exists = req.content.isNotBlank(), fileName = "AGENTS.md", content = req.content, isOverride = false))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: RemoteSuperCallException) {
                call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
            } catch (err: IllegalStateException) {
                call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
            }
            return@put
        }
        val dir = controller.superRouterWorkspaceDir()
        if (mode == SuperHostMode.LOCAL_HOST || controller.isSuperOrchestratorInitialized) {
            controller.superOrchestrator.writeSuperInstructions(req.content)
        } else {
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                controller.botRegistry.agentDocStore.save(dir.absolutePath, req.content)
            }
        }
        val saved = withContext(Dispatchers.IO) {
            controller.botRegistry.agentDocStore.read(dir.absolutePath)
        }
        call.respond(
            AgentDocDto(
                exists = saved != null,
                fileName = saved?.fileName ?: "AGENTS.md",
                content = saved?.content ?: req.content,
                isOverride = saved?.isOverride ?: false,
            ),
        )
    }

    delete("/v1/super/agents-doc") {
        val mode = controller.superOrchestrator.hostStatus.value.mode
        if (mode == SuperHostMode.REMOTE_OFFLINE || mode == SuperHostMode.HANDOVER_SWITCHING) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Super host is offline or switching"))
            return@delete
        }
        if (mode == SuperHostMode.REMOTE_CLIENT) {
            try {
                controller.superOrchestrator.writeSuperInstructions("")
                call.respond(HealthResponse(ok = true))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: RemoteSuperCallException) {
                call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
            } catch (err: IllegalStateException) {
                call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
            }
            return@delete
        }
        val dir = controller.superRouterWorkspaceDir()
        if (mode == SuperHostMode.LOCAL_HOST || controller.isSuperOrchestratorInitialized) {
            controller.superOrchestrator.writeSuperInstructions("")
        } else {
            withContext(Dispatchers.IO) {
                controller.botRegistry.agentDocStore.delete(dir.absolutePath)
            }
        }
        call.respond(HealthResponse(ok = true))
    }

    // ── Direct Dispatched Bot Controls ───────────────────────────────────────
    post("/v1/super/bots/{botRef}/stop") {
        val botRef = call.parameters["botRef"].orEmpty().trim()
        if (botRef.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Missing botRef"))
            return@post
        }
        try {
            controller.superOrchestrator.ensureStarted()
            controller.superOrchestrator.stopDispatchedBot(botRef)
            call.respond(HealthResponse(ok = true))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: IllegalArgumentException) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse(err.message ?: "Bot not found: $botRef"))
        } catch (err: RemoteSuperCallException) {
            call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
        } catch (err: IllegalStateException) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
        }
    }

    post("/v1/super/bots/{botRef}/question/{requestId}/answer") {
        val botRef = call.parameters["botRef"].orEmpty().trim()
        val requestId = call.parameters["requestId"].orEmpty().trim()
        val req = call.receive<AnswerQuestionRequest>()
        if (botRef.isEmpty() || requestId.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Missing botRef or requestId"))
            return@post
        }
        try {
            controller.superOrchestrator.ensureStarted()
            controller.superOrchestrator.answerBotQuestion(botRef, requestId, req.answers.map { it.toDomain() })
            call.respond(HealthResponse(ok = true))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: IllegalArgumentException) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse(err.message ?: "Bot or question not found"))
        } catch (err: RemoteSuperCallException) {
            call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
        } catch (err: IllegalStateException) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
        }
    }

    post("/v1/super/bots/{botRef}/question/{requestId}/dismiss") {
        val botRef = call.parameters["botRef"].orEmpty().trim()
        val requestId = call.parameters["requestId"].orEmpty().trim()
        if (botRef.isEmpty() || requestId.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Missing botRef or requestId"))
            return@post
        }
        try {
            controller.superOrchestrator.ensureStarted()
            controller.superOrchestrator.dismissBotQuestion(botRef, requestId)
            call.respond(HealthResponse(ok = true))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: IllegalArgumentException) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse(err.message ?: "Bot or question not found"))
        } catch (err: RemoteSuperCallException) {
            call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
        } catch (err: IllegalStateException) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
        }
    }

    get("/v1/super/bots/{botRef}/inspect") {
        val botRef = call.parameters["botRef"].orEmpty().trim()
        if (botRef.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Missing botRef"))
            return@get
        }
        val tail = call.request.queryParameters["tail"]?.toIntOrNull()?.coerceIn(1, 200) ?: 20
        try {
            controller.superOrchestrator.ensureStarted()
            val result = controller.superOrchestrator.inspectBot(botRef, tail)
            if (result == null) {
                call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $botRef"))
                return@get
            }
            call.respond(
                result.toDto(
                    selfDeviceId = controller.currentSelfDeviceId(),
                    compactionTriggerPercent = controller.settingsStore.current().compactionTriggerPercent,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: IllegalArgumentException) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse(err.message ?: "Bot not found: $botRef"))
        } catch (err: RemoteSuperCallException) {
            call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(err.message ?: "Super host error"))
        } catch (err: IllegalStateException) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse(err.message ?: "Super host unavailable"))
        }
    }

    // ── Settings & Providers ─────────────────────────────────────────────────
    get("/v1/settings") {
        val s = controller.settingsStore.current()
        call.respond(
            SettingsDto(
                deviceName = s.deviceName,
                defaultProvider = s.defaultProvider,
                defaultModel = s.defaultModel,
                defaultThinkingLevel = s.defaultThinkingLevel,
                compactionTriggerPercent = s.compactionTriggerPercent,
                servePort = s.servePort,
                language = s.language,
                sendKey = s.sendKey,
                sendWhileRunning = s.sendWhileRunning,
                chatFontScale = s.chatFontScale,
                processDetail = s.processDetail,
                autoRetry = s.autoRetry,
                backgroundJobWake = s.backgroundJobWake,
                userNickname = s.userNickname,
                userAvatar = s.userAvatar,
                customSystemInstruction = s.customSystemInstruction,
                osName = controller.platform.profile.osName,
                arch = controller.platform.profile.arch,
                shellName = controller.platform.profile.shellName,
                homeDir = controller.paths.homeDir.absolutePath,
            ),
        )
    }

    patch("/v1/settings") {
        val req = call.receive<PatchSettingsRequest>()
        if (req.servePort != null && req.servePort !in 0..65535) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("servePort must be between 0 and 65535."))
            return@patch
        }
        val normalizedAvatar: String? = if (req.userAvatar != null && !req.clearUserAvatar) {
            val raw = req.userAvatar.trim()
            if (raw.isEmpty()) {
                ""
            } else {
                io.github.sadami3066.sora.data.relay.AvatarCodec.normalizeToDataUrl(raw)
                    ?: run {
                        call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Invalid avatar image"))
                        return@patch
                    }
            }
        } else {
            null
        }
        val before = controller.settingsStore.current()
        val updated = controller.settingsStore.update { cur ->
            val nextThinking = req.defaultThinkingLevel?.trim()?.let { raw ->
                ThinkingLevel.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }?.name
            } ?: cur.defaultThinkingLevel
            val nextNickname = req.userNickname?.trim()?.take(64) ?: cur.userNickname
            val nextAvatar = when {
                req.clearUserAvatar -> ""
                normalizedAvatar != null -> normalizedAvatar
                else -> cur.userAvatar
            }
            val profileChanged = nextNickname != cur.userNickname || nextAvatar != cur.userAvatar
            val nextProfileUpdatedAt = if (profileChanged) {
                maxOf(System.currentTimeMillis(), cur.userProfileUpdatedAt + 1L)
            } else {
                cur.userProfileUpdatedAt
            }
            cur.copy(
                deviceName = req.deviceName?.trim()?.takeIf { it.isNotEmpty() } ?: cur.deviceName,
                defaultProvider = req.defaultProvider?.trim()?.takeIf { it.isNotEmpty() } ?: cur.defaultProvider,
                defaultModel = req.defaultModel?.trim()?.takeIf { it.isNotEmpty() } ?: cur.defaultModel,
                defaultThinkingLevel = nextThinking,
                compactionTriggerPercent = req.compactionTriggerPercent?.coerceIn(50, 95) ?: cur.compactionTriggerPercent,
                servePort = req.servePort ?: cur.servePort,
                language = req.language?.trim()?.takeIf { it.isNotEmpty() } ?: cur.language,
                sendKey = req.sendKey?.trim()?.takeIf { it.isNotEmpty() } ?: cur.sendKey,
                sendWhileRunning = req.sendWhileRunning?.trim()?.takeIf { it.isNotEmpty() } ?: cur.sendWhileRunning,
                chatFontScale = req.chatFontScale?.coerceIn(85, 140) ?: cur.chatFontScale,
                processDetail = req.processDetail?.trim()?.takeIf { it.isNotEmpty() } ?: cur.processDetail,
                autoRetry = req.autoRetry ?: cur.autoRetry,
                backgroundJobWake = req.backgroundJobWake ?: cur.backgroundJobWake,
                userNickname = nextNickname,
                userAvatar = nextAvatar,
                userProfileUpdatedAt = nextProfileUpdatedAt,
                customSystemInstruction = req.customSystemInstruction?.trim()?.take(4_000) ?: cur.customSystemInstruction,
            )
        }
        val profileUpdated =
            before.userNickname != updated.userNickname ||
                before.userAvatar != updated.userAvatar
        if (profileUpdated) {
            controller.pushUserProfileToRelay(
                nickname = updated.userNickname,
                avatarDataUrl = updated.userAvatar.takeIf { it.isNotEmpty() },
                clearAvatar = updated.userAvatar.isEmpty(),
                updatedAt = updated.userProfileUpdatedAt,
            )
            controller.notifySettingsChanged("profile:${updated.userProfileUpdatedAt}")
        }
        val needsReload =
            before.deviceName != updated.deviceName ||
                before.defaultProvider != updated.defaultProvider ||
                before.defaultModel != updated.defaultModel ||
                before.defaultThinkingLevel != updated.defaultThinkingLevel ||
                before.compactionTriggerPercent != updated.compactionTriggerPercent ||
                before.userNickname != updated.userNickname ||
                before.customSystemInstruction != updated.customSystemInstruction
        if (before.deviceName != updated.deviceName) {
            runCatching {
                val account = controller.relayStore.read()
                val token = controller.relayStore.token()
                if (account != null && !token.isNullOrBlank()) {
                    controller.relayClient.renameDevice(account, token, account.deviceId, updated.deviceName)
                    controller.relayStore.save(account.copy(deviceName = updated.deviceName), token)
                }
            }
            controller.notifyBotsChanged("device_name")
        }
        if (needsReload) {
            controller.reloadAll()
        }
        controller.notifySettingsChanged("settings")
        call.respond(
            SettingsDto(
                deviceName = updated.deviceName,
                defaultProvider = updated.defaultProvider,
                defaultModel = updated.defaultModel,
                defaultThinkingLevel = updated.defaultThinkingLevel,
                compactionTriggerPercent = updated.compactionTriggerPercent,
                servePort = updated.servePort,
                language = updated.language,
                sendKey = updated.sendKey,
                sendWhileRunning = updated.sendWhileRunning,
                chatFontScale = updated.chatFontScale,
                processDetail = updated.processDetail,
                autoRetry = updated.autoRetry,
                backgroundJobWake = updated.backgroundJobWake,
                userNickname = updated.userNickname,
                userAvatar = updated.userAvatar,
                customSystemInstruction = updated.customSystemInstruction,
                osName = controller.platform.profile.osName,
                arch = controller.platform.profile.arch,
                shellName = controller.platform.profile.shellName,
                homeDir = controller.paths.homeDir.absolutePath,
            ),
        )
    }

    get("/v1/providers") {
        val configuredIds = controller.configuredProviderIds()
        val customById = controller.customProviderStore.entries.value.associateBy { it.id }
        val storedKeys = runCatching { controller.apiKeyStore.readAll() }.getOrDefault(emptyMap())
        val list = controller.providerCatalog.summaries.map { summary ->
            val custom = customById[summary.id]
            val resolvedKey = storedKeys[summary.id]
            val envVal = HostSecretEnv.envSecretFallback("api_key_", summary.id)
            val keyToMask = if (custom != null) custom.apiKey.takeIf { it.isNotBlank() } else (resolvedKey ?: envVal)
            val fromEnv = custom == null && !envVal.isNullOrBlank() && (resolvedKey.isNullOrBlank() || resolvedKey == envVal)
            ProviderDto(
                id = summary.id,
                name = summary.name,
                baseUrl = summary.baseUrl,
                supportsApiKey = summary.supportsApiKey,
                hasOAuth = summary.hasOAuth,
                isCustom = custom != null,
                configured = summary.id in configuredIds,
                keyHint = maskApiKey(keyToMask),
                hasEnvKey = fromEnv,
                models = controller.providerCatalog.models(summary.id).map { m ->
                    ModelOptionDto(
                        id = m.id,
                        displayName = m.displayName,
                        thinkingLevels = m.thinkingLevels.map { it.name },
                    )
                },
            )
        }
        call.respond(list)
    }

    put("/v1/providers/{providerId}/key") {
        val providerId = call.parameters["providerId"].orEmpty().trim()
        val req = call.receive<SaveProviderKeyRequest>()
        if (providerId.isEmpty() || req.apiKey.isBlank()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Provider ID and API key are required"))
            return@put
        }
        controller.apiKeyStore.save(providerId, req.apiKey.trim())
        controller.reloadAll(preferredProviderId = providerId)
        call.respond(HealthResponse(ok = true))
    }

    delete("/v1/providers/{providerId}/key") {
        val providerId = call.parameters["providerId"].orEmpty().trim()
        if (providerId.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Provider ID is required"))
            return@delete
        }
        controller.apiKeyStore.save(providerId, null)
        controller.reloadAll()
        call.respond(HealthResponse(ok = true))
    }

    // ── Relay & Doctor ───────────────────────────────────────────────────────
    val relayAuthMutex = kotlinx.coroutines.sync.Mutex()

    post("/v1/relay/pair") {
        val req = call.receive<RelayPairRequest>()
        val link = req.link.trim()
        if (link.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Pairing link is required"))
            return@post
        }
        val deviceName = req.deviceName?.trim()?.takeIf { it.isNotEmpty() }
            ?: controller.settingsStore.current().deviceName
        if (!relayAuthMutex.tryLock()) {
            call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Relay pairing is already in progress"))
            return@post
        }
        try {
            val settledPrior = withTimeoutOrNull(5_000L) { controller.relayController.state.first { !it.signingIn } }
            if (settledPrior == null) {
                call.respond(HttpStatusCode.Conflict, ApiErrorResponse("Relay pairing is already in progress"))
                return@post
            }
            controller.relayController.signIn(link, req.loginSecret?.trim()?.takeIf { it.isNotEmpty() }, deviceName)
            val settled = withTimeoutOrNull(20_000L) {
                controller.relayController.state.first { !it.signingIn && (it.error != null || it.account != null) }
            }
            val account = settled?.account
            if (settled != null && settled.error == null && account != null) {
                controller.reloadAll()
                call.respond(
                    RelayStatusDto(
                        enrolled = true,
                        state = if (controller.isRelayLiveInitialized) controller.relayLive.state.value.name else "Disabled",
                        origin = account.origin,
                        deviceId = account.deviceId,
                        deviceName = account.deviceName,
                        allowRemote = controller.relayStore.readAllowRemote(),
                        superHostDeviceId = if (controller.isRelayLiveInitialized) controller.relayLive.superHost.value?.deviceId else null,
                    ),
                )
            } else {
                call.respond(
                    HttpStatusCode.BadRequest,
                    ApiErrorResponse("Relay pairing failed: ${settled?.error?.name ?: "Timed out"}"),
                )
            }
        } finally {
            relayAuthMutex.unlock()
        }
    }

    post("/v1/relay/logout") {
        relayAuthMutex.lock()
        try {
            val account = controller.relayStore.read()
            if (account != null) {
                controller.relayController.beforeSignOut = {
                    if (controller.isSuperOrchestratorInitialized) {
                        controller.superOrchestrator.prepareForSignOut()
                    }
                }
                controller.relayController.signOut()
                withTimeoutOrNull(6_000L) {
                    controller.relayStore.account.first { it == null }
                }
                controller.reloadAll()
            } else {
                controller.relayController.signOut()
            }
            call.respond(HealthResponse(ok = true))
        } finally {
            relayAuthMutex.unlock()
        }
    }

    get("/v1/doctor") {
        val probeMcp = call.request.queryParameters["probeMcp"]?.equals("true", ignoreCase = true) ?: false
        val report = DoctorService(controller, controller.platform, controller.extensionRegistry)
            .run(probeMcpServers = probeMcp)
        call.respond(report)
    }

    get("/v1/doctor/export") {
        val probeMcp = call.request.queryParameters["probeMcp"]?.equals("true", ignoreCase = true) ?: true
        val report = DoctorService(controller, controller.platform, controller.extensionRegistry)
            .run(probeMcpServers = probeMcp)
        val configured = controller.configuredProviderIds()
        val settings = controller.settingsStore.current()
        val bots = controller.botRegistry.listAllBots()
        val mcpCfg = runCatching { controller.mcpConfigStore.load() }.getOrNull()
        val timers = runCatching { controller.timerService.timers.value }.getOrDefault(emptyList())
        val relayEnrolled = controller.relayStore.read() != null
        val relayState = if (controller.isRelayLiveInitialized) controller.relayLive.state.value.name else "Disabled"

        val md = buildString {
            appendLine("# Sora Diagnostics Report (Redacted)")
            appendLine()
            appendLine("- Generated At: ${java.time.Instant.now()}")
            appendLine("- Version: ${io.github.sadami3066.sora.host.brand.AppBrand.VERSION}")
            appendLine("- Platform: ${controller.platform.profile.osName} (${controller.platform.profile.arch}), shell=${controller.platform.profile.shellName}")
            appendLine("- Default Model: `${settings.defaultProvider}/${settings.defaultModel}` (thinking=${settings.defaultThinkingLevel})")
            appendLine("- Bots: ${bots.size}, Timers: ${timers.size} (${timers.count { it.enabled }} enabled)")
            appendLine("- Relay: enrolled=$relayEnrolled, state=$relayState")
            appendLine("- Configured Providers (IDs only, secrets omitted): ${configured.sorted().joinToString(", ").ifEmpty { "(none)" }}")
            appendLine("- MCP Servers (metadata only, headers/env omitted):")
            if (mcpCfg == null || mcpCfg.servers.isEmpty()) {
                appendLine("  - (none)")
            } else {
                mcpCfg.servers.entries.sortedBy { it.key }.forEach { (name, cfg) ->
                    val kind = when (cfg) {
                        is io.github.sadami3066.sora.sdk.mcp.config.McpServerConfig.Http -> "http"
                        is io.github.sadami3066.sora.sdk.mcp.config.McpServerConfig.Stdio -> "stdio"
                    }
                    appendLine("  - `$name` ($kind, enabled=${cfg.enabled})")
                }
            }
            appendLine()
            appendLine("## Health Checks (Redacted)")
            val homePath = controller.paths.homeDir.absolutePath
            val userHome = System.getProperty("user.home").orEmpty()
            report.checks.forEach { row ->
                val safeSummary = if (row.category.equals("relay", ignoreCase = true)) {
                    "enrolled=$relayEnrolled, state=$relayState"
                } else {
                    redactDiagnosticsSummary(row.summary, homePath, userHome)
                }
                appendLine("- [${row.status}] **${row.category} / ${row.name}**: $safeSummary")
            }
        }
        call.response.header(
            io.ktor.http.HttpHeaders.ContentDisposition,
            io.ktor.http.ContentDisposition.Attachment.withParameter(
                io.ktor.http.ContentDisposition.Parameters.FileName,
                "sora-diagnostics.md",
            ).toString(),
        )
        call.respondText(md, ContentType.Text.Plain)
    }
}

private fun redactDiagnosticsSummary(raw: String, homePath: String, userHome: String): String {
    var out = raw
    if (homePath.isNotBlank()) out = out.replace(homePath, "<SORA_HOME>")
    if (userHome.isNotBlank()) out = out.replace(userHome, "<USER_HOME>")
    // Strip URLs (including query strings / basic auth)
    out = out.replace(Regex("""https?://[^\s"'<>]+"""), "<URL_REDACTED>")
    // Strip common bearer / API key / secret token shapes
    out = out.replace(Regex("""(?i)(bearer\s+)[A-Za-z0-9._~+/=-]{8,}"""), "$1<REDACTED>")
    out = out.replace(Regex("""\b(?:sk|oc_sk|pk|ghp|gho|xox[baprs])_[A-Za-z0-9_-]{8,}\b"""), "<KEY_REDACTED>")
    out = out.replace(Regex("""(?i)(api[_-]?key|token|secret|password|authorization)\s*[:=]\s*[^\s,;}\]]+"""), "$1=<REDACTED>")
    // Strip Unix/Windows absolute filesystem paths that might leak usernames or private directories
    out = out.replace(Regex("""/(?:Users|home|var|tmp|opt|mnt)/[^\s,;:)]+"""), "<PATH_REDACTED>")
    out = out.replace(Regex("""[A-Za-z]:\\[^\s,;:)]+"""), "<PATH_REDACTED>")
    return out.take(280)
}

internal fun maskApiKey(raw: String?): String? {
    val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        clean.length < 9 -> "••••"
        clean.length < 16 -> "••••${clean.takeLast(4)}"
        else -> "${clean.take(4)}••••${clean.takeLast(4)}"
    }
}
