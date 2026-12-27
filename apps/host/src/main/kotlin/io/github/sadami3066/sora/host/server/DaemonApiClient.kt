package io.github.sadami3066.sora.host.server

import io.github.sadami3066.sora.host.core.DoctorReport
import io.github.sadami3066.sora.host.core.InboxItem
import io.github.sadami3066.sora.host.market.MarketCatalogResponse
import io.github.sadami3066.sora.host.market.MarketInstallRequest
import io.github.sadami3066.sora.host.market.MarketInstallResponse
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody

class DaemonApiException(
    val httpStatus: Int,
    val code: String?,
    override val message: String,
) : RuntimeException(message) {
    fun toCliExitCode(): Int = when (httpStatus) {
        400 -> 2
        409, 503 -> 3
        408, 504 -> 4
        else -> 1
    }
}

data class SseEventFrame(
    val id: String?,
    val event: String,
    val rawData: String,
    val payload: SseEventPayload?,
)

class SseSubscription(
    val frames: ReceiveChannel<SseEventFrame>,
    private val onClose: () -> Unit,
) : Closeable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { onClose() }
            frames.cancel()
        }
    }
}

class TerminalSseSubscription(
    val frames: ReceiveChannel<TerminalStreamFrame>,
    private val onClose: () -> Unit,
) : Closeable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { onClose() }
            frames.cancel()
        }
    }
}

/**
 * Full typed loopback HTTP + SSE client talking to `LocalControlServer` (`/api/v1/...`).
 * Always closes both OkHttpClient pools cleanly so CLI processes exit immediately.
 */
class DaemonApiClient(
    baseUrl: String,
    private val bearerToken: String,
) : Closeable {
    private val rootUrl: HttpUrl = baseUrl.trimEnd('/').toHttpUrl()
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        explicitNulls = false
    }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val octetMediaType = "application/octet-stream".toMediaType()

    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val sseHttp = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    override fun close() {
        shutdownClient(http)
        shutdownClient(sseHttp)
    }

    private fun shutdownClient(client: OkHttpClient) {
        runCatching { client.dispatcher.cancelAll() }
        runCatching { client.dispatcher.executorService.shutdownNow() }
        runCatching { client.connectionPool.evictAll() }
    }

    // ── Daemon / System ──────────────────────────────────────────────────────
    fun getHealth(): HealthResponse = getJson(listOf("health"), HealthResponse.serializer())
    fun getStatus(): StatusResponse = getJson(listOf("status"), StatusResponse.serializer())
    fun reload(): HealthResponse = postEmptyJson(listOf("reload"), HealthResponse.serializer())
    fun shutdown(): HealthResponse = postEmptyJson(listOf("shutdown"), HealthResponse.serializer())
    fun getDoctor(probeMcp: Boolean = false): DoctorReport = getJson(
        listOf("doctor"),
        DoctorReport.serializer(),
        query = mapOf("probeMcp" to probeMcp.toString()),
    )
    fun exportDoctorMarkdown(probeMcp: Boolean = true): String = getText(
        listOf("doctor", "export"),
        query = mapOf("probeMcp" to probeMcp.toString()),
    )
    fun getSettings(): SettingsDto = getJson(listOf("settings"), SettingsDto.serializer())
    fun patchSettings(req: PatchSettingsRequest): SettingsDto = patchJson(
        listOf("settings"),
        PatchSettingsRequest.serializer(),
        req,
        SettingsDto.serializer(),
    )

    // ── SSE Streams ──────────────────────────────────────────────────────────
    fun openEventsStream(lastEventId: String? = null): SseSubscription {
        val ticket = postEmptyJson(listOf("auth", "sse-ticket"), SseTicketResponse.serializer()).ticket
        val query = buildMap {
            put("ticket", ticket)
            if (!lastEventId.isNullOrBlank()) put("lastEventId", lastEventId)
        }
        val req = Request.Builder()
            .url(buildUrl(listOf("events"), query))
            .header("Accept", "text/event-stream")
            .get()
            .build()
        val call = sseHttp.newCall(req)
        val resp = call.execute()
        if (!resp.isSuccessful) {
            resp.use { throw parseHttpError(it.code, it.body.string()) }
        }
        val channel = Channel<SseEventFrame>(Channel.UNLIMITED)
        val readyLatch = CountDownLatch(1)
        val readerThread = thread(isDaemon = true, name = "sora-cli-sse") {
            try {
                resp.use { r ->
                    val stream = r.body.byteStream()
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                        var currentId: String? = null
                        var currentEvent = "message"
                        val dataLines = ArrayList<String>()
                        fun dispatch() {
                            if (dataLines.isEmpty()) {
                                currentId = null
                                currentEvent = "message"
                                return
                            }
                            val rawData = dataLines.joinToString("\n")
                            dataLines.clear()
                            val payload = runCatching {
                                json.decodeFromString(SseEventPayload.serializer(), rawData)
                            }.getOrNull()
                            val eventName = currentEvent.ifBlank { payload?.type ?: "message" }
                            if (eventName == "ready") {
                                readyLatch.countDown()
                            }
                            channel.trySend(
                                SseEventFrame(
                                    id = currentId,
                                    event = eventName,
                                    rawData = rawData,
                                    payload = payload,
                                ),
                            )
                            currentId = null
                            currentEvent = "message"
                        }
                        while (true) {
                            val line = reader.readLine() ?: break
                            when {
                                line.isEmpty() -> dispatch()
                                line.startsWith(":") -> Unit
                                line.startsWith("id:") -> currentId = line.substring(3).trim()
                                line.startsWith("event:") -> currentEvent = line.substring(6).trim()
                                line.startsWith("data:") -> dataLines.add(line.substring(5).removePrefix(" "))
                            }
                        }
                        dispatch()
                    }
                }
            } catch (_: Throwable) {
                // Stream closed or cancelled.
            } finally {
                readyLatch.countDown()
                channel.close()
            }
        }
        readyLatch.await(3, TimeUnit.SECONDS)
        return SseSubscription(
            frames = channel,
            onClose = {
                runCatching { call.cancel() }
                runCatching { resp.close() }
                runCatching { readerThread.interrupt() }
            },
        )
    }

    fun openTerminalStream(termId: String): TerminalSseSubscription {
        val req = Request.Builder()
            .url(buildUrl(listOf("terminals", termId, "stream")))
            .header("Authorization", "Bearer $bearerToken")
            .header("Accept", "text/event-stream")
            .get()
            .build()
        val call = sseHttp.newCall(req)
        val resp = call.execute()
        if (!resp.isSuccessful) {
            resp.use { throw parseHttpError(it.code, it.body.string()) }
        }
        val channel = Channel<TerminalStreamFrame>(Channel.UNLIMITED)
        val readerThread = thread(isDaemon = true, name = "sora-cli-term-sse") {
            try {
                resp.use { r ->
                    val stream = r.body.byteStream()
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                        val dataLines = ArrayList<String>()
                        fun dispatch() {
                            if (dataLines.isEmpty()) return
                            val rawData = dataLines.joinToString("\n")
                            dataLines.clear()
                            val frame = runCatching {
                                json.decodeFromString(TerminalStreamFrame.serializer(), rawData)
                            }.getOrNull() ?: return
                            channel.trySend(frame)
                        }
                        while (true) {
                            val line = reader.readLine() ?: break
                            when {
                                line.isEmpty() -> dispatch()
                                line.startsWith(":") -> Unit
                                line.startsWith("data:") -> dataLines.add(line.substring(5).removePrefix(" "))
                            }
                        }
                        dispatch()
                    }
                }
            } catch (_: Throwable) {
            } finally {
                channel.close()
            }
        }
        return TerminalSseSubscription(
            frames = channel,
            onClose = {
                runCatching { call.cancel() }
                runCatching { resp.close() }
                runCatching { readerThread.interrupt() }
            },
        )
    }

    // ── Bots ─────────────────────────────────────────────────────────────────
    fun listBots(): List<BotDto> = getJson(listOf("bots"), ListSerializer(BotDto.serializer()))
    fun addBot(req: AddBotRequest): BotDto = postJson(listOf("bots"), AddBotRequest.serializer(), req, BotDto.serializer())
    fun updateBot(id: String, req: UpdateBotRequest): BotDto = patchJson(
        listOf("bots", id),
        UpdateBotRequest.serializer(),
        req,
        BotDto.serializer(),
    )
    fun deleteBot(id: String): HealthResponse = deleteJson(listOf("bots", id), HealthResponse.serializer())
    fun getBotPolicy(id: String): BotPolicyDto = getJson(listOf("bots", id, "policy"), BotPolicyDto.serializer())
    fun updateBotPolicy(id: String, req: UpdateBotPolicyRequest): BotPolicyDto = putJson(
        listOf("bots", id, "policy"),
        UpdateBotPolicyRequest.serializer(),
        req,
        BotPolicyDto.serializer(),
    )
    fun getBotAgentsDoc(id: String): AgentDocDto = getJson(listOf("bots", id, "agents-doc"), AgentDocDto.serializer())
    fun saveBotAgentsDoc(id: String, content: String): AgentDocDto = putJson(
        listOf("bots", id, "agents-doc"),
        SaveAgentDocRequest.serializer(),
        SaveAgentDocRequest(content),
        AgentDocDto.serializer(),
    )
    fun deleteBotAgentsDoc(id: String): HealthResponse = deleteJson(listOf("bots", id, "agents-doc"), HealthResponse.serializer())
    fun getBotModels(id: String, sessionId: String? = null): RemoteBotModelsResponse = getJson(
        listOf("bots", id, "models"),
        RemoteBotModelsResponse.serializer(),
        query = sessionId?.takeIf { it.isNotBlank() }?.let { mapOf("sessionId" to it) }.orEmpty(),
    )
    fun getBotCommands(id: String): List<SlashCommandDto> = getJson(
        listOf("bots", id, "commands"),
        ListSerializer(SlashCommandDto.serializer()),
    )
    fun getBotSession(id: String, limit: Int? = null, before: Int? = null): SessionDetailDto = getJson(
        listOf("bots", id, "session"),
        SessionDetailDto.serializer(),
        query = buildMap {
            limit?.let { put("limit", it.toString()) }
            before?.let { put("before", it.toString()) }
        },
    )
    fun resetBot(id: String): ResetBotSessionResponse = postEmptyJson(
        listOf("bots", id, "reset"),
        ResetBotSessionResponse.serializer(),
    )
    fun listBotArchives(id: String): List<ArchivedSessionSummaryDto> = getJson(
        listOf("bots", id, "archives"),
        ListSerializer(ArchivedSessionSummaryDto.serializer()),
    )
    fun readBotArchive(id: String, archiveId: String): ArchivedSessionDetailDto = getJson(
        listOf("bots", id, "archives", archiveId),
        ArchivedSessionDetailDto.serializer(),
    )
    fun rewindBot(id: String, beforeUserTurnIndex: Int): HealthResponse = postJson(
        listOf("bots", id, "rewind"),
        RewindBotRequest.serializer(),
        RewindBotRequest(beforeUserTurnIndex),
        HealthResponse.serializer(),
    )
    fun stageBotAttachmentStream(id: String, file: File, mimeType: String? = null): StagedAttachmentDto {
        val query = buildMap {
            put("name", file.name)
            mimeType?.takeIf { it.isNotBlank() }?.let { put("mime", it) }
        }
        val body = file.asRequestBody(octetMediaType)
        return executeJson(
            Request.Builder()
                .url(buildUrl(listOf("bots", id, "attachments", "stream"), query))
                .header("Authorization", "Bearer $bearerToken")
                .post(body)
                .build(),
            StagedAttachmentDto.serializer(),
        )
    }

    // ── Sessions ─────────────────────────────────────────────────────────────
    fun getSession(sid: String, limit: Int? = null, before: Int? = null): SessionDetailDto = getJson(
        listOf("sessions", sid),
        SessionDetailDto.serializer(),
        query = buildMap {
            limit?.let { put("limit", it.toString()) }
            before?.let { put("before", it.toString()) }
        },
    )
    fun exportSessionJsonl(sid: String): String = getText(listOf("sessions", sid, "export"))
    fun promptSession(sid: String, req: PromptRequest): HealthResponse = postJson(
        listOf("sessions", sid, "prompt"),
        PromptRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun steerSession(sid: String, req: PromptRequest): HealthResponse = postJson(
        listOf("sessions", sid, "steer"),
        PromptRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun followupSession(sid: String, req: PromptRequest): HealthResponse = postJson(
        listOf("sessions", sid, "followup"),
        PromptRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun abortSession(sid: String): HealthResponse = postEmptyJson(listOf("sessions", sid, "abort"), HealthResponse.serializer())
    fun retrySession(sid: String): HealthResponse = postEmptyJson(listOf("sessions", sid, "retry"), HealthResponse.serializer())
    fun compactSession(sid: String): CompactResponse = postEmptyJson(listOf("sessions", sid, "compact"), CompactResponse.serializer())
    fun setSessionModel(sid: String, req: SetModelRequest): HealthResponse = putJson(
        listOf("sessions", sid, "model"),
        SetModelRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun clearSessionQueue(sid: String, req: RemoveQueueItemRequest? = null): List<QueuedInputDto> {
        val body = if (req != null) {
            json.encodeToString(RemoveQueueItemRequest.serializer(), req).toRequestBody(jsonMediaType)
        } else {
            null
        }
        return executeJson(
            Request.Builder()
                .url(buildUrl(listOf("sessions", sid, "queue")))
                .header("Authorization", "Bearer $bearerToken")
                .delete(body)
                .build(),
            ListSerializer(QueuedInputDto.serializer()),
        )
    }
    fun promoteSessionQueue(sid: String, text: String): List<QueuedInputDto> = postJson(
        listOf("sessions", sid, "queue", "promote"),
        PromoteQueueItemRequest.serializer(),
        PromoteQueueItemRequest(text),
        ListSerializer(QueuedInputDto.serializer()),
    )
    fun getGoal(sid: String): GoalResponse = getJson(listOf("sessions", sid, "goal"), GoalResponse.serializer())
    fun createGoal(sid: String, req: CreateGoalRequest): GoalResponse = postJson(
        listOf("sessions", sid, "goal"),
        CreateGoalRequest.serializer(),
        req,
        GoalResponse.serializer(),
    )
    fun pauseGoal(sid: String): GoalResponse = postEmptyJson(listOf("sessions", sid, "goal", "pause"), GoalResponse.serializer())
    fun resumeGoal(sid: String, extraRounds: Int? = null): GoalResponse = postJson(
        listOf("sessions", sid, "goal", "resume"),
        ResumeGoalRequest.serializer(),
        ResumeGoalRequest(extraRounds),
        GoalResponse.serializer(),
    )
    fun clearGoal(sid: String): GoalResponse = deleteJson(listOf("sessions", sid, "goal"), GoalResponse.serializer())
    fun listJobs(sid: String): List<JobSnapshotDto> = getJson(
        listOf("sessions", sid, "jobs"),
        ListSerializer(JobSnapshotDto.serializer()),
    )
    fun getJobOutput(sid: String, jobId: String): JobOutputDto = getJson(
        listOf("sessions", sid, "jobs", jobId, "output"),
        JobOutputDto.serializer(),
    )
    fun killJob(sid: String, jobId: String): HealthResponse = postEmptyJson(
        listOf("sessions", sid, "jobs", jobId, "kill"),
        HealthResponse.serializer(),
    )
    fun clearSettledJobs(sid: String): HealthResponse = deleteJson(
        listOf("sessions", sid, "jobs", "settled"),
        HealthResponse.serializer(),
    )
    fun downloadSessionArtifact(
        sid: String,
        path: String? = null,
        artifactId: String? = null,
        destFile: File,
    ): Long = downloadToFile(
        listOf("sessions", sid, "artifact"),
        query = buildMap {
            path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
            artifactId?.takeIf { it.isNotBlank() }?.let { put("artifactId", it) }
            put("download", "1")
        },
        destFile = destFile,
    )

    // ── Groups ───────────────────────────────────────────────────────────────
    fun listGroups(refresh: Boolean = false): List<ProjectGroupDto> = getJson(
        listOf("groups"),
        ListSerializer(ProjectGroupDto.serializer()),
        query = if (refresh) mapOf("refresh" to "1") else emptyMap(),
    )
    fun getGroup(id: String): ProjectGroupDto = getJson(listOf("groups", id), ProjectGroupDto.serializer())
    fun createGroup(req: CreateGroupRequest): ProjectGroupDto = postJson(
        listOf("groups"),
        CreateGroupRequest.serializer(),
        req,
        ProjectGroupDto.serializer(),
    )
    fun updateGroup(id: String, req: UpdateGroupRequest): ProjectGroupDto = patchJson(
        listOf("groups", id),
        UpdateGroupRequest.serializer(),
        req,
        ProjectGroupDto.serializer(),
    )
    fun deleteGroup(id: String): HealthResponse = deleteJson(listOf("groups", id), HealthResponse.serializer())
    fun inviteGroupMembers(id: String, botRefs: List<String>): ProjectGroupDto = postJson(
        listOf("groups", id, "members"),
        InviteGroupMembersRequest.serializer(),
        InviteGroupMembersRequest(botRefs),
        ProjectGroupDto.serializer(),
    )
    fun kickGroupMember(id: String, botRef: String): ProjectGroupDto = deleteJson(
        listOf("groups", id, "members", botRef),
        ProjectGroupDto.serializer(),
    )
    fun listGroupMessages(id: String, limit: Int? = null, before: Long? = null): GroupFeedPageDto = getJson(
        listOf("groups", id, "messages"),
        GroupFeedPageDto.serializer(),
        query = buildMap {
            limit?.let { put("limit", it.toString()) }
            before?.let { put("before", it.toString()) }
        },
    )
    fun stageGroupAttachmentStream(id: String, file: File, mimeType: String? = null): GroupAttachmentMetaDto {
        val query = buildMap {
            put("name", file.name)
            mimeType?.takeIf { it.isNotBlank() }?.let { put("mimeType", it) }
        }
        return executeJson(
            Request.Builder()
                .url(buildUrl(listOf("groups", id, "attachments", "stream"), query))
                .header("Authorization", "Bearer $bearerToken")
                .post(file.asRequestBody(octetMediaType))
                .build(),
            GroupAttachmentMetaDto.serializer(),
        )
    }
    fun sendGroupMessage(id: String, req: SendGroupMessageRequest): GroupMessageDto = postJson(
        listOf("groups", id, "messages"),
        SendGroupMessageRequest.serializer(),
        req,
        GroupMessageDto.serializer(),
    )
    fun stopGroup(id: String, req: StopGroupRequest = StopGroupRequest()): HealthResponse = postJson(
        listOf("groups", id, "stop"),
        StopGroupRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun retryGroupReply(id: String, messageId: String, botRef: String): GroupReplyDto = postJson(
        listOf("groups", id, "messages", messageId, "retry"),
        RetryGroupReplyRequest.serializer(),
        RetryGroupReplyRequest(botRef),
        GroupReplyDto.serializer(),
    )
    fun answerGroupQuestion(
        id: String,
        messageId: String,
        requestId: String,
        req: AnswerGroupQuestionRequest,
    ): HealthResponse = postJson(
        listOf("groups", id, "messages", messageId, "questions", requestId, "answer"),
        AnswerGroupQuestionRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun cancelGroupQuestion(
        id: String,
        messageId: String,
        requestId: String,
        req: CancelGroupQuestionRequest,
    ): HealthResponse = postJson(
        listOf("groups", id, "messages", messageId, "questions", requestId, "cancel"),
        CancelGroupQuestionRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun downloadGroupArtifact(
        groupId: String,
        botRef: String,
        artifactId: String,
        path: String? = null,
        name: String? = null,
        destFile: File,
    ): Long = downloadToFile(
        listOf("groups", groupId, "artifacts", botRef, artifactId),
        query = buildMap {
            path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
            name?.takeIf { it.isNotBlank() }?.let { put("name", it) }
            put("download", "1")
        },
        destFile = destFile,
    )

    // ── Super ────────────────────────────────────────────────────────────────
    fun getSuperState(): SuperStateResponse = getJson(listOf("super", "state"), SuperStateResponse.serializer())
    fun getSuperCard(cardId: String): DispatchedCardDto = getJson(
        listOf("super", "cards", cardId),
        DispatchedCardDto.serializer(),
    )
    fun getSuperHost(): SuperHostResponseDto = getJson(listOf("super", "host"), SuperHostResponseDto.serializer())
    fun switchSuperHost(req: SwitchSuperHostRequest): SwitchSuperHostResponse = putJson(
        listOf("super", "host"),
        SwitchSuperHostRequest.serializer(),
        req,
        SwitchSuperHostResponse.serializer(),
    )
    fun retrySuperHost(): SuperHostResponseDto = postEmptyJson(
        listOf("super", "host", "retry"),
        SuperHostResponseDto.serializer(),
    )
    fun forceTakeoverSuperHost(): SuperHostResponseDto = postEmptyJson(
        listOf("super", "host", "force-takeover"),
        SuperHostResponseDto.serializer(),
    )
    fun listSuperModels(): List<ProviderDto> = getJson(
        listOf("super", "models"),
        ListSerializer(ProviderDto.serializer()),
    )
    fun setSuperModel(req: SetModelRequest): HealthResponse = putJson(
        listOf("super", "model"),
        SetModelRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun promptSuper(req: PromptRequest): HealthResponse = postJson(
        listOf("super", "prompt"),
        PromptRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun abortSuper(): HealthResponse = postEmptyJson(listOf("super", "abort"), HealthResponse.serializer())
    fun compactSuper(): CompactResponse = postEmptyJson(listOf("super", "compact"), CompactResponse.serializer())
    fun resetSuper(): HealthResponse = postEmptyJson(listOf("super", "reset"), HealthResponse.serializer())
    fun stageSuperAttachment(req: StageAttachmentRequest): StagedAttachmentDto = postJson(
        listOf("super", "attachments"),
        StageAttachmentRequest.serializer(),
        req,
        StagedAttachmentDto.serializer(),
    )
    fun answerSuperQuestion(requestId: String, req: AnswerQuestionRequest): HealthResponse = postJson(
        listOf("super", "question", requestId, "answer"),
        AnswerQuestionRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun dismissSuperQuestion(requestId: String): HealthResponse = postEmptyJson(
        listOf("super", "question", requestId, "dismiss"),
        HealthResponse.serializer(),
    )
    fun getSuperTeam(): List<SuperTeamBotDto> = getJson(
        listOf("super", "team"),
        ListSerializer(SuperTeamBotDto.serializer()),
    )
    fun setSuperTeam(botRef: String, enabled: Boolean): List<SuperTeamBotDto> = putJson(
        listOf("super", "team"),
        SetSuperTeamRequest.serializer(),
        SetSuperTeamRequest(botRef, enabled),
        ListSerializer(SuperTeamBotDto.serializer()),
    )
    fun getSuperSettings(): SuperSettingsDto = getJson(listOf("super", "settings"), SuperSettingsDto.serializer())
    fun updateSuperSettings(req: UpdateSuperSettingsRequest): SuperSettingsDto = putJson(
        listOf("super", "settings"),
        UpdateSuperSettingsRequest.serializer(),
        req,
        SuperSettingsDto.serializer(),
    )
    fun getSuperAgentsDoc(): AgentDocDto = getJson(listOf("super", "agents-doc"), AgentDocDto.serializer())
    fun saveSuperAgentsDoc(content: String): AgentDocDto = putJson(
        listOf("super", "agents-doc"),
        SaveAgentDocRequest.serializer(),
        SaveAgentDocRequest(content),
        AgentDocDto.serializer(),
    )
    fun deleteSuperAgentsDoc(): HealthResponse = deleteJson(listOf("super", "agents-doc"), HealthResponse.serializer())
    fun inspectSuperBot(botRef: String, tail: Int = 20): BotInspectDto = getJson(
        listOf("super", "bots", botRef, "inspect"),
        BotInspectDto.serializer(),
        query = mapOf("tail" to tail.toString()),
    )
    fun stopSuperBot(botRef: String): HealthResponse = postEmptyJson(
        listOf("super", "bots", botRef, "stop"),
        HealthResponse.serializer(),
    )
    fun answerSuperBotQuestion(botRef: String, requestId: String, req: AnswerQuestionRequest): HealthResponse = postJson(
        listOf("super", "bots", botRef, "question", requestId, "answer"),
        AnswerQuestionRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun dismissSuperBotQuestion(botRef: String, requestId: String): HealthResponse = postEmptyJson(
        listOf("super", "bots", botRef, "question", requestId, "dismiss"),
        HealthResponse.serializer(),
    )

    // ── Relay & Questions ────────────────────────────────────────────────────
    fun getRelayStatus(): RelayStatusDto = getJson(listOf("relay", "status"), RelayStatusDto.serializer())
    fun pairRelay(req: RelayPairRequest): RelayStatusDto = postJson(
        listOf("relay", "pair"),
        RelayPairRequest.serializer(),
        req,
        RelayStatusDto.serializer(),
    )
    fun requestPairCode(): PairCodeResponse = postEmptyJson(listOf("relay", "pair-code"), PairCodeResponse.serializer())
    fun logoutRelay(): HealthResponse = postEmptyJson(listOf("relay", "logout"), HealthResponse.serializer())
    fun listRelayDevices(): List<RelayDeviceDto> = getJson(
        listOf("relay", "devices"),
        ListSerializer(RelayDeviceDto.serializer()),
    )
    fun renameRelayDevice(id: String, name: String): HealthResponse = patchJson(
        listOf("relay", "devices", id),
        RenameDeviceRequest.serializer(),
        RenameDeviceRequest(name),
        HealthResponse.serializer(),
    )
    fun revokeRelayDevice(id: String): HealthResponse = deleteJson(
        listOf("relay", "devices", id),
        HealthResponse.serializer(),
    )
    fun setAllowRemote(allowRemote: Boolean): RelayStatusDto = putJson(
        listOf("relay", "allow-remote"),
        AllowRemoteRequest.serializer(),
        AllowRemoteRequest(allowRemote),
        RelayStatusDto.serializer(),
    )
    fun listQuestions(): List<PendingQuestionDto> = getJson(
        listOf("questions"),
        ListSerializer(PendingQuestionDto.serializer()),
    )
    fun answerQuestion(requestId: String, req: AnswerQuestionRequest): HealthResponse = postJson(
        listOf("questions", requestId, "answer"),
        AnswerQuestionRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun dismissQuestion(requestId: String): HealthResponse = postEmptyJson(
        listOf("questions", requestId, "dismiss"),
        HealthResponse.serializer(),
    )

    // ── Bot Workspace Files & Device FS ──────────────────────────────────────
    fun listBotFiles(botId: String, path: String? = null): WorkspaceFileListResponse = getJson(
        listOf("bots", botId, "files"),
        WorkspaceFileListResponse.serializer(),
        query = path?.takeIf { it.isNotBlank() }?.let { mapOf("path" to it) }.orEmpty(),
    )
    fun readBotFile(botId: String, path: String): WorkspaceFileReadResponse = getJson(
        listOf("bots", botId, "files", "read"),
        WorkspaceFileReadResponse.serializer(),
        query = mapOf("path" to path),
    )
    fun downloadBotFileRaw(botId: String, path: String, destFile: File): Long = downloadToFile(
        listOf("bots", botId, "files", "raw"),
        query = mapOf("path" to path, "download" to "1"),
        destFile = destFile,
    )
    fun uploadBotFile(botId: String, req: UploadWorkspaceFileRequest): UploadWorkspaceFileResponse = postJson(
        listOf("bots", botId, "files", "upload"),
        UploadWorkspaceFileRequest.serializer(),
        req,
        UploadWorkspaceFileResponse.serializer(),
    )
    fun mkdirBotFile(botId: String, path: String): HealthResponse = postJson(
        listOf("bots", botId, "files", "mkdir"),
        WorkspaceMkdirRequest.serializer(),
        WorkspaceMkdirRequest(path),
        HealthResponse.serializer(),
    )
    fun renameBotFile(botId: String, from: String, to: String): HealthResponse = postJson(
        listOf("bots", botId, "files", "rename"),
        WorkspaceRenameRequest.serializer(),
        WorkspaceRenameRequest(from, to),
        HealthResponse.serializer(),
    )
    fun deleteBotFile(botId: String, path: String, recursive: Boolean = false): HealthResponse = deleteJson(
        listOf("bots", botId, "files"),
        HealthResponse.serializer(),
        query = mapOf("path" to path, "recursive" to recursive.toString()),
    )
    fun searchBotFiles(botId: String, query: String, path: String? = null): WorkspaceSearchResponse = getJson(
        listOf("bots", botId, "files", "search"),
        WorkspaceSearchResponse.serializer(),
        query = buildMap {
            put("q", query)
            path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
        },
    )
    fun getBotGitStatus(botId: String): GitStatusResponse = getJson(
        listOf("bots", botId, "git", "status"),
        GitStatusResponse.serializer(),
    )
    fun getBotGitDiff(botId: String, path: String? = null, staged: Boolean = false): GitDiffResponse = getJson(
        listOf("bots", botId, "git", "diff"),
        GitDiffResponse.serializer(),
        query = buildMap {
            path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
            if (staged) put("staged", "1")
        },
    )

    fun listFsRoots(deviceId: String? = null): DeviceFsRootsResponse = getJson(
        listOf("fs", "roots"),
        DeviceFsRootsResponse.serializer(),
        query = deviceId?.takeIf { it.isNotBlank() }?.let { mapOf("deviceId" to it) }.orEmpty(),
    )
    fun listFs(deviceId: String? = null, root: String, path: String? = null): FsListResponse = getJson(
        listOf("fs", "list"),
        FsListResponse.serializer(),
        query = buildMap {
            deviceId?.takeIf { it.isNotBlank() }?.let { put("deviceId", it) }
            put("root", root)
            path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
        },
    )
    fun readFs(deviceId: String? = null, root: String, path: String): FsReadResponse = getJson(
        listOf("fs", "read"),
        FsReadResponse.serializer(),
        query = buildMap {
            deviceId?.takeIf { it.isNotBlank() }?.let { put("deviceId", it) }
            put("root", root)
            put("path", path)
        },
    )
    fun downloadFsRaw(deviceId: String? = null, root: String, path: String, destFile: File): Long = downloadToFile(
        listOf("fs", "raw"),
        query = buildMap {
            deviceId?.takeIf { it.isNotBlank() }?.let { put("deviceId", it) }
            put("root", root)
            put("path", path)
            put("download", "1")
        },
        destFile = destFile,
    )
    fun uploadFs(req: FsUploadRequest): UploadWorkspaceFileResponse = postJson(
        listOf("fs", "upload"),
        FsUploadRequest.serializer(),
        req,
        UploadWorkspaceFileResponse.serializer(),
    )
    fun mkdirFs(req: FsMkdirRequest): HealthResponse = postJson(
        listOf("fs", "mkdir"),
        FsMkdirRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun renameFs(req: FsRenameRequest): HealthResponse = postJson(
        listOf("fs", "rename"),
        FsRenameRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun deleteFs(deviceId: String? = null, root: String, path: String, recursive: Boolean = false): HealthResponse = deleteJson(
        listOf("fs"),
        HealthResponse.serializer(),
        query = buildMap {
            deviceId?.takeIf { it.isNotBlank() }?.let { put("deviceId", it) }
            put("root", root)
            put("path", path)
            put("recursive", recursive.toString())
        },
    )
    fun searchFs(deviceId: String? = null, root: String, query: String, path: String? = null): FsSearchResponse = getJson(
        listOf("fs", "search"),
        FsSearchResponse.serializer(),
        query = buildMap {
            deviceId?.takeIf { it.isNotBlank() }?.let { put("deviceId", it) }
            put("root", root)
            put("q", query)
            path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
        },
    )
    fun getFsGitStatus(root: String): GitStatusResponse = getJson(
        listOf("fs", "git", "status"),
        GitStatusResponse.serializer(),
        query = mapOf("root" to root),
    )
    fun getFsGitDiff(root: String, path: String? = null, staged: Boolean = false): GitDiffResponse = getJson(
        listOf("fs", "git", "diff"),
        GitDiffResponse.serializer(),
        query = buildMap {
            put("root", root)
            path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
            if (staged) put("staged", "1")
        },
    )

    // ── Terminals ────────────────────────────────────────────────────────────
    fun listTerminals(botId: String? = null, cwd: String? = null): List<TerminalInfoDto> = getJson(
        listOf("terminals"),
        ListSerializer(TerminalInfoDto.serializer()),
        query = buildMap {
            botId?.takeIf { it.isNotBlank() }?.let { put("botId", it) }
            cwd?.takeIf { it.isNotBlank() }?.let { put("cwd", it) }
        },
    )
    fun openTerminal(req: CreateTerminalRequest): TerminalInfoDto = postJson(
        listOf("terminals"),
        CreateTerminalRequest.serializer(),
        req,
        TerminalInfoDto.serializer(),
    )
    fun sendTerminalInput(termId: String, data: String): HealthResponse = postJson(
        listOf("terminals", termId, "input"),
        TerminalInputRequest.serializer(),
        TerminalInputRequest(data),
        HealthResponse.serializer(),
    )
    fun resizeTerminal(termId: String, cols: Int, rows: Int): HealthResponse = postJson(
        listOf("terminals", termId, "resize"),
        TerminalResizeRequest.serializer(),
        TerminalResizeRequest(cols, rows),
        HealthResponse.serializer(),
    )
    fun closeTerminal(termId: String): HealthResponse = deleteJson(
        listOf("terminals", termId),
        HealthResponse.serializer(),
    )

    // ── Providers / Custom Providers / Web Search ────────────────────────────
    fun listProviders(): List<ProviderDto> = getJson(
        listOf("providers"),
        ListSerializer(ProviderDto.serializer()),
    )
    fun saveProviderKey(providerId: String, apiKey: String): HealthResponse = putJson(
        listOf("providers", providerId, "key"),
        SaveProviderKeyRequest.serializer(),
        SaveProviderKeyRequest(apiKey),
        HealthResponse.serializer(),
    )
    fun deleteProviderKey(providerId: String): HealthResponse = deleteJson(
        listOf("providers", providerId, "key"),
        HealthResponse.serializer(),
    )
    fun listCustomProviders(): List<CustomProviderDto> = getJson(
        listOf("providers", "custom"),
        ListSerializer(CustomProviderDto.serializer()),
    )
    fun createCustomProvider(req: SaveCustomProviderRequest): CustomProviderDto = postJson(
        listOf("providers", "custom"),
        SaveCustomProviderRequest.serializer(),
        req,
        CustomProviderDto.serializer(),
    )
    fun updateCustomProvider(id: String, req: SaveCustomProviderRequest): CustomProviderDto = putJson(
        listOf("providers", "custom", id),
        SaveCustomProviderRequest.serializer(),
        req,
        CustomProviderDto.serializer(),
    )
    fun deleteCustomProvider(id: String): HealthResponse = deleteJson(
        listOf("providers", "custom", id),
        HealthResponse.serializer(),
    )
    fun discoverCustomProviderModels(req: DiscoverModelsRequest): DiscoverModelsResponse = postJson(
        listOf("providers", "custom", "discover"),
        DiscoverModelsRequest.serializer(),
        req,
        DiscoverModelsResponse.serializer(),
    )
    fun listWebSearch(): List<WebSearchProviderDto> = getJson(
        listOf("web-search"),
        ListSerializer(WebSearchProviderDto.serializer()),
    )
    fun saveWebSearchKey(providerId: String, apiKey: String): HealthResponse = putJson(
        listOf("web-search", providerId),
        SaveProviderKeyRequest.serializer(),
        SaveProviderKeyRequest(apiKey),
        HealthResponse.serializer(),
    )
    fun deleteWebSearchKey(providerId: String): HealthResponse = deleteJson(
        listOf("web-search", providerId),
        HealthResponse.serializer(),
    )

    // ── Skills ───────────────────────────────────────────────────────────────
    fun listSkills(): List<InstalledSkillDto> = getJson(
        listOf("skills"),
        ListSerializer(InstalledSkillDto.serializer()),
    )
    fun getSkillContent(id: String): SkillContentResponse = getJson(
        listOf("skills", id, "content"),
        SkillContentResponse.serializer(),
    )
    fun installSkillZip(fileName: String, base64Zip: String): InstalledSkillDto = postJson(
        listOf("skills", "install"),
        InstallSkillRequest.serializer(),
        InstallSkillRequest(fileName, base64Zip),
        InstalledSkillDto.serializer(),
    )
    fun toggleSkill(name: String, enabled: Boolean): HealthResponse = putJson(
        listOf("skills", name, "toggle"),
        ToggleSkillRequest.serializer(),
        ToggleSkillRequest(enabled),
        HealthResponse.serializer(),
    )
    fun deleteSkill(id: String): HealthResponse = deleteJson(
        listOf("skills", id),
        HealthResponse.serializer(),
    )

    // ── MCP ──────────────────────────────────────────────────────────────────
    fun listMcp(): List<McpServerDto> = getJson(
        listOf("mcp"),
        ListSerializer(McpServerDto.serializer()),
    )
    fun upsertMcp(name: String, req: UpsertMcpServerRequest): HealthResponse = putJson(
        listOf("mcp", name),
        UpsertMcpServerRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )
    fun toggleMcp(name: String, enabled: Boolean): HealthResponse = postJson(
        listOf("mcp", name, "toggle"),
        ToggleMcpRequest.serializer(),
        ToggleMcpRequest(enabled),
        HealthResponse.serializer(),
    )
    fun deleteMcp(name: String): HealthResponse = deleteJson(
        listOf("mcp", name),
        HealthResponse.serializer(),
    )
    fun probeMcpAll(): List<McpServerDto> = postEmptyJson(
        listOf("mcp", "probe"),
        ListSerializer(McpServerDto.serializer()),
    )
    fun probeMcp(name: String): McpServerDto = postEmptyJson(
        listOf("mcp", name, "probe"),
        McpServerDto.serializer(),
    )
    fun importMcpRaw(req: ImportMcpRawRequest): HealthResponse = putJson(
        listOf("mcp", "raw"),
        ImportMcpRawRequest.serializer(),
        req,
        HealthResponse.serializer(),
    )

    // ── Timers ───────────────────────────────────────────────────────────────
    fun listTimers(scope: String? = null): List<TimerDto> = getJson(
        listOf("timers"),
        ListSerializer(TimerDto.serializer()),
        query = scope?.takeIf { it.isNotBlank() }?.let { mapOf("scope" to it) }.orEmpty(),
    )
    fun createTimer(req: SaveTimerRequest): TimerDto = postJson(
        listOf("timers"),
        SaveTimerRequest.serializer(),
        req,
        TimerDto.serializer(),
    )
    fun updateTimer(id: String, req: SaveTimerRequest, deviceId: String? = null): TimerDto = putJson(
        listOf("timers", id),
        SaveTimerRequest.serializer(),
        req,
        TimerDto.serializer(),
        query = deviceId?.takeIf { it.isNotBlank() }?.let { mapOf("deviceId" to it) }.orEmpty(),
    )
    fun toggleTimer(id: String, enabled: Boolean, deviceId: String? = null): TimerDto = postJson(
        listOf("timers", id, "toggle"),
        ToggleTimerRequest.serializer(),
        ToggleTimerRequest(enabled),
        TimerDto.serializer(),
        query = deviceId?.takeIf { it.isNotBlank() }?.let { mapOf("deviceId" to it) }.orEmpty(),
    )
    fun runTimerNow(id: String, deviceId: String? = null): HealthResponse = postEmptyJson(
        listOf("timers", id, "run-now"),
        HealthResponse.serializer(),
        query = deviceId?.takeIf { it.isNotBlank() }?.let { mapOf("deviceId" to it) }.orEmpty(),
    )
    fun deleteTimer(id: String, deviceId: String? = null): HealthResponse = deleteJson(
        listOf("timers", id),
        HealthResponse.serializer(),
        query = deviceId?.takeIf { it.isNotBlank() }?.let { mapOf("deviceId" to it) }.orEmpty(),
    )

    // ── Memory ───────────────────────────────────────────────────────────────
    fun getMemorySnapshot(includeArchived: Boolean = false): MemoryFullSnapshotResponse = getJson(
        listOf("memory", "snapshot"),
        MemoryFullSnapshotResponse.serializer(),
        query = if (includeArchived) mapOf("includeArchived" to "true") else emptyMap(),
    )
    fun listMemoryEvents(query: String? = null, limit: Int? = null, includeHistory: Boolean = false): List<MemoryEventDto> = getJson(
        listOf("memory", "events"),
        ListSerializer(MemoryEventDto.serializer()),
        query = buildMap {
            query?.takeIf { it.isNotBlank() }?.let { put("query", it) }
            limit?.let { put("limit", it.toString()) }
            if (includeHistory) put("includeHistory", "true")
        },
    )
    fun createMemoryEvent(req: CreateMemoryEventRequest): MemoryEventDto = postJson(
        listOf("memory", "events"),
        CreateMemoryEventRequest.serializer(),
        req,
        MemoryEventDto.serializer(),
    )
    fun deleteMemoryEvent(id: String): HealthResponse = deleteJson(
        listOf("memory", "events", id),
        HealthResponse.serializer(),
    )
    fun consolidateMemory(): HealthResponse = postEmptyJson(
        listOf("memory", "consolidate"),
        HealthResponse.serializer(),
    )
    fun syncMemory(): HealthResponse = postEmptyJson(
        listOf("memory", "sync"),
        HealthResponse.serializer(),
    )
    fun getMemorySyncStatus(): MemorySyncStatusDto = getJson(
        listOf("memory", "sync", "status"),
        MemorySyncStatusDto.serializer(),
    )
    fun exportMemoryMarkdown(): String = getText(listOf("memory", "export"))

    // ── Market & Inbox ───────────────────────────────────────────────────────
    fun listMarketEntries(type: String? = null, refresh: Boolean = false): MarketCatalogResponse {
        val query = type?.takeIf { it.isNotBlank() }?.let { mapOf("type" to it) }.orEmpty()
        return if (refresh) {
            postEmptyJson(listOf("market", "refresh"), MarketCatalogResponse.serializer(), query)
        } else {
            getJson(listOf("market", "entries"), MarketCatalogResponse.serializer(), query)
        }
    }
    fun installMarketEntry(entryId: String, apiKey: String? = null): MarketInstallResponse = postJson(
        listOf("market", "install"),
        MarketInstallRequest.serializer(),
        MarketInstallRequest(entryId = entryId, apiKey = apiKey),
        MarketInstallResponse.serializer(),
    )
    fun listInbox(): List<InboxItem> = getJson(listOf("inbox"), ListSerializer(InboxItem.serializer()))
    fun updateInboxStatus(id: String, status: String): InboxItem = postJson(
        listOf("inbox", id, "status"),
        UpdateInboxStatusRequest.serializer(),
        UpdateInboxStatusRequest(status),
        InboxItem.serializer(),
    )
    fun clearSettledInbox(): List<InboxItem> = deleteJson(
        listOf("inbox", "cleared"),
        ListSerializer(InboxItem.serializer()),
    )
    fun deleteInboxItem(id: String): HealthResponse = deleteJson(
        listOf("inbox", id),
        HealthResponse.serializer(),
    )

    // ── Low-Level Helpers ────────────────────────────────────────────────────
    private fun buildUrl(segments: List<String>, query: Map<String, String> = emptyMap()): HttpUrl {
        val builder = rootUrl.newBuilder()
            .addPathSegment("api")
            .addPathSegment("v1")
        segments.forEach { builder.addPathSegment(it) }
        query.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build()
    }

    private fun <T> getJson(
        segments: List<String>,
        deserializer: DeserializationStrategy<T>,
        query: Map<String, String> = emptyMap(),
    ): T = executeJson(
        Request.Builder()
            .url(buildUrl(segments, query))
            .header("Authorization", "Bearer $bearerToken")
            .get()
            .build(),
        deserializer,
    )

    private fun getText(
        segments: List<String>,
        query: Map<String, String> = emptyMap(),
    ): String {
        val req = Request.Builder()
            .url(buildUrl(segments, query))
            .header("Authorization", "Bearer $bearerToken")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) throw parseHttpError(resp.code, body)
            return body
        }
    }

    private fun downloadToFile(
        segments: List<String>,
        query: Map<String, String> = emptyMap(),
        destFile: File,
    ): Long {
        val req = Request.Builder()
            .url(buildUrl(segments, query))
            .header("Authorization", "Bearer $bearerToken")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw parseHttpError(resp.code, resp.body.string())
            }
            destFile.parentFile?.mkdirs()
            val stream = resp.body.byteStream()
            return stream.use { input ->
                destFile.outputStream().buffered().use { output ->
                    input.copyTo(output)
                }
            }
        }
    }

    private fun <T> postEmptyJson(
        segments: List<String>,
        deserializer: DeserializationStrategy<T>,
        query: Map<String, String> = emptyMap(),
    ): T = executeJson(
        Request.Builder()
            .url(buildUrl(segments, query))
            .header("Authorization", "Bearer $bearerToken")
            .post(emptyBody())
            .build(),
        deserializer,
    )

    private fun <Req, Res> postJson(
        segments: List<String>,
        reqSerializer: SerializationStrategy<Req>,
        body: Req,
        resDeserializer: DeserializationStrategy<Res>,
        query: Map<String, String> = emptyMap(),
    ): Res = executeJson(
        Request.Builder()
            .url(buildUrl(segments, query))
            .header("Authorization", "Bearer $bearerToken")
            .post(json.encodeToString(reqSerializer, body).toRequestBody(jsonMediaType))
            .build(),
        resDeserializer,
    )

    private fun <Req, Res> putJson(
        segments: List<String>,
        reqSerializer: SerializationStrategy<Req>,
        body: Req,
        resDeserializer: DeserializationStrategy<Res>,
        query: Map<String, String> = emptyMap(),
    ): Res = executeJson(
        Request.Builder()
            .url(buildUrl(segments, query))
            .header("Authorization", "Bearer $bearerToken")
            .put(json.encodeToString(reqSerializer, body).toRequestBody(jsonMediaType))
            .build(),
        resDeserializer,
    )

    private fun <Req, Res> patchJson(
        segments: List<String>,
        reqSerializer: SerializationStrategy<Req>,
        body: Req,
        resDeserializer: DeserializationStrategy<Res>,
        query: Map<String, String> = emptyMap(),
    ): Res = executeJson(
        Request.Builder()
            .url(buildUrl(segments, query))
            .header("Authorization", "Bearer $bearerToken")
            .patch(json.encodeToString(reqSerializer, body).toRequestBody(jsonMediaType))
            .build(),
        resDeserializer,
    )

    private fun <T> deleteJson(
        segments: List<String>,
        deserializer: DeserializationStrategy<T>,
        query: Map<String, String> = emptyMap(),
    ): T = executeJson(
        Request.Builder()
            .url(buildUrl(segments, query))
            .header("Authorization", "Bearer $bearerToken")
            .delete()
            .build(),
        deserializer,
    )

    private fun emptyBody(): RequestBody = "".toRequestBody(jsonMediaType)

    private fun <T> executeJson(req: Request, deserializer: DeserializationStrategy<T>): T {
        val call: Call = http.newCall(req)
        call.execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw parseHttpError(resp.code, raw)
            }
            return json.decodeFromString(deserializer, raw)
        }
    }

    private fun parseHttpError(status: Int, body: String): DaemonApiException {
        val parsed = runCatching { json.decodeFromString(ApiErrorResponse.serializer(), body) }.getOrNull()
        if (parsed != null && parsed.error.isNotBlank()) {
            return DaemonApiException(status, parsed.code, parsed.error)
        }
        val termParsed = runCatching { json.decodeFromString(TerminalErrorResponse.serializer(), body) }.getOrNull()
        if (termParsed != null && termParsed.error.isNotBlank()) {
            return DaemonApiException(status, termParsed.code, termParsed.error)
        }
        val fallback = body.trim().take(240).ifBlank { "HTTP $status" }
        return DaemonApiException(status, null, fallback)
    }
}
