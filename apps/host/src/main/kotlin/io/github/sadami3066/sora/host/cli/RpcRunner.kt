package io.github.sadami3066.sora.host.cli

import io.github.sadami3066.sora.host.core.DoctorReport
import io.github.sadami3066.sora.host.core.DoctorService
import io.github.sadami3066.sora.host.core.SoraController
import io.github.sadami3066.sora.host.server.AddBotRequest
import io.github.sadami3066.sora.host.server.AnswerQuestionRequest
import io.github.sadami3066.sora.host.server.BotDto
import io.github.sadami3066.sora.host.server.BotInspectDto
import io.github.sadami3066.sora.host.server.BotPolicyDto
import io.github.sadami3066.sora.host.server.CompactResponse
import io.github.sadami3066.sora.host.server.CreateGoalRequest
import io.github.sadami3066.sora.host.server.CreateGroupRequest
import io.github.sadami3066.sora.host.server.CreateTerminalRequest
import io.github.sadami3066.sora.host.server.CustomProviderDto
import io.github.sadami3066.sora.host.server.DaemonApiClient
import io.github.sadami3066.sora.host.server.DaemonApiException
import io.github.sadami3066.sora.host.server.DeviceFsRootsResponse
import io.github.sadami3066.sora.host.server.FsListResponse
import io.github.sadami3066.sora.host.server.FsMkdirRequest
import io.github.sadami3066.sora.host.server.FsReadResponse
import io.github.sadami3066.sora.host.server.FsRenameRequest
import io.github.sadami3066.sora.host.server.FsSearchResponse
import io.github.sadami3066.sora.host.server.FsUploadRequest
import io.github.sadami3066.sora.host.server.GoalResponse
import io.github.sadami3066.sora.host.server.GroupFeedPageDto
import io.github.sadami3066.sora.host.server.GroupMessageDto
import io.github.sadami3066.sora.host.server.GroupReplyDto
import io.github.sadami3066.sora.host.server.HealthResponse
import io.github.sadami3066.sora.host.server.ImageAttachmentDto
import io.github.sadami3066.sora.host.server.JobOutputDto
import io.github.sadami3066.sora.host.server.JobSnapshotDto
import io.github.sadami3066.sora.host.server.MemoryEventDto
import io.github.sadami3066.sora.host.server.MemoryFullSnapshotResponse
import io.github.sadami3066.sora.host.server.PendingQuestionDto
import io.github.sadami3066.sora.host.server.ProjectGroupDto
import io.github.sadami3066.sora.host.server.PromptRequest
import io.github.sadami3066.sora.host.server.ProviderDto
import io.github.sadami3066.sora.host.server.RelayDeviceDto
import io.github.sadami3066.sora.host.server.RelayStatusDto
import io.github.sadami3066.sora.host.server.RemoteBotModelsResponse
import io.github.sadami3066.sora.host.server.ResetBotSessionResponse
import io.github.sadami3066.sora.host.server.SaveTimerRequest
import io.github.sadami3066.sora.host.server.SendGroupMessageRequest
import io.github.sadami3066.sora.host.server.SessionDetailDto
import io.github.sadami3066.sora.host.server.SetModelRequest
import io.github.sadami3066.sora.host.server.SseEventFrame
import io.github.sadami3066.sora.host.server.StatusResponse
import io.github.sadami3066.sora.host.server.StopGroupRequest
import io.github.sadami3066.sora.host.server.SuperHostResponseDto
import io.github.sadami3066.sora.host.server.SuperStateResponse
import io.github.sadami3066.sora.host.server.SuperTeamBotDto
import io.github.sadami3066.sora.host.server.SwitchSuperHostRequest
import io.github.sadami3066.sora.host.server.SwitchSuperHostResponse
import io.github.sadami3066.sora.host.server.TerminalInfoDto
import io.github.sadami3066.sora.host.server.TimerDto
import io.github.sadami3066.sora.host.server.UpdateBotPolicyRequest
import io.github.sadami3066.sora.host.server.UpdateBotRequest
import io.github.sadami3066.sora.host.server.UpdateGroupRequest
import io.github.sadami3066.sora.host.server.UploadWorkspaceFileRequest
import io.github.sadami3066.sora.host.server.WorkspaceFileListResponse
import io.github.sadami3066.sora.host.server.WorkspaceFileReadResponse
import io.github.sadami3066.sora.host.server.WorkspaceSearchResponse
import io.github.sadami3066.sora.runtime.RuntimeEvent
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.PrintStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Line-delimited JSON-RPC 2.0 interface (`--mode rpc`) over stdin/stdout so agents, editors,
 * and external harnesses can drive Sora programmatically (local & cross-device via DaemonApiClient).
 */
object RpcRunner {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    private val DAEMON_CAPABILITIES = listOf(
        "rpc.ping", "rpc.capabilities", "status.get", "doctor.run",
        "bots.list", "bots.add", "bots.update", "bots.rm", "bots.models", "bots.policy.get", "bots.policy.set",
        "session.list", "session.open", "session.get", "session.reset", "session.rewind", "session.archives",
        "session.prompt", "session.steer", "session.followup", "session.abort", "session.compact", "session.retry",
        "session.set_model", "session.goal.get", "session.goal.create", "session.goal.pause", "session.goal.resume",
        "session.goal.clear", "session.jobs.list", "session.jobs.output", "session.jobs.kill",
        "groups.list", "groups.get", "groups.create", "groups.update", "groups.delete", "groups.invite",
        "groups.kick", "groups.messages", "groups.send", "groups.stop", "groups.retry",
        "super.state", "super.host", "super.host.switch", "super.models", "super.set_model", "super.team",
        "super.team.set", "super.prompt", "super.abort", "super.compact", "super.reset", "super.inspect", "super.stop_bot",
        "questions.list", "questions.answer", "questions.dismiss",
        "relay.status", "relay.devices",
        "fs.roots", "fs.list", "fs.read", "fs.search", "fs.upload", "fs.mkdir", "fs.rename", "fs.delete",
        "term.list", "term.open", "term.input", "term.resize", "term.close",
        "timers.list", "timers.create", "timers.toggle", "timers.run_now", "timers.delete",
        "memory.snapshot", "memory.events", "memory.consolidate", "memory.sync",
        "providers.list", "providers.custom.list",
    )

    suspend fun runWithDaemon(
        client: DaemonApiClient,
        origin: DaemonOrigin,
        input: BufferedReader = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8)),
        out: PrintStream = System.out,
    ): Int {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sse = runCatching { client.openEventsStream() }
            .onFailure { err ->
                emit(
                    out,
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("method", "rpc.warning")
                        put(
                            "params",
                            buildJsonObject {
                                put("code", "sse_unavailable")
                                put("message", err.message ?: err::class.simpleName ?: "SSE stream unavailable")
                            },
                        )
                    },
                )
            }
            .getOrNull()
        val eventJob = if (sse != null) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                for (frame in sse.frames) {
                    val notification = mapSseFrameToNotification(frame) ?: continue
                    emit(out, notification)
                }
            }
        } else {
            null
        }
        val inFlightJobs = java.util.Collections.synchronizedSet(HashSet<kotlinx.coroutines.Job>())
        try {
            while (true) {
                val line = withContext(Dispatchers.IO) { input.readLine() } ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                lateinit var reqJob: kotlinx.coroutines.Job
                reqJob = scope.launch {
                    try {
                        val response = handleDaemonLine(client, origin, trimmed)
                        emit(out, response)
                    } finally {
                        inFlightJobs.remove(reqJob)
                    }
                }
                inFlightJobs.add(reqJob)
                if (reqJob.isCompleted) {
                    inFlightJobs.remove(reqJob)
                }
            }
            val pending = synchronized(inFlightJobs) { inFlightJobs.toList() }
            pending.forEach { it.join() }
            return CliExitCodes.OK
        } finally {
            eventJob?.cancel()
            runCatching { sse?.close() }
            scope.cancel()
        }
    }

    internal suspend fun handleDaemonLine(
        client: DaemonApiClient,
        origin: DaemonOrigin,
        rawLine: String,
    ): JsonObject {
        val req = runCatching { json.parseToJsonElement(rawLine).jsonObject }.getOrNull()
            ?: return errorResponse(JsonNull, -32700, "Parse error: invalid JSON")
        val id: JsonElement = req["id"] ?: JsonNull
        val method = (req["method"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val params = req["params"] as? JsonObject ?: JsonObject(emptyMap())
        if (method.isEmpty()) {
            return errorResponse(id, -32600, "Invalid Request: missing method")
        }
        return try {
            val result: JsonElement = when (method) {
                "rpc.ping" -> buildJsonObject { put("pong", true) }
                "rpc.capabilities" -> buildJsonObject {
                    put("daemonOrigin", origin.name.lowercase())
                    put("methods", buildJsonArray { DAEMON_CAPABILITIES.forEach { add(JsonPrimitive(it)) } })
                }
                "status.get" -> json.encodeToJsonElement(StatusResponse.serializer(), client.getStatus())
                "doctor.run" -> json.encodeToJsonElement(
                    DoctorReport.serializer(),
                    client.getDoctor(probeMcp = params.bool("probeMcp") ?: false),
                )

                // Bots
                "bots.list" -> json.encodeToJsonElement(ListSerializer(BotDto.serializer()), client.listBots())
                "bots.add" -> {
                    val body = json.decodeFromJsonElement(AddBotRequest.serializer(), params)
                    json.encodeToJsonElement(BotDto.serializer(), client.addBot(body))
                }
                "bots.update" -> {
                    val botId = params.reqStr("botId")
                    val patch = params["patch"]?.jsonObject ?: params
                    val rawBody = json.decodeFromJsonElement(UpdateBotRequest.serializer(), patch)
                    val implicitModelUpdate = ("defaultModel" in patch || "defaultThinkingLevel" in patch) &&
                        "updateDefaultModel" !in patch
                    val body = if (implicitModelUpdate) {
                        val existing = if (rawBody.defaultModel == null && rawBody.defaultThinkingLevel != null) {
                            runCatching { client.listBots().firstOrNull { it.id == botId } }.getOrNull()
                        } else {
                            null
                        }
                        rawBody.copy(
                            defaultModel = rawBody.defaultModel ?: existing?.defaultModel,
                            updateDefaultModel = true,
                        )
                    } else {
                        rawBody
                    }
                    json.encodeToJsonElement(BotDto.serializer(), client.updateBot(botId, body))
                }
                "bots.rm" -> json.encodeToJsonElement(HealthResponse.serializer(), client.deleteBot(params.reqStr("botId")))
                "bots.models" -> json.encodeToJsonElement(
                    RemoteBotModelsResponse.serializer(),
                    client.getBotModels(params.reqStr("botId"), params.str("sessionId")),
                )
                "bots.policy.get" -> json.encodeToJsonElement(BotPolicyDto.serializer(), client.getBotPolicy(params.reqStr("botId")))
                "bots.policy.set" -> {
                    val botId = params.reqStr("botId")
                    val policyObj = params["policy"]?.jsonObject ?: params
                    val body = json.decodeFromJsonElement(UpdateBotPolicyRequest.serializer(), policyObj)
                    json.encodeToJsonElement(BotPolicyDto.serializer(), client.updateBotPolicy(botId, body))
                }

                // Sessions
                "session.list" -> buildJsonArray {
                    client.listBots().forEach { b ->
                        val sessionId = if (!b.isRemote || b.online) {
                            runCatching { client.getBotSession(b.id, limit = 1).sessionId }.getOrNull()
                        } else {
                            null
                        }
                        add(
                            buildJsonObject {
                                sessionId?.let {
                                    put("id", it)
                                    put("sessionId", it)
                                }
                                put("botId", b.id)
                                put("botName", b.name)
                                put("isRemote", b.isRemote)
                                put("online", b.online)
                                put("busy", b.busy)
                                put("cwd", b.cwd)
                            },
                        )
                    }
                }
                "session.open" -> json.encodeToJsonElement(
                    SessionDetailDto.serializer(),
                    client.getBotSession(params.reqStr("botId"), params.int("limit"), params.int("before")),
                )
                "session.get" -> json.encodeToJsonElement(
                    SessionDetailDto.serializer(),
                    client.getSession(params.reqStr("sessionId"), params.int("limit"), params.int("before")),
                )
                "session.reset" -> json.encodeToJsonElement(
                    ResetBotSessionResponse.serializer(),
                    client.resetBot(params.reqStr("botId")),
                )
                "session.rewind" -> json.encodeToJsonElement(
                    HealthResponse.serializer(),
                    client.rewindBot(params.reqStr("botId"), params.int("beforeUserTurnIndex") ?: throw IllegalArgumentException("beforeUserTurnIndex required")),
                )
                "session.archives" -> json.encodeToJsonElement(
                    ListSerializer(io.github.sadami3066.sora.host.server.ArchivedSessionSummaryDto.serializer()),
                    client.listBotArchives(params.reqStr("botId")),
                )
                "session.prompt" -> {
                    val sid = params.reqStr("sessionId")
                    val text = params.str("text").orEmpty()
                    val steer = params.bool("steer") ?: false
                    val images = params.imagesOrEmpty()
                    json.encodeToJsonElement(HealthResponse.serializer(), client.promptSession(sid, PromptRequest(text = text, steer = steer, images = images)))
                }
                "session.steer" -> json.encodeToJsonElement(
                    HealthResponse.serializer(),
                    client.steerSession(params.reqStr("sessionId"), PromptRequest(text = params.reqStr("text"), steer = true, images = params.imagesOrEmpty())),
                )
                "session.followup" -> json.encodeToJsonElement(
                    HealthResponse.serializer(),
                    client.followupSession(params.reqStr("sessionId"), PromptRequest(text = params.reqStr("text"), images = params.imagesOrEmpty())),
                )
                "session.abort" -> json.encodeToJsonElement(HealthResponse.serializer(), client.abortSession(params.reqStr("sessionId")))
                "session.compact" -> json.encodeToJsonElement(CompactResponse.serializer(), client.compactSession(params.reqStr("sessionId")))
                "session.retry" -> json.encodeToJsonElement(HealthResponse.serializer(), client.retrySession(params.reqStr("sessionId")))
                "session.set_model" -> json.encodeToJsonElement(
                    HealthResponse.serializer(),
                    client.setSessionModel(
                        params.reqStr("sessionId"),
                        SetModelRequest(
                            providerId = params.reqStr("providerId"),
                            modelId = params.reqStr("modelId"),
                            thinkingLevel = params.str("thinkingLevel") ?: "OFF",
                        ),
                    ),
                )
                "session.goal.get" -> json.encodeToJsonElement(GoalResponse.serializer(), client.getGoal(params.reqStr("sessionId")))
                "session.goal.create" -> json.encodeToJsonElement(
                    GoalResponse.serializer(),
                    client.createGoal(params.reqStr("sessionId"), CreateGoalRequest(params.reqStr("objective"), params.int("maxRounds"))),
                )
                "session.goal.pause" -> json.encodeToJsonElement(GoalResponse.serializer(), client.pauseGoal(params.reqStr("sessionId")))
                "session.goal.resume" -> json.encodeToJsonElement(
                    GoalResponse.serializer(),
                    client.resumeGoal(params.reqStr("sessionId"), params.int("extraRounds")),
                )
                "session.goal.clear" -> json.encodeToJsonElement(GoalResponse.serializer(), client.clearGoal(params.reqStr("sessionId")))
                "session.jobs.list" -> json.encodeToJsonElement(
                    ListSerializer(JobSnapshotDto.serializer()),
                    client.listJobs(params.reqStr("sessionId")),
                )
                "session.jobs.output" -> json.encodeToJsonElement(
                    JobOutputDto.serializer(),
                    client.getJobOutput(params.reqStr("sessionId"), params.reqStr("jobId")),
                )
                "session.jobs.kill" -> json.encodeToJsonElement(
                    HealthResponse.serializer(),
                    client.killJob(params.reqStr("sessionId"), params.reqStr("jobId")),
                )

                // Groups
                "groups.list" -> json.encodeToJsonElement(
                    ListSerializer(ProjectGroupDto.serializer()),
                    client.listGroups(refresh = params.bool("refresh") ?: false),
                )
                "groups.get" -> json.encodeToJsonElement(ProjectGroupDto.serializer(), client.getGroup(params.reqStr("groupId")))
                "groups.create" -> json.encodeToJsonElement(
                    ProjectGroupDto.serializer(),
                    client.createGroup(json.decodeFromJsonElement(CreateGroupRequest.serializer(), params)),
                )
                "groups.update" -> {
                    val gid = params.reqStr("groupId")
                    val patch = params["patch"]?.jsonObject ?: params
                    json.encodeToJsonElement(
                        ProjectGroupDto.serializer(),
                        client.updateGroup(gid, json.decodeFromJsonElement(UpdateGroupRequest.serializer(), patch)),
                    )
                }
                "groups.delete" -> json.encodeToJsonElement(HealthResponse.serializer(), client.deleteGroup(params.reqStr("groupId")))
                "groups.invite" -> {
                    val refs = params["botRefs"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                    json.encodeToJsonElement(ProjectGroupDto.serializer(), client.inviteGroupMembers(params.reqStr("groupId"), refs))
                }
                "groups.kick" -> json.encodeToJsonElement(
                    ProjectGroupDto.serializer(),
                    client.kickGroupMember(params.reqStr("groupId"), params.reqStr("botRef")),
                )
                "groups.messages" -> json.encodeToJsonElement(
                    GroupFeedPageDto.serializer(),
                    client.listGroupMessages(params.reqStr("groupId"), params.int("limit"), params.long("before")),
                )
                "groups.send" -> {
                    val gid = params.reqStr("groupId")
                    val body = params["message"]?.jsonObject ?: params
                    json.encodeToJsonElement(
                        GroupMessageDto.serializer(),
                        client.sendGroupMessage(gid, json.decodeFromJsonElement(SendGroupMessageRequest.serializer(), body)),
                    )
                }
                "groups.stop" -> json.encodeToJsonElement(
                    HealthResponse.serializer(),
                    client.stopGroup(
                        params.reqStr("groupId"),
                        StopGroupRequest(
                            botRef = params.str("botRef"),
                            messageId = params.str("messageId"),
                            cancelQueued = params.bool("cancelQueued") ?: false,
                        ),
                    ),
                )
                "groups.retry" -> json.encodeToJsonElement(
                    GroupReplyDto.serializer(),
                    client.retryGroupReply(params.reqStr("groupId"), params.reqStr("messageId"), params.reqStr("botRef")),
                )

                // Super
                "super.state" -> json.encodeToJsonElement(SuperStateResponse.serializer(), client.getSuperState())
                "super.host" -> json.encodeToJsonElement(SuperHostResponseDto.serializer(), client.getSuperHost())
                "super.host.switch" -> json.encodeToJsonElement(
                    SwitchSuperHostResponse.serializer(),
                    client.switchSuperHost(
                        SwitchSuperHostRequest(
                            targetDeviceId = params.reqStr("targetDeviceId"),
                            abortIfBusy = params.bool("abortIfBusy") ?: false,
                        ),
                    ),
                )
                "super.models" -> json.encodeToJsonElement(ListSerializer(ProviderDto.serializer()), client.listSuperModels())
                "super.set_model" -> json.encodeToJsonElement(
                    HealthResponse.serializer(),
                    client.setSuperModel(
                        SetModelRequest(
                            providerId = params.reqStr("providerId"),
                            modelId = params.reqStr("modelId"),
                            thinkingLevel = params.str("thinkingLevel") ?: "OFF",
                        ),
                    ),
                )
                "super.team" -> json.encodeToJsonElement(ListSerializer(SuperTeamBotDto.serializer()), client.getSuperTeam())
                "super.team.set" -> json.encodeToJsonElement(
                    ListSerializer(SuperTeamBotDto.serializer()),
                    client.setSuperTeam(params.reqStr("botRef"), params.bool("enabled") ?: throw IllegalArgumentException("enabled required")),
                )
                "super.prompt" -> json.encodeToJsonElement(
                    HealthResponse.serializer(),
                    client.promptSuper(
                        PromptRequest(
                            text = params.str("text").orEmpty(),
                            steer = params.bool("steer") ?: false,
                            images = params.imagesOrEmpty(),
                        ),
                    ),
                )
                "super.abort" -> json.encodeToJsonElement(HealthResponse.serializer(), client.abortSuper())
                "super.compact" -> json.encodeToJsonElement(CompactResponse.serializer(), client.compactSuper())
                "super.reset" -> json.encodeToJsonElement(HealthResponse.serializer(), client.resetSuper())
                "super.inspect" -> json.encodeToJsonElement(
                    BotInspectDto.serializer(),
                    client.inspectSuperBot(params.reqStr("botRef"), params.int("tail") ?: 20),
                )
                "super.stop_bot" -> json.encodeToJsonElement(HealthResponse.serializer(), client.stopSuperBot(params.reqStr("botRef")))

                // Questions & Relay
                "questions.list" -> json.encodeToJsonElement(ListSerializer(PendingQuestionDto.serializer()), client.listQuestions())
                "questions.answer" -> {
                    val reqId = params.reqStr("requestId")
                    val body = json.decodeFromJsonElement(AnswerQuestionRequest.serializer(), params)
                    json.encodeToJsonElement(HealthResponse.serializer(), client.answerQuestion(reqId, body))
                }
                "questions.dismiss" -> json.encodeToJsonElement(HealthResponse.serializer(), client.dismissQuestion(params.reqStr("requestId")))
                "relay.status" -> json.encodeToJsonElement(RelayStatusDto.serializer(), client.getRelayStatus())
                "relay.devices" -> json.encodeToJsonElement(ListSerializer(RelayDeviceDto.serializer()), client.listRelayDevices())

                // FS
                "fs.roots" -> json.encodeToJsonElement(DeviceFsRootsResponse.serializer(), client.listFsRoots(params.str("deviceId")))
                "fs.list" -> {
                    val botId = params.str("botId")
                    if (!botId.isNullOrBlank()) {
                        json.encodeToJsonElement(WorkspaceFileListResponse.serializer(), client.listBotFiles(botId, params.str("path")))
                    } else {
                        json.encodeToJsonElement(FsListResponse.serializer(), client.listFs(params.str("deviceId"), params.reqStr("root"), params.str("path")))
                    }
                }
                "fs.read" -> {
                    val botId = params.str("botId")
                    if (!botId.isNullOrBlank()) {
                        json.encodeToJsonElement(WorkspaceFileReadResponse.serializer(), client.readBotFile(botId, params.reqStr("path")))
                    } else {
                        json.encodeToJsonElement(FsReadResponse.serializer(), client.readFs(params.str("deviceId"), params.reqStr("root"), params.reqStr("path")))
                    }
                }
                "fs.search" -> {
                    val botId = params.str("botId")
                    if (!botId.isNullOrBlank()) {
                        json.encodeToJsonElement(WorkspaceSearchResponse.serializer(), client.searchBotFiles(botId, params.reqStr("query"), params.str("path")))
                    } else {
                        json.encodeToJsonElement(FsSearchResponse.serializer(), client.searchFs(params.str("deviceId"), params.reqStr("root"), params.reqStr("query"), params.str("path")))
                    }
                }
                "fs.upload" -> {
                    val botId = params.str("botId")
                    if (!botId.isNullOrBlank()) {
                        json.encodeToJsonElement(
                            io.github.sadami3066.sora.host.server.UploadWorkspaceFileResponse.serializer(),
                            client.uploadBotFile(
                                botId,
                                UploadWorkspaceFileRequest(
                                    path = params.reqStr("path"),
                                    dataBase64 = params.reqStr("dataBase64"),
                                    overwrite = params.bool("overwrite") ?: true,
                                ),
                            ),
                        )
                    } else {
                        json.encodeToJsonElement(
                            io.github.sadami3066.sora.host.server.UploadWorkspaceFileResponse.serializer(),
                            client.uploadFs(json.decodeFromJsonElement(FsUploadRequest.serializer(), params)),
                        )
                    }
                }
                "fs.mkdir" -> {
                    val botId = params.str("botId")
                    if (!botId.isNullOrBlank()) {
                        json.encodeToJsonElement(HealthResponse.serializer(), client.mkdirBotFile(botId, params.reqStr("path")))
                    } else {
                        json.encodeToJsonElement(HealthResponse.serializer(), client.mkdirFs(json.decodeFromJsonElement(FsMkdirRequest.serializer(), params)))
                    }
                }
                "fs.rename" -> {
                    val botId = params.str("botId")
                    if (!botId.isNullOrBlank()) {
                        json.encodeToJsonElement(HealthResponse.serializer(), client.renameBotFile(botId, params.reqStr("from"), params.reqStr("to")))
                    } else {
                        json.encodeToJsonElement(HealthResponse.serializer(), client.renameFs(json.decodeFromJsonElement(FsRenameRequest.serializer(), params)))
                    }
                }
                "fs.delete" -> {
                    val botId = params.str("botId")
                    val recursive = params.bool("recursive") ?: false
                    if (!botId.isNullOrBlank()) {
                        json.encodeToJsonElement(HealthResponse.serializer(), client.deleteBotFile(botId, params.reqStr("path"), recursive))
                    } else {
                        json.encodeToJsonElement(HealthResponse.serializer(), client.deleteFs(params.str("deviceId"), params.reqStr("root"), params.reqStr("path"), recursive))
                    }
                }

                // Terminals
                "term.list" -> json.encodeToJsonElement(ListSerializer(TerminalInfoDto.serializer()), client.listTerminals(params.str("botId"), params.str("cwd")))
                "term.open" -> json.encodeToJsonElement(
                    TerminalInfoDto.serializer(),
                    client.openTerminal(json.decodeFromJsonElement(CreateTerminalRequest.serializer(), params)),
                )
                "term.input" -> json.encodeToJsonElement(HealthResponse.serializer(), client.sendTerminalInput(params.reqStr("termId"), params.reqStr("data")))
                "term.resize" -> json.encodeToJsonElement(
                    HealthResponse.serializer(),
                    client.resizeTerminal(params.reqStr("termId"), params.int("cols") ?: 120, params.int("rows") ?: 30),
                )
                "term.close" -> json.encodeToJsonElement(HealthResponse.serializer(), client.closeTerminal(params.reqStr("termId")))

                // Timers
                "timers.list" -> json.encodeToJsonElement(ListSerializer(TimerDto.serializer()), client.listTimers(params.str("scope")))
                "timers.create" -> json.encodeToJsonElement(TimerDto.serializer(), client.createTimer(json.decodeFromJsonElement(SaveTimerRequest.serializer(), params)))
                "timers.toggle" -> json.encodeToJsonElement(
                    TimerDto.serializer(),
                    client.toggleTimer(params.reqStr("id"), params.bool("enabled") ?: throw IllegalArgumentException("enabled required"), params.str("deviceId")),
                )
                "timers.run_now" -> json.encodeToJsonElement(HealthResponse.serializer(), client.runTimerNow(params.reqStr("id"), params.str("deviceId")))
                "timers.delete" -> json.encodeToJsonElement(HealthResponse.serializer(), client.deleteTimer(params.reqStr("id"), params.str("deviceId")))

                // Memory & Providers
                "memory.snapshot" -> json.encodeToJsonElement(
                    MemoryFullSnapshotResponse.serializer(),
                    client.getMemorySnapshot(params.bool("includeArchived") ?: false),
                )
                "memory.events" -> json.encodeToJsonElement(
                    ListSerializer(MemoryEventDto.serializer()),
                    client.listMemoryEvents(params.str("query"), params.int("limit"), params.bool("includeHistory") ?: false),
                )
                "memory.consolidate" -> json.encodeToJsonElement(HealthResponse.serializer(), client.consolidateMemory())
                "memory.sync" -> json.encodeToJsonElement(HealthResponse.serializer(), client.syncMemory())
                "providers.list" -> json.encodeToJsonElement(ListSerializer(ProviderDto.serializer()), client.listProviders())
                "providers.custom.list" -> json.encodeToJsonElement(ListSerializer(CustomProviderDto.serializer()), client.listCustomProviders())

                else -> return errorResponse(id, -32601, "Method not found: $method")
            }
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("result", result)
            }
        } catch (err: IllegalArgumentException) {
            errorResponse(id, -32602, err.message ?: "Invalid params")
        } catch (err: DaemonApiException) {
            val code = when (err.httpStatus) {
                400 -> -32602
                404 -> -32004
                409, 503 -> -32003
                else -> -32000
            }
            errorResponse(id, code, err.message)
        } catch (err: Exception) {
            errorResponse(id, -32000, err.message ?: "Internal error")
        }
    }

    private fun mapSseFrameToNotification(frame: SseEventFrame): JsonObject? {
        val ev = frame.event
        if (ev == "ready" || ev == "resync_required") return null
        val rpcMethod = when {
            ev.startsWith("super_") || ev.startsWith("dispatch_") -> "super.event"
            ev.startsWith("group") -> "group.event"
            ev == "questions_changed" -> "question.changed"
            ev == "devices_changed" || ev == "bots_changed" -> "devices.changed"
            ev == "settings_changed" -> "settings.changed"
            ev == "jobs_changed" -> "jobs.changed"
            ev == "goal_changed" -> "goal.changed"
            ev == "inbox_changed" -> "inbox.changed"
            ev == "interrupted_changed" -> "interrupted.changed"
            ev == "timers_changed" -> "timers.changed"
            ev == "memory_changed" -> "memory.changed"
            else -> "session.event"
        }
        val params = runCatching { json.parseToJsonElement(frame.rawData) }.getOrElse {
            buildJsonObject { put("event", ev); put("raw", frame.rawData) }
        }
        return buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", rpcMethod)
            put("params", buildJsonObject {
                put("event", ev)
                frame.id?.let { put("id", it) }
                put("data", params)
            })
        }
    }

    // ── Legacy direct-controller RPC methods (retained for backward compatibility & unit tests) ──
    suspend fun run(
        controller: SoraController,
        defaultCwd: File,
        input: BufferedReader = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8)),
        out: PrintStream = System.out,
    ): Int {
        controller.bootstrap()
        val doctorService = DoctorService(controller, controller.platform, controller.extensionRegistry)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val promptJobs = ConcurrentHashMap<String, Job>()
        val eventJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.runtimeHost.events.collect { wrapped ->
                val notification = serializeRuntimeEvent(wrapped.sessionId, wrapped.event) ?: return@collect
                emit(out, notification)
            }
        }
        try {
            while (true) {
                val line = withContext(Dispatchers.IO) { input.readLine() } ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val response = handleLine(
                    controller = controller,
                    doctorService = doctorService,
                    defaultCwd = defaultCwd,
                    rawLine = trimmed,
                    asyncPromptLauncher = { sid, text ->
                        promptJobs[sid]?.cancel()
                        val job = scope.launch {
                            try {
                                controller.runtimeHost.send(sid, text)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (err: Exception) {
                                emit(
                                    out,
                                    buildJsonObject {
                                        put("jsonrpc", "2.0")
                                        put("method", "session.event")
                                        put(
                                            "params",
                                            buildJsonObject {
                                                put("sessionId", sid)
                                                put(
                                                    "event",
                                                    buildJsonObject {
                                                        put("type", "error")
                                                        put("message", err.message ?: err::class.java.simpleName)
                                                    },
                                                )
                                            },
                                        )
                                    },
                                )
                            }
                        }
                        promptJobs[sid] = job
                        job.invokeOnCompletion { promptJobs.remove(sid, job) }
                    },
                )
                emit(out, response)
            }
            return 0
        } finally {
            promptJobs.values.forEach { it.cancel() }
            eventJob.cancel()
            scope.cancel()
        }
    }

    internal suspend fun handleLine(
        controller: SoraController,
        doctorService: DoctorService,
        defaultCwd: File,
        rawLine: String,
        asyncPromptLauncher: ((sessionId: String, text: String) -> Unit)? = null,
    ): JsonObject {
        val req = runCatching { json.parseToJsonElement(rawLine).jsonObject }.getOrNull()
            ?: return errorResponse(JsonNull, -32700, "Parse error: invalid JSON")
        val id: JsonElement = req["id"] ?: JsonNull
        val method = (req["method"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val params = req["params"] as? JsonObject ?: JsonObject(emptyMap())
        if (method.isEmpty()) {
            return errorResponse(id, -32600, "Invalid Request: missing method")
        }
        return try {
            val result: JsonElement = when (method) {
                "rpc.ping" -> buildJsonObject { put("pong", true) }
                "bots.list" -> buildJsonArray {
                    controller.botRegistry.listAllBots().forEach { bot ->
                        add(
                            buildJsonObject {
                                put("id", bot.id)
                                put("name", bot.name)
                                put("cwd", bot.cwd)
                                put("isHome", bot.isHome)
                            },
                        )
                    }
                }
                "doctor.run" -> {
                    val report = doctorService.run(probeMcpServers = false)
                    json.parseToJsonElement(Json.encodeToString(DoctorReport.serializer(), report))
                }
                "session.list" -> buildJsonArray {
                    controller.botRegistry.listAllBots().forEach { bot ->
                        val sid = controller.runtimeHost.botSessionId(bot.id)
                        add(
                            buildJsonObject {
                                put("botId", bot.id)
                                put("botName", bot.name)
                                put("id", sid ?: bot.id)
                                put("cwd", bot.cwd)
                            },
                        )
                    }
                }
                "session.create" -> {
                    val botId = params.str("botId")?.trim()?.takeIf { it.isNotEmpty() }
                    val opened = if (botId != null) {
                        controller.runtimeHost.archiveAndResetBot(botId)
                    } else {
                        val cwd = params.str("cwd")?.takeIf { it.isNotBlank() }?.let(::File) ?: defaultCwd
                        controller.runtimeHost.openAdhocDirectorySession(cwd)
                    }
                    buildJsonObject {
                        put("sessionId", opened.sessionId)
                        put("cwd", opened.cwd)
                        opened.filePath?.let { put("filePath", it) }
                    }
                }
                "session.resume" -> {
                    val target = params.str("botId") ?: params.str("sessionId")
                        ?: throw IllegalArgumentException("botId or sessionId required")
                    val bot = controller.botRegistry.findBot(target)
                        ?: controller.botRegistry.listAllBots().firstOrNull {
                            controller.runtimeHost.botSessionId(it.id)?.startsWith(target) == true
                        }
                        ?: throw IllegalArgumentException("Bot or session not found: $target")
                    val opened = controller.runtimeHost.openBotSession(bot.id)
                    buildJsonObject {
                        put("sessionId", opened.sessionId)
                        put("cwd", opened.cwd)
                    }
                }
                "session.prompt" -> {
                    val sid = params.str("sessionId") ?: throw IllegalArgumentException("sessionId required")
                    val text = params.str("text") ?: throw IllegalArgumentException("text required")
                    if (asyncPromptLauncher != null) {
                        asyncPromptLauncher.invoke(sid, text)
                    } else {
                        controller.runtimeHost.send(sid, text)
                    }
                    buildJsonObject { put("accepted", true) }
                }
                "session.steer" -> {
                    val sid = params.str("sessionId") ?: throw IllegalArgumentException("sessionId required")
                    val text = params.str("text") ?: throw IllegalArgumentException("text required")
                    controller.runtimeHost.steer(sid, text)
                    buildJsonObject { put("accepted", true) }
                }
                "session.followup" -> {
                    val sid = params.str("sessionId") ?: throw IllegalArgumentException("sessionId required")
                    val text = params.str("text") ?: throw IllegalArgumentException("text required")
                    controller.runtimeHost.followUp(sid, text)
                    buildJsonObject { put("accepted", true) }
                }
                "session.abort" -> {
                    val sid = params.str("sessionId") ?: throw IllegalArgumentException("sessionId required")
                    val dropped = controller.runtimeHost.stop(sid)
                    buildJsonObject {
                        put("aborted", true)
                        put("droppedInputs", dropped.size)
                    }
                }
                else -> return errorResponse(id, -32601, "Method not found: $method")
            }
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("result", result)
            }
        } catch (err: IllegalArgumentException) {
            errorResponse(id, -32602, err.message ?: "Invalid params")
        } catch (err: Exception) {
            errorResponse(id, -32000, err.message ?: "Internal error")
        }
    }

    private fun serializeRuntimeEvent(sessionId: String, event: RuntimeEvent): JsonObject? {
        val payload = when (event) {
            is RuntimeEvent.RunStarted -> buildJsonObject {
                put("type", "run_started")
                put("runId", event.runId)
            }
            is RuntimeEvent.TextDelta -> buildJsonObject {
                put("type", "assistant_delta")
                put("runId", event.runId)
                put("text", event.text)
            }
            is RuntimeEvent.ReasoningDelta -> buildJsonObject {
                put("type", "thinking_delta")
                put("runId", event.runId)
                put("text", event.text)
            }
            is RuntimeEvent.ToolStarted -> buildJsonObject {
                put("type", "tool_start")
                put("runId", event.runId)
                put("callId", event.callId)
                put("name", event.name)
            }
            is RuntimeEvent.ToolFinished -> buildJsonObject {
                put("type", "tool_end")
                put("runId", event.runId)
                put("callId", event.callId)
                put("name", event.name)
                put("isError", event.isError)
                put("output", event.result)
            }
            is RuntimeEvent.RunFinished -> buildJsonObject {
                put("type", "turn_done")
                put("runId", event.runId)
                put("status", event.status.name)
                put("text", event.text)
            }
            is RuntimeEvent.RunFailed -> buildJsonObject {
                put("type", "error")
                put("runId", event.runId)
                put("message", event.message)
            }
            else -> return null
        }
        return buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", "session.event")
            put(
                "params",
                buildJsonObject {
                    put("sessionId", sessionId)
                    put("event", payload)
                },
            )
        }
    }

    private fun errorResponse(id: JsonElement, code: Int, message: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put(
            "error",
            buildJsonObject {
                put("code", code)
                put("message", message)
            },
        )
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.reqStr(key: String): String =
        str(key)?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("$key required")

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.imagesOrEmpty(): List<ImageAttachmentDto> {
        val raw = this["images"] ?: return emptyList()
        return json.decodeFromJsonElement(ListSerializer(ImageAttachmentDto.serializer()), raw)
    }

    private fun emit(out: PrintStream, obj: JsonObject) {
        synchronized(out) {
            out.println(obj.toString())
            out.flush()
        }
    }
}
