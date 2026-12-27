package io.github.sadami3066.sora.host.cli

import io.github.sadami3066.sora.host.server.CancelGroupQuestionRequest
import io.github.sadami3066.sora.host.server.DaemonApiClient
import io.github.sadami3066.sora.host.server.DaemonApiException
import io.github.sadami3066.sora.host.server.GroupAttachmentMetaDto
import io.github.sadami3066.sora.host.server.GroupMessageDto
import io.github.sadami3066.sora.host.server.GroupMessageImageDto
import io.github.sadami3066.sora.host.server.GroupReplyDto
import io.github.sadami3066.sora.host.server.PendingQuestionDto
import io.github.sadami3066.sora.host.server.PromptRequest
import io.github.sadami3066.sora.host.server.SendGroupMessageRequest
import io.github.sadami3066.sora.host.server.SetModelRequest
import io.github.sadami3066.sora.host.server.SseEventPayload
import io.github.sadami3066.sora.host.server.StageAttachmentRequest
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.ThinkingLevel
import java.io.File
import java.io.PrintStream
import java.util.Base64
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class QuestionPolicy {
    FAIL,
    DISMISS,
    WAIT,
    ;

    companion object {
        fun parse(raw: String?): QuestionPolicy? {
            if (raw.isNullOrBlank()) return FAIL
            return when (raw.trim().lowercase()) {
                "fail", "exit" -> FAIL
                "dismiss", "cancel", "skip" -> DISMISS
                "wait", "block" -> WAIT
                else -> null
            }
        }
    }
}

data class TurnRunOptions(
    val outputMode: CliOutputMode,
    val modelSpec: String? = null,
    val thinking: ThinkingLevel? = null,
    val attachments: List<File> = emptyList(),
    val images: List<File> = emptyList(),
    val steer: Boolean = false,
    val followup: Boolean = false,
    val async: Boolean = false,
    val timeoutSeconds: Int = 0,
    val onQuestion: QuestionPolicy = QuestionPolicy.FAIL,
    val showThinking: Boolean = false,
)

/**
 * Streams Bot (local or remote), Group, and Super turns through `DaemonApiClient` + SSE.
 */
object DaemonTurnRunner {
    suspend fun runBotTurn(
        client: DaemonApiClient,
        botSelector: String,
        prompt: String,
        options: TurnRunOptions,
        out: PrintStream,
        err: PrintStream,
    ): Int {
        if (options.steer && options.followup) {
            throw IllegalArgumentException("--steer and --followup cannot be combined.")
        }
        val bot = resolveBotSelector(client, botSelector)
        val detail = client.getBotSession(bot.id, limit = 1)
        val sessionId = detail.sessionId
        val wasBusy = detail.busy

        if (options.modelSpec != null || options.thinking != null) {
            val currentModel = detail.model
            val parsed = options.modelSpec?.let { raw ->
                HeadlessRunner.parseModelSpec(raw)
                    ?: throw IllegalArgumentException("Invalid model format '$raw'. Expected provider/model.")
            }
            val providerId = parsed?.providerId ?: currentModel?.providerId
                ?: throw IllegalArgumentException("Specify --model provider/model when session has no active model.")
            val modelId = parsed?.modelId ?: currentModel?.modelId
                ?: throw IllegalArgumentException("Specify --model provider/model when session has no active model.")
            val thinking = (options.thinking?.name ?: currentModel?.thinkingLevel ?: ThinkingLevel.OFF.name)
            client.setSessionModel(sessionId, SetModelRequest(providerId, modelId, thinking))
        }

        val images = CliAttachments.encodeImages(options.images)
        val stagedNotes = options.attachments.map { file ->
            if (!file.isFile || !file.canRead()) {
                throw IllegalArgumentException("Attachment file not found or unreadable: ${file.path}")
            }
            val staged = client.stageBotAttachmentStream(bot.id, file, CliAttachments.guessMime(file))
            "[Attached file: ${staged.name} (${staged.path})]"
        }
        val fullText = buildPromptWithAttachments(prompt, stagedNotes)
        if (fullText.isBlank() && images.isEmpty()) {
            throw IllegalArgumentException("Prompt text or attachment is required.")
        }

        val promptReq = PromptRequest(text = fullText, steer = options.steer, images = images)

        if (options.async) {
            when {
                options.followup -> client.followupSession(sessionId, promptReq)
                options.steer -> client.steerSession(sessionId, promptReq)
                else -> client.promptSession(sessionId, promptReq)
            }
            if (options.outputMode == CliOutputMode.JSON) {
                CliJson.printElement(
                    out,
                    buildJsonObject {
                        put("accepted", true)
                        put("mode", "bot")
                        put("botId", bot.id)
                        put("botName", bot.name)
                        put("isRemote", bot.isRemote)
                        put("sessionId", sessionId)
                    },
                )
            } else {
                out.println("Accepted (bot=${bot.name}, session=$sessionId)")
                out.flush()
            }
            return CliExitCodes.OK
        }

        client.openEventsStream().use { sse ->
            if (options.outputMode == CliOutputMode.JSON) {
                CliJson.printElement(
                    out,
                    buildJsonObject {
                        put("type", "session_started")
                        put("sessionId", sessionId)
                        put("mode", "bot")
                        put("botId", bot.id)
                        put("botName", bot.name)
                        put("isRemote", bot.isRemote)
                        bot.deviceId?.let { put("deviceId", it) }
                        put("cwd", detail.cwd ?: bot.cwd)
                    },
                )
            }
            when {
                options.followup -> client.followupSession(sessionId, promptReq)
                options.steer -> client.steerSession(sessionId, promptReq)
                else -> client.promptSession(sessionId, promptReq)
            }
            if (options.followup && detail.busy) {
                if (options.outputMode == CliOutputMode.JSON) {
                    CliJson.printElement(
                        out,
                        buildJsonObject {
                            put("type", "followup_queued")
                            put("sessionId", sessionId)
                        },
                    )
                } else {
                    out.println("Queued follow-up for session $sessionId.")
                    out.flush()
                }
                return CliExitCodes.OK
            }

            val result = awaitWithOptionalTimeout(options.timeoutSeconds) {
                collectBotOrSuperSse(
                    sse = sse.frames,
                    client = client,
                    prefix = "",
                    targetSessionId = sessionId,
                    waitForNewRun = wasBusy && !options.steer && !options.followup,
                    options = options,
                    out = out,
                    err = err,
                )
            }
            return result ?: run {
                CliJson.emitError(
                    err,
                    options.outputMode == CliOutputMode.JSON,
                    "Timed out after ${options.timeoutSeconds}s waiting for session $sessionId",
                    code = "timeout",
                    exitCode = CliExitCodes.TIMEOUT,
                )
                CliExitCodes.TIMEOUT
            }
        }
    }

    suspend fun runSuperTurn(
        client: DaemonApiClient,
        prompt: String,
        options: TurnRunOptions,
        out: PrintStream,
        err: PrintStream,
    ): Int {
        if (options.followup) {
            throw IllegalArgumentException("--followup is not supported for --super; use --steer instead.")
        }
        val state = client.getSuperState()
        val wasBusy = state.busy
        val hostMode = state.hostStatus?.mode?.lowercase()
        if (hostMode == "remote_offline" || hostMode == "handover_switching") {
            CliJson.emitError(
                err,
                options.outputMode == CliOutputMode.JSON,
                "Super host is currently $hostMode",
                code = "super_host_unavailable",
                exitCode = CliExitCodes.UNAVAILABLE_OR_CONFLICT,
            )
            return CliExitCodes.UNAVAILABLE_OR_CONFLICT
        }

        if (options.modelSpec != null || options.thinking != null) {
            val parsed = options.modelSpec?.let { raw ->
                HeadlessRunner.parseModelSpec(raw)
                    ?: throw IllegalArgumentException("Invalid model format '$raw'. Expected provider/model.")
            }
            val providerId = parsed?.providerId ?: state.providerId
            val modelId = parsed?.modelId ?: state.modelId
            val thinking = options.thinking?.name ?: state.thinkingLevel
            client.setSuperModel(SetModelRequest(providerId, modelId, thinking))
        }

        val images = CliAttachments.encodeImages(options.images)
        val stagedNotes = options.attachments.map { file ->
            if (!file.isFile || !file.canRead()) {
                throw IllegalArgumentException("Attachment file not found or unreadable: ${file.path}")
            }
            val b64 = Base64.getEncoder().encodeToString(file.readBytes())
            val staged = client.stageSuperAttachment(
                StageAttachmentRequest(
                    name = file.name,
                    mimeType = CliAttachments.guessMime(file),
                    dataBase64 = b64,
                ),
            )
            "[Attached file: ${staged.name} (${staged.path})]"
        }
        val fullText = buildPromptWithAttachments(prompt, stagedNotes)
        if (fullText.isBlank() && images.isEmpty()) {
            throw IllegalArgumentException("Prompt text or attachment is required.")
        }
        val promptReq = PromptRequest(text = fullText, steer = options.steer, images = images)

        if (options.async) {
            client.promptSuper(promptReq)
            if (options.outputMode == CliOutputMode.JSON) {
                CliJson.printElement(
                    out,
                    buildJsonObject {
                        put("accepted", true)
                        put("mode", "super")
                        put("sessionId", SuperRuntime.SUPER_THREAD_SESSION_ID)
                    },
                )
            } else {
                out.println("Accepted (super)")
                out.flush()
            }
            return CliExitCodes.OK
        }

        client.openEventsStream().use { sse ->
            if (options.outputMode == CliOutputMode.JSON) {
                CliJson.printElement(
                    out,
                    buildJsonObject {
                        put("type", "session_started")
                        put("sessionId", SuperRuntime.SUPER_THREAD_SESSION_ID)
                        put("mode", "super")
                        state.hostStatus?.hostDeviceId?.let { put("hostDeviceId", it) }
                    },
                )
            }
            client.promptSuper(promptReq)
            val result = awaitWithOptionalTimeout(options.timeoutSeconds) {
                collectBotOrSuperSse(
                    sse = sse.frames,
                    client = client,
                    prefix = "super_",
                    targetSessionId = null,
                    waitForNewRun = wasBusy && !options.steer && !options.followup,
                    options = options,
                    out = out,
                    err = err,
                )
            }
            return result ?: run {
                CliJson.emitError(
                    err,
                    options.outputMode == CliOutputMode.JSON,
                    "Timed out after ${options.timeoutSeconds}s waiting for Super turn",
                    code = "timeout",
                    exitCode = CliExitCodes.TIMEOUT,
                )
                CliExitCodes.TIMEOUT
            }
        }
    }

    suspend fun runGroupTurn(
        client: DaemonApiClient,
        groupSelector: String,
        prompt: String,
        mentions: List<String>,
        dispatchMode: String?,
        options: TurnRunOptions,
        out: PrintStream,
        err: PrintStream,
    ): Int {
        val group = resolveGroupSelector(client, groupSelector, refresh = true)
        val resolvedMentions = resolveGroupMentions(client, group.memberBotRefs, mentions)
        val images = CliAttachments.encodeImages(options.images).map {
            GroupMessageImageDto(data = it.data, mimeType = it.mimeType, name = it.name)
        }
        val attachments: List<GroupAttachmentMetaDto> = options.attachments.map { file ->
            if (!file.isFile || !file.canRead()) {
                throw IllegalArgumentException("Attachment file not found or unreadable: ${file.path}")
            }
            client.stageGroupAttachmentStream(group.id, file, CliAttachments.guessMime(file))
        }
        val text = prompt.trim()
        if (text.isEmpty() && images.isEmpty() && attachments.isEmpty()) {
            throw IllegalArgumentException("Group message text or attachment is required.")
        }
        val sendReq = SendGroupMessageRequest(
            text = text,
            images = images,
            attachments = attachments,
            targetBotRefs = resolvedMentions,
            mode = dispatchMode?.trim()?.takeIf { it.isNotEmpty() },
        )

        if (options.async) {
            val sent = client.sendGroupMessage(group.id, sendReq)
            if (options.outputMode == CliOutputMode.JSON) {
                CliJson.print(out, GroupMessageDto.serializer(), sent)
            } else {
                out.println("Sent group message ${sent.id} (group=${group.name}, targets=${sent.targetBotRefs.size})")
                out.flush()
            }
            return CliExitCodes.OK
        }

        client.openEventsStream().use { sse ->
            val sent = client.sendGroupMessage(group.id, sendReq)
            val expectedBots = (sent.replies.map { it.botRef } + sent.targetBotRefs).toMutableSet()
            if (expectedBots.isEmpty() && (dispatchMode.equals("broadcast", ignoreCase = true) || resolvedMentions.isEmpty())) {
                expectedBots.addAll(group.memberBotRefs)
            }
            val replyStates = linkedMapOf<String, String>()
            val replyTexts = linkedMapOf<String, StringBuilder>()
            val completedBots = HashSet<String>()
            val handledQuestions = HashSet<String>()
            var anyError = false
            val terminalStatuses = setOf("done", "error", "stopped", "cancelled")

            fun emitTerminalReply(reply: GroupReplyDto) {
                if (!completedBots.add(reply.botRef)) return
                val st = reply.status.lowercase()
                if (st == "error") anyError = true
                val finalText = reply.text.ifBlank { replyTexts[reply.botRef]?.toString().orEmpty() }
                if (options.outputMode == CliOutputMode.JSON) {
                    CliJson.printElement(
                        out,
                        buildJsonObject {
                            put("type", "group_reply_done")
                            put("groupId", group.id)
                            put("messageId", sent.id)
                            put("botRef", reply.botRef)
                            put("botName", reply.botName)
                            put("status", st)
                            put("text", finalText)
                            reply.error?.let { put("error", it) }
                        },
                    )
                } else {
                    out.println("[${reply.botName} · $st]")
                    if (finalText.isNotBlank()) out.println(finalText)
                    if (reply.error != null) err.println("[error] ${reply.botName}: ${reply.error}")
                    out.flush()
                }
            }

            sent.replies.forEach { reply ->
                val st = reply.status.lowercase()
                replyStates[reply.botRef] = st
                if (st in terminalStatuses) {
                    emitTerminalReply(reply)
                }
            }

            if (options.outputMode == CliOutputMode.JSON) {
                CliJson.printElement(
                    out,
                    buildJsonObject {
                        put("type", "group_message_sent")
                        put("groupId", group.id)
                        put("groupName", group.name)
                        put("messageId", sent.id)
                        put("targets", buildJsonArray { expectedBots.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    },
                )
            }

            if (expectedBots.isEmpty()) {
                return CliExitCodes.OK
            }

            if (expectedBots.all { it in completedBots }) {
                return if (anyError) CliExitCodes.RUNTIME_ERROR else CliExitCodes.OK
            }

            val result = awaitWithOptionalTimeout(options.timeoutSeconds) {
                for (frame in sse.frames) {
                    val payload = frame.payload ?: continue
                    if (payload.groupId != group.id) continue
                    when (frame.event) {
                        "group_reply_delta" -> {
                            if (payload.messageId != sent.id) continue
                            val botRef = payload.botRef.orEmpty()
                            val delta = payload.delta.orEmpty()
                            if (delta.isEmpty()) continue
                            replyTexts.getOrPut(botRef) { StringBuilder() }.append(delta)
                            if (options.outputMode == CliOutputMode.JSON) {
                                CliJson.printElement(
                                    out,
                                    buildJsonObject {
                                        put("type", "group_reply_delta")
                                        put("groupId", group.id)
                                        put("messageId", sent.id)
                                        put("botRef", botRef)
                                        put("delta", delta)
                                    },
                                )
                            }
                        }
                        "group_reply_updated" -> {
                            if (payload.messageId != sent.id) continue
                            val rawReply = payload.payload ?: continue
                            val reply = runCatching {
                                CliJson.codec.decodeFromString(GroupReplyDto.serializer(), rawReply)
                            }.getOrNull() ?: continue
                            expectedBots.add(reply.botRef)
                            val st = reply.status.lowercase()
                            replyStates[reply.botRef] = st

                            if (st == "waiting_question" && reply.pendingQuestion != null) {
                                val reqId = reply.pendingQuestion.requestId
                                if (handledQuestions.add(reqId)) {
                                    if (options.outputMode == CliOutputMode.JSON) {
                                        CliJson.printElement(
                                            out,
                                            buildJsonObject {
                                                put("type", "question_requested")
                                                put("scope", "group")
                                                put("groupId", group.id)
                                                put("messageId", sent.id)
                                                put("botRef", reply.botRef)
                                                put("requestId", reqId)
                                                put("questions", CliJson.codec.encodeToJsonElement(
                                                    kotlinx.serialization.builtins.ListSerializer(
                                                        io.github.sadami3066.sora.host.server.GroupReplyUserQuestionDto.serializer(),
                                                    ),
                                                    reply.pendingQuestion.questions,
                                                ))
                                            },
                                        )
                                    } else {
                                        err.println("[question] ${reply.botName} (${reply.botRef}) requested input: requestId=$reqId")
                                    }
                                    when (options.onQuestion) {
                                        QuestionPolicy.FAIL -> return@awaitWithOptionalTimeout CliExitCodes.QUESTION_REQUIRED
                                        QuestionPolicy.DISMISS -> runCatching {
                                            client.cancelGroupQuestion(
                                                group.id,
                                                sent.id,
                                                reqId,
                                                CancelGroupQuestionRequest(reply.botRef),
                                            )
                                        }
                                        QuestionPolicy.WAIT -> Unit
                                    }
                                }
                            }

                            if (st in terminalStatuses) {
                                emitTerminalReply(reply)
                            }

                            if (expectedBots.all { it in completedBots }) {
                                return@awaitWithOptionalTimeout if (anyError) CliExitCodes.RUNTIME_ERROR else CliExitCodes.OK
                            }
                        }
                    }
                }
                CliExitCodes.RUNTIME_ERROR
            }
            return result ?: run {
                CliJson.emitError(
                    err,
                    options.outputMode == CliOutputMode.JSON,
                    "Timed out after ${options.timeoutSeconds}s waiting for group replies",
                    code = "timeout",
                    exitCode = CliExitCodes.TIMEOUT,
                )
                CliExitCodes.TIMEOUT
            }
        }
    }

    private suspend fun collectBotOrSuperSse(
        sse: kotlinx.coroutines.channels.ReceiveChannel<io.github.sadami3066.sora.host.server.SseEventFrame>,
        client: DaemonApiClient,
        prefix: String,
        targetSessionId: String?,
        waitForNewRun: Boolean = false,
        options: TurnRunOptions,
        out: PrintStream,
        err: PrintStream,
    ): Int {
        var printedAnyText = false
        var activeRunId: String? = null
        var sawRunStarted = !waitForNewRun
        val handledQuestions = HashSet<String>()
        val isJson = options.outputMode == CliOutputMode.JSON
        val isSuper = prefix == "super_"

        for (frame in sse) {
            val payload = frame.payload ?: continue
            val event = frame.event

            if (isSuper && event == "dispatch_progress") {
                if (isJson) {
                    CliJson.printElement(
                        out,
                        buildJsonObject {
                            put("type", "dispatch_progress")
                            payload.botRef?.let { put("botRef", it) }
                            payload.dispatchId?.let { put("dispatchId", it) }
                            payload.status?.let { put("status", it) }
                            payload.text?.let { put("text", it) }
                        },
                    )
                } else if (!payload.text.isNullOrBlank()) {
                    err.println("[dispatch:${payload.botRef.orEmpty()}] ${payload.status.orEmpty()} ${payload.text}")
                }
                continue
            }

            if (isSuper && event == "dispatch_question" && payload.status == "requested") {
                val reqId = payload.text.orEmpty()
                val botRef = payload.botRef.orEmpty()
                if (reqId.isNotEmpty() && handledQuestions.add("bot:$reqId")) {
                    val q = runCatching {
                        client.getSuperState().pendingBotQuestions.firstOrNull { it.requestId == reqId }
                    }.getOrNull()
                    if (isJson) {
                        CliJson.printElement(
                            out,
                            buildJsonObject {
                                put("type", "question_requested")
                                put("scope", "super_bot")
                                put("botRef", botRef)
                                put("requestId", reqId)
                                if (q != null) {
                                    put("questions", CliJson.codec.encodeToJsonElement(
                                        kotlinx.serialization.builtins.ListSerializer(
                                            io.github.sadami3066.sora.host.server.UserQuestionDto.serializer(),
                                        ),
                                        q.questions,
                                    ))
                                }
                            },
                        )
                    } else {
                        err.println("[question] dispatched bot $botRef requires input: requestId=$reqId")
                    }
                    when (options.onQuestion) {
                        QuestionPolicy.FAIL -> return CliExitCodes.QUESTION_REQUIRED
                        QuestionPolicy.DISMISS -> runCatching { client.dismissSuperBotQuestion(botRef, reqId) }
                        QuestionPolicy.WAIT -> Unit
                    }
                }
                continue
            }

            if (event == "questions_changed") {
                if (isSuper) {
                    val superQ = runCatching { client.getSuperState().pendingQuestion }.getOrNull()
                    if (superQ != null && handledQuestions.add("super:${superQ.requestId}")) {
                        emitPendingQuestion(out, err, isJson, "super", superQ)
                        when (options.onQuestion) {
                            QuestionPolicy.FAIL -> return CliExitCodes.QUESTION_REQUIRED
                            QuestionPolicy.DISMISS -> runCatching { client.dismissSuperQuestion(superQ.requestId) }
                            QuestionPolicy.WAIT -> Unit
                        }
                    }
                } else if (targetSessionId != null) {
                    val match = runCatching {
                        client.listQuestions().firstOrNull { it.sessionId == targetSessionId }
                    }.getOrNull()
                    if (match != null && handledQuestions.add("bot:${match.requestId}")) {
                        emitPendingQuestion(out, err, isJson, "bot", match)
                        when (options.onQuestion) {
                            QuestionPolicy.FAIL -> return CliExitCodes.QUESTION_REQUIRED
                            QuestionPolicy.DISMISS -> runCatching { client.dismissQuestion(match.requestId) }
                            QuestionPolicy.WAIT -> Unit
                        }
                    }
                }
                continue
            }

            if (!isSuper && targetSessionId != null && payload.sessionId != targetSessionId) {
                continue
            }

            if (event == "${prefix}run_started") {
                if (!payload.runId.isNullOrBlank()) {
                    activeRunId = payload.runId
                }
                sawRunStarted = true
                continue
            }

            val isRunScoped = event.startsWith(prefix) && event != "${prefix}run_failed"
            if (isRunScoped && !sawRunStarted) {
                continue
            }
            if (event.startsWith(prefix) &&
                activeRunId != null &&
                !payload.runId.isNullOrBlank() &&
                payload.runId != activeRunId
            ) {
                continue
            }

            when (event) {
                "${prefix}reasoning_delta" -> {
                    val text = payload.text.orEmpty()
                    if (text.isEmpty()) continue
                    if (isJson) {
                        CliJson.printElement(
                            out,
                            buildJsonObject {
                                put("type", "thinking_delta")
                                payload.runId?.let { put("runId", it) }
                                put("text", text)
                            },
                        )
                    } else if (options.showThinking) {
                        err.print(text)
                        err.flush()
                    }
                }

                "${prefix}text_delta" -> {
                    val text = payload.text.orEmpty()
                    if (text.isEmpty()) continue
                    printedAnyText = true
                    if (isJson) {
                        CliJson.printElement(
                            out,
                            buildJsonObject {
                                put("type", "assistant_delta")
                                payload.runId?.let { put("runId", it) }
                                put("text", text)
                            },
                        )
                    } else {
                        out.print(text)
                        out.flush()
                    }
                }

                "${prefix}tool_started" -> {
                    if (isJson) {
                        CliJson.printElement(
                            out,
                            buildJsonObject {
                                put("type", "tool_start")
                                payload.runId?.let { put("runId", it) }
                                payload.callId?.let { put("callId", it) }
                                put("name", payload.toolName.orEmpty())
                                payload.arguments?.let { args ->
                                    put("arguments", buildJsonObject {
                                        args.forEach { (k, v) -> put(k, v) }
                                    })
                                }
                            },
                        )
                    } else {
                        val desc = payload.arguments?.get("description")?.takeIf { it.isNotBlank() }
                        val name = payload.toolName.orEmpty()
                        err.println(if (desc != null) "[tool] $name: $desc" else "[tool] $name")
                    }
                }

                "${prefix}tool_finished" -> {
                    if (isJson) {
                        CliJson.printElement(
                            out,
                            buildJsonObject {
                                put("type", "tool_end")
                                payload.runId?.let { put("runId", it) }
                                payload.callId?.let { put("callId", it) }
                                put("name", payload.toolName.orEmpty())
                                put("isError", payload.isError == true)
                                payload.durationMs?.let { put("durationMs", it) }
                                put("output", payload.output.orEmpty())
                            },
                        )
                    } else if (payload.isError == true) {
                        val firstLine = payload.output.orEmpty().lineSequence().firstOrNull().orEmpty()
                        err.println("[tool error] ${payload.toolName.orEmpty()}: $firstLine")
                    }
                }

                "${prefix}custom_card" -> {
                    if (isJson) {
                        CliJson.printElement(
                            out,
                            buildJsonObject {
                                put("type", "custom_card")
                                payload.customType?.let { put("customType", it) }
                                payload.text?.let { put("text", it) }
                                payload.payload?.let { put("payload", it) }
                            },
                        )
                    }
                }

                "${prefix}usage_changed" -> {
                    val u = payload.usage
                    if (isJson && u != null) {
                        CliJson.printElement(
                            out,
                            buildJsonObject {
                                put("type", "usage")
                                payload.sessionId?.let { put("sessionId", it) }
                                put("inputTokens", u.inputTokens)
                                put("outputTokens", u.outputTokens)
                                put("contextTokens", u.contextTokens)
                                put("contextWindow", u.contextWindow)
                                put("cost", u.cost)
                            },
                        )
                    }
                }

                "${prefix}notice", "${prefix}capabilities_changed" -> {
                    if (isJson && !payload.text.isNullOrBlank()) {
                        CliJson.printElement(
                            out,
                            buildJsonObject {
                                put("type", if (event.endsWith("capabilities_changed")) "capabilities_changed" else "notice")
                                put("text", payload.text)
                            },
                        )
                    }
                }

                "${prefix}run_finished" -> {
                    val status = payload.status.orEmpty().ifBlank { "done" }
                    val text = payload.text.orEmpty()
                    if (isJson) {
                        CliJson.printElement(
                            out,
                            buildJsonObject {
                                put("type", "turn_done")
                                payload.runId?.let { put("runId", it) }
                                put("status", status.uppercase())
                                put("text", text)
                            },
                        )
                    } else {
                        if (!printedAnyText && text.isNotBlank()) {
                            out.println(text)
                        } else if (printedAnyText) {
                            out.println()
                        }
                        out.flush()
                    }
                    return if (status.equals("done", ignoreCase = true)) CliExitCodes.OK else CliExitCodes.RUNTIME_ERROR
                }

                "${prefix}run_failed" -> {
                    val msg = payload.text.orEmpty().ifBlank { "Run failed" }
                    if (isJson) {
                        CliJson.printElement(
                            out,
                            buildJsonObject {
                                put("type", "error")
                                payload.runId?.let { put("runId", it) }
                                put("message", msg)
                            },
                        )
                    } else {
                        err.println("Error: $msg")
                    }
                    return CliExitCodes.RUNTIME_ERROR
                }
            }
        }
        return CliExitCodes.RUNTIME_ERROR
    }

    private fun emitPendingQuestion(
        out: PrintStream,
        err: PrintStream,
        isJson: Boolean,
        scope: String,
        question: PendingQuestionDto,
    ) {
        if (isJson) {
            CliJson.printElement(
                out,
                buildJsonObject {
                    put("type", "question_requested")
                    put("scope", scope)
                    put("requestId", question.requestId)
                    put("sessionId", question.sessionId)
                    put("questions", CliJson.codec.encodeToJsonElement(
                        kotlinx.serialization.builtins.ListSerializer(
                            io.github.sadami3066.sora.host.server.UserQuestionDto.serializer(),
                        ),
                        question.questions,
                    ))
                },
            )
        } else {
            err.println("[question] Pending confirmation ($scope): requestId=${question.requestId}")
            question.questions.forEach { q ->
                err.println("  - ${q.id}: ${q.question}")
            }
            err.println("  Answer with: sora question answer ${question.requestId} --scope $scope --answer <qId>=<label>")
        }
    }

    private fun resolveGroupMentions(
        client: DaemonApiClient,
        memberBotRefs: List<String>,
        mentions: List<String>,
    ): List<String> {
        if (mentions.isEmpty()) return emptyList()
        val bots = runCatching { client.listBots() }.getOrDefault(emptyList())
        return mentions.map { raw ->
            val clean = raw.trim().removePrefix("@")
            if (clean in memberBotRefs) return@map clean
            val suffixHit = memberBotRefs.filter { it.endsWith(":$clean") }
            if (suffixHit.size == 1) return@map suffixHit.first()
            val byName = bots.firstOrNull { b ->
                b.name.equals(clean, ignoreCase = true) && (
                    b.id in memberBotRefs ||
                        memberBotRefs.any { ref ->
                            ref.endsWith(":${b.remoteBotId ?: b.id}")
                        }
                    )
            }
            if (byName != null) {
                memberBotRefs.firstOrNull { it == byName.id || it.endsWith(":${byName.remoteBotId ?: byName.id}") }
                    ?: clean
            } else {
                clean
            }
        }.distinct()
    }

    private fun buildPromptWithAttachments(prompt: String, notes: List<String>): String {
        val parts = ArrayList<String>()
        if (notes.isNotEmpty()) parts.add(notes.joinToString("\n"))
        if (prompt.isNotBlank()) parts.add(prompt.trim())
        return parts.joinToString("\n\n")
    }

    private suspend fun <T> awaitWithOptionalTimeout(timeoutSeconds: Int, block: suspend () -> T): T? =
        if (timeoutSeconds > 0) {
            withTimeoutOrNull(timeoutSeconds.toLong() * 1_000L) { block() }
        } else {
            block()
        }
}
