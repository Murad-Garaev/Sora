package io.github.sadami3066.sora.runtime

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class SuperHostMode {
    LOCAL_STANDALONE,
    LOCAL_HOST,
    REMOTE_CLIENT,
    REMOTE_OFFLINE,
    HANDOVER_SWITCHING,
}

enum class SuperHostNoticeKind {
    MODEL_FALLBACK,
    MESH_UPGRADE,
    SYNCING_SNAPSHOT,
    SYNC_FAILED,
}

data class SuperHostStatus(
    val mode: SuperHostMode = SuperHostMode.LOCAL_STANDALONE,
    val selfDeviceId: String = SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
    val hostDeviceId: String? = null,
    val hostDeviceName: String = "",
    val hostPlatform: String = "",
    val epoch: Long = 0L,
    val hostOnline: Boolean = true,
    val lastSyncedAt: Long? = null,
    val notice: String? = null,
    val noticeKind: SuperHostNoticeKind? = null,
    val noticeArg: String? = null,
    val error: String? = null,
) {
    val isReadOnlyOffline: Boolean
        get() = mode == SuperHostMode.REMOTE_OFFLINE || mode == SuperHostMode.HANDOVER_SWITCHING
}

data class SuperCallerContext(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
)

data class SuperHostCandidate(
    val deviceId: String,
    val name: String,
    val platform: String,
    val online: Boolean,
    val supportsSuperHost: Boolean,
    val isSelf: Boolean,
    val isCurrentHost: Boolean,
    val lastSeen: Long = 0L,
    val remoteAccessDisabled: Boolean = false,
)

data class SuperModelCatalog(
    val providers: List<ProviderSummary> = emptyList(),
    val modelsByProvider: Map<String, List<ModelOption>> = emptyMap(),
)

data class SuperRouterExport(
    val sessionJsonl: String = "",
    val instructionsFileName: String = "AGENTS.md",
    val instructionsContent: String? = null,
    val modelPreference: ModelConfig? = null,
)

data class SuperTimerExport(
    val name: String,
    val prompt: String,
    val triggerJson: String,
    val enabled: Boolean,
    val targetBotId: String = SuperRuntime.SORA_TIMER_TARGET,
    val targetMemberBotRefs: List<String> = emptyList(),
    val id: String? = null,
    val zoneId: String? = null,
    val lastDeliveredAt: Long? = null,
    val createdAt: Long = 0L,
)

data class SuperHostSnapshotData(
    val schemaVersion: Int = 1,
    val exportedAt: Long = System.currentTimeMillis(),
    val sourceDeviceId: String,
    val sourceDeviceName: String,
    val epoch: Long,
    val router: SuperRouterExport,
    val settings: SuperRuntimeSettings = SuperRuntimeSettings(),
    val canonicalWhitelist: Map<String, Boolean> = emptyMap(),
    val timers: List<SuperTimerExport> = emptyList(),
    val blueprints: List<BotBlueprint> = emptyList(),
    val cards: List<DispatchedCardRef> = emptyList(),
)

sealed interface SuperSwitchHostResult {
    data class Switched(
        val hostDeviceId: String,
        val epoch: Long,
        val modelFallbackNotice: String? = null,
    ) : SuperSwitchHostResult

    data class NeedsBusyConfirmation(val hostDeviceName: String) : SuperSwitchHostResult

    data class Failed(val message: String, val code: String = "error") : SuperSwitchHostResult
}

data class BotCapabilitiesSummary(
    val skills: List<String> = emptyList(),
    val plugins: List<String> = emptyList(),
    val mcpServers: List<String> = emptyList(),
    val screenTools: Boolean = false,
    val miniappTools: Boolean = false,
    val browserTools: Boolean = false,
    val memoryDispatch: Boolean = false,
    val memoryScope: MemoryAccessScope = MemoryAccessScope.PERSONAL,
    val disabledBaseTools: List<String> = emptyList(),
    val systemShell: String? = null,
)

data class BotBlueprint(
    val ref: String,
    val botId: String,
    val name: String,
    val avatar: String? = null,
    val intro: String = "",
    val deviceId: String = SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
    val deviceName: String = "",
    val online: Boolean = true,
    val capabilities: BotCapabilitiesSummary = BotCapabilitiesSummary(),
    val enabledInSuper: Boolean = true,
    val defaultModel: ModelConfig? = null,
    val busy: Boolean = false,
    val groupId: String? = null,
    val groupName: String? = null,
    val groupWorkingDir: String? = null,
) {
    fun isOnDevice(targetDeviceId: String): Boolean = deviceId == targetDeviceId
}

enum class BotDispatchStatus {
    QUEUED,
    RUNNING,
    WAITING_INPUT,
    STALLED,
}

val BotDispatchStatus.isActive: Boolean
    get() = this == BotDispatchStatus.QUEUED ||
        this == BotDispatchStatus.RUNNING ||
        this == BotDispatchStatus.WAITING_INPUT ||
        this == BotDispatchStatus.STALLED

data class BotDispatchRecord(
    val dispatchId: String,
    val botRef: String,
    val botId: String,
    val botName: String,
    val botAvatar: String? = null,
    val deviceId: String = SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
    val deviceName: String = "",
    val status: BotDispatchStatus,
    val promptPreview: String,
    val activeStepText: String? = null,
    val pendingQuestion: PendingQuestion? = null,
    val startedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val lastProgressAt: Long = 0L,
    val linkOffline: Boolean = false,
) {
    fun isOnDevice(targetDeviceId: String): Boolean = deviceId == targetDeviceId
}

sealed interface BotDispatchProgressEvent {
    val botRef: String
    val dispatchId: String

    data class StatusChanged(
        override val botRef: String,
        override val dispatchId: String,
        val status: BotDispatchStatus,
        val activeStepText: String? = null,
        val isProgress: Boolean = true,
    ) : BotDispatchProgressEvent

    data class ApprovalRequested(
        override val botRef: String,
        override val dispatchId: String,
        val question: PendingQuestion,
    ) : BotDispatchProgressEvent

    data class ApprovalResolved(
        override val botRef: String,
        override val dispatchId: String,
        val requestId: String,
    ) : BotDispatchProgressEvent
}

sealed interface BotDispatchMilestone {
    val dispatchId: String
    val botRef: String
    val botName: String
    val timestamp: Long

    data class Completed(
        override val dispatchId: String,
        override val botRef: String,
        override val botName: String,
        val summary: String,
        val artifacts: List<DispatchedArtifactRef> = emptyList(),
        val cards: List<DispatchedCardRef> = emptyList(),
        override val timestamp: Long = System.currentTimeMillis(),
    ) : BotDispatchMilestone

    data class Failed(
        override val dispatchId: String,
        override val botRef: String,
        override val botName: String,
        val error: String,
        val artifacts: List<DispatchedArtifactRef> = emptyList(),
        val cards: List<DispatchedCardRef> = emptyList(),
        override val timestamp: Long = System.currentTimeMillis(),
    ) : BotDispatchMilestone

    data class Stalled(
        override val dispatchId: String,
        override val botRef: String,
        override val botName: String,
        val elapsedMs: Long,
        val lastStepText: String? = null,
        override val timestamp: Long = System.currentTimeMillis(),
    ) : BotDispatchMilestone

    data class WaitingInputTimeout(
        override val dispatchId: String,
        override val botRef: String,
        override val botName: String,
        val requestId: String,
        val questions: List<UserQuestion>,
        val waitedMs: Long,
        override val timestamp: Long = System.currentTimeMillis(),
    ) : BotDispatchMilestone

    data class Aborted(
        override val dispatchId: String,
        override val botRef: String,
        override val botName: String,
        override val timestamp: Long = System.currentTimeMillis(),
    ) : BotDispatchMilestone
}

data class BotInspectResult(
    val botRef: String,
    val botId: String,
    val botName: String,
    val deviceId: String,
    val busy: Boolean,
    val activeStepText: String? = null,
    val historyMessages: List<AssistantMessage> = emptyList(),
    val pendingQuestion: PendingQuestion? = null,
    val usage: SessionUsage? = null,
    val activeDispatch: BotDispatchRecord? = null,
)

data class SuperRuntimeSettings(
    val stallTimeoutMs: Long = 10 * 60_000L,
    val questionTimeoutMs: Long = 3 * 60_000L,
    val coalesceWindowMs: Long = 1_500L,
    val receiptMaxChars: Int = 1_500,
) {
    fun normalized(): SuperRuntimeSettings = copy(
        stallTimeoutMs = (stallTimeoutMs / 60_000L).toInt().coerceIn(0, MAX_STALL_TIMEOUT_MINUTES) * 60_000L,
        questionTimeoutMs = (questionTimeoutMs / 60_000L).toInt().coerceIn(0, MAX_QUESTION_TIMEOUT_MINUTES) * 60_000L,
        coalesceWindowMs = coalesceWindowMs.coerceIn(0L, MAX_COALESCE_WINDOW_MS),
        receiptMaxChars = receiptMaxChars.coerceIn(MIN_RECEIPT_CHARS, MAX_RECEIPT_CHARS),
    )

    companion object {
        const val MAX_STALL_TIMEOUT_MINUTES = 60
        const val MAX_QUESTION_TIMEOUT_MINUTES = 180
        const val MAX_COALESCE_WINDOW_MS = 10_000L
        const val MIN_RECEIPT_CHARS = 500
        const val MAX_RECEIPT_CHARS = 10_000
    }
}

data class SuperSettingsPatch(
    val stallTimeoutMs: Long? = null,
    val questionTimeoutMs: Long? = null,
    val coalesceWindowMs: Long? = null,
    val receiptMaxChars: Int? = null,
) {
    fun hasAnyField(): Boolean =
        stallTimeoutMs != null ||
            questionTimeoutMs != null ||
            coalesceWindowMs != null ||
            receiptMaxChars != null

    fun applyTo(base: SuperRuntimeSettings): SuperRuntimeSettings = base.copy(
        stallTimeoutMs = stallTimeoutMs ?: base.stallTimeoutMs,
        questionTimeoutMs = questionTimeoutMs ?: base.questionTimeoutMs,
        coalesceWindowMs = coalesceWindowMs ?: base.coalesceWindowMs,
        receiptMaxChars = receiptMaxChars ?: base.receiptMaxChars,
    ).normalized()
}

data class SuperTimerItem(
    val id: String,
    val name: String,
    val prompt: String,
    val triggerType: String,
    val date: String? = null,
    val time: String? = null,
    val days: List<Int> = emptyList(),
    val cronExpression: String? = null,
    val enabled: Boolean = true,
    val targetBotId: String = SuperRuntime.SORA_TIMER_TARGET,
    val targetMemberBotRefs: List<String> = emptyList(),
    val nextRunAt: Long? = null,
    val lastDeliveredAt: Long? = null,
    val lastError: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

data class SuperTimerSaveRequest(
    val name: String,
    val prompt: String,
    val triggerType: String,
    val date: String? = null,
    val time: String? = null,
    val days: List<Int> = emptyList(),
    val cronExpression: String? = null,
    val enabled: Boolean = true,
    val targetBotId: String = SuperRuntime.SORA_TIMER_TARGET,
    val targetMemberBotRefs: List<String> = emptyList(),
)

data class SuperThreadState(
    val messages: List<AssistantMessage> = emptyList(),
    val busy: Boolean = false,
    val streamingText: String = "",
    val streamingReasoning: String = "",
    val streamingSteps: List<AssistantStep> = emptyList(),
    val activeToolText: String? = null,
    val providerId: String = "",
    val modelId: String = "",
    val modelLabel: String = "",
    val thinkingLevel: ThinkingLevel = ThinkingLevel.OFF,
    val thinkingLevels: List<ThinkingLevel> = listOf(ThinkingLevel.OFF),
    val usage: SessionUsage? = null,
    val pendingQuestion: PendingQuestion? = null,
    val ready: Boolean = false,
    val error: String? = null,
    val archivedCount: Int = 0,
)

interface SuperRuntime {
    val threadState: StateFlow<SuperThreadState>
    val activeDispatches: StateFlow<List<BotDispatchRecord>>
    val blueprints: StateFlow<List<BotBlueprint>>
    val pendingBotQuestions: StateFlow<List<PendingQuestion>>
    val dispatchProgress: SharedFlow<BotDispatchProgressEvent>
    val superThreadEvents: SharedFlow<RuntimeEvent>
    val hostStatus: StateFlow<SuperHostStatus>
        get() = DEFAULT_LOCAL_HOST_STATUS
    val selfDeviceId: String
        get() = hostStatus.value.selfDeviceId

    fun bindTimerHandler()
    suspend fun ensureStarted()
    suspend fun send(text: String, images: List<ImagePart> = emptyList())
    suspend fun send(
        text: String,
        images: List<ImagePart> = emptyList(),
        caller: SuperCallerContext?,
    ) = send(text, images)
    suspend fun steer(text: String, images: List<ImagePart> = emptyList())
    suspend fun steer(
        text: String,
        images: List<ImagePart> = emptyList(),
        caller: SuperCallerContext?,
    ) = steer(text, images)
    fun abortSuper()
    suspend fun compactSuper()
    suspend fun archiveAndResetSuper()
    suspend fun answerSuperQuestion(requestId: String, answers: List<QuestionAnswer>)
    suspend fun cancelSuperQuestion(requestId: String)
    suspend fun answerBotQuestion(botRef: String, requestId: String, answers: List<QuestionAnswer>)
    suspend fun dismissBotQuestion(botRef: String, requestId: String)
    suspend fun stopDispatchedBot(botRef: String)
    suspend fun inspectBot(botRef: String, tail: Int = 30): BotInspectResult?
    suspend fun setBotEnabledInSuper(botRef: String, enabled: Boolean)
    suspend fun refreshBlueprints()
    suspend fun changeSuperModel(providerId: String, modelId: String, thinkingLevel: ThinkingLevel)
    suspend fun changeSuperThinking(thinkingLevel: ThinkingLevel)
    suspend fun resolveArtifactFile(refOrPath: String): File?
    fun cardById(cardId: String): DispatchedCardRef?
    fun allCards(): List<DispatchedCardRef> = emptyList()
    fun dismissError()
    fun dismissHostNotice() {}
    suspend fun listSuperModels(): SuperModelCatalog? = null
    suspend fun readSuperSettings(): SuperRuntimeSettings? = null
    suspend fun updateSuperSettings(settings: SuperRuntimeSettings): SuperRuntimeSettings? = null
    suspend fun patchSuperSettings(patch: SuperSettingsPatch): SuperRuntimeSettings? =
        updateSuperSettings(patch.applyTo(readSuperSettings() ?: SuperRuntimeSettings()))
    suspend fun readSuperInstructions(): String? = null
    suspend fun writeSuperInstructions(content: String) {}
    suspend fun listSuperTimers(): List<SuperTimerItem> = emptyList()
    suspend fun saveSuperTimer(id: String?, request: SuperTimerSaveRequest): SuperTimerItem? = null
    suspend fun toggleSuperTimer(id: String, enabled: Boolean): SuperTimerItem? = null
    suspend fun deleteSuperTimer(id: String): Boolean = false
    suspend fun runSuperTimerNow(id: String): Boolean = false
    suspend fun stageClientAttachment(name: String, file: File): String? = file.absolutePath
    suspend fun retryHostConnection() {}
    suspend fun forceTakeoverWithoutSnapshot() {}

    companion object {
        private val DEFAULT_LOCAL_HOST_STATUS: StateFlow<SuperHostStatus> =
            MutableStateFlow(SuperHostStatus())

        const val DEFAULT_LOCAL_DEVICE_ID = "local"
        const val HOME_BOT_REF = "bot:$DEFAULT_LOCAL_DEVICE_ID:home"
        const val SUPER_THREAD_SESSION_ID = "super:router"
        const val SORA_TIMER_TARGET = "sora"
        const val GROUP_TIMER_TARGET_PREFIX = "group:"
        const val BOT_ARTIFACT_SCHEME = "bot-artifact://"
        const val CANONICAL_BOT_PREFIX = "bot:"

        fun groupTimerTarget(groupId: String): String = "$GROUP_TIMER_TARGET_PREFIX${groupId.trim()}"

        fun isGroupTimerTarget(target: String): Boolean {
            val clean = target.trim()
            return clean.startsWith(GROUP_TIMER_TARGET_PREFIX) &&
                clean.length > GROUP_TIMER_TARGET_PREFIX.length
        }

        fun groupIdFromTimerTarget(target: String): String? {
            val clean = target.trim()
            return if (clean.startsWith(GROUP_TIMER_TARGET_PREFIX)) {
                clean.removePrefix(GROUP_TIMER_TARGET_PREFIX).trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
        }

        fun isSuperManagedTimerTarget(target: String): Boolean {
            val clean = target.trim()
            return clean == SORA_TIMER_TARGET || isGroupTimerTarget(clean)
        }

        fun localBotRef(botId: String, selfDeviceId: String = DEFAULT_LOCAL_DEVICE_ID): String =
            canonicalBotRef(selfDeviceId, botId)

        fun remoteBotRef(deviceId: String, botId: String): String =
            canonicalBotRef(deviceId, botId)

        fun canonicalBotRef(deviceId: String, botId: String): String {
            val cleanDevice = deviceId.trim().ifEmpty { DEFAULT_LOCAL_DEVICE_ID }
            val cleanBot = botId.trim()
            return "$CANONICAL_BOT_PREFIX$cleanDevice:$cleanBot"
        }

        fun parseCanonicalBotRef(ref: String): Pair<String, String>? {
            val clean = ref.trim()
            if (!clean.startsWith(CANONICAL_BOT_PREFIX)) return null
            val rest = clean.removePrefix(CANONICAL_BOT_PREFIX)
            val colon = rest.indexOf(':')
            if (colon <= 0 || colon >= rest.lastIndex) return null
            val deviceId = rest.substring(0, colon).trim()
            val botId = rest.substring(colon + 1).trim()
            if (deviceId.isEmpty() || botId.isEmpty()) return null
            return deviceId to botId
        }

        fun parseAnyBotRef(
            ref: String,
            fallbackLocalDeviceId: String = DEFAULT_LOCAL_DEVICE_ID,
        ): Pair<String, String>? {
            parseCanonicalBotRef(ref)?.let { return it }
            val clean = ref.trim()
            if (clean.startsWith("local:")) {
                val botId = clean.removePrefix("local:").trim()
                if (botId.isNotEmpty()) {
                    return fallbackLocalDeviceId.trim().ifEmpty { DEFAULT_LOCAL_DEVICE_ID } to botId
                }
            }
            if (clean.startsWith("remote:")) {
                val rest = clean.removePrefix("remote:")
                val colon = rest.indexOf(':')
                if (colon > 0 && colon < rest.lastIndex) {
                    val dev = rest.substring(0, colon).trim()
                    val botId = rest.substring(colon + 1).trim()
                    if (dev.isNotEmpty() && botId.isNotEmpty()) return dev to botId
                }
            }
            return null
        }

        fun toCanonicalBotRef(botRef: String, hostDeviceId: String): String {
            val targetDevice = hostDeviceId.trim().ifEmpty { DEFAULT_LOCAL_DEVICE_ID }
            val parsed = parseAnyBotRef(botRef, targetDevice) ?: return botRef.trim()
            val resolvedDevice = if (parsed.first == DEFAULT_LOCAL_DEVICE_ID) targetDevice else parsed.first
            return canonicalBotRef(resolvedDevice, parsed.second)
        }

        fun fromCanonicalBotRef(canonicalRef: String, selfDeviceId: String): String =
            toCanonicalBotRef(canonicalRef, selfDeviceId)

        fun botArtifactUri(botRef: String, artifactId: String): String =
            "$BOT_ARTIFACT_SCHEME$botRef/$artifactId"
    }
}
