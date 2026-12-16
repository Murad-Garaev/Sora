package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.RequestAbortedException
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.textResult
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

enum class TimerToolScope {
    SESSION_ONLY,
    SORA_AND_BOTS,
}

data class FederatedTimerEntry(
    val timer: SuperTimerItem,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val isRemote: Boolean = false,
    val targetBotRef: String? = null,
)

class FederatedTimerException(
    val code: String,
    override val message: String,
) : IllegalStateException(message)

interface FederatedTimerGateway {
    suspend fun listTimers(): List<FederatedTimerEntry>

    suspend fun createTimer(
        targetBotRef: String?,
        name: String,
        prompt: String,
        trigger: TimerTrigger,
        enabled: Boolean,
        targetMemberBotRefs: List<String> = emptyList(),
    ): FederatedTimerEntry

    suspend fun updateTimer(
        id: String,
        sourceDeviceId: String? = null,
        targetBotRef: String? = null,
        name: String? = null,
        prompt: String? = null,
        trigger: TimerTrigger? = null,
        enabled: Boolean? = null,
        targetMemberBotRefs: List<String>? = null,
    ): FederatedTimerEntry?

    suspend fun toggleTimer(
        id: String,
        enabled: Boolean,
        sourceDeviceId: String? = null,
    ): FederatedTimerEntry?

    suspend fun deleteTimer(
        id: String,
        sourceDeviceId: String? = null,
    ): Boolean

    suspend fun runTimerNow(
        id: String,
        sourceDeviceId: String? = null,
    ): Boolean
}

private val TOOL_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm")

private val FREQUENCY_VALUES = buildJsonArray {
    add(JsonPrimitive("once"))
    add(JsonPrimitive("cron"))
}

private val TIMER_ACTION_VALUES = buildJsonArray {
    add(JsonPrimitive("create"))
    add(JsonPrimitive("list"))
    add(JsonPrimitive("update"))
    add(JsonPrimitive("delete"))
}

private fun buildTimerParameters(
    scope: TimerToolScope,
    hasFederatedGateway: Boolean = false,
): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("action") {
            put("type", "string")
            put("enum", TIMER_ACTION_VALUES)
            put("description", "create, list, update or delete")
        }
        putJsonObject("id") {
            put("type", "string")
            put("description", "Timer id from timer(action=list), required for update and delete")
        }
        putJsonObject("prompt") {
            put("type", "string")
            put("description", "Message sent to the conversation when the timer fires")
        }
        putJsonObject("frequency") {
            put("type", "string")
            put("enum", FREQUENCY_VALUES)
            put("description", "Trigger kind: once for a single date and time, cron for a five-field cron expression")
        }
        putJsonObject("name") {
            put("type", "string")
            put("description", "Display name for the timer (defaults to the prompt preview)")
        }
        putJsonObject("date") {
            put("type", "string")
            put("description", "Date in YYYY-MM-DD format, required for once")
        }
        putJsonObject("time") {
            put("type", "string")
            put("description", "Local time in HH:mm 24-hour format, required for once")
        }
        putJsonObject("cron") {
            put("type", "string")
            put("description", "Five-field cron expression in local time: minute hour day-of-month month day-of-week, e.g. 0 9 * * 1-5")
        }
        putJsonObject("enabled") {
            put("type", "boolean")
            put("description", "Whether the timer is enabled")
        }
        if (scope == TimerToolScope.SORA_AND_BOTS) {
            putJsonObject("botId") {
                put("type", "string")
                put(
                    "description",
                    if (hasFederatedGateway) {
                        "Optional target: 'sora', a Bot id or canonical ref (e.g. home, bot:<deviceId>:<botId>), or 'group:<groupId>' for a team timer. Supported on create and update."
                    } else {
                        "Optional target: 'sora', a Bot id (e.g. home), or 'group:<groupId>' to bind a created timer to that Bot or team instead of Sora"
                    },
                )
            }
            putJsonObject("targetMemberBotRefs") {
                put("type", "array")
                putJsonObject("items") { put("type", "string") }
                put("description", "Optional member bot refs subset when botId is 'group:<groupId>'; omit to notify all team members")
            }
        }
    }
    put("required", buildJsonArray { add(JsonPrimitive("action")) })
}

fun timerTools(
    service: TimerService,
    binding: SessionBinding,
    scope: TimerToolScope = TimerToolScope.SESSION_ONLY,
    botTargetValidator: (suspend (String) -> Boolean)? = null,
    hasCalendarTool: Boolean = true,
    federatedGateway: FederatedTimerGateway? = null,
): List<CodingTool> = listOf(timerTool(service, binding, scope, botTargetValidator, hasCalendarTool, federatedGateway))

private fun timerTool(
    service: TimerService,
    binding: SessionBinding,
    scope: TimerToolScope,
    botTargetValidator: (suspend (String) -> Boolean)?,
    hasCalendarTool: Boolean,
    federatedGateway: FederatedTimerGateway?,
): CodingTool {
    val activeGateway = if (scope == TimerToolScope.SORA_AND_BOTS) federatedGateway else null
    val parameters = buildTimerParameters(scope, hasFederatedGateway = activeGateway != null)
    val baseDescription = if (hasCalendarTool) {
        "Create, list, update or delete timers bound to this conversation. A timer triggers an automated conversation prompt on a schedule (unlike calendar, which manages events in the phone's Calendar app). frequency=once needs date/time; frequency=cron needs a five-field expression."
    } else {
        "Create, list, update or delete timers bound to this conversation. A timer triggers an automated conversation prompt on a schedule. frequency=once needs date/time; frequency=cron needs a five-field expression."
    }
    val fullDescription = if (scope == TimerToolScope.SORA_AND_BOTS) {
        if (activeGateway != null) {
            "$baseDescription Lists and manages Sora, team (group:<groupId>), plus local and paired peer Bot timers; pass botId (sora, group:<groupId>, or bot id/ref) on create or update."
        } else {
            "$baseDescription Lists and manages Sora, team (group:<groupId>), and Bot timers; pass botId on create to schedule a reminder directly on a specific Bot or team."
        }
    } else {
        baseDescription
    }
    return CodingTool(
        name = "timer",
        description = fullDescription,
        parameters = parameters,
        label = "timer",
        execute = { _, args, signal, _ ->
            signal?.throwIfAborted()
            timerToolResult {
                when (args.requiredString("action").lowercase()) {
                    "create" -> if (activeGateway != null) {
                        createFederatedTimer(activeGateway, binding, parameters, args)
                    } else {
                        createTimer(service, binding, parameters, scope, botTargetValidator, args)
                    }
                    "list" -> if (activeGateway != null) {
                        listFederatedTimers(activeGateway, binding, parameters, args)
                    } else {
                        listTimers(service, binding, parameters, scope, args)
                    }
                    "update" -> if (activeGateway != null) {
                        updateFederatedTimer(activeGateway, binding, parameters, args)
                    } else {
                        updateTimer(service, binding, parameters, scope, args)
                    }
                    "delete" -> if (activeGateway != null) {
                        deleteFederatedTimer(activeGateway, binding, parameters, args)
                    } else {
                        deleteTimer(service, binding, parameters, scope, args)
                    }
                    else -> textResult("action must be create, list, update or delete.", isError = true)
                }
            }
        },
    )
}

private suspend fun createTimer(
    service: TimerService,
    binding: SessionBinding,
    parameters: JsonObject,
    scope: TimerToolScope,
    botTargetValidator: (suspend (String) -> Boolean)?,
    args: JsonObject,
): AgentToolResult {
    val allowed = buildSet {
        addAll(listOf("action", "prompt", "name", "frequency", "date", "time", "cron", "enabled"))
        if (scope == TimerToolScope.SORA_AND_BOTS) {
            add("botId")
            add("targetMemberBotRefs")
        }
    }
    validateActionArgs(
        label = "timer(action=create)",
        args = args,
        parameters = parameters,
        allowedFields = allowed,
        requiredFields = setOf("prompt", "frequency"),
    )
    val session = requireSession(binding)
    val requestedBotId = if (scope == TimerToolScope.SORA_AND_BOTS) {
        args.stringOrNull("botId")?.trim()?.takeIf { it.isNotEmpty() }
    } else {
        null
    }
    val targetBotId = if (requestedBotId != null) {
        if (botTargetValidator != null && !botTargetValidator(requestedBotId)) {
            throw IllegalArgumentException("Target not found: $requestedBotId")
        }
        requestedBotId
    } else {
        currentTargetBotId(session)
    }
    val targetMemberBotRefs = if (scope == TimerToolScope.SORA_AND_BOTS && SuperRuntime.isGroupTimerTarget(targetBotId)) {
        args.optionalStringList("targetMemberBotRefs").orEmpty()
    } else {
        emptyList()
    }
    val prompt = args.requiredString("prompt")
    val frequency = args.requiredString("frequency")
    val name = args.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: promptPreview(prompt)
    val trigger = parseTrigger(args, base = null, requestedFrequency = frequency)
    val created = service.create(
        NewTimer(
            name = name,
            prompt = prompt,
            trigger = trigger,
            enabled = args.boolOrNull("enabled") ?: true,
            targetBotId = targetBotId,
            targetMemberBotRefs = targetMemberBotRefs,
        ),
    )
    return textResult(timerJson(created, includeTarget = scope == TimerToolScope.SORA_AND_BOTS).toString())
}

private suspend fun listTimers(
    service: TimerService,
    binding: SessionBinding,
    parameters: JsonObject,
    scope: TimerToolScope,
    args: JsonObject,
): AgentToolResult {
    validateActionArgs("timer(action=list)", args = args, parameters = parameters, allowedFields = setOf("action"))
    val currentTarget = currentTargetBotId(requireSession(binding))
    val timers = service.list()
        .filter { belongsToScope(it.targetBotId, currentTarget, scope) }
        .sortedWith(compareBy({ it.nextRunAt ?: Long.MAX_VALUE }, { it.createdAt }))
    val result = buildJsonObject {
        putJsonArray("timers") {
            timers.forEach { add(timerJson(it, includeTarget = scope == TimerToolScope.SORA_AND_BOTS)) }
        }
    }
    return textResult(result.toString())
}

private suspend fun updateTimer(
    service: TimerService,
    binding: SessionBinding,
    parameters: JsonObject,
    scope: TimerToolScope,
    args: JsonObject,
): AgentToolResult {
    validateActionArgs(
        label = "timer(action=update)",
        args = args,
        parameters = parameters,
        allowedFields = buildSet {
            addAll(listOf("action", "id", "prompt", "name", "frequency", "date", "time", "cron", "enabled"))
            if (scope == TimerToolScope.SORA_AND_BOTS) add("targetMemberBotRefs")
        },
        requiredFields = setOf("id"),
    )
    val currentTarget = currentTargetBotId(requireSession(binding))
    val id = args.requiredString("id")
    val existing = service.list()
        .firstOrNull { it.id == id && belongsToScope(it.targetBotId, currentTarget, scope) }
        ?: throw IllegalArgumentException("Timer not found: $id")
    val hasTriggerArgs = listOf("frequency", "date", "time", "cron").any { args.containsKey(it) }
    val trigger = if (hasTriggerArgs) {
        parseTrigger(args, base = existing.trigger, requestedFrequency = args.stringOrNull("frequency"))
    } else {
        null
    }
    require(args.keys.any { it !in setOf("id", "action") }) { "timer update requires at least one changed field" }
    val patch = TimerPatch(
        name = args.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() },
        prompt = args.stringOrNull("prompt")?.takeIf { it.isNotBlank() },
        trigger = trigger,
        enabled = args.boolOrNull("enabled"),
        targetMemberBotRefs = if (scope == TimerToolScope.SORA_AND_BOTS && SuperRuntime.isGroupTimerTarget(existing.targetBotId)) {
            args.optionalStringList("targetMemberBotRefs")
        } else {
            null
        },
    )
    val updated = service.update(id, patch)
        ?: throw IllegalArgumentException("Timer not found: $id")
    return textResult(timerJson(updated, includeTarget = scope == TimerToolScope.SORA_AND_BOTS).toString())
}

private suspend fun deleteTimer(
    service: TimerService,
    binding: SessionBinding,
    parameters: JsonObject,
    scope: TimerToolScope,
    args: JsonObject,
): AgentToolResult {
    validateActionArgs(
        label = "timer(action=delete)",
        args = args,
        parameters = parameters,
        allowedFields = setOf("action", "id"),
        requiredFields = setOf("id"),
    )
    val currentTarget = currentTargetBotId(requireSession(binding))
    val id = args.requiredString("id")
    val existing = service.list()
        .firstOrNull { it.id == id && belongsToScope(it.targetBotId, currentTarget, scope) }
        ?: throw IllegalArgumentException("Timer not found: $id")
    if (!service.delete(existing.id)) {
        throw IllegalArgumentException("Timer not found: $id")
    }
    val result = buildJsonObject {
        put("deleted", true)
        put("id", id)
    }
    return textResult(result.toString())
}

private suspend fun createFederatedTimer(
    gateway: FederatedTimerGateway,
    binding: SessionBinding,
    parameters: JsonObject,
    args: JsonObject,
): AgentToolResult {
    validateActionArgs(
        label = "timer(action=create)",
        args = args,
        parameters = parameters,
        allowedFields = setOf("action", "prompt", "name", "frequency", "date", "time", "cron", "enabled", "botId", "targetMemberBotRefs"),
        requiredFields = setOf("prompt", "frequency"),
    )
    val session = requireSession(binding)
    val requestedBotRef = args.stringOrNull("botId")?.trim()?.takeIf { it.isNotEmpty() }
        ?: currentTargetBotId(session)
    val prompt = args.requiredString("prompt")
    val frequency = args.requiredString("frequency")
    val name = args.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: promptPreview(prompt)
    val trigger = parseTrigger(args, base = null, requestedFrequency = frequency)
    val created = gateway.createTimer(
        targetBotRef = requestedBotRef,
        name = name,
        prompt = prompt,
        trigger = trigger,
        enabled = args.boolOrNull("enabled") ?: true,
        targetMemberBotRefs = args.optionalStringList("targetMemberBotRefs").orEmpty(),
    )
    return textResult(federatedTimerJson(created).toString())
}

private suspend fun listFederatedTimers(
    gateway: FederatedTimerGateway,
    binding: SessionBinding,
    parameters: JsonObject,
    args: JsonObject,
): AgentToolResult {
    validateActionArgs("timer(action=list)", args = args, parameters = parameters, allowedFields = setOf("action"))
    requireSession(binding)
    val entries = gateway.listTimers()
        .sortedWith(compareBy({ it.timer.nextRunAt ?: Long.MAX_VALUE }, { it.timer.createdAt }))
    val result = buildJsonObject {
        putJsonArray("timers") {
            entries.forEach { add(federatedTimerJson(it)) }
        }
    }
    return textResult(result.toString())
}

private suspend fun updateFederatedTimer(
    gateway: FederatedTimerGateway,
    binding: SessionBinding,
    parameters: JsonObject,
    args: JsonObject,
): AgentToolResult {
    validateActionArgs(
        label = "timer(action=update)",
        args = args,
        parameters = parameters,
        allowedFields = setOf("action", "id", "prompt", "name", "frequency", "date", "time", "cron", "enabled", "botId", "targetMemberBotRefs"),
        requiredFields = setOf("id"),
    )
    requireSession(binding)
    val id = args.requiredString("id")
    require(args.keys.any { it !in setOf("id", "action") }) { "timer update requires at least one changed field" }
    val hasTriggerArgs = listOf("frequency", "date", "time", "cron").any { args.containsKey(it) }
    val trigger = if (hasTriggerArgs) {
        val baseTrigger = gateway.listTimers().firstOrNull { it.timer.id == id }?.timer
            ?.let { runCatching { it.toTimerTrigger() }.getOrNull() }
        parseTrigger(args, base = baseTrigger, requestedFrequency = args.stringOrNull("frequency"))
    } else {
        null
    }
    val updated = gateway.updateTimer(
        id = id,
        sourceDeviceId = null,
        targetBotRef = args.stringOrNull("botId")?.trim()?.takeIf { it.isNotEmpty() },
        name = args.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() },
        prompt = args.stringOrNull("prompt")?.takeIf { it.isNotBlank() },
        trigger = trigger,
        enabled = args.boolOrNull("enabled"),
        targetMemberBotRefs = args.optionalStringList("targetMemberBotRefs"),
    ) ?: throw IllegalArgumentException("Timer not found: $id")
    return textResult(federatedTimerJson(updated).toString())
}

private suspend fun deleteFederatedTimer(
    gateway: FederatedTimerGateway,
    binding: SessionBinding,
    parameters: JsonObject,
    args: JsonObject,
): AgentToolResult {
    validateActionArgs(
        label = "timer(action=delete)",
        args = args,
        parameters = parameters,
        allowedFields = setOf("action", "id"),
        requiredFields = setOf("id"),
    )
    requireSession(binding)
    val id = args.requiredString("id")
    if (!gateway.deleteTimer(id)) {
        throw IllegalArgumentException("Timer not found: $id")
    }
    val result = buildJsonObject {
        put("deleted", true)
        put("id", id)
    }
    return textResult(result.toString())
}

private fun federatedTimerJson(entry: FederatedTimerEntry): JsonObject = buildJsonObject {
    val item = entry.timer
    put("id", item.id)
    put("name", item.name)
    val isSora = item.targetBotId == SuperRuntime.SORA_TIMER_TARGET
    val isGroup = SuperRuntime.isGroupTimerTarget(item.targetBotId)
    put("target", when {
        isSora -> "sora"
        isGroup -> "group"
        else -> "bot"
    })
    if (isGroup) {
        SuperRuntime.groupIdFromTimerTarget(item.targetBotId)?.let { put("groupId", it) }
        if (item.targetMemberBotRefs.isNotEmpty()) {
            putJsonArray("targetMemberBotRefs") {
                item.targetMemberBotRefs.forEach { add(JsonPrimitive(it)) }
            }
        }
    } else if (!isSora) {
        put("botId", entry.targetBotRef?.takeIf { it.isNotBlank() } ?: item.targetBotId)
    }
    entry.deviceId?.let { put("deviceId", it) }
    entry.deviceName?.let { put("deviceName", it) }
    put("isRemote", entry.isRemote)
    val triggerObj = runCatching { item.toTimerTrigger().toJsonObject() }.getOrNull()
    if (triggerObj != null) {
        put("trigger", triggerObj)
    } else {
        put("triggerType", item.triggerType)
    }
    if (item.nextRunAt == null) put("nextRunAt", JsonNull) else put("nextRunAt", item.nextRunAt)
    put("enabled", item.enabled)
    if (item.lastDeliveredAt == null) put("lastDeliveredAt", JsonNull) else put("lastDeliveredAt", item.lastDeliveredAt)
    if (item.lastError == null) put("lastError", JsonNull) else put("lastError", item.lastError)
}

private fun currentTargetBotId(session: BoundSession): String {
    val explicit = session.botId?.trim()?.takeIf { it.isNotEmpty() }
    if (explicit != null) return explicit
    if (session.sessionId == SuperRuntime.SUPER_THREAD_SESSION_ID) return SuperRuntime.SORA_TIMER_TARGET
    return AgentRuntime.parseBotSessionId(session.sessionId)
        ?: session.sessionId.takeIf { it.isNotBlank() }
        ?: AgentRuntimeHost.HOME_ID
}

private fun belongsToScope(
    timerTargetBotId: String,
    currentTargetBotId: String,
    scope: TimerToolScope,
): Boolean = when (scope) {
    TimerToolScope.SESSION_ONLY -> timerTargetBotId == currentTargetBotId
    TimerToolScope.SORA_AND_BOTS -> true
}

private fun requireSession(binding: SessionBinding): BoundSession =
    binding.current() ?: throw IllegalArgumentException("Current conversation is not bound")

private suspend fun timerToolResult(block: suspend () -> AgentToolResult): AgentToolResult =
    try {
        block()
    } catch (error: RequestAbortedException) {
        throw error
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        textResult(error.message ?: "Timer operation failed", isError = true)
    }

private fun timerJson(timer: Timer, includeTarget: Boolean = false): JsonObject = buildJsonObject {
    put("id", timer.id)
    put("name", timer.name)
    if (includeTarget) {
        val isSora = timer.targetBotId == SuperRuntime.SORA_TIMER_TARGET
        val isGroup = SuperRuntime.isGroupTimerTarget(timer.targetBotId)
        put("target", when {
            isSora -> "sora"
            isGroup -> "group"
            else -> "bot"
        })
        if (isGroup) {
            SuperRuntime.groupIdFromTimerTarget(timer.targetBotId)?.let { put("groupId", it) }
            if (timer.targetMemberBotRefs.isNotEmpty()) {
                putJsonArray("targetMemberBotRefs") {
                    timer.targetMemberBotRefs.forEach { add(JsonPrimitive(it)) }
                }
            }
        } else if (!isSora) {
            put("botId", timer.targetBotId)
        }
    }
    put("trigger", timer.trigger.toJsonObject())
    if (timer.nextRunAt == null) {
        put("nextRunAt", JsonNull)
    } else {
        put("nextRunAt", timer.nextRunAt)
    }
    put("enabled", timer.enabled)
    if (timer.lastDeliveredAt == null) {
        put("lastDeliveredAt", JsonNull)
    } else {
        put("lastDeliveredAt", timer.lastDeliveredAt)
    }
    if (timer.lastError == null) {
        put("lastError", JsonNull)
    } else {
        put("lastError", timer.lastError.name)
    }
}

private fun parseTrigger(args: JsonObject, base: TimerTrigger?, requestedFrequency: String?): TimerTrigger {
    val frequency = requestedFrequency?.trim()?.lowercase()
        ?: args.stringOrNull("frequency")?.trim()?.lowercase()
        ?: when (base) {
            is TimerTrigger.Cron -> "cron"
            is TimerTrigger.Once -> "once"
            else -> null
        }
        ?: throw IllegalArgumentException("Missing frequency (once or cron)")
    if (frequency == "once" && args.containsKey("cron")) throw IllegalArgumentException("once does not accept cron")
    if (frequency == "cron" && (args.containsKey("date") || args.containsKey("time"))) throw IllegalArgumentException("cron does not accept date/time")
    return when (frequency) {
        "once" -> {
            val baseOnce = base as? TimerTrigger.Once
            val date = args.stringOrNull("date")?.trim()?.takeIf { it.isNotEmpty() }
                ?.let(::parseDate)
                ?: baseOnce?.date
                ?: throw IllegalArgumentException("once requires date (YYYY-MM-DD)")
            val time = parseTimeArg(args, baseOnce?.time)
                ?: throw IllegalArgumentException("once requires time (HH:mm)")
            TimerTrigger.Once(date, time)
        }
        "cron" -> {
            val baseCron = base as? TimerTrigger.Cron
            val expression = args.stringOrNull("cron")?.trim()?.takeIf { it.isNotEmpty() }
                ?: baseCron?.expression
                ?: throw IllegalArgumentException("cron requires a five-field cron expression")
            TimerTrigger.Cron(expression)
        }
        else -> throw IllegalArgumentException("frequency must be once or cron")
    }
}

private fun parseTimeArg(args: JsonObject, fallback: LocalTime?): LocalTime? {
    val raw = args.stringOrNull("time")?.trim()?.takeIf { it.isNotEmpty() } ?: return fallback
    return parseTime(raw)
}

private fun parseTime(raw: String): LocalTime {
    val iso = runCatching { LocalTime.parse(raw) }.getOrNull()
    if (iso != null) return iso
    return try {
        LocalTime.parse(raw, TOOL_TIME_FORMAT)
    } catch (error: DateTimeParseException) {
        throw IllegalArgumentException("Invalid time: $raw (use HH:mm)")
    }
}

private fun parseDate(raw: String): LocalDate = try {
    LocalDate.parse(raw)
} catch (error: DateTimeParseException) {
    throw IllegalArgumentException("Invalid date: $raw (use YYYY-MM-DD)")
}

private fun promptPreview(prompt: String): String {
    val normalized = prompt.trim().replace(Regex("\\s+"), " ")
    return if (normalized.length <= 28) normalized.ifEmpty { "Reminder" } else normalized.take(28) + "…"
}

private fun JsonObject.stringOrNull(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.boolOrNull(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

private fun JsonObject.requiredString(name: String): String =
    stringOrNull(name)?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw IllegalArgumentException("Missing required parameter: $name")

private fun JsonObject.optionalStringList(name: String): List<String>? {
    if (!containsKey(name) || this[name] is JsonNull) return null
    val arr = this[name] as? JsonArray
        ?: throw IllegalArgumentException("$name must be an array of strings")
    return arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }.distinct()
}
