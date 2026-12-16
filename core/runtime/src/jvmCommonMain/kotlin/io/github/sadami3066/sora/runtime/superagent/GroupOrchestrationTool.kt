package io.github.sadami3066.sora.runtime.superagent

import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.ProjectGroup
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

private const val GROUP_ACTION_LIST = "list"
private const val GROUP_ACTION_SEND = "send"
private const val GROUP_ACTION_STEER = "steer"
private const val GROUP_ACTION_INSPECT = "inspect"
private const val GROUP_ACTION_STOP = "stop"
private const val GROUP_ACTION_ANSWER = "answer"
private const val GROUP_ACTION_DISMISS = "dismiss"

private const val DEFAULT_GROUP_INSPECT_TAIL = 10
private const val MAX_GROUP_INSPECT_TAIL = 30
private const val DEFAULT_GROUP_MAX_CHARS = 1500
private const val MIN_GROUP_MAX_CHARS = 100
private const val MAX_GROUP_MAX_CHARS = 8000

private val GROUP_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

private val GROUP_ACTION_ENUM = buildJsonArray {
    add(JsonPrimitive(GROUP_ACTION_LIST))
    add(JsonPrimitive(GROUP_ACTION_SEND))
    add(JsonPrimitive(GROUP_ACTION_STEER))
    add(JsonPrimitive(GROUP_ACTION_INSPECT))
    add(JsonPrimitive(GROUP_ACTION_STOP))
    add(JsonPrimitive(GROUP_ACTION_ANSWER))
    add(JsonPrimitive(GROUP_ACTION_DISMISS))
}

private val groupToolParameters: JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("action") {
            put("type", "string")
            put("enum", GROUP_ACTION_ENUM)
            put("description", "list, send, steer, inspect, stop, answer, or dismiss")
        }
        putJsonObject("group") {
            put("type", "string")
            put("description", "Target team (group) id or display name from <available_groups>")
        }
        putJsonObject("message") {
            put("type", "string")
            put("description", "Task or steering message to post to the team (action=send|steer)")
        }
        putJsonObject("mentions") {
            put("type", "array")
            putJsonObject("items") { put("type", "string") }
            put("description", "Optional subset of member bot refs/names/ids to address on send or steer; omit to broadcast to all members")
        }
        putJsonObject("member") {
            put("type", "string")
            put("description", "Target team member bot ref/name/id (required for answer/dismiss; optional filter for stop)")
        }
        putJsonObject("messageId") {
            put("type", "string")
            put("description", "Team message id from inspect or [Group update] (required for answer/dismiss)")
        }
        putJsonObject("requestId") {
            put("type", "string")
            put("description", "Pending ask_user_question requestId from inspect or [Group update] (required for answer/dismiss)")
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
            put("description", "Answers to the member bot's pending ask_user_question when action=answer")
        }
        putJsonObject("attachments") {
            put("type", "array")
            putJsonObject("items") { put("type", "string") }
            put("description", "Optional local file paths or bot-artifact:// URIs to attach on send or steer")
        }
        putJsonObject("tail") {
            put("type", "integer")
            put("minimum", 1)
            put("maximum", MAX_GROUP_INSPECT_TAIL)
            put("default", DEFAULT_GROUP_INSPECT_TAIL)
            put("description", "How many recent group messages to return on inspect (default 10)")
        }
        putJsonObject("maxChars") {
            put("type", "integer")
            put("minimum", MIN_GROUP_MAX_CHARS)
            put("maximum", MAX_GROUP_MAX_CHARS)
            put("default", DEFAULT_GROUP_MAX_CHARS)
            put("description", "Maximum characters per message preview on inspect (default $DEFAULT_GROUP_MAX_CHARS, max $MAX_GROUP_MAX_CHARS)")
        }
    }
    put("required", buildJsonArray { add(JsonPrimitive("action")) })
    put("additionalProperties", false)
}

fun groupOrchestrationTool(
    gateway: GroupSuperGateway,
    blueprintsProvider: () -> List<BotBlueprint> = { emptyList() },
    selfDeviceIdProvider: () -> String = { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID },
): CodingTool = CodingTool(
    name = "group",
    description =
        "Coordinate multi-bot teams (groups) listed in <available_groups>: list teams and member bots (action=list), send or steer tasks (broadcast or @mentions), inspect recent messages, stages, questions & cards (action=inspect), stop active turns (action=stop), or answer/dismiss member questions (action=answer|dismiss).",
    parameters = groupToolParameters,
    label = "Team dispatch",
    promptGuidelines = listOf(
        "Use group(action=list) to inspect available teams, working directories, and member statuses before dispatching work.",
        "Use group(action=steer) to guide active turns in a team, group(action=stop) with optional member to halt turns, and group(action=answer|dismiss) when a member asks a pending question.",
    ),
    execute = { _, arguments, signal, _ ->
        signal?.throwIfAborted()
        groupToolResult {
            val action = arguments.requiredGroupString("action").lowercase(Locale.ROOT)
            when (action) {
                GROUP_ACTION_LIST -> {
                    val query = arguments.optionalGroupString("group")
                    val all = gateway.currentGroups()
                    val groups = if (query == null) {
                        all
                    } else {
                        listOfNotNull(findGroupByQuery(all, query))
                    }
                    textResult(formatGroupList(groups, blueprintsProvider(), selfDeviceIdProvider()))
                }

                GROUP_ACTION_SEND, GROUP_ACTION_STEER -> {
                    val groupQuery = arguments.requiredGroupString("group")
                    val message = arguments.optionalGroupString("message").orEmpty()
                    val attachments = arguments.optionalGroupStringList("attachments")
                    if (message.isEmpty() && attachments.isEmpty()) {
                        throw IllegalArgumentException("$action requires a non-empty 'message' or 'attachments'")
                    }
                    val groups = gateway.currentGroups()
                    val group = findGroupByQuery(groups, groupQuery)
                        ?: throw IllegalArgumentException("Team '$groupQuery' was not found.")
                    if (!group.enabledInSuper) {
                        throw IllegalStateException(
                            "Team '${group.name}' (${group.id}) is disabled for Sora dispatch. Enable it in Sora Team or Team Settings.",
                        )
                    }
                    if (group.memberBotRefs.isEmpty()) {
                        throw IllegalStateException("Team '${group.name}' (${group.id}) has no member bots.")
                    }
                    val mentions = arguments.optionalGroupStringList("mentions")
                    val result = if (action == GROUP_ACTION_STEER) {
                        gateway.steerGroup(
                            groupQuery = group.id,
                            message = message,
                            mentionBotQueries = mentions,
                            attachmentPaths = attachments,
                        )
                    } else {
                        gateway.sendToGroup(
                            groupQuery = group.id,
                            message = message,
                            mentionBotQueries = mentions,
                            attachmentPaths = attachments,
                        )
                    }
                    val targetDesc = if (result.isBroadcast) {
                        "broadcast to all ${result.targetBotRefs.size} members"
                    } else {
                        "targeted ${result.targetBotRefs.joinToString(", ")}"
                    }
                    val verb = if (action == GROUP_ACTION_STEER) "Steered" else "Dispatched to"
                    textResult(
                        "$verb team '${result.group.name}' (${result.group.id}) | messageId=${result.messageId} | $targetDesc. " +
                            "Replies arrive asynchronously; use group(action=inspect, group=\"${result.group.id}\") to read team progress and outputs.",
                    )
                }

                GROUP_ACTION_INSPECT -> {
                    val groupQuery = arguments.requiredGroupString("group")
                    val tail = (arguments.groupIntArg("tail") ?: DEFAULT_GROUP_INSPECT_TAIL)
                        .coerceIn(1, MAX_GROUP_INSPECT_TAIL)
                    val maxChars = (arguments.groupIntArg("maxChars") ?: DEFAULT_GROUP_MAX_CHARS)
                        .coerceIn(MIN_GROUP_MAX_CHARS, MAX_GROUP_MAX_CHARS)
                    val result = gateway.inspectGroup(groupQuery, tail)
                    textResult(formatGroupInspect(result, maxChars))
                }

                GROUP_ACTION_STOP -> {
                    val groupQuery = arguments.requiredGroupString("group")
                    val member = arguments.optionalGroupString("member")
                    val stopped = gateway.stopGroup(groupQuery, member)
                    val scopeLabel = if (member != null) "member '$member' in team '$groupQuery'" else "team '$groupQuery'"
                    textResult("Stopped $stopped active/queued turn(s) in $scopeLabel.")
                }

                GROUP_ACTION_ANSWER -> {
                    val groupQuery = arguments.requiredGroupString("group")
                    val messageId = arguments.requiredGroupString("messageId")
                    val member = arguments.requiredGroupString("member")
                    val requestId = arguments.requiredGroupString("requestId")
                    val answers = arguments.parseGroupAnswers()
                    gateway.answerGroupQuestion(groupQuery, messageId, member, requestId, answers)
                    textResult("Submitted answer for member '$member' in team '$groupQuery' (requestId=$requestId).")
                }

                GROUP_ACTION_DISMISS -> {
                    val groupQuery = arguments.requiredGroupString("group")
                    val messageId = arguments.requiredGroupString("messageId")
                    val member = arguments.requiredGroupString("member")
                    val requestId = arguments.requiredGroupString("requestId")
                    gateway.dismissGroupQuestion(groupQuery, messageId, member, requestId)
                    textResult("Dismissed question for member '$member' in team '$groupQuery' (requestId=$requestId).")
                }

                else -> throw IllegalArgumentException("Unsupported action '$action' for group tool")
            }
        }
    },
)

private inline fun groupToolResult(block: () -> AgentToolResult): AgentToolResult = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (aborted: RequestAbortedException) {
    throw aborted
} catch (err: Exception) {
    textResult(
        buildJsonObject {
            put("ok", false)
            put("error", err.message ?: "Group dispatch failed")
        }.toString(),
        isError = true,
    )
}

private fun formatGroupList(
    groups: List<ProjectGroup>,
    blueprints: List<BotBlueprint>,
    selfDeviceId: String,
): String {
    val enabled = groups.filter { it.enabledInSuper }
    if (enabled.isEmpty()) {
        val disabledCount = groups.count { !it.enabledInSuper }
        return if (disabledCount > 0) {
            "No teams are enabled for Sora dispatch ($disabledCount disabled in Sora Team)."
        } else {
            "No teams exist yet."
        }
    }
    val botsByRef = blueprints.associateBy { it.ref }
    return buildString {
        append("Enabled Teams (${enabled.size}):\n")
        enabled.forEach { grp ->
            append("\n- ").append(grp.name).append(" | id=").append(grp.id)
            grp.workingDir?.let { wd ->
                append(" | cwd=").append(wd.path).append(" (device=").append(wd.deviceId).append(")")
            }
            if (grp.projectBrief.isNotBlank()) {
                append("\n  brief: ").append(grp.projectBrief.trim().take(240))
            }
            append("\n  members (${grp.memberBotRefs.size}): ")
            if (grp.memberBotRefs.isEmpty()) {
                append("none")
            } else {
                append(
                    grp.memberBotRefs.joinToString("; ") { ref ->
                        val canonical = SuperRuntime.toCanonicalBotRef(ref, selfDeviceId)
                        val bp = botsByRef[ref] ?: botsByRef[canonical]
                        if (bp != null) {
                            "${bp.name} [$ref, ${if (bp.online) "online" else "offline"}${if (bp.busy) ", busy" else ""}]"
                        } else {
                            ref
                        }
                    },
                )
            }
        }
    }.trimEnd()
}

private fun formatGroupInspect(
    result: GroupSuperInspectResult,
    maxChars: Int = DEFAULT_GROUP_MAX_CHARS,
): String = buildString {
    val grp = result.group
    append("Team: ").append(grp.name).append(" (").append(grp.id).append(")")
    append(" | enabled=").append(if (grp.enabledInSuper) "yes" else "no")
    grp.workingDir?.let { wd ->
        append(" | cwd=").append(wd.path).append(" (").append(wd.deviceId).append(")")
    }
    append('\n')
    if (result.recentMessages.isEmpty()) {
        append("\n(No messages in this team yet.)")
        return@buildString
    }
    append("\nRecent messages (${result.recentMessages.size}):\n")
    result.recentMessages.forEach { msg ->
        val ts = if (msg.createdAt > 0L) " [${GROUP_TIME_FORMATTER.format(Instant.ofEpochMilli(msg.createdAt))}]" else ""
        val scopeLabel = if (msg.isBroadcast) "broadcast" else msg.targetBotRefs.joinToString(",")
        append("\n[user | messageId=").append(msg.id).append("$ts | $scopeLabel] ")
            .append(truncateGroupText(msg.text.trim(), maxChars)).append('\n')
        msg.replies.forEach { reply ->
            val rStatus = reply.status.wireValue()
            val stageSuffix = reply.stage?.trim()?.takeIf { it.isNotEmpty() }?.let { " | stage=$it" }.orEmpty()
            val rawBody = reply.text.trim()
            append("  - ").append(reply.botName).append(" (").append(reply.botRef).append(") [")
                .append(rStatus).append(stageSuffix).append(']')
            if (rawBody.isNotEmpty()) {
                append(": ").append(truncateGroupText(rawBody, maxChars))
            } else if (!reply.error.isNullOrBlank()) {
                append(": error=").append(reply.error?.take(180))
            }
            append('\n')
            reply.pendingQuestion?.let { pq ->
                val qSummary = pq.questions.joinToString("; ") { q ->
                    val opts = if (q.options.isNotEmpty()) {
                        " options=[${q.options.joinToString(", ") { o -> o.label }}]"
                    } else {
                        ""
                    }
                    "id=${q.id}: ${q.question}$opts"
                }
                append("    pending_question (requestId=").append(pq.requestId).append("): ").append(qSummary).append('\n')
            }
            if (reply.cards.isNotEmpty()) {
                val titles = reply.cards.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                        ?: (obj["toolName"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                }
                append("    cards (${reply.cards.size})")
                if (titles.isNotEmpty()) append(": ").append(titles.joinToString(", "))
                append('\n')
            }
        }
    }
}.trimEnd()

private fun truncateGroupText(text: String, maxChars: Int): String =
    if (text.length <= maxChars) text else "${text.take(maxChars)}... [truncated, total ${text.length} chars]"

private fun JsonObject.requiredGroupString(name: String): String =
    optionalGroupString(name) ?: throw IllegalArgumentException("Missing required argument: $name")

private fun JsonObject.optionalGroupString(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.groupIntArg(name: String): Int? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

private fun JsonObject.optionalGroupStringList(name: String): List<String> =
    (this[name] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }

private fun JsonObject.parseGroupAnswers(): List<QuestionAnswer> {
    val arr = this["answers"] as? JsonArray ?: throw IllegalArgumentException("Missing required argument: answers")
    return arr.mapIndexed { index, element ->
        val obj = element as? JsonObject ?: throw IllegalArgumentException("answers[$index] must be an object")
        val questionId = obj.optionalGroupString("questionId")
            ?: throw IllegalArgumentException("answers[$index].questionId is required")
        val selected = (obj["selected"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
        val custom = obj.optionalGroupString("custom")
        val skipped = (obj["skipped"] as? JsonPrimitive)?.booleanOrNull ?: false
        QuestionAnswer(
            questionId = questionId,
            selected = selected,
            custom = custom,
            skipped = skipped,
        )
    }
}
