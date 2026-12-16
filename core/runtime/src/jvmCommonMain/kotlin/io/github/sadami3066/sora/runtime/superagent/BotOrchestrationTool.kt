package io.github.sadami3066.sora.runtime.superagent

import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.RequestAbortedException
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.textResult
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

interface BotOrchestrationGateway {
    fun selfDeviceId(): String = SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
    fun isDeviceOnline(deviceId: String): Boolean = true
    suspend fun listBots(query: String? = null): List<BotBlueprint> = emptyList()
    suspend fun listActiveDispatches(): List<BotDispatchRecord> = emptyList()
    suspend fun sendToBot(
        botQuery: String,
        message: String,
        attachmentPaths: List<String> = emptyList(),
    ): BotDispatchRecord
    suspend fun steerBot(botQuery: String, message: String): BotDispatchRecord?
    suspend fun stopBot(botQuery: String)
    suspend fun inspectBot(botQuery: String, tail: Int = 30): BotInspectResult
    suspend fun compactBot(botQuery: String)
    suspend fun answerBotQuestion(
        botQuery: String,
        requestId: String,
        answers: List<QuestionAnswer>,
    )
    suspend fun dismissBotQuestion(
        botQuery: String,
        requestId: String,
    )
}

private const val BOT_ACTION_LIST = "list"
private const val BOT_ACTION_SEND = "send"
private const val BOT_ACTION_STEER = "steer"
private const val BOT_ACTION_STOP = "stop"
private const val BOT_ACTION_INSPECT = "inspect"
private const val BOT_ACTION_COMPACT = "compact"
private const val BOT_ACTION_ANSWER = "answer"
private const val BOT_ACTION_DISMISS = "dismiss"

private const val DEFAULT_INSPECT_TAIL = 30
private const val MAX_INSPECT_TAIL = 200
private const val DEFAULT_INSPECT_MAX_CHARS = 1500
private const val MIN_INSPECT_MAX_CHARS = 100
private const val MAX_INSPECT_MAX_CHARS = 8000
private const val MAX_TOOL_ARGS_PREVIEW = 180

private val ISO_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

private val BOT_ACTION_ENUM = buildJsonArray {
    add(JsonPrimitive(BOT_ACTION_LIST))
    add(JsonPrimitive(BOT_ACTION_SEND))
    add(JsonPrimitive(BOT_ACTION_STEER))
    add(JsonPrimitive(BOT_ACTION_STOP))
    add(JsonPrimitive(BOT_ACTION_INSPECT))
    add(JsonPrimitive(BOT_ACTION_COMPACT))
    add(JsonPrimitive(BOT_ACTION_ANSWER))
    add(JsonPrimitive(BOT_ACTION_DISMISS))
}

private val botToolParameters: JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("action") {
            put("type", "string")
            put("enum", BOT_ACTION_ENUM)
            put("description", "list, send, steer, stop, inspect, compact, answer, or dismiss")
        }
        putJsonObject("bot") {
            put("type", "string")
            put("description", "Target bot ref (e.g. bot:<deviceId>:<botId>), id, or display name from <available_bots>")
        }
        putJsonObject("message") {
            put("type", "string")
            put("description", "Instruction for send or steer")
        }
        putJsonObject("attachments") {
            put("type", "array")
            putJsonObject("items") { put("type", "string") }
            put("description", "Optional local file paths or bot-artifact:// URIs to forward to the Bot on send")
        }
        putJsonObject("tail") {
            put("type", "integer")
            put("minimum", 1)
            put("maximum", MAX_INSPECT_TAIL)
            put("default", DEFAULT_INSPECT_TAIL)
            put("description", "How many recent conversation messages to return on inspect (default 30)")
        }
        putJsonObject("maxChars") {
            put("type", "integer")
            put("minimum", MIN_INSPECT_MAX_CHARS)
            put("maximum", MAX_INSPECT_MAX_CHARS)
            put("default", DEFAULT_INSPECT_MAX_CHARS)
            put("description", "Maximum characters per message preview on inspect (default $DEFAULT_INSPECT_MAX_CHARS, max $MAX_INSPECT_MAX_CHARS)")
        }
        putJsonObject("requestId") {
            put("type", "string")
            put("description", "Pending ask_user_question requestId from [Bot waiting-input timeout] on answer/dismiss")
        }
        putJsonObject("answers") {
            put("type", "array")
            putJsonObject("items") {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("questionId") { put("type", "string") }
                    putJsonObject("selected") {
                        put("type", "array")
                        putJsonObject("items") { put("type", "string") }
                    }
                    putJsonObject("custom") { put("type", "string") }
                    putJsonObject("skipped") { put("type", "boolean") }
                }
                put("required", buildJsonArray { add(JsonPrimitive("questionId")) })
            }
            put("description", "Answers to the Bot's pending ask_user_question when action=answer")
        }
    }
    put("required", buildJsonArray { add(JsonPrimitive("action")) })
}

internal val BOT_TOOL_GUIDELINES: List<String> = listOf(
    "Use bot(action=list) to inspect available Bots across devices, their online status, and whether they are currently busy.",
    "Use bot(action=send, bot=..., message=..., attachments=...) to dispatch a task directly to a Bot's single conversation. If the Bot is idle it starts immediately; if busy it queues cleanly. You will receive a [Bot update] when the turn completes.",
    "Use bot(action=steer) to guide an in-progress Bot turn, bot(action=stop) to abort it, bot(action=inspect) to check its recent conversation, and bot(action=compact) to free context.",
    "When a Bot asks the user a question via ask_user_question, the user can reply in either Sora or the Bot's own chat. Only call bot(action=answer|dismiss) after receiving a [Bot waiting-input timeout] notice.",
)

fun botOrchestrationTool(gateway: BotOrchestrationGateway): CodingTool = CodingTool(
    name = "bot",
    description = "Discover Bots (action=list), inspect recent conversations (action=inspect), and dispatch/steer/stop/compact/answer tasks across devices.",
    parameters = botToolParameters,
    label = "bot",
    promptGuidelines = BOT_TOOL_GUIDELINES,
    execute = { _, args, signal, _ ->
        signal?.throwIfAborted()
        botToolResult {
            when (val action = args.requiredArgString("action").lowercase(Locale.ROOT)) {
                BOT_ACTION_LIST -> {
                    val query = args.optionalArgString("bot")
                    val bots = gateway.listBots(query)
                    val dispatches = gateway.listActiveDispatches()
                    textResult(formatBotList(bots, dispatches, gateway.selfDeviceId()))
                }

                BOT_ACTION_SEND -> {
                    val bot = args.requiredArgString("bot")
                    val message = args.optionalArgString("message").orEmpty()
                    val attachments = args.optionalStringList("attachments")
                    require(message.isNotBlank() || attachments.isNotEmpty()) {
                        "message or attachments must not be empty"
                    }
                    val record = gateway.sendToBot(bot, message, attachments)
                    val verb = if (record.status.name == "QUEUED") "queued" else "started"
                    textResult(
                        "Dispatched task ($verb) to ${record.botName} (${record.botRef}) [dispatchId=${record.dispatchId}]. " +
                            "You will receive a [Bot update] when the Bot completes this turn.",
                    )
                }

                BOT_ACTION_STEER -> {
                    val bot = args.requiredArgString("bot")
                    val message = args.requiredArgString("message")
                    val record = gateway.steerBot(bot, message)
                    textResult(
                        if (record != null) {
                            "Steered ${record.botName} (${record.botRef}) [dispatchId=${record.dispatchId}]."
                        } else {
                            "Steered Bot '$bot'."
                        },
                    )
                }

                BOT_ACTION_STOP -> {
                    val bot = args.requiredArgString("bot")
                    gateway.stopBot(bot)
                    textResult("Stopped active turn on Bot '$bot'.")
                }

                BOT_ACTION_INSPECT -> {
                    val bot = args.requiredArgString("bot")
                    val tail = (args.intArg("tail") ?: DEFAULT_INSPECT_TAIL).coerceIn(1, MAX_INSPECT_TAIL)
                    val maxChars = (args.intArg("maxChars") ?: DEFAULT_INSPECT_MAX_CHARS)
                        .coerceIn(MIN_INSPECT_MAX_CHARS, MAX_INSPECT_MAX_CHARS)
                    val result = gateway.inspectBot(bot, tail)
                    textResult(formatInspectResult(result, maxChars))
                }

                BOT_ACTION_COMPACT -> {
                    val bot = args.requiredArgString("bot")
                    gateway.compactBot(bot)
                    textResult("Compacted conversation for Bot '$bot'.")
                }

                BOT_ACTION_ANSWER -> {
                    val bot = args.requiredArgString("bot")
                    val requestId = args.requiredArgString("requestId")
                    val answers = args.parseAnswers()
                    gateway.answerBotQuestion(bot, requestId, answers)
                    textResult("Submitted answer for Bot '$bot' request $requestId.")
                }

                BOT_ACTION_DISMISS -> {
                    val bot = args.requiredArgString("bot")
                    val requestId = args.requiredArgString("requestId")
                    gateway.dismissBotQuestion(bot, requestId)
                    textResult("Dismissed question request $requestId for Bot '$bot'.")
                }

                else -> throw IllegalArgumentException("Unsupported bot action: $action")
            }
        }
    },
)

private inline fun botToolResult(block: () -> AgentToolResult): AgentToolResult = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (aborted: RequestAbortedException) {
    throw aborted
} catch (err: Exception) {
    textResult(
        buildJsonObject {
            put("ok", false)
            put("error", err.message ?: "Bot dispatch failed")
        }.toString(),
        isError = true,
    )
}

private fun formatBotList(
    bots: List<BotBlueprint>,
    dispatches: List<BotDispatchRecord>,
    selfDeviceId: String,
): String {
    val enabled = bots.filter { it.enabledInSuper }
    if (enabled.isEmpty()) {
        return "No Bots are enabled for Sora dispatch."
    }
    val dispatchesByRef = dispatches.groupBy { it.botRef }
    return buildString {
        append("Available Bots (${enabled.size}):\n")
        enabled.forEach { bot ->
            val devLabel = if (bot.isOnDevice(selfDeviceId)) "${bot.deviceName} (host)" else bot.deviceName.ifBlank { bot.deviceId }
            val botDispatches = dispatchesByRef[bot.ref].orEmpty()
            val dispatch = botDispatches.firstOrNull { it.status.name != "QUEUED" } ?: botDispatches.firstOrNull()
            val extraQueued = (botDispatches.size - 1).coerceAtLeast(0)
            val queuedSuffix = if (extraQueued > 0) " (+$extraQueued queued)" else ""
            val state = when {
                !bot.online -> "offline"
                dispatch != null -> "${dispatch.status.name.lowercase(Locale.ROOT)} (dispatchId=${dispatch.dispatchId})$queuedSuffix"
                bot.busy -> "busy (user chat)"
                else -> "idle"
            }
            append("\n- ").append(bot.name).append(" | ref=").append(bot.ref)
                .append(" | device=").append(devLabel)
                .append(" | status=").append(state)
            if (bot.intro.isNotBlank()) {
                append("\n  intro: ").append(bot.intro)
            }
            dispatch?.activeStepText?.takeIf { it.isNotBlank() }?.let { step ->
                append("\n  active_step: ").append(step)
            }
            dispatch?.pendingQuestion?.let { q ->
                append("\n  pending_question: ").append(q.requestId)
            }
        }
    }
}

private fun formatInspectResult(result: BotInspectResult, maxChars: Int = DEFAULT_INSPECT_MAX_CHARS): String = buildString {
    append("Bot: ").append(result.botName).append(" (").append(result.botRef).append(")\n")
    append("Busy: ").append(if (result.busy) "yes" else "no")
    result.activeStepText?.takeIf { it.isNotBlank() }?.let { append(" | step=").append(it) }
    append('\n')
    result.activeDispatch?.let { d ->
        append("Active dispatch: ").append(d.dispatchId).append(" (").append(d.status.name.lowercase(Locale.ROOT)).append(")\n")
    }
    result.pendingQuestion?.let { q ->
        append("Pending question (${q.requestId}): ")
        append(q.questions.joinToString("; ") { it.question }).append('\n')
    }
    result.usage?.let { usage ->
        append("Context usage: ").append(usage.contextTokens).append('/').append(usage.contextWindow).append('\n')
    }
    if (result.historyMessages.isNotEmpty()) {
        append("\nRecent messages (${result.historyMessages.size}):\n")
        result.historyMessages.forEach { msg ->
            val role = msg.role.name.lowercase(Locale.ROOT)
            val ts = if (msg.startedAt > 0L) " [${ISO_TIME_FORMATTER.format(Instant.ofEpochMilli(msg.startedAt))}]" else ""
            val rawText = msg.text.trim()
            if (rawText.isNotEmpty()) {
                val body = truncateWithLengthNotice(rawText, maxChars)
                append("[$role$ts] ").append(body).append('\n')
            } else if (msg.steps.isNotEmpty()) {
                append("[$role$ts] (${msg.steps.size} steps)\n")
            }
        }
    } else {
        append("\n(No conversation messages yet.)\n")
    }
}.trimEnd()

private fun truncateWithLengthNotice(text: String, maxChars: Int): String =
    if (text.length <= maxChars) text else "${text.take(maxChars)}... [truncated, total ${text.length} chars]"

private fun JsonObject.requiredArgString(name: String): String =
    optionalArgString(name) ?: throw IllegalArgumentException("Missing required argument: $name")

private fun JsonObject.optionalArgString(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.intArg(name: String): Int? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

private fun JsonObject.optionalStringList(name: String): List<String> =
    (this[name] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }

private fun JsonObject.parseAnswers(): List<QuestionAnswer> {
    val arr = this["answers"] as? JsonArray ?: throw IllegalArgumentException("Missing required argument: answers")
    return arr.mapIndexed { index, element ->
        val obj = element as? JsonObject ?: throw IllegalArgumentException("answers[$index] must be an object")
        val questionId = obj.optionalArgString("questionId")
            ?: throw IllegalArgumentException("answers[$index].questionId is required")
        val selected = (obj["selected"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
        val custom = obj.optionalArgString("custom")
        val skipped = (obj["skipped"] as? JsonPrimitive)?.booleanOrNull ?: false
        QuestionAnswer(
            questionId = questionId,
            selected = selected,
            custom = custom,
            skipped = skipped,
        )
    }
}
