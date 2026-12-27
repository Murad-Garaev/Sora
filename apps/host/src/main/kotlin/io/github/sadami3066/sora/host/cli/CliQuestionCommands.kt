package io.github.sadami3066.sora.host.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import io.github.sadami3066.sora.host.server.AnswerGroupQuestionRequest
import io.github.sadami3066.sora.host.server.AnswerQuestionRequest
import io.github.sadami3066.sora.host.server.CancelGroupQuestionRequest
import io.github.sadami3066.sora.host.server.HealthResponse
import io.github.sadami3066.sora.host.server.QuestionAnswerDto
import io.github.sadami3066.sora.host.server.UserQuestionDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
internal data class UnifiedPendingQuestionDto(
    val scope: String,
    val requestId: String,
    val sessionId: String,
    val botRef: String? = null,
    val groupId: String? = null,
    val messageId: String? = null,
    val questions: List<UserQuestionDto> = emptyList(),
)

internal class QuestionCommand : CliktCommand(name = "question") {
    override fun help(context: Context): String = "List, answer, or dismiss pending ask_user_question confirmations."

    init {
        subcommands(
            QuestionListCommand(),
            QuestionAnswerCommand(),
            QuestionDismissCommand(),
        )
    }

    override fun run() = Unit
}

private class QuestionListCommand : SoraSubcommand("list") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val items = buildList {
            client.listQuestions().forEach { q ->
                add(UnifiedPendingQuestionDto(scope = "bot", requestId = q.requestId, sessionId = q.sessionId, questions = q.questions))
            }
            val superState = runCatching { client.getSuperState() }.getOrNull()
            superState?.pendingQuestion?.let { q ->
                add(UnifiedPendingQuestionDto(scope = "super", requestId = q.requestId, sessionId = q.sessionId, questions = q.questions))
            }
            superState?.pendingBotQuestions?.forEach { q ->
                val ref = superState.activeDispatches.firstOrNull { it.pendingQuestion?.requestId == q.requestId }?.botRef
                add(
                    UnifiedPendingQuestionDto(
                        scope = "super_bot",
                        requestId = q.requestId,
                        sessionId = q.sessionId,
                        botRef = ref,
                        questions = q.questions,
                    ),
                )
            }
            val groups = runCatching { client.listGroups(refresh = false) }.getOrDefault(emptyList())
            groups.forEach { group ->
                val page = runCatching { client.listGroupMessages(group.id, limit = 20, before = null) }.getOrNull() ?: return@forEach
                page.messages.forEach { msg ->
                    msg.replies.forEach { reply ->
                        val pq = reply.pendingQuestion
                        if (reply.status.equals("waiting_question", ignoreCase = true) && pq != null) {
                            add(
                                UnifiedPendingQuestionDto(
                                    scope = "group",
                                    requestId = pq.requestId,
                                    sessionId = pq.sessionId,
                                    botRef = reply.botRef,
                                    groupId = group.id,
                                    messageId = msg.id,
                                    questions = pq.questions.map { gq ->
                                        UserQuestionDto(
                                            id = gq.id,
                                            header = gq.header,
                                            question = gq.question,
                                            options = gq.options.map { opt ->
                                                io.github.sadami3066.sora.host.server.QuestionOptionDto(
                                                    label = opt.label,
                                                    description = opt.description,
                                                )
                                            },
                                            multiSelect = gq.multiSelect,
                                        )
                                    },
                                ),
                            )
                        }
                    }
                }
            }
        }
        if (isJson) {
            CliJson.print(out(), ListSerializer(UnifiedPendingQuestionDto.serializer()), items)
        } else if (items.isEmpty()) {
            out().println("No pending questions.")
        } else {
            items.forEach { item ->
                val refStr = item.botRef?.let { " botRef=$it" }.orEmpty()
                val groupStr = item.groupId?.let { " group=$it" }.orEmpty()
                val msgStr = item.messageId?.let { " message=$it" }.orEmpty()
                out().println("[${item.scope}] requestId=${item.requestId} session=${item.sessionId}$groupStr$msgStr$refStr")
                item.questions.forEach { q ->
                    val opts = q.options.joinToString(" | ") { it.label }
                    out().println("  - ${q.id}: ${q.question}${if (opts.isNotEmpty()) " [$opts]" else ""}")
                }
            }
        }
        CliExitCodes.OK
    }
}

private class QuestionAnswerCommand : SoraSubcommand("answer") {
    private val requestId by argument("requestId", help = "Pending question request ID")
    private val scope by option("--scope", help = "bot|super|super-bot|group").default("bot")
    private val botRef by option("--bot-ref", help = "Required for super-bot and group scopes")
    private val groupId by option("--group", help = "Required for group scope")
    private val messageId by option("--message", help = "Required for group scope")
    private val answerPairs by option("--answer", help = "Selected answer as qId=label (repeatable)").multiple()
    private val customPairs by option("--custom", help = "Custom answer as qId=text (repeatable)").multiple()
    private val answersJson by option("--answers-json", help = "Raw JSON array of QuestionAnswerDto")

    override fun run() = runApi(needsRelay = scope.lowercase() != "bot") { client, _ ->
        val answers: List<QuestionAnswerDto> = if (!answersJson.isNullOrBlank()) {
            runCatching {
                CliJson.codec.decodeFromString(ListSerializer(QuestionAnswerDto.serializer()), answersJson!!)
            }.getOrElse { failUsage("Invalid --answers-json: ${it.message}") }
        } else {
            val byId = linkedMapOf<String, MutableList<String>>()
            val customs = linkedMapOf<String, String>()
            answerPairs.forEach { raw ->
                val idx = raw.indexOf('=')
                if (idx <= 0) failUsage("Invalid --answer '$raw'. Expected qId=label.")
                val qId = raw.substring(0, idx).trim()
                val label = raw.substring(idx + 1).trim()
                byId.getOrPut(qId) { mutableListOf() }.add(label)
            }
            customPairs.forEach { raw ->
                val idx = raw.indexOf('=')
                if (idx <= 0) failUsage("Invalid --custom '$raw'. Expected qId=text.")
                customs[raw.substring(0, idx).trim()] = raw.substring(idx + 1)
            }
            val ids = (byId.keys + customs.keys).distinct()
            ids.map { qId ->
                QuestionAnswerDto(
                    questionId = qId,
                    selected = byId[qId].orEmpty(),
                    custom = customs[qId],
                )
            }
        }
        if (answers.isEmpty()) {
            failUsage("Provide at least one --answer, --custom, or --answers-json.")
        }
        val res = when (scope.trim().lowercase().replace('_', '-')) {
            "bot" -> client.answerQuestion(requestId, AnswerQuestionRequest(answers))
            "super" -> client.answerSuperQuestion(requestId, AnswerQuestionRequest(answers))
            "super-bot" -> {
                val ref = botRef?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--bot-ref is required for super-bot.")
                client.answerSuperBotQuestion(ref, requestId, AnswerQuestionRequest(answers))
            }
            "group" -> {
                val g = groupId?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--group is required for group.")
                val m = messageId?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--message is required for group.")
                val ref = botRef?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--bot-ref is required for group.")
                val resolvedGroup = resolveGroupSelector(client, g)
                client.answerGroupQuestion(resolvedGroup.id, m, requestId, AnswerGroupQuestionRequest(ref, answers))
            }
            else -> failUsage("Invalid --scope '$scope'. Expected bot, super, super-bot, or group.")
        }
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Answered question $requestId.")
        CliExitCodes.OK
    }
}

private class QuestionDismissCommand : SoraSubcommand("dismiss") {
    private val requestId by argument("requestId", help = "Pending question request ID")
    private val scope by option("--scope", help = "bot|super|super-bot|group").default("bot")
    private val botRef by option("--bot-ref", help = "Required for super-bot and group scopes")
    private val groupId by option("--group", help = "Required for group scope")
    private val messageId by option("--message", help = "Required for group scope")

    override fun run() = runApi(needsRelay = scope.lowercase() != "bot") { client, _ ->
        val res = when (scope.trim().lowercase().replace('_', '-')) {
            "bot" -> client.dismissQuestion(requestId)
            "super" -> client.dismissSuperQuestion(requestId)
            "super-bot" -> {
                val ref = botRef?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--bot-ref is required for super-bot.")
                client.dismissSuperBotQuestion(ref, requestId)
            }
            "group" -> {
                val g = groupId?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--group is required for group.")
                val m = messageId?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--message is required for group.")
                val ref = botRef?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--bot-ref is required for group.")
                val resolvedGroup = resolveGroupSelector(client, g)
                client.cancelGroupQuestion(resolvedGroup.id, m, requestId, CancelGroupQuestionRequest(ref))
            }
            else -> failUsage("Invalid --scope '$scope'. Expected bot, super, super-bot, or group.")
        }
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Dismissed question $requestId.")
        CliExitCodes.OK
    }
}
