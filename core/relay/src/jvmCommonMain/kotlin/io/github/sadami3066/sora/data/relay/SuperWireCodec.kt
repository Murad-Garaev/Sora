package io.github.sadami3066.sora.data.relay

import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotCapabilitiesSummary
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotDispatchStatus
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.DispatchedArtifactRef
import io.github.sadami3066.sora.runtime.DispatchedCardRef
import io.github.sadami3066.sora.runtime.MemoryAccessScope
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.ModelOption
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.ProviderSummary
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.QuestionOption
import io.github.sadami3066.sora.runtime.SessionUsage
import io.github.sadami3066.sora.runtime.SuperHostSnapshotData
import io.github.sadami3066.sora.runtime.SuperModelCatalog
import io.github.sadami3066.sora.runtime.SuperRouterExport
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperRuntimeSettings
import io.github.sadami3066.sora.runtime.SuperSettingsPatch
import io.github.sadami3066.sora.runtime.SuperThreadState
import io.github.sadami3066.sora.runtime.SuperTimerExport
import io.github.sadami3066.sora.runtime.SuperTimerItem
import io.github.sadami3066.sora.runtime.SuperTimerSaveRequest
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.UserQuestion
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

object SuperWireCodec {
    const val MAX_SNAPSHOT_GZIP_BYTES: Int = 6 * 1024 * 1024
    private const val MAX_UNCOMPRESSED_SNAPSHOT_BYTES: Int = 28 * 1024 * 1024
    private const val INLINE_IMAGE_MIN_DATA_CHARS: Int = 16_384
    private const val SNAPSHOT_BLOCK_TEXT_LIMIT: Int = 4_000
    private val JSON = Json { ignoreUnknownKeys = true }

    fun encodeThreadState(state: SuperThreadState, maxChars: Int = HistoryWireCodec.DEFAULT_WIRE_BUDGET_CHARS): JsonObject {
        val budgeted = HistoryWireCodec.encodeMessagesBudgeted(state.messages, maxChars = maxChars)
        return buildJsonObject {
            put("messages", budgeted.messages)
            put("busy", state.busy)
            put("streamingText", state.streamingText)
            put("streamingReasoning", state.streamingReasoning)
            if (state.streamingSteps.isNotEmpty()) {
                put("streamingSteps", HistoryWireCodec.encodeSteps(state.streamingSteps))
            }
            state.activeToolText?.let { put("activeToolText", it) }
            put("providerId", state.providerId)
            put("modelId", state.modelId)
            put("modelLabel", state.modelLabel)
            put("thinkingLevel", state.thinkingLevel.name)
            put("thinkingLevels", buildJsonArray { state.thinkingLevels.forEach { add(JsonPrimitive(it.name)) } })
            state.usage?.let { put("usage", encodeUsage(it)) }
            state.pendingQuestion?.let { put("pendingQuestion", encodePendingQuestion(it)) }
            put("ready", state.ready)
            state.error?.let { put("error", it) }
            put("archivedCount", state.archivedCount)
        }
    }

    fun decodeThreadState(obj: JsonObject): SuperThreadState {
        val messages = HistoryWireCodec.decodeMessages(obj["messages"] as? JsonArray)
        val levels = (obj["thinkingLevels"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::parseThinkingLevel) }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(ThinkingLevel.OFF)
        return SuperThreadState(
            messages = messages,
            busy = obj.bool("busy") ?: false,
            streamingText = obj.str("streamingText").orEmpty(),
            streamingReasoning = obj.str("streamingReasoning").orEmpty(),
            streamingSteps = HistoryWireCodec.decodeSteps(obj["streamingSteps"] as? JsonArray),
            activeToolText = obj.str("activeToolText"),
            providerId = obj.str("providerId").orEmpty(),
            modelId = obj.str("modelId").orEmpty(),
            modelLabel = obj.str("modelLabel").orEmpty(),
            thinkingLevel = parseThinkingLevel(obj.str("thinkingLevel")) ?: ThinkingLevel.OFF,
            thinkingLevels = levels,
            usage = (obj["usage"] as? JsonObject)?.let(::decodeUsage),
            pendingQuestion = (obj["pendingQuestion"] as? JsonObject)?.let(::decodePendingQuestion),
            ready = obj.bool("ready") ?: true,
            error = obj.str("error"),
            archivedCount = obj.int("archivedCount") ?: 0,
        )
    }

    fun encodeBotDispatchRecord(record: BotDispatchRecord): JsonObject = buildJsonObject {
        val deviceId = record.deviceId.trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
        val canonicalRef = SuperRuntime.toCanonicalBotRef(record.botRef, deviceId)
        val normalizedAvatar = AvatarCodec.normalizeToDataUrl(record.botAvatar)
        put("dispatchId", record.dispatchId)
        put("botRef", canonicalRef)
        put("botId", record.botId)
        put("botName", record.botName)
        normalizedAvatar?.let { put("botAvatar", it) }
        put("deviceId", deviceId)
        put("deviceName", record.deviceName)
        put("status", record.status.name)
        put("promptPreview", record.promptPreview)
        record.activeStepText?.let { put("activeStepText", it) }
        record.pendingQuestion?.let { put("pendingQuestion", encodePendingQuestion(it)) }
        put("startedAt", record.startedAt)
        put("updatedAt", record.updatedAt)
        put("lastProgressAt", record.lastProgressAt)
        if (record.linkOffline) put("linkOffline", true)
    }

    fun decodeBotDispatchRecord(obj: JsonObject): BotDispatchRecord? {
        val dispatchId = obj.str("dispatchId") ?: return null
        val rawBotRef = obj.str("botRef") ?: return null
        val botId = obj.str("botId") ?: return null
        val rawDeviceId = obj.str("deviceId")?.trim()?.takeIf { it.isNotEmpty() }
            ?: SuperRuntime.parseAnyBotRef(rawBotRef)?.first
            ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
        val canonicalRef = SuperRuntime.toCanonicalBotRef(rawBotRef, rawDeviceId)
        return BotDispatchRecord(
            dispatchId = dispatchId,
            botRef = canonicalRef,
            botId = botId,
            botName = obj.str("botName") ?: botId,
            botAvatar = obj.str("botAvatar")?.let(AvatarCodec::normalizeToDataUrl),
            deviceId = rawDeviceId,
            deviceName = obj.str("deviceName").orEmpty(),
            status = obj.str("status")?.let { runCatching { BotDispatchStatus.valueOf(it) }.getOrNull() }
                ?: BotDispatchStatus.RUNNING,
            promptPreview = obj.str("promptPreview").orEmpty(),
            activeStepText = obj.str("activeStepText"),
            pendingQuestion = (obj["pendingQuestion"] as? JsonObject)?.let(::decodePendingQuestion),
            startedAt = obj.long("startedAt") ?: 0L,
            updatedAt = obj.long("updatedAt") ?: 0L,
            lastProgressAt = obj.long("lastProgressAt") ?: 0L,
            linkOffline = obj.bool("linkOffline") ?: false,
        )
    }

    fun encodeDispatchProgressEvent(event: BotDispatchProgressEvent): JsonObject = when (event) {
        is BotDispatchProgressEvent.StatusChanged -> buildJsonObject {
            put("kind", "status_changed")
            put("botRef", event.botRef)
            put("dispatchId", event.dispatchId)
            put("status", event.status.name)
            event.activeStepText?.let { put("activeStepText", it) }
        }
        is BotDispatchProgressEvent.ApprovalRequested -> buildJsonObject {
            put("kind", "approval_requested")
            put("botRef", event.botRef)
            put("dispatchId", event.dispatchId)
            put("question", encodePendingQuestion(event.question))
        }
        is BotDispatchProgressEvent.ApprovalResolved -> buildJsonObject {
            put("kind", "approval_resolved")
            put("botRef", event.botRef)
            put("dispatchId", event.dispatchId)
            put("requestId", event.requestId)
        }
    }

    fun decodeDispatchProgressEvent(obj: JsonObject): BotDispatchProgressEvent? {
        val botRef = obj.str("botRef") ?: return null
        val dispatchId = obj.str("dispatchId") ?: return null
        return when (obj.str("kind")) {
            "status_changed" -> BotDispatchProgressEvent.StatusChanged(
                botRef = botRef,
                dispatchId = dispatchId,
                status = obj.str("status")?.let { runCatching { BotDispatchStatus.valueOf(it) }.getOrNull() }
                    ?: BotDispatchStatus.RUNNING,
                activeStepText = obj.str("activeStepText"),
            )
            "approval_requested" -> {
                val question = (obj["question"] as? JsonObject)?.let(::decodePendingQuestion) ?: return null
                BotDispatchProgressEvent.ApprovalRequested(
                    botRef = botRef,
                    dispatchId = dispatchId,
                    question = question,
                )
            }
            "approval_resolved" -> {
                val requestId = obj.str("requestId") ?: return null
                BotDispatchProgressEvent.ApprovalResolved(
                    botRef = botRef,
                    dispatchId = dispatchId,
                    requestId = requestId,
                )
            }
            else -> null
        }
    }

    fun encodeBotInspectResult(result: BotInspectResult): JsonObject = buildJsonObject {
        put("botRef", result.botRef)
        put("botId", result.botId)
        put("botName", result.botName)
        put("deviceId", result.deviceId)
        put("busy", result.busy)
        result.activeStepText?.let { put("activeStepText", it) }
        put("historyMessages", HistoryWireCodec.encodeMessagesBudgeted(result.historyMessages).messages)
        result.pendingQuestion?.let { put("pendingQuestion", encodePendingQuestion(it)) }
        result.usage?.let { put("usage", encodeUsage(it)) }
        result.activeDispatch?.let { put("activeDispatch", encodeBotDispatchRecord(it)) }
    }

    fun decodeBotInspectResult(obj: JsonObject): BotInspectResult? {
        val botRef = obj.str("botRef") ?: return null
        val botId = obj.str("botId") ?: return null
        return BotInspectResult(
            botRef = botRef,
            botId = botId,
            botName = obj.str("botName") ?: botId,
            deviceId = obj.str("deviceId") ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
            busy = obj.bool("busy") ?: false,
            activeStepText = obj.str("activeStepText"),
            historyMessages = HistoryWireCodec.decodeMessages(obj["historyMessages"] as? JsonArray),
            pendingQuestion = (obj["pendingQuestion"] as? JsonObject)?.let(::decodePendingQuestion),
            usage = (obj["usage"] as? JsonObject)?.let(::decodeUsage),
            activeDispatch = (obj["activeDispatch"] as? JsonObject)?.let(::decodeBotDispatchRecord),
        )
    }

    fun encodeBlueprint(bp: BotBlueprint): JsonObject = buildJsonObject {
        val deviceId = bp.deviceId.trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
        val canonicalRef = SuperRuntime.toCanonicalBotRef(bp.ref, deviceId)
        val normalizedAvatar = AvatarCodec.normalizeToDataUrl(bp.avatar)
        put("ref", canonicalRef)
        put("botId", bp.botId)
        put("name", bp.name)
        normalizedAvatar?.let { put("avatar", it) }
        put("intro", bp.intro)
        put("deviceId", deviceId)
        put("deviceName", bp.deviceName)
        put("online", bp.online)
        put("enabledInSuper", bp.enabledInSuper)
        put("busy", bp.busy)
        bp.groupId?.takeIf { it.isNotBlank() }?.let { put("groupId", it) }
        bp.groupName?.takeIf { it.isNotBlank() }?.let { put("groupName", it) }
        bp.groupWorkingDir?.takeIf { it.isNotBlank() }?.let { put("groupWorkingDir", it) }
        bp.defaultModel?.let { m ->
            put(
                "defaultModel",
                buildJsonObject {
                    put("providerId", m.providerId)
                    put("modelId", m.modelId)
                    put("thinkingLevel", m.thinkingLevel.name)
                },
            )
        }
        put(
            "capabilities",
            buildJsonObject {
                put("skills", buildJsonArray { bp.capabilities.skills.forEach { add(JsonPrimitive(it)) } })
                put("plugins", buildJsonArray { bp.capabilities.plugins.forEach { add(JsonPrimitive(it)) } })
                put("mcpServers", buildJsonArray { bp.capabilities.mcpServers.forEach { add(JsonPrimitive(it)) } })
                put("screenTools", bp.capabilities.screenTools)
                put("miniappTools", bp.capabilities.miniappTools)
                put("browserTools", bp.capabilities.browserTools)
                put("memoryDispatch", bp.capabilities.memoryDispatch)
                put("memoryScope", bp.capabilities.memoryScope.name)
                bp.capabilities.systemShell?.takeIf { it.isNotBlank() }?.let { put("systemShell", it) }
                if (bp.capabilities.disabledBaseTools.isNotEmpty()) {
                    put(
                        "disabledBaseTools",
                        buildJsonArray { bp.capabilities.disabledBaseTools.forEach { add(JsonPrimitive(it)) } },
                    )
                }
            },
        )
    }

    fun decodeBlueprint(obj: JsonObject): BotBlueprint? {
        val ref = obj.str("ref") ?: return null
        val botId = obj.str("botId") ?: return null
        val capsObj = obj["capabilities"] as? JsonObject
        val caps = if (capsObj != null) {
            BotCapabilitiesSummary(
                skills = capsObj.stringList("skills"),
                plugins = capsObj.stringList("plugins"),
                mcpServers = capsObj.stringList("mcpServers"),
                screenTools = capsObj.bool("screenTools") ?: false,
                miniappTools = capsObj.bool("miniappTools") ?: false,
                browserTools = capsObj.bool("browserTools") ?: false,
                memoryDispatch = capsObj.bool("memoryDispatch") ?: false,
                memoryScope = capsObj.str("memoryScope")?.let { runCatching { MemoryAccessScope.valueOf(it) }.getOrNull() }
                    ?: MemoryAccessScope.PERSONAL,
                disabledBaseTools = capsObj.stringList("disabledBaseTools"),
                systemShell = capsObj.str("systemShell")?.takeIf { it.isNotBlank() },
            )
        } else {
            BotCapabilitiesSummary()
        }
        val rawDeviceId = obj.str("deviceId")?.trim()?.takeIf { it.isNotEmpty() }
            ?: SuperRuntime.parseAnyBotRef(ref)?.first
            ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
        val canonicalRef = SuperRuntime.toCanonicalBotRef(ref, rawDeviceId)
        val defaultModelObj = obj["defaultModel"] as? JsonObject
        val defaultModel = defaultModelObj?.let { m ->
            val providerId = m.str("providerId") ?: return@let null
            val modelId = m.str("modelId") ?: return@let null
            ModelConfig(
                providerId = providerId,
                modelId = modelId,
                thinkingLevel = parseThinkingLevel(m.str("thinkingLevel")) ?: ThinkingLevel.OFF,
            )
        }
        return BotBlueprint(
            ref = canonicalRef,
            botId = botId,
            name = obj.str("name") ?: botId,
            avatar = obj.str("avatar")?.let(AvatarCodec::normalizeToDataUrl),
            intro = obj.str("intro").orEmpty(),
            deviceId = rawDeviceId,
            deviceName = obj.str("deviceName").orEmpty(),
            online = obj.bool("online") ?: true,
            capabilities = caps,
            enabledInSuper = obj.bool("enabledInSuper") ?: true,
            defaultModel = defaultModel,
            busy = obj.bool("busy") ?: false,
            groupId = obj.str("groupId"),
            groupName = obj.str("groupName"),
            groupWorkingDir = obj.str("groupWorkingDir"),
        )
    }

    fun encodeSettings(settings: SuperRuntimeSettings): JsonObject = buildJsonObject {
        put("stallTimeoutMs", settings.stallTimeoutMs)
        put("questionTimeoutMs", settings.questionTimeoutMs)
        put("coalesceWindowMs", settings.coalesceWindowMs)
        put("receiptMaxChars", settings.receiptMaxChars)
    }

    fun decodeSettings(obj: JsonObject): SuperRuntimeSettings = SuperRuntimeSettings(
        stallTimeoutMs = obj.long("stallTimeoutMs") ?: (10 * 60_000L),
        questionTimeoutMs = obj.long("questionTimeoutMs") ?: (3 * 60_000L),
        coalesceWindowMs = obj.long("coalesceWindowMs") ?: 1_500L,
        receiptMaxChars = obj.int("receiptMaxChars") ?: 1_500,
    ).normalized()

    fun encodeSettingsPatch(patch: SuperSettingsPatch): JsonObject = buildJsonObject {
        patch.stallTimeoutMs?.let { put("stallTimeoutMs", it) }
        patch.questionTimeoutMs?.let { put("questionTimeoutMs", it) }
        patch.coalesceWindowMs?.let { put("coalesceWindowMs", it) }
        patch.receiptMaxChars?.let { put("receiptMaxChars", it) }
    }

    fun decodeSettingsPatch(obj: JsonObject): SuperSettingsPatch = SuperSettingsPatch(
        stallTimeoutMs = obj.long("stallTimeoutMs"),
        questionTimeoutMs = obj.long("questionTimeoutMs"),
        coalesceWindowMs = obj.long("coalesceWindowMs"),
        receiptMaxChars = obj.int("receiptMaxChars"),
    )

    fun encodeTimerItem(item: SuperTimerItem): JsonObject = buildJsonObject {
        put("id", item.id)
        put("name", item.name)
        put("prompt", item.prompt)
        put("triggerType", item.triggerType)
        item.date?.let { put("date", it) }
        item.time?.let { put("time", it) }
        if (item.days.isNotEmpty()) {
            put("days", buildJsonArray { item.days.forEach { add(JsonPrimitive(it)) } })
        }
        item.cronExpression?.let { put("cronExpression", it) }
        put("enabled", item.enabled)
        put("targetBotId", item.targetBotId)
        if (item.targetMemberBotRefs.isNotEmpty()) {
            put(
                "targetMemberBotRefs",
                buildJsonArray { item.targetMemberBotRefs.forEach { add(JsonPrimitive(it)) } },
            )
        }
        item.nextRunAt?.let { put("nextRunAt", it) }
        item.lastDeliveredAt?.let { put("lastDeliveredAt", it) }
        item.lastError?.let { put("lastError", it) }
        put("createdAt", item.createdAt)
        put("updatedAt", item.updatedAt)
    }

    fun decodeTimerItem(obj: JsonObject): SuperTimerItem? {
        val id = obj.str("id") ?: return null
        val name = obj.str("name") ?: return null
        val prompt = obj.str("prompt") ?: return null
        val triggerType = obj.str("triggerType") ?: return null
        val targetBotId = obj.str("targetBotId") ?: SuperRuntime.SORA_TIMER_TARGET
        return SuperTimerItem(
            id = id,
            name = name,
            prompt = prompt,
            triggerType = triggerType,
            date = obj.str("date"),
            time = obj.str("time"),
            days = (obj["days"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }.orEmpty(),
            cronExpression = obj.str("cronExpression"),
            enabled = obj.bool("enabled") ?: true,
            targetBotId = targetBotId,
            targetMemberBotRefs = (obj["targetMemberBotRefs"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { ref -> ref.isNotEmpty() } }
                ?.distinct()
                .orEmpty(),
            nextRunAt = obj.long("nextRunAt"),
            lastDeliveredAt = obj.long("lastDeliveredAt"),
            lastError = obj.str("lastError"),
            createdAt = obj.long("createdAt") ?: 0L,
            updatedAt = obj.long("updatedAt") ?: 0L,
        )
    }

    fun encodeTimerSaveRequest(req: SuperTimerSaveRequest): JsonObject = buildJsonObject {
        put("name", req.name)
        put("prompt", req.prompt)
        put("triggerType", req.triggerType)
        req.date?.let { put("date", it) }
        req.time?.let { put("time", it) }
        if (req.days.isNotEmpty()) {
            put("days", buildJsonArray { req.days.forEach { add(JsonPrimitive(it)) } })
        }
        req.cronExpression?.let { put("cronExpression", it) }
        put("enabled", req.enabled)
        put("targetBotId", req.targetBotId)
        if (req.targetMemberBotRefs.isNotEmpty()) {
            put(
                "targetMemberBotRefs",
                buildJsonArray { req.targetMemberBotRefs.forEach { add(JsonPrimitive(it)) } },
            )
        }
    }

    fun decodeTimerSaveRequest(obj: JsonObject): SuperTimerSaveRequest? {
        val name = obj.str("name") ?: return null
        val prompt = obj.str("prompt") ?: return null
        val triggerType = obj.str("triggerType") ?: return null
        return SuperTimerSaveRequest(
            name = name,
            prompt = prompt,
            triggerType = triggerType,
            date = obj.str("date"),
            time = obj.str("time"),
            days = (obj["days"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }.orEmpty(),
            cronExpression = obj.str("cronExpression"),
            enabled = obj.bool("enabled") ?: true,
            targetBotId = obj.str("targetBotId") ?: SuperRuntime.SORA_TIMER_TARGET,
            targetMemberBotRefs = (obj["targetMemberBotRefs"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { ref -> ref.isNotEmpty() } }
                ?.distinct()
                .orEmpty(),
        )
    }

    fun encodeModelCatalog(catalog: SuperModelCatalog): JsonObject = buildJsonObject {
        put(
            "providers",
            buildJsonArray {
                catalog.providers.forEach { p ->
                    val models = catalog.modelsByProvider[p.id].orEmpty()
                    add(
                        buildJsonObject {
                            put("id", p.id)
                            put("name", p.name)
                            put("modelCount", models.size)
                            p.baseUrl?.let { put("baseUrl", it) }
                            put("hasOAuth", p.hasOAuth)
                            put("supportsApiKey", p.supportsApiKey)
                            put("models", buildJsonArray {
                                models.forEach { m ->
                                    add(
                                        buildJsonObject {
                                            put("providerId", m.providerId)
                                            put("id", m.id)
                                            put("displayName", m.displayName)
                                            put("thinkingLevels", buildJsonArray {
                                                m.thinkingLevels.forEach { add(JsonPrimitive(it.name)) }
                                            })
                                        },
                                    )
                                }
                            })
                        },
                    )
                }
            },
        )
    }

    fun decodeModelCatalog(obj: JsonObject): SuperModelCatalog {
        val providers = mutableListOf<ProviderSummary>()
        val modelsByProvider = LinkedHashMap<String, List<ModelOption>>()
        (obj["providers"] as? JsonArray).orEmpty().forEach { elem ->
            val pObj = elem as? JsonObject ?: return@forEach
            val id = pObj.str("id") ?: return@forEach
            val name = pObj.str("name") ?: id
            val models = (pObj["models"] as? JsonArray).orEmpty().mapNotNull { mElem ->
                val mObj = mElem as? JsonObject ?: return@mapNotNull null
                val mId = mObj.str("id") ?: return@mapNotNull null
                val levels = (mObj["thinkingLevels"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::parseThinkingLevel) }
                    ?.takeIf { it.isNotEmpty() }
                    ?: listOf(ThinkingLevel.OFF)
                ModelOption(
                    providerId = mObj.str("providerId") ?: id,
                    id = mId,
                    displayName = mObj.str("displayName") ?: mId,
                    thinkingLevels = levels,
                )
            }
            providers += ProviderSummary(
                id = id,
                name = name,
                modelCount = pObj.int("modelCount") ?: models.size,
                baseUrl = pObj.str("baseUrl"),
                hasOAuth = pObj.bool("hasOAuth") ?: false,
                supportsApiKey = pObj.bool("supportsApiKey") ?: true,
            )
            modelsByProvider[id] = models
        }
        return SuperModelCatalog(providers = providers, modelsByProvider = modelsByProvider)
    }

    fun encodeAnswers(answers: List<QuestionAnswer>): JsonArray = buildJsonArray {
        answers.forEach { ans ->
            add(
                buildJsonObject {
                    put("id", ans.questionId)
                    put("selected", buildJsonArray { ans.selected.forEach { add(JsonPrimitive(it)) } })
                    ans.custom?.let { put("custom", it) }
                    put("skipped", ans.skipped)
                },
            )
        }
    }

    fun decodeAnswers(array: JsonArray?): List<QuestionAnswer> =
        array.orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val qId = obj.str("id") ?: obj.str("questionId") ?: return@mapNotNull null
            QuestionAnswer(
                questionId = qId,
                selected = obj.stringList("selected"),
                custom = obj.str("custom"),
                skipped = obj.bool("skipped") ?: false,
            )
        }

    fun encodeSnapshotGzip(snapshot: SuperHostSnapshotData): ByteArray {
        var current = snapshot
        val fitsBudget: (ByteArray, ByteArray) -> Boolean = { raw, gz ->
            raw.size <= MAX_UNCOMPRESSED_SNAPSHOT_BYTES && gz.size <= MAX_SNAPSHOT_GZIP_BYTES
        }
        val raw0 = encodeSnapshotJson(current).toString().toByteArray(Charsets.UTF_8)
        val gz0 = gzip(raw0)
        if (fitsBudget(raw0, gz0)) return gz0

        val strippedJsonl = stripLargeInlineImages(current.router.sessionJsonl)
        current = current.copy(router = current.router.copy(sessionJsonl = strippedJsonl))
        val raw1 = encodeSnapshotJson(current).toString().toByteArray(Charsets.UTF_8)
        val gz1 = gzip(raw1)
        if (fitsBudget(raw1, gz1)) return gz1

        val truncatedJsonl = truncateLargeJsonlPayloads(current.router.sessionJsonl, SNAPSHOT_BLOCK_TEXT_LIMIT)
        current = current.copy(router = current.router.copy(sessionJsonl = truncatedJsonl))
        val raw2 = encodeSnapshotJson(current).toString().toByteArray(Charsets.UTF_8)
        val gz2 = gzip(raw2)
        if (fitsBudget(raw2, gz2)) return gz2

        if (current.blueprints.any { !it.avatar.isNullOrBlank() }) {
            current = current.copy(blueprints = current.blueprints.map { it.copy(avatar = null) })
            val raw2b = encodeSnapshotJson(current).toString().toByteArray(Charsets.UTF_8)
            val gz2b = gzip(raw2b)
            if (fitsBudget(raw2b, gz2b)) return gz2b
        }

        val lines = current.router.sessionJsonl.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.size > 2) {
            val header = lines.firstOrNull()?.takeIf { first ->
                runCatching {
                    (JSON.parseToJsonElement(first) as? JsonObject)?.str("type") == "session"
                }.getOrDefault(false)
            }
            val body = if (header != null) lines.drop(1) else lines
            var keepTail = (body.size * 2) / 3
            while (keepTail >= 1) {
                val compactedLines = buildList {
                    if (header != null) add(header)
                    addAll(body.takeLast(keepTail))
                }
                val candidate = current.copy(
                    router = current.router.copy(sessionJsonl = compactedLines.joinToString("\n")),
                )
                val rawN = encodeSnapshotJson(candidate).toString().toByteArray(Charsets.UTF_8)
                val gzN = gzip(rawN)
                if (fitsBudget(rawN, gzN)) return gzN
                if (keepTail == 1) break
                keepTail = (keepTail / 2).coerceAtLeast(1)
            }
        }

        val minimal = current.copy(
            router = current.router.copy(sessionJsonl = ""),
            blueprints = current.blueprints.map { it.copy(avatar = null) },
        )
        return gzip(encodeSnapshotJson(minimal).toString().toByteArray(Charsets.UTF_8))
    }

    fun decodeSnapshotGzip(gzipBytes: ByteArray): SuperHostSnapshotData? {
        val text = runCatching { gunzip(gzipBytes).toString(Charsets.UTF_8) }.getOrNull() ?: return null
        val obj = runCatching { JSON.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        return decodeSnapshotJson(obj)
    }

    fun encodeSnapshotJson(snapshot: SuperHostSnapshotData): JsonObject = buildJsonObject {
        put("schemaVersion", snapshot.schemaVersion)
        put("exportedAt", snapshot.exportedAt)
        put("sourceDeviceId", snapshot.sourceDeviceId)
        put("sourceDeviceName", snapshot.sourceDeviceName)
        put("epoch", snapshot.epoch)
        put(
            "router",
            buildJsonObject {
                put("sessionJsonl", snapshot.router.sessionJsonl)
                put("instructionsFileName", snapshot.router.instructionsFileName)
                snapshot.router.instructionsContent?.let { put("instructionsContent", it) }
                snapshot.router.modelPreference?.let { m ->
                    put(
                        "modelPreference",
                        buildJsonObject {
                            put("providerId", m.providerId)
                            put("modelId", m.modelId)
                            put("thinkingLevel", m.thinkingLevel.name)
                        },
                    )
                }
            },
        )
        put("settings", encodeSettings(snapshot.settings))
        put(
            "canonicalWhitelist",
            buildJsonObject {
                snapshot.canonicalWhitelist.forEach { (k, v) -> put(k, v) }
            },
        )
        put(
            "timers",
            buildJsonArray {
                snapshot.timers.forEach { t ->
                    add(
                        buildJsonObject {
                            put("name", t.name)
                            put("prompt", t.prompt)
                            put("triggerJson", t.triggerJson)
                            put("enabled", t.enabled)
                            put("targetBotId", t.targetBotId)
                            if (t.targetMemberBotRefs.isNotEmpty()) {
                                put(
                                    "targetMemberBotRefs",
                                    buildJsonArray { t.targetMemberBotRefs.forEach { add(JsonPrimitive(it)) } },
                                )
                            }
                            t.id?.takeIf { it.isNotBlank() }?.let { put("id", it) }
                            t.zoneId?.takeIf { it.isNotBlank() }?.let { put("zoneId", it) }
                            t.lastDeliveredAt?.let { put("lastDeliveredAt", it) }
                            if (t.createdAt > 0L) put("createdAt", t.createdAt)
                        },
                    )
                }
            },
        )
        if (snapshot.blueprints.isNotEmpty()) {
            put(
                "blueprints",
                buildJsonArray {
                    snapshot.blueprints.forEach { add(encodeBlueprint(it)) }
                },
            )
        }
        if (snapshot.cards.isNotEmpty()) {
            put(
                "cards",
                buildJsonArray {
                    snapshot.cards.forEach { add(encodeCardRef(it)) }
                },
            )
        }
    }

    fun decodeSnapshotJson(obj: JsonObject): SuperHostSnapshotData? {
        val sourceDeviceId = obj.str("sourceDeviceId") ?: return null
        val routerObj = obj["router"] as? JsonObject ?: return null
        val prefObj = routerObj["modelPreference"] as? JsonObject
        val modelPref = prefObj?.let { p ->
            val providerId = p.str("providerId") ?: return@let null
            val modelId = p.str("modelId") ?: return@let null
            ModelConfig(
                providerId = providerId,
                modelId = modelId,
                thinkingLevel = parseThinkingLevel(p.str("thinkingLevel")) ?: ThinkingLevel.OFF,
            )
        }
        val whitelist = LinkedHashMap<String, Boolean>()
        (obj["canonicalWhitelist"] as? JsonObject)?.forEach { (k, v) ->
            (v as? JsonPrimitive)?.booleanOrNull?.let { whitelist[k] = it }
        }
        val timers = (obj["timers"] as? JsonArray)?.mapNotNull { elem ->
            val tObj = elem as? JsonObject ?: return@mapNotNull null
            val name = tObj.str("name") ?: return@mapNotNull null
            val prompt = tObj.str("prompt") ?: return@mapNotNull null
            val triggerJson = tObj.str("triggerJson") ?: return@mapNotNull null
            SuperTimerExport(
                name = name,
                prompt = prompt,
                triggerJson = triggerJson,
                enabled = tObj.bool("enabled") ?: true,
                targetBotId = tObj.str("targetBotId") ?: SuperRuntime.SORA_TIMER_TARGET,
                targetMemberBotRefs = (tObj["targetMemberBotRefs"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { ref -> ref.isNotEmpty() } }
                    ?.distinct()
                    .orEmpty(),
                id = tObj.str("id"),
                zoneId = tObj.str("zoneId"),
                lastDeliveredAt = tObj.long("lastDeliveredAt"),
                createdAt = tObj.long("createdAt") ?: 0L,
            )
        }.orEmpty()
        return SuperHostSnapshotData(
            schemaVersion = obj.int("schemaVersion") ?: 1,
            exportedAt = obj.long("exportedAt") ?: 0L,
            sourceDeviceId = sourceDeviceId,
            sourceDeviceName = obj.str("sourceDeviceName") ?: sourceDeviceId,
            epoch = obj.long("epoch") ?: 1L,
            router = SuperRouterExport(
                sessionJsonl = routerObj.str("sessionJsonl").orEmpty(),
                instructionsFileName = routerObj.str("instructionsFileName") ?: "AGENTS.md",
                instructionsContent = routerObj.str("instructionsContent"),
                modelPreference = modelPref,
            ),
            settings = (obj["settings"] as? JsonObject)?.let(::decodeSettings) ?: SuperRuntimeSettings(),
            canonicalWhitelist = whitelist,
            timers = timers,
            blueprints = (obj["blueprints"] as? JsonArray)
                ?.mapNotNull { (it as? JsonObject)?.let(::decodeBlueprint) }
                .orEmpty(),
            cards = (obj["cards"] as? JsonArray)
                ?.mapNotNull { (it as? JsonObject)?.let(::decodeCardRef) }
                .orEmpty(),
        )
    }

    private fun stripLargeInlineImages(jsonl: String): String {
        if (jsonl.isBlank()) return jsonl
        return jsonl.lineSequence().joinToString("\n") { line ->
            if (line.isBlank()) return@joinToString line
            val parsed = runCatching { JSON.parseToJsonElement(line) }.getOrNull() ?: return@joinToString line
            transformSnapshotElement(parsed, stripImages = true, maxTextChars = Int.MAX_VALUE).toString()
        }
    }

    private fun truncateLargeJsonlPayloads(jsonl: String, maxTextChars: Int): String {
        if (jsonl.isBlank()) return jsonl
        return jsonl.lineSequence().joinToString("\n") { line ->
            if (line.isBlank()) return@joinToString line
            val parsed = runCatching { JSON.parseToJsonElement(line) }.getOrNull() ?: return@joinToString line
            transformSnapshotElement(parsed, stripImages = true, maxTextChars = maxTextChars).toString()
        }
    }

    private fun transformSnapshotElement(
        element: JsonElement,
        stripImages: Boolean,
        maxTextChars: Int,
    ): JsonElement = when (element) {
        is JsonArray -> JsonArray(element.map { transformSnapshotElement(it, stripImages, maxTextChars) })
        is JsonObject -> {
            val typeStr = (element["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val dataStr = (element["data"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (stripImages && typeStr == "image" && dataStr != null && dataStr.length >= INLINE_IMAGE_MIN_DATA_CHARS) {
                buildJsonObject {
                    put("type", "text")
                    put("text", "[Image omitted in backup snapshot]")
                }
            } else {
                buildJsonObject {
                    element.forEach { (key, value) ->
                        if (maxTextChars < Int.MAX_VALUE &&
                            (key == "text" || key == "thinking" || key == "output") &&
                            value is JsonPrimitive &&
                            value.isString &&
                            value.content.length > maxTextChars
                        ) {
                            put(key, value.content.take(maxTextChars) + "… [truncated in backup snapshot]")
                        } else {
                            put(key, transformSnapshotElement(value, stripImages, maxTextChars))
                        }
                    }
                }
            }
        }
        else -> element
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private const val MAX_DECOMPRESSED_SNAPSHOT_BYTES = 32 * 1024 * 1024

    private fun gunzip(bytes: ByteArray): ByteArray {
        GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > MAX_DECOMPRESSED_SNAPSHOT_BYTES) {
                    throw IllegalStateException("Decompressed snapshot exceeds 32 MiB safety limit")
                }
                out.write(buf, 0, read)
            }
            return out.toByteArray()
        }
    }

    private fun encodeUsage(u: SessionUsage): JsonObject = buildJsonObject {
        put("contextTokens", u.contextTokens)
        put("contextWindow", u.contextWindow)
        put("inputTokens", u.inputTokens)
        put("outputTokens", u.outputTokens)
        put("cacheReadTokens", u.cacheReadTokens)
        put("cacheWriteTokens", u.cacheWriteTokens)
        put("cost", u.cost)
    }

    private fun decodeUsage(obj: JsonObject): SessionUsage = SessionUsage(
        contextTokens = obj.long("contextTokens") ?: 0L,
        contextWindow = obj.long("contextWindow") ?: 0L,
        inputTokens = obj.long("inputTokens") ?: 0L,
        outputTokens = obj.long("outputTokens") ?: 0L,
        cacheReadTokens = obj.long("cacheReadTokens") ?: 0L,
        cacheWriteTokens = obj.long("cacheWriteTokens") ?: 0L,
        cost = (obj["cost"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
    )

    fun encodePendingQuestion(pq: PendingQuestion): JsonObject = buildJsonObject {
        put("requestId", pq.requestId)
        put("sessionId", pq.sessionId)
        put("toolCallId", pq.toolCallId)
        put(
            "questions",
            buildJsonArray {
                pq.questions.forEach { q ->
                    add(
                        buildJsonObject {
                            put("id", q.id)
                            q.header?.let { put("header", it) }
                            put("question", q.question)
                            put("multiSelect", q.multiSelect)
                            put(
                                "options",
                                buildJsonArray {
                                    q.options.forEach { opt ->
                                        add(
                                            buildJsonObject {
                                                put("label", opt.label)
                                                opt.description?.let { put("description", it) }
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                }
            },
        )
    }

    fun decodePendingQuestion(obj: JsonObject): PendingQuestion? {
        val requestId = obj.str("requestId") ?: return null
        val questions = (obj["questions"] as? JsonArray).orEmpty().mapNotNull { elem ->
            val qObj = elem as? JsonObject ?: return@mapNotNull null
            val qId = qObj.str("id") ?: return@mapNotNull null
            val text = qObj.str("question") ?: return@mapNotNull null
            val options = (qObj["options"] as? JsonArray).orEmpty().mapNotNull { oElem ->
                val oObj = oElem as? JsonObject ?: return@mapNotNull null
                val label = oObj.str("label") ?: return@mapNotNull null
                QuestionOption(label = label, description = oObj.str("description"))
            }
            UserQuestion(
                id = qId,
                header = qObj.str("header"),
                question = text,
                options = options,
                multiSelect = qObj.bool("multiSelect") ?: false,
            )
        }
        return PendingQuestion(
            requestId = requestId,
            sessionId = obj.str("sessionId").orEmpty(),
            toolCallId = obj.str("toolCallId").orEmpty(),
            questions = questions,
        )
    }

    fun encodeArtifactRef(art: DispatchedArtifactRef): JsonObject = buildJsonObject {
        put("artifactId", art.artifactId)
        put("botRef", art.botRef)
        put("kind", art.kind)
        put("path", art.path)
        put("name", art.name)
        art.title?.let { put("title", it) }
        art.mimeType?.let { put("mimeType", it) }
        art.sizeBytes?.let { put("sizeBytes", it) }
        art.remoteDeviceId?.let { put("remoteDeviceId", it) }
        art.remoteBotId?.let { put("remoteBotId", it) }
        art.remoteArtifactId?.let { put("remoteArtifactId", it) }
        put("createdAt", art.createdAt)
    }

    fun decodeArtifactRef(obj: JsonObject): DispatchedArtifactRef? {
        val artifactId = obj.str("artifactId") ?: return null
        return DispatchedArtifactRef(
            artifactId = artifactId,
            botRef = obj.str("botRef").orEmpty(),
            kind = obj.str("kind") ?: "file",
            path = obj.str("path").orEmpty(),
            name = obj.str("name") ?: artifactId,
            title = obj.str("title"),
            mimeType = obj.str("mimeType"),
            sizeBytes = obj.long("sizeBytes"),
            remoteDeviceId = obj.str("remoteDeviceId"),
            remoteBotId = obj.str("remoteBotId"),
            remoteArtifactId = obj.str("remoteArtifactId"),
            createdAt = obj.long("createdAt") ?: 0L,
        )
    }

    fun encodeCardRef(card: DispatchedCardRef): JsonObject = buildJsonObject {
        put("cardId", card.cardId)
        put("botRef", card.botRef)
        put("toolName", card.toolName)
        card.title?.let { put("title", it) }
        put("argsJson", card.argsJson)
        put("outputText", card.outputText)
        put("detailsJson", card.detailsJson)
        put("payloadJson", card.payloadJson)
        put("createdAt", card.createdAt)
    }

    fun decodeCardRef(obj: JsonObject): DispatchedCardRef? {
        val cardId = obj.str("cardId") ?: return null
        return DispatchedCardRef(
            cardId = cardId,
            botRef = obj.str("botRef").orEmpty(),
            toolName = obj.str("toolName").orEmpty(),
            title = obj.str("title"),
            argsJson = obj.str("argsJson") ?: "{}",
            outputText = obj.str("outputText").orEmpty(),
            detailsJson = obj.str("detailsJson").orEmpty(),
            payloadJson = obj.str("payloadJson") ?: "{}",
            createdAt = obj.long("createdAt") ?: 0L,
        )
    }

    fun parseThinkingLevel(raw: String?): ThinkingLevel? {
        val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return ThinkingLevel.entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.stringList(key: String): List<String> =
        (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
}
