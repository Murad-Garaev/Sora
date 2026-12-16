package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.ai.RequestAbortedException
import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.textResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private val GOAL_ACTION_VALUES = buildJsonArray {
    add(JsonPrimitive("get"))
    add(JsonPrimitive("create"))
    add(JsonPrimitive("edit"))
    add(JsonPrimitive("pause"))
    add(JsonPrimitive("resume"))
    add(JsonPrimitive("complete"))
    add(JsonPrimitive("blocked"))
}

private val goalParameters: JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("action") {
            put("type", "string")
            put("enum", GOAL_ACTION_VALUES)
            put("description", "get, create, edit, pause, resume, complete or blocked")
        }
        putJsonObject("goalId") {
            put("type", "string")
            put("description", "Id of the current goal from goal(action=get); required for edit, pause, resume, complete, and blocked")
        }
        putJsonObject("revision") {
            put("type", "integer")
            put("description", "Current goal revision from goal(action=get); required for edit, pause, resume, complete, and blocked")
        }
        putJsonObject("objective") {
            put("type", "string")
            put("description", "Concrete objective, required for create and optional for edit")
        }
        putJsonObject("maxRounds") {
            put("type", "integer")
            put("description", "Optional maximum goal rounds, 1-100; defaults to 20")
        }
        putJsonObject("extraRounds") {
            put("type", "integer")
            put("description", "Optional extra rounds to add when resuming a round-limited goal (1-100)")
        }
        putJsonObject("blockedReason") {
            put("type", "string")
            put("description", "Concrete blocker description, required for action=blocked")
        }
        putJsonObject("summary") {
            put("type", "string")
            put("description", "Optional concise completion summary for action=complete")
        }
    }
    put("required", buildJsonArray { add(JsonPrimitive("action")) })
}

private val GOAL_TOOL_GUIDELINES = listOf(
    "Only create, edit, pause, or resume a goal when the user directly asks for it.",
    "During an active goal, call goal(action=complete) as soon as the objective is genuinely achieved, or goal(action=blocked) with a concrete blocker reason when an external dependency prevents progress.",
    "Always pass the exact goalId and revision returned by goal(action=get) or the <active_goal> section.",
)

fun goalTools(
    binding: SessionBinding,
    service: GoalService,
    runningJobsCount: (String) -> Int = { 0 },
    defaultMaxRounds: () -> Int = { GoalService.DEFAULT_MAX_ROUNDS },
): List<CodingTool> = listOf(goalTool(binding, service, runningJobsCount, defaultMaxRounds))

private fun goalTool(
    binding: SessionBinding,
    service: GoalService,
    runningJobsCount: (String) -> Int,
    defaultMaxRounds: () -> Int,
): CodingTool = CodingTool(
    name = "goal",
    description = "Read or change this conversation's goal. action=get reads it; create arms a new goal; edit, pause, resume, complete and blocked change it. Changes need the exact goalId and revision from action=get; create, edit, pause and resume require a direct user request.",
    parameters = goalParameters,
    label = "goal",
    promptSnippet = "Manage this conversation's multi-round goal",
    promptGuidelines = GOAL_TOOL_GUIDELINES,
    execute = { _, args, signal, _ ->
        signal?.throwIfAborted()
        goalToolResult {
            val session = binding.current()
                ?: return@goalToolResult textResult("No session is bound. Goal tools require an active session.", isError = true)
            when (val action = args.requiredString("action").lowercase()) {
                "get" -> {
                    validateActionArgs("goal(action=get)", args, goalParameters, setOf("action"))
                    textResult(goalViewJson(service.goals.value[session.sessionId]).toString())
                }
                "create" -> createGoal(service, session.sessionId, args, defaultMaxRounds)
                "edit", "pause", "resume", "complete", "blocked" ->
                    changeGoal(service, session.sessionId, args, action, runningJobsCount)
                else -> textResult(
                    "action must be get, create, edit, pause, resume, complete or blocked.",
                    isError = true,
                )
            }
        }
    },
)

private suspend fun createGoal(
    service: GoalService,
    sessionId: String,
    args: JsonObject,
    defaultMaxRounds: () -> Int,
): AgentToolResult {
    validateActionArgs(
        label = "goal(action=create)",
        args = args,
        parameters = goalParameters,
        allowedFields = setOf("action", "objective", "maxRounds"),
        requiredFields = setOf("objective"),
    )
    val source = service.currentTurnSource(sessionId)
    if (!source.isUserInitiated()) {
        return textResult(
            "create is only allowed when the user directly asks for a goal. Do not create goals on your own.",
            isError = true,
        )
    }
    val objective = args.requiredString("objective")
    val maxRounds = args.intOrNull("maxRounds", "max_goal_rounds") ?: defaultMaxRounds().takeIf { it > 0 }
    val created = service.create(sessionId, objective, maxRounds)
        ?: return textResult("The objective must not be blank.", isError = true)
    return textResult(goalViewJson(created).toString())
}

private suspend fun changeGoal(
    service: GoalService,
    sessionId: String,
    args: JsonObject,
    action: String,
    runningJobsCount: (String) -> Int,
): AgentToolResult {
    val changeFields = when (action) {
        "edit" -> setOf("objective", "maxRounds")
        "resume" -> setOf("extraRounds")
        "complete" -> setOf("summary")
        "blocked" -> setOf("blockedReason")
        else -> emptySet()
    }
    val requiredFields = if (action == "blocked") {
        setOf("action", "goalId", "revision", "blockedReason")
    } else {
        setOf("action", "goalId", "revision")
    }
    validateActionArgs(
        label = "action=$action",
        args = args,
        parameters = goalParameters,
        allowedFields = setOf("goalId", "revision", "action") + changeFields,
        requiredFields = requiredFields,
    )
    val goalId = args.requiredString("goalId", "goal_id")
    val revision = args.requiredInt("revision")
    val source = service.currentTurnSource(sessionId)
    val outcome: GoalMutationResult = when (action) {
        "edit" -> {
            if (!source.isUserInitiated()) {
                return textResult(
                    "edit is only allowed when the user directly asks. Continue the current turn.",
                    isError = true,
                )
            }
            val objective = args.stringOrNull("objective")?.trim()?.takeIf { it.isNotEmpty() }
            val maxRounds = args.intOrNull("maxRounds", "max_goal_rounds")
            if (objective == null && maxRounds == null) {
                return textResult("edit requires objective or maxRounds.", isError = true)
            }
            service.editChecked(sessionId, goalId, revision, objective, maxRounds)
        }

        "pause" -> {
            if (!source.isUserInitiated()) {
                return textResult(
                    "pause is only allowed when the user directly asks. Continue the current turn.",
                    isError = true,
                )
            }
            service.pauseChecked(sessionId, goalId, revision)
        }

        "resume" -> {
            if (!source.isUserInitiated()) {
                return textResult(
                    "resume is only allowed when the user directly asks. Continue the current turn.",
                    isError = true,
                )
            }
            val extraRounds = args.intOrNull("extraRounds") ?: 0
            service.resumeChecked(sessionId, goalId, revision, extraRounds)
        }

        "complete" -> {
            if (source != TurnSource.USER && source != TurnSource.RETRY && source != TurnSource.GOAL && source != TurnSource.JOB) {
                return textResult(
                    "complete is only allowed during a user turn, background job wake, or a goal round.",
                    isError = true,
                )
            }
            service.completeChecked(sessionId, goalId, revision, args.stringOrNull("summary"))
        }

        "blocked" -> {
            if (source != TurnSource.GOAL && source != TurnSource.JOB) {
                return textResult(
                    "blocked is only allowed during a goal round. Continue working toward the objective.",
                    isError = true,
                )
            }
            val reason = args.requiredString("blockedReason", "blocked_reason")
            service.blockChecked(sessionId, goalId, revision, reason)
        }

        else -> return textResult(
            "action must be get, create, edit, pause, resume, complete or blocked.",
            isError = true,
        )
    }
    return when (outcome) {
        is GoalMutationResult.Error -> textResult(outcome.message, isError = true)
        is GoalMutationResult.Ok -> {
            val warning = if (action == "complete") {
                val runningJobs = runCatching { runningJobsCount(sessionId) }.getOrDefault(0)
                if (runningJobs > 0) {
                    "$runningJobs background job(s) are still running in this session. Use job(action=list) or job(action=kill) if they are no longer needed."
                } else {
                    null
                }
            } else {
                null
            }
            textResult(goalViewJson(outcome.view, warning).toString())
        }
    }
}

private fun goalViewJson(view: GoalView?, warning: String? = null): JsonObject = buildJsonObject {
    if (view == null) {
        put("goal", JsonNull)
    } else {
        put("goal", buildJsonObject {
            put("id", view.goal.id)
            put("revision", view.goal.revision)
            put("objective", view.goal.objective)
            put("phase", view.goal.phase.name)
            put("roundsStarted", view.goal.roundsStarted)
            put("maxRounds", view.goal.maxRounds)
            if (view.goal.blockedReason == null) {
                put("blockedReason", JsonNull)
            } else {
                put("blockedReason", view.goal.blockedReason)
            }
            view.goal.completionSummary?.takeIf { it.isNotBlank() }?.let { put("completionSummary", it) }
            put("createdAt", view.goal.createdAt)
            put("updatedAt", view.goal.updatedAt)
        })
    }
    putJsonObject("activation") { put("armed", view?.armed ?: false) }
    if (!warning.isNullOrBlank()) {
        put("warning", warning)
    }
}

private suspend fun goalToolResult(block: suspend () -> AgentToolResult): AgentToolResult =
    try {
        block()
    } catch (error: RequestAbortedException) {
        throw error
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        textResult(error.message ?: "Goal operation failed", isError = true)
    }

private fun TurnSource?.isUserInitiated(): Boolean =
    this == TurnSource.USER || this == TurnSource.RETRY

private fun JsonObject.stringOrNull(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.intOrNull(vararg names: String): Int? {
    names.forEach { name ->
        val value = stringOrNull(name) ?: return@forEach
        return value.toIntOrNull() ?: value.toDoubleOrNull()?.toInt()
    }
    return null
}

private fun JsonObject.requiredString(vararg names: String): String =
    names.firstNotNullOfOrNull { name -> stringOrNull(name)?.trim()?.takeIf { it.isNotEmpty() } }
        ?: throw IllegalArgumentException("Missing required parameter: ${names.first()}")

private fun JsonObject.requiredInt(vararg names: String): Int =
    intOrNull(*names) ?: throw IllegalArgumentException("Missing or invalid required parameter: ${names.first()}")

internal fun validateActionArgs(
    label: String,
    args: JsonObject,
    parameters: JsonObject,
    allowedFields: Set<String>,
    requiredFields: Set<String> = emptySet(),
) {
    val properties = parameters["properties"]?.jsonObject ?: JsonObject(emptyMap())
    val unexpected = args.keys.filter { key -> key !in allowedFields && args[key] !is JsonNull }
    if (unexpected.isNotEmpty()) {
        throw IllegalArgumentException("$label does not accept: ${unexpected.joinToString()}")
    }
    val invalid = args.keys.filter { key ->
        val raw = args[key]
        if (raw is JsonNull && key !in requiredFields) return@filter false
        val value = raw as? JsonPrimitive
        val type = (properties[key]?.jsonObject?.get("type") as? JsonPrimitive)?.content
        when (type) {
            "string" -> value == null || !value.isString
            "boolean" -> value == null || value.isString || value.booleanOrNull == null
            "number", "integer" -> value == null || value.isString || value.doubleOrNull?.isFinite() != true ||
                (type == "integer" && value.doubleOrNull!! % 1.0 != 0.0)
            else -> false
        }
    }
    if (invalid.isNotEmpty()) {
        throw IllegalArgumentException("Invalid argument type: ${invalid.joinToString()}")
    }
    val missing = requiredFields.filter { key -> args[key] == null || args[key] is JsonNull }
    if (missing.isNotEmpty()) {
        throw IllegalArgumentException("$label requires: ${missing.joinToString()}")
    }
}
