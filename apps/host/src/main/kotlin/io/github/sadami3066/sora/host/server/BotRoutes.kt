package io.github.sadami3066.sora.host.server

import io.github.sadami3066.sora.data.AGENT_DOC_MAX_BYTES
import io.github.sadami3066.sora.data.relay.AvatarCodec
import io.github.sadami3066.sora.data.relay.RemoteBot
import io.github.sadami3066.sora.data.relay.RemoteWorkspaces
import io.github.sadami3066.sora.host.core.SoraController
import io.github.sadami3066.sora.host.platform.HostSecretEnv
import io.github.sadami3066.sora.remote.RemoteAdminResult
import io.github.sadami3066.sora.remote.RemoteControlResult
import io.github.sadami3066.sora.remote.RemoteSessionRegistry
import io.github.sadami3066.sora.runtime.MemoryAccessScope
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.RuntimeWorkspace
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put

internal fun Route.installBotRoutes(controller: SoraController) {
    get("/v1/bots") {
        val localBots = controller.botRegistry.listAllBots().map { ws ->
            toLocalBotDto(controller, ws)
        }
        val remoteBots = controller.remoteBots.value.map { rb ->
            toRemoteBotDto(controller, rb)
        }
        call.respond(localBots + remoteBots)
    }

    post("/v1/bots") {
        val req = call.receive<AddBotRequest>()
        val targetDeviceId = req.targetDeviceId?.trim()?.takeIf { it.isNotEmpty() }
        val localDeviceId = controller.relayStore.read()?.deviceId
        if (targetDeviceId != null && targetDeviceId != localDeviceId) {
            val cleanName = req.name?.trim().orEmpty()
            if (cleanName.isEmpty()) {
                call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Bot name is required"))
                return@post
            }
            when (
                val res = controller.remoteBotAdminClient.createBot(
                    deviceId = targetDeviceId,
                    name = cleanName,
                    avatarDataUrl = req.avatar,
                    intro = req.intro,
                    enabledInSuper = req.enabledInSuper,
                    customCwd = req.customCwd,
                )
            ) {
                is RemoteAdminResult.Ok -> {
                    val dev = controller.relayLive.devices.value.firstOrNull { it.deviceId == targetDeviceId }
                    val createdId = "remote:$targetDeviceId:${res.value.id}"
                    controller.registerCreatedRemoteBot(
                        RemoteBot(
                            deviceId = targetDeviceId,
                            deviceName = dev?.name ?: targetDeviceId,
                            botId = res.value.id,
                            botName = res.value.name,
                            online = dev?.online ?: true,
                            avatar = res.value.avatar,
                            capabilities = dev?.capabilities.orEmpty(),
                            intro = req.intro?.trim().orEmpty(),
                            platform = dev?.platform.orEmpty(),
                            customCwd = res.value.customCwd,
                            enabledInSuper = req.enabledInSuper,
                        ),
                    )
                    call.respond(
                        HttpStatusCode.Created,
                        BotDto(
                            id = createdId,
                            name = res.value.name,
                            cwd = res.value.customCwd.orEmpty(),
                            customCwd = res.value.customCwd,
                            isHome = res.value.id == "home",
                            avatar = res.value.avatar,
                            intro = req.intro?.trim()?.takeIf { it.isNotEmpty() },
                            enabledInSuper = req.enabledInSuper,
                            isRemote = true,
                            deviceId = targetDeviceId,
                            deviceName = dev?.name ?: targetDeviceId,
                            remoteBotId = res.value.id,
                            online = dev?.online ?: true,
                            capabilities = dev?.capabilities.orEmpty(),
                        ),
                    )
                }
                is RemoteAdminResult.Error -> {
                    call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(res.message))
                }
            }
            return@post
        }

        val rawModel = req.model?.trim()?.takeIf { it.isNotEmpty() }
        val parsedModel = if (rawModel != null) {
            val spec = parseControlModelSpec(rawModel) ?: run {
                call.respond(
                    HttpStatusCode.BadRequest,
                    ApiErrorResponse("Invalid model format '$rawModel'. Expected provider/model."),
                )
                return@post
            }
            val thinking = parseOptionalThinking(req.thinkingLevel) ?: spec.thinkingLevel
            spec.copy(thinkingLevel = thinking)
        } else {
            null
        }
        try {
            val cleanName = req.name?.trim().orEmpty()
            if (cleanName.isEmpty()) {
                call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("Bot name is required"))
                return@post
            }
            val added = controller.botRegistry.addBot(
                name = cleanName,
                defaultModel = parsedModel,
                intro = req.intro,
                avatar = req.avatar,
                enabledInSuper = req.enabledInSuper,
                customCwd = req.customCwd,
            )
            if (!req.enabledInSuper) {
                val selfId = controller.currentSelfDeviceId()
                val canonicalRef = SuperRuntime.canonicalBotRef(selfId, added.id)
                runCatching {
                    controller.botDispatchTracker.ensure()
                    controller.botDispatchTracker.setBotEnabled(canonicalRef, false, selfId)
                }
            }
            if (controller.isRelayLiveInitialized) controller.relayLive.refreshBots()
            if (controller.isSuperOrchestratorInitialized) runCatching { controller.superOrchestrator.refreshBlueprints() }
            controller.notifyBotsChanged("created:${added.id}")
            call.respond(HttpStatusCode.Created, toLocalBotDto(controller, added))
        } catch (err: IllegalArgumentException) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse(err.message ?: "Invalid request"))
        }
    }

    patch("/v1/bots/{id}") {
        val id = call.parameters["id"].orEmpty()
        val req = call.receive<UpdateBotRequest>()

        val remote = controller.findRemoteBotByWorkspaceId(id)
        if (remote != null) {
            when (
                val res = controller.remoteBotAdminClient.updateBot(
                    deviceId = remote.deviceId,
                    botId = remote.botId,
                    name = req.name,
                    avatarDataUrl = req.avatar,
                    clearAvatar = req.clearAvatar,
                    intro = req.intro,
                    clearIntro = req.clearIntro,
                    enabledInSuper = req.enabledInSuper,
                    customCwd = req.customCwd,
                    clearCustomCwd = req.clearCustomCwd,
                )
            ) {
                is RemoteAdminResult.Ok -> {
                    if (req.enabledInSuper != null) {
                        val canonicalRef = SuperRuntime.canonicalBotRef(remote.deviceId, remote.botId)
                        runCatching {
                            controller.superOrchestrator.ensureStarted()
                            controller.superOrchestrator.setBotEnabledInSuper(canonicalRef, req.enabledInSuper)
                        }
                    }
                    call.respond(
                        toRemoteBotDto(
                            controller,
                            remote.copy(
                                botName = res.value.name,
                                avatar = if (req.clearAvatar) null else (res.value.avatar ?: remote.avatar),
                                intro = if (req.clearIntro) "" else (req.intro?.trim() ?: remote.intro),
                                customCwd = if (req.clearCustomCwd) null else (res.value.customCwd ?: remote.customCwd),
                                enabledInSuper = req.enabledInSuper ?: remote.enabledInSuper,
                            ),
                            enabledInSuperOverride = req.enabledInSuper,
                        ),
                    )
                }
                is RemoteAdminResult.Error -> {
                    call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(res.message))
                }
            }
            return@patch
        }

        val parsedModel: ModelConfig? = if (req.updateDefaultModel) {
            val rawModel = req.defaultModel?.trim()?.takeIf { it.isNotEmpty() }
            if (rawModel == null) {
                null
            } else {
                val spec = parseControlModelSpec(rawModel) ?: run {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("Invalid model format '$rawModel'. Expected provider/model."),
                    )
                    return@patch
                }
                val thinking = parseOptionalThinking(req.defaultThinkingLevel) ?: spec.thinkingLevel
                spec.copy(thinkingLevel = thinking)
            }
        } else {
            null
        }
        try {
            val previousBot = controller.botRegistry.findBotById(id)
            val updated = controller.botRegistry.updateBot(
                idOrName = id,
                name = req.name,
                intro = req.intro,
                clearIntro = req.clearIntro,
                avatar = req.avatar,
                clearAvatar = req.clearAvatar,
                defaultModel = parsedModel,
                updateDefaultModel = req.updateDefaultModel,
                enabledInSuper = req.enabledInSuper,
                customCwd = req.customCwd,
                clearCustomCwd = req.clearCustomCwd,
                byIdOnly = true,
            )
            if (updated == null) {
                call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $id"))
                return@patch
            }
            if (previousBot?.customCwd != updated.customCwd) {
                runCatching { controller.runtimeHost.reconfigureBotSession(updated.id, forceReattach = true) }
            }
            if (req.enabledInSuper != null) {
                val selfId = controller.currentSelfDeviceId()
                val canonicalRef = SuperRuntime.canonicalBotRef(selfId, updated.id)
                val mode = controller.superOrchestrator.hostStatus.value.mode
                if (mode == SuperHostMode.LOCAL_STANDALONE || mode == SuperHostMode.LOCAL_HOST || mode == SuperHostMode.REMOTE_CLIENT) {
                    runCatching {
                        controller.superOrchestrator.ensureStarted()
                        controller.superOrchestrator.setBotEnabledInSuper(canonicalRef, req.enabledInSuper)
                    }.onFailure {
                        runCatching {
                            controller.botDispatchTracker.ensure()
                            controller.botDispatchTracker.setBotEnabled(canonicalRef, req.enabledInSuper, selfId)
                        }
                    }
                } else {
                    runCatching {
                        controller.botDispatchTracker.ensure()
                        controller.botDispatchTracker.setBotEnabled(canonicalRef, req.enabledInSuper, selfId)
                    }
                }
            }
            if (controller.isRelayLiveInitialized) controller.relayLive.refreshBots()
            if (controller.isSuperOrchestratorInitialized) runCatching { controller.superOrchestrator.refreshBlueprints() }
            controller.notifyBotsChanged("updated:${updated.id}")
            call.respond(toLocalBotDto(controller, updated))
        } catch (err: IllegalArgumentException) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse(err.message ?: "Invalid request"))
        }
    }

    delete("/v1/bots/{id}") {
        val id = call.parameters["id"].orEmpty()
        val remote = controller.findRemoteBotByWorkspaceId(id)
        if (remote != null) {
            when (val res = controller.remoteBotAdminClient.deleteBot(remote.deviceId, remote.botId)) {
                is RemoteAdminResult.Ok -> {
                    val canonicalRef = SuperRuntime.canonicalBotRef(remote.deviceId, remote.botId)
                    runCatching { controller.groupCoordinator.removeBotReferences(canonicalRef) }
                    call.respond(HealthResponse(ok = true))
                }
                is RemoteAdminResult.Error -> call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(res.message))
            }
            return@delete
        }
        try {
            val targetBot = controller.botRegistry.findBotById(id)
            if (targetBot == null) {
                call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $id"))
                return@delete
            }
            require(!targetBot.isHome) { "Cannot remove the default Home bot." }
            controller.runtimeHost.stopBot(targetBot.id, cancelQueuedDispatches = true).forEach { stoppedSessionId ->
                controller.autoRetryController.cancel(stoppedSessionId)
            }
            controller.runtimeHost.botSessionId(targetBot.id)?.let { sid ->
                controller.autoRetryController.cancel(sid)
            }
            runCatching { controller.ptySessionManager.killForBot(targetBot.id) }
            runCatching { controller.timerService.deleteByTarget(targetBot.id) }
            val removed = controller.botRegistry.removeBot(id, byIdOnly = true)
            if (removed == null) {
                call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $id"))
            } else {
                val selfId = controller.currentSelfDeviceId()
                val canonicalRef = SuperRuntime.canonicalBotRef(selfId, removed.id)
                runCatching { controller.groupCoordinator.removeBotReferences(canonicalRef) }
                runCatching {
                    controller.botDispatchTracker.ensure()
                    controller.botDispatchTracker.setBotEnabled(canonicalRef, false, selfId)
                }
                if (controller.isSuperOrchestratorInitialized) {
                    runCatching { controller.superOrchestrator.refreshBlueprints() }
                }
                if (controller.isRelayLiveInitialized) controller.relayLive.refreshBots()
                controller.notifyBotsChanged("deleted:${removed.id}")
                call.respond(HealthResponse(ok = true))
            }
        } catch (err: IllegalArgumentException) {
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse(err.message ?: "Cannot remove bot"))
        }
    }

    get("/v1/bots/{id}/agents-doc") {
        val id = call.parameters["id"].orEmpty()
        val remote = controller.findRemoteBotByWorkspaceId(id)
        if (remote != null) {
            when (val res = controller.remoteBotControlClient.readInstructions(remote.deviceId, remote.botId)) {
                is RemoteControlResult.Ok -> call.respond(
                    AgentDocDto(
                        exists = res.value.content.isNotEmpty(),
                        fileName = "AGENTS.md",
                        content = res.value.content,
                        isOverride = false,
                    ),
                )
                is RemoteControlResult.Error -> call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(res.message))
            }
            return@get
        }
        val bot = controller.botRegistry.findBotById(id)
        if (bot == null) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $id"))
            return@get
        }
        val doc = controller.botRegistry.agentDocStore.read(bot.cwd)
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

    put("/v1/bots/{id}/agents-doc") {
        val id = call.parameters["id"].orEmpty()
        val req = call.receive<SaveAgentDocRequest>()
        if (req.content.toByteArray(Charsets.UTF_8).size > AGENT_DOC_MAX_BYTES) {
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("Instructions exceed maximum size of ${AGENT_DOC_MAX_BYTES / 1024} KB."),
            )
            return@put
        }
        val remote = controller.findRemoteBotByWorkspaceId(id)
        if (remote != null) {
            when (val res = controller.remoteBotControlClient.writeInstructions(remote.deviceId, remote.botId, req.content)) {
                is RemoteControlResult.Ok -> call.respond(
                    AgentDocDto(
                        exists = res.value.content.isNotEmpty(),
                        fileName = "AGENTS.md",
                        content = res.value.content,
                        isOverride = false,
                    ),
                )
                is RemoteControlResult.Error -> call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(res.message))
            }
            return@put
        }
        val bot = controller.botRegistry.findBotById(id)
        if (bot == null) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $id"))
            return@put
        }
        val ok = controller.botRegistry.agentDocStore.save(bot.cwd, req.content)
        if (!ok) {
            call.respond(HttpStatusCode.InternalServerError, ApiErrorResponse("Failed to save bot instructions"))
            return@put
        }
        val saved = controller.botRegistry.agentDocStore.read(bot.cwd)
        call.respond(
            if (saved == null) {
                AgentDocDto(exists = false)
            } else {
                AgentDocDto(
                    exists = true,
                    fileName = saved.fileName,
                    content = saved.content,
                    isOverride = saved.isOverride,
                )
            },
        )
    }

    delete("/v1/bots/{id}/agents-doc") {
        val id = call.parameters["id"].orEmpty()
        val remote = controller.findRemoteBotByWorkspaceId(id)
        if (remote != null) {
            when (val res = controller.remoteBotControlClient.writeInstructions(remote.deviceId, remote.botId, "")) {
                is RemoteControlResult.Ok -> call.respond(HealthResponse(ok = true))
                is RemoteControlResult.Error -> call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(res.message))
            }
            return@delete
        }
        val bot = controller.botRegistry.findBotById(id)
        if (bot == null) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $id"))
            return@delete
        }
        controller.botRegistry.agentDocStore.delete(bot.cwd)
        call.respond(HealthResponse(ok = true))
    }

    get("/v1/bots/{id}/policy") {
        val id = call.parameters["id"].orEmpty()
        val remote = controller.findRemoteBotByWorkspaceId(id)
        if (remote != null) {
            when (val res = controller.remoteBotControlClient.getCapabilities(remote.deviceId, remote.botId)) {
                is RemoteControlResult.Ok -> {
                    val snap = res.value
                    val canonicalRef = SuperRuntime.canonicalBotRef(remote.deviceId, remote.botId)
                    val superEnabled = if (controller.isSuperOrchestratorInitialized) {
                        controller.superOrchestrator.blueprints.value
                            .firstOrNull { it.ref == canonicalRef }?.enabledInSuper
                    } else {
                        null
                    } ?: runCatching {
                        controller.botDispatchTracker.ensure()
                        controller.botDispatchTracker.isBotEnabled(canonicalRef, controller.currentSelfDeviceId())
                    }.getOrDefault(true)
                    call.respond(
                        BotPolicyDto(
                            allCapabilities = if (snap.isHome) true else snap.policy.allCapabilities,
                            skills = snap.policy.skills.sorted(),
                            plugins = snap.policy.plugins.sorted(),
                            mcpServers = snap.policy.mcpServers.sorted(),
                            availableSkills = snap.skills.sorted(),
                            availableSkillItems = snap.skillItems
                                .sortedBy { it.name }
                                .map { SkillSummaryDto(name = it.name, description = it.description) },
                            availablePlugins = snap.plugins.map { BotCapabilityPluginDto(id = it.id, name = it.name) },
                            availableMcpServers = snap.mcpServers.sorted(),
                            screenTools = snap.policy.screenTools,
                            screenToolsSupported = snap.screenToolsSupported,
                            screenToolsReady = snap.screenToolsReady,
                            miniappTools = snap.policy.miniappTools,
                            miniappToolsSupported = snap.miniappToolsSupported,
                            browserTools = snap.policy.effectiveBrowserTools(defaultEnabled = snap.browserToolsSupported),
                            browserToolsSupported = snap.browserToolsSupported,
                            browserToolsReady = snap.browserToolsReady,
                            memoryScope = snap.policy.effectiveMemoryScope().wire.lowercase(),
                            memoryDispatch = snap.policy.effectiveMemoryDispatch(snap.isHome),
                            superEnabled = superEnabled,
                            disabledBaseTools = snap.policy.disabledBaseTools.sorted(),
                            availableBaseTools = snap.availableBaseTools,
                        ),
                    )
                }
                is RemoteControlResult.Error -> call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(res.message))
            }
            return@get
        }
        val bot = controller.botRegistry.findBotById(id)
        if (bot == null) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $id"))
            return@get
        }
        call.respond(buildBotPolicyDto(controller, bot))
    }

    put("/v1/bots/{id}/policy") {
        val id = call.parameters["id"].orEmpty()
        val req = call.receive<UpdateBotPolicyRequest>()
        val remote = controller.findRemoteBotByWorkspaceId(id)
        if (remote != null) {
            val currentRes = controller.remoteBotControlClient.getCapabilities(remote.deviceId, remote.botId)
            val snap = when (currentRes) {
                is RemoteControlResult.Ok -> currentRes.value
                is RemoteControlResult.Error -> {
                    call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(currentRes.message))
                    return@put
                }
            }
            val nextScope = req.memoryScope?.trim()?.takeIf { it.isNotEmpty() }?.let { MemoryAccessScope.fromWire(it) }
                ?: snap.policy.memoryScope
            val nextPolicy = snap.policy.copy(
                allCapabilities = if (snap.isHome) true else (req.allCapabilities ?: snap.policy.allCapabilities),
                skills = req.skills?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: snap.policy.skills,
                plugins = req.plugins?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: snap.policy.plugins,
                mcpServers = req.mcpServers?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: snap.policy.mcpServers,
                screenTools = req.screenTools ?: snap.policy.screenTools,
                miniappTools = req.miniappTools ?: snap.policy.miniappTools,
                browserTools = req.browserTools ?: snap.policy.browserTools,
                memoryScope = nextScope,
                memoryDispatch = when {
                    nextScope == MemoryAccessScope.OFF -> false
                    req.memoryDispatch != null -> req.memoryDispatch
                    else -> snap.policy.memoryDispatch
                },
                disabledBaseTools = req.disabledBaseTools?.let {
                    io.github.sadami3066.sora.runtime.BaseToolCatalog.sanitizeDisabled(it)
                } ?: snap.policy.disabledBaseTools,
            )
            when (val setRes = controller.remoteBotControlClient.setCapabilities(remote.deviceId, remote.botId, nextPolicy)) {
                is RemoteControlResult.Ok -> {
                    val canonicalRef = SuperRuntime.canonicalBotRef(remote.deviceId, remote.botId)
                    if (req.superEnabled != null) {
                        runCatching {
                            controller.superOrchestrator.ensureStarted()
                            controller.superOrchestrator.setBotEnabledInSuper(canonicalRef, req.superEnabled)
                        }
                    }
                    val updated = setRes.value
                    val superEnabled = req.superEnabled
                        ?: controller.superOrchestrator.blueprints.value
                            .firstOrNull { it.ref == canonicalRef }?.enabledInSuper
                        ?: runCatching {
                            controller.botDispatchTracker.ensure()
                            controller.botDispatchTracker.isBotEnabled(canonicalRef, controller.currentSelfDeviceId())
                        }.getOrDefault(true)
                    call.respond(
                        BotPolicyDto(
                            allCapabilities = if (updated.isHome) true else updated.policy.allCapabilities,
                            skills = updated.policy.skills.sorted(),
                            plugins = updated.policy.plugins.sorted(),
                            mcpServers = updated.policy.mcpServers.sorted(),
                            availableSkills = updated.skills.sorted(),
                            availableSkillItems = updated.skillItems
                                .sortedBy { it.name }
                                .map { SkillSummaryDto(name = it.name, description = it.description) },
                            availablePlugins = updated.plugins.map { BotCapabilityPluginDto(id = it.id, name = it.name) },
                            availableMcpServers = updated.mcpServers.sorted(),
                            screenTools = updated.policy.screenTools,
                            screenToolsSupported = updated.screenToolsSupported,
                            screenToolsReady = updated.screenToolsReady,
                            miniappTools = updated.policy.miniappTools,
                            miniappToolsSupported = updated.miniappToolsSupported,
                            browserTools = updated.policy.effectiveBrowserTools(defaultEnabled = updated.browserToolsSupported),
                            browserToolsSupported = updated.browserToolsSupported,
                            browserToolsReady = updated.browserToolsReady,
                            memoryScope = updated.policy.effectiveMemoryScope().wire.lowercase(),
                            memoryDispatch = updated.policy.effectiveMemoryDispatch(updated.isHome),
                            superEnabled = superEnabled,
                            disabledBaseTools = updated.policy.disabledBaseTools.sorted(),
                            availableBaseTools = updated.availableBaseTools,
                        ),
                    )
                }
                is RemoteControlResult.Error -> call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(setRes.message))
            }
            return@put
        }

        val bot = controller.botRegistry.findBotById(id)
        if (bot == null) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $id"))
            return@put
        }
        val existing = controller.botRegistry.policyStore.policyForCwd(bot.cwd)
        val nextScope = req.memoryScope?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            MemoryAccessScope.fromWire(raw)
        } ?: existing.memoryScope
        val nextAllCapabilities = if (bot.isHome) {
            true
        } else {
            req.allCapabilities ?: existing.allCapabilities
        }
        val nextDispatch = when {
            nextScope == MemoryAccessScope.OFF -> false
            req.memoryDispatch != null -> req.memoryDispatch
            else -> existing.memoryDispatch
        }
        val updatedPolicy = existing.copy(
            allCapabilities = nextAllCapabilities,
            skills = req.skills?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: existing.skills,
            mcpServers = req.mcpServers?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: existing.mcpServers,
            browserTools = req.browserTools ?: existing.browserTools,
            memoryScope = nextScope,
            memoryDispatch = nextDispatch,
            disabledBaseTools = req.disabledBaseTools?.let {
                io.github.sadami3066.sora.runtime.BaseToolCatalog.sanitizeDisabled(it)
            } ?: existing.disabledBaseTools,
        )
        controller.botRegistry.policyStore.update(bot.cwd, updatedPolicy, emitCwdChange = false)
        if (req.superEnabled != null) {
            controller.botRegistry.updateBot(bot.id, enabledInSuper = req.superEnabled, byIdOnly = true)
            val selfId = controller.currentSelfDeviceId()
            val canonicalRef = SuperRuntime.canonicalBotRef(selfId, bot.id)
            val mode = controller.superOrchestrator.hostStatus.value.mode
            if (mode == SuperHostMode.LOCAL_STANDALONE || mode == SuperHostMode.LOCAL_HOST || mode == SuperHostMode.REMOTE_CLIENT) {
                runCatching {
                    controller.superOrchestrator.ensureStarted()
                    controller.superOrchestrator.setBotEnabledInSuper(canonicalRef, req.superEnabled)
                }.onFailure {
                    runCatching {
                        controller.botDispatchTracker.ensure()
                        controller.botDispatchTracker.setBotEnabled(canonicalRef, req.superEnabled, selfId)
                    }
                }
            } else {
                runCatching {
                    controller.botDispatchTracker.ensure()
                    controller.botDispatchTracker.setBotEnabled(canonicalRef, req.superEnabled, selfId)
                }
            }
        }
        controller.applyPolicyChangeForCwd(bot.cwd, emitRelaySync = true)
        call.respond(buildBotPolicyDto(controller, bot))
    }

    get("/v1/bots/{id}/models") {
        val id = call.parameters["id"].orEmpty()
        val sessionId = call.request.queryParameters["sessionId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: controller.runtimeHost.botSessionId(id)
        val remote = controller.findRemoteBotByWorkspaceId(id)
        if (remote != null) {
            val peerSessionId = sessionId?.let { RemoteSessionRegistry.peerSessionId(it) }
            when (val res = controller.remoteBotControlClient.fetchModels(remote.deviceId, remote.botId, peerSessionId)) {
                is RemoteControlResult.Ok -> {
                    val snap = res.value
                    if (sessionId != null) {
                        RemoteSessionRegistry.updateRemoteModel(
                            sessionId = sessionId,
                            providerId = snap.currentModel?.providerId,
                            modelId = snap.currentModel?.modelId,
                            thinkingLevel = snap.currentThinkingLevel,
                        )
                    }
                    val modelsByProvider = snap.models.groupBy { it.providerId }
                    val providers = snap.providers.map { summary ->
                        ProviderDto(
                            id = summary.id,
                            name = summary.name,
                            baseUrl = summary.baseUrl,
                            supportsApiKey = summary.supportsApiKey,
                            hasOAuth = summary.hasOAuth,
                            configured = true,
                            models = modelsByProvider[summary.id].orEmpty().map { m ->
                                ModelOptionDto(
                                    id = m.id,
                                    displayName = m.displayName,
                                    thinkingLevels = m.thinkingLevels.map { it.name },
                                )
                            },
                        )
                    }
                    call.respond(
                        RemoteBotModelsResponse(
                            providers = providers,
                            currentProviderId = snap.currentModel?.providerId,
                            currentModelId = snap.currentModel?.modelId,
                            currentThinkingLevel = snap.currentThinkingLevel?.name,
                        ),
                    )
                }
                is RemoteControlResult.Error -> call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(res.message))
            }
            return@get
        }
        val bot = controller.botRegistry.findBotById(id)
        if (bot == null) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $id"))
            return@get
        }
        val configuredIds = controller.configuredProviderIds()
        val customById = controller.customProviderStore.entries.value.associateBy { it.id }
        val storedKeys = runCatching { controller.apiKeyStore.readAll() }.getOrDefault(emptyMap())
        val providers = controller.providerCatalog.summaries.filter { it.id in configuredIds }.map { summary ->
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
                configured = true,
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
        val currentModel = sessionId?.let { runCatching { controller.runtimeHost.sessionModel(it) }.getOrNull() }
        call.respond(
            RemoteBotModelsResponse(
                providers = providers,
                currentProviderId = currentModel?.providerId ?: bot.defaultModel?.providerId,
                currentModelId = currentModel?.modelId ?: bot.defaultModel?.modelId,
                currentThinkingLevel = currentModel?.thinkingLevel?.name ?: bot.defaultModel?.thinkingLevel?.name,
            ),
        )
    }

    get("/v1/bots/{id}/commands") {
        val id = call.parameters["id"].orEmpty()
        val remote = controller.findRemoteBotByWorkspaceId(id)
        if (remote != null) {
            when (val res = controller.remoteBotControlClient.fetchCommands(remote.deviceId, remote.botId)) {
                is RemoteControlResult.Ok -> call.respond(
                    res.value.map { c ->
                        SlashCommandDto(name = c.name, description = c.description, source = c.source)
                    },
                )
                is RemoteControlResult.Error -> call.respond(HttpStatusCode.BadGateway, ApiErrorResponse(res.message))
            }
            return@get
        }
        val bot = controller.botRegistry.findBotById(id)
        if (bot == null) {
            call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Bot not found: $id"))
            return@get
        }
        val disabled = controller.settingsStore.current().disabledExtensions.toSet()
        val policy = controller.botRegistry.policyForCwd(bot.cwd)
        val ext = controller.extensionRegistry.snapshot(bot.cwd)
        val enabledSkills = policy.enabledSkills(ext.skills.map { it.name }.toSet())
        val commands = buildList {
            add(SlashCommandDto(name = "compact", description = "Compact conversation context", source = "builtin"))
            if ("builtin:planning" !in disabled && policy.isBaseToolEnabled("goal")) {
                add(SlashCommandDto(name = "goal", description = "Start a multi-step autonomous goal", source = "builtin"))
            }
            ext.skills
                .filter { it.name in enabledSkills && "skill:${it.name}" !in disabled }
                .sortedBy { it.name.lowercase() }
                .forEach { skill ->
                    add(SlashCommandDto(name = "skill:${skill.name}", description = skill.description, source = "skill"))
                }
            ext.prompts
                .filter { "prompt:${it.name}" !in disabled }
                .sortedBy { it.name.lowercase() }
                .forEach { prompt ->
                    add(SlashCommandDto(name = prompt.name, description = prompt.description, source = "prompt"))
                }
        }
        call.respond(commands)
    }
}

private suspend fun toLocalBotDto(controller: SoraController, ws: RuntimeWorkspace): BotDto {
    val policy = controller.botRegistry.policyForCwd(ws.cwd)
    val selfId = controller.currentSelfDeviceId()
    val canonicalRef = SuperRuntime.canonicalBotRef(selfId, ws.id)
    val enabledInSuper = ws.enabledInSuper && if (controller.isBotDispatchTrackerInitialized) {
        controller.botDispatchTracker.isBotEnabled(canonicalRef, selfId)
    } else {
        true
    }
    val activeSessionId = controller.runtimeHost.botSessionId(ws.id)
    val busy = (activeSessionId != null && activeSessionId in controller.runtimeHost.busySessionIds.value) ||
        (controller.isBotDispatchTrackerInitialized &&
            controller.botDispatchTracker.activeDispatchForBot(canonicalRef) != null)
    val group = controller.groupCoordinator.groups.value.firstOrNull { canonicalRef in it.memberBotRefs }
    val effectiveCwd = group?.workingDir?.takeIf { it.deviceId == selfId || it.deviceId == SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
        ?.path?.trim()?.takeIf { it.isNotEmpty() }
        ?: ws.defaultWorkingDir()
    return BotDto(
        id = ws.id,
        name = ws.name,
        cwd = effectiveCwd,
        customCwd = ws.customCwd,
        isHome = ws.isHome,
        avatar = AvatarCodec.normalizeToDataUrl(ws.avatar),
        intro = ws.intro,
        defaultModel = ws.defaultModel?.let { "${it.providerId}/${it.modelId}" },
        defaultThinkingLevel = ws.defaultModel?.thinkingLevel?.name,
        hasAgentsDoc = controller.botRegistry.agentDocStore.read(ws.cwd) != null,
        memoryScope = policy.effectiveMemoryScope().wire.lowercase(),
        memoryDispatch = policy.effectiveMemoryDispatch(ws.isHome),
        enabledInSuper = enabledInSuper,
        busy = busy,
        isRemote = false,
        deviceId = selfId,
        deviceName = controller.settingsStore.current().deviceName,
        online = true,
        capabilities = controller.localPlatformCapabilities(),
        groupId = group?.id,
        groupName = group?.name,
        lastMessagePreview = ws.lastMessagePreview,
        lastMessageAt = ws.lastMessageAt,
    )
}

private fun toRemoteBotDto(
    controller: SoraController,
    rb: RemoteBot,
    enabledInSuperOverride: Boolean? = null,
): BotDto {
    val workspaceId = RemoteWorkspaces.workspaceId(rb)
    val dir = RemoteWorkspaces.directory(controller.remoteWorkspaceRoot, rb)
    val caps = rb.botCapabilities
    val canonicalRef = SuperRuntime.canonicalBotRef(rb.deviceId, rb.botId)
    val enabledInSuper = enabledInSuperOverride ?: if (controller.isBotDispatchTrackerInitialized) {
        controller.botDispatchTracker.isBotEnabled(canonicalRef, controller.currentSelfDeviceId())
    } else {
        true
    }
    val activeMirrorSid = controller.runtimeHost.botSessionId(workspaceId)
    val busy = (controller.isBotDispatchTrackerInitialized &&
        controller.botDispatchTracker.activeDispatchForBot(canonicalRef) != null) ||
        (rb.busy == true) ||
        (activeMirrorSid != null && (
            activeMirrorSid in controller.runtimeHost.busySessionIds.value ||
                RemoteSessionRegistry.isPassiveStreaming(activeMirrorSid)
            ))
    val group = controller.groupCoordinator.groups.value.firstOrNull { canonicalRef in it.memberBotRefs }
    val effectiveRemoteCwd = group?.workingDir?.takeIf { it.deviceId == rb.deviceId }?.path?.trim()?.takeIf { it.isNotEmpty() }
        ?: rb.customCwd?.trim()?.takeIf { it.isNotEmpty() }
        ?: dir.absolutePath
    return BotDto(
        id = workspaceId,
        name = rb.botName,
        cwd = effectiveRemoteCwd,
        customCwd = rb.customCwd,
        isHome = rb.botId == "home",
        avatar = AvatarCodec.normalizeToDataUrl(rb.avatar),
        intro = rb.intro.takeIf { it.isNotBlank() },
        hasAgentsDoc = false,
        memoryScope = caps?.memoryScope?.lowercase() ?: "personal",
        memoryDispatch = caps?.memoryDispatch ?: false,
        enabledInSuper = enabledInSuper,
        busy = busy,
        isRemote = true,
        deviceId = rb.deviceId,
        deviceName = rb.deviceName,
        remoteBotId = rb.botId,
        online = rb.online,
        capabilities = rb.capabilities,
        groupId = group?.id,
        groupName = group?.name,
        lastMessagePreview = rb.lastMessagePreview,
        lastMessageAt = rb.lastMessageAt,
    )
}

private suspend fun buildBotPolicyDto(controller: SoraController, bot: RuntimeWorkspace): BotPolicyDto {
    val stored = controller.botRegistry.policyStore.policyForCwd(bot.cwd)
    val effectiveAll = if (bot.isHome) true else stored.allCapabilities
    val ext = controller.extensionRegistry.snapshot(bot.cwd)
    val sortedSkills = ext.skills.sortedBy { it.name }
    val availableSkills = sortedSkills.map { it.name }
    val availableSkillItems = sortedSkills.map { SkillSummaryDto(name = it.name, description = it.description) }
    val availableMcp = ext.mcp.servers.keys.sorted()
    val selfId = controller.currentSelfDeviceId()
    val canonicalRef = SuperRuntime.canonicalBotRef(selfId, bot.id)
    val superEnabled = if (controller.isSuperOrchestratorInitialized) {
        controller.superOrchestrator.blueprints.value.firstOrNull { it.ref == canonicalRef }?.enabledInSuper
    } else {
        null
    } ?: (
        bot.enabledInSuper && runCatching {
            controller.botDispatchTracker.ensure()
            controller.botDispatchTracker.isBotEnabled(canonicalRef, selfId)
        }.getOrDefault(true)
    )
    return BotPolicyDto(
        allCapabilities = effectiveAll,
        skills = stored.skills.sorted(),
        mcpServers = stored.mcpServers.sorted(),
        availableSkills = availableSkills,
        availableSkillItems = availableSkillItems,
        availableMcpServers = availableMcp,
        screenTools = false,
        screenToolsSupported = false,
        screenToolsReady = false,
        miniappTools = false,
        miniappToolsSupported = false,
        browserTools = stored.effectiveBrowserTools(defaultEnabled = true),
        browserToolsSupported = true,
        browserToolsReady = controller.isDesktopBrowserReady(),
        memoryScope = stored.effectiveMemoryScope().wire.lowercase(),
        memoryDispatch = stored.effectiveMemoryDispatch(bot.isHome),
        superEnabled = superEnabled,
        disabledBaseTools = stored.disabledBaseTools.sorted(),
        availableBaseTools = io.github.sadami3066.sora.runtime.BaseToolCatalog.availableFor(
            platform = io.github.sadami3066.sora.runtime.BaseToolPlatform.DESKTOP,
        ),
    )
}

private fun parseOptionalThinking(raw: String?): ThinkingLevel? {
    val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return ThinkingLevel.entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
}
