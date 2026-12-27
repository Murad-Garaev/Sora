package io.github.sadami3066.sora.host.server

import io.github.sadami3066.sora.host.brand.AppBrand
import io.github.sadami3066.sora.host.config.HostSuperSettings
import io.github.sadami3066.sora.runtime.ActiveRunSnapshot
import io.github.sadami3066.sora.runtime.AssistantMessage
import io.github.sadami3066.sora.runtime.AssistantStep
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.InputQueueKind
import io.github.sadami3066.sora.runtime.InterruptedRun
import io.github.sadami3066.sora.runtime.MemoryAuditEntry
import io.github.sadami3066.sora.runtime.MemoryBlock
import io.github.sadami3066.sora.runtime.MemoryEntity
import io.github.sadami3066.sora.runtime.MemoryEntityRelation
import io.github.sadami3066.sora.runtime.MemoryEvent
import io.github.sadami3066.sora.runtime.MemoryOverview
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.QueuedInput
import io.github.sadami3066.sora.runtime.SessionUsage
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.ToolTrace
import io.github.sadami3066.sora.runtime.TurnNotice
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class ServeLockInfo(
    val pid: Long,
    val port: Int,
    val token: String,
    val startedAt: Long,
)

@Serializable
data class ApiErrorResponse(
    val error: String,
    val code: String? = null,
)

@Serializable
data class HealthResponse(
    val ok: Boolean = true,
    val version: String = AppBrand.VERSION,
)

@Serializable
data class StatusResponse(
    val version: String,
    val homeDir: String,
    val pid: Long,
    val port: Int,
    val relayState: String,
    val relayOrigin: String? = null,
    val relayDeviceId: String? = null,
    val relayDeviceName: String? = null,
    val botsCount: Int,
    val busySessionsCount: Int,
    val mcpServersCount: Int,
    val memoryEntities: Int,
    val memoryEvents: Int,
    val activeTimersCount: Int,
)

@Serializable
data class BotDto(
    val id: String,
    val name: String,
    val cwd: String,
    val customCwd: String? = null,
    val isHome: Boolean,
    val avatar: String? = null,
    val intro: String? = null,
    val defaultModel: String? = null,
    val defaultThinkingLevel: String? = null,
    val hasAgentsDoc: Boolean = false,
    val memoryScope: String = "personal",
    val memoryDispatch: Boolean = false,
    val enabledInSuper: Boolean = true,
    val busy: Boolean = false,
    val isRemote: Boolean = false,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val remoteBotId: String? = null,
    val online: Boolean = true,
    val capabilities: List<String> = emptyList(),
    val groupId: String? = null,
    val groupName: String? = null,
    val lastMessagePreview: String? = null,
    val lastMessageAt: Long? = null,
)

@Serializable
data class AddBotRequest(
    val name: String? = null,
    val model: String? = null,
    val thinkingLevel: String? = null,
    val intro: String? = null,
    val targetDeviceId: String? = null,
    val avatar: String? = null,
    val enabledInSuper: Boolean = true,
    val customCwd: String? = null,
)

@Serializable
data class SlashCommandDto(
    val name: String,
    val description: String = "",
    val source: String = "builtin",
)

@Serializable
data class RemoteBotModelsResponse(
    val providers: List<ProviderDto> = emptyList(),
    val currentProviderId: String? = null,
    val currentModelId: String? = null,
    val currentThinkingLevel: String? = null,
)

@Serializable
data class UpdateBotRequest(
    val name: String? = null,
    val intro: String? = null,
    val clearIntro: Boolean = false,
    val avatar: String? = null,
    val clearAvatar: Boolean = false,
    val defaultModel: String? = null,
    val defaultThinkingLevel: String? = null,
    val updateDefaultModel: Boolean = false,
    val enabledInSuper: Boolean? = null,
    val customCwd: String? = null,
    val clearCustomCwd: Boolean = false,
)

@Serializable
data class AgentDocDto(
    val exists: Boolean,
    val fileName: String = "AGENTS.md",
    val content: String = "",
    val isOverride: Boolean = false,
)

@Serializable
data class SaveAgentDocRequest(
    val content: String,
)

@Serializable
data class BotCapabilityPluginDto(
    val id: String,
    val name: String,
)

@Serializable
data class SkillSummaryDto(
    val name: String,
    val description: String = "",
)

@Serializable
data class BotPolicyDto(
    val allCapabilities: Boolean = true,
    val skills: List<String> = emptyList(),
    val plugins: List<String> = emptyList(),
    val mcpServers: List<String> = emptyList(),
    val availableSkills: List<String> = emptyList(),
    val availableSkillItems: List<SkillSummaryDto> = emptyList(),
    val availablePlugins: List<BotCapabilityPluginDto> = emptyList(),
    val availableMcpServers: List<String> = emptyList(),
    val screenTools: Boolean = false,
    val screenToolsSupported: Boolean = false,
    val screenToolsReady: Boolean = false,
    val miniappTools: Boolean = false,
    val miniappToolsSupported: Boolean = false,
    val browserTools: Boolean = false,
    val browserToolsSupported: Boolean = false,
    val browserToolsReady: Boolean = false,
    val memoryScope: String = "personal",
    val memoryDispatch: Boolean = false,
    val superEnabled: Boolean = false,
    val disabledBaseTools: List<String> = emptyList(),
    val availableBaseTools: List<io.github.sadami3066.sora.runtime.BaseToolDescriptor> = emptyList(),
)

@Serializable
data class UpdateBotPolicyRequest(
    val allCapabilities: Boolean? = null,
    val skills: List<String>? = null,
    val plugins: List<String>? = null,
    val mcpServers: List<String>? = null,
    val screenTools: Boolean? = null,
    val miniappTools: Boolean? = null,
    val browserTools: Boolean? = null,
    val memoryScope: String? = null,
    val memoryDispatch: Boolean? = null,
    val superEnabled: Boolean? = null,
    val disabledBaseTools: List<String>? = null,
)

@Serializable
data class RelayStatusDto(
    val enrolled: Boolean,
    val state: String,
    val origin: String? = null,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val allowRemote: Boolean = true,
    val superHostDeviceId: String? = null,
)

@Serializable
data class RelayDeviceDto(
    val deviceId: String,
    val name: String,
    val platform: String,
    val online: Boolean,
    val lastSeen: Long,
    val botCount: Int,
    val capabilities: List<String> = emptyList(),
    val isSelf: Boolean = false,
    val isSuperHost: Boolean = false,
)

@Serializable
data class RenameDeviceRequest(
    val name: String,
)

@Serializable
data class AllowRemoteRequest(
    val allowRemote: Boolean,
)

@Serializable
data class QuestionOptionDto(
    val label: String,
    val description: String? = null,
)

@Serializable
data class UserQuestionDto(
    val id: String,
    val header: String? = null,
    val question: String,
    val options: List<QuestionOptionDto> = emptyList(),
    val multiSelect: Boolean = false,
)

@Serializable
data class PendingQuestionDto(
    val requestId: String,
    val sessionId: String,
    val toolCallId: String,
    val questions: List<UserQuestionDto> = emptyList(),
)

@Serializable
data class QuestionAnswerDto(
    val questionId: String,
    val selected: List<String> = emptyList(),
    val custom: String? = null,
    val skipped: Boolean = false,
)

@Serializable
data class PairCodeResponse(
    val link: String,
    val expiresAt: Long? = null,
)

@Serializable
data class RelayPairRequest(
    val link: String,
    val loginSecret: String? = null,
    val deviceName: String? = null,
)

@Serializable
data class AnswerQuestionRequest(
    val answers: List<QuestionAnswerDto> = emptyList(),
)

@Serializable
data class SseTicketResponse(
    val ticket: String,
    val expiresInSeconds: Int = 30,
)

@Serializable
data class ResetBotSessionResponse(
    val botId: String,
    val newSessionId: String,
    val archivedId: String? = null,
)

@Serializable
data class ArchivedSessionSummaryDto(
    val archiveId: String,
    val botId: String,
    val archivedAt: Long,
    val messageCount: Int,
    val preview: String = "",
)

@Serializable
data class ArchivedSessionDetailDto(
    val archiveId: String,
    val botId: String,
    val messages: List<MessageDto> = emptyList(),
)

@Serializable
data class RewindBotRequest(
    val beforeUserTurnIndex: Int,
)

@Serializable
data class ToolImageDto(
    val mimeType: String,
    val dataUrl: String,
)

@Serializable
data class ToolTraceDto(
    val id: Long,
    val callId: String,
    val name: String,
    val arguments: Map<String, String> = emptyMap(),
    val status: String,
    val output: String? = null,
    val error: String? = null,
    val startedAt: Long = 0L,
    val durationMs: Long? = null,
    val images: List<ToolImageDto> = emptyList(),
)

@Serializable
data class CapabilitiesDeltaDto(
    val toolsAdded: List<String> = emptyList(),
    val toolsRemoved: List<String> = emptyList(),
    val skillsAdded: List<String> = emptyList(),
    val skillsRemoved: List<String> = emptyList(),
)

@Serializable
data class MessageStepDto(
    val kind: String,
    val id: Long,
    val text: String? = null,
    val tool: ToolTraceDto? = null,
    val customType: String? = null,
    val payload: String? = null,
    val capabilitiesDelta: CapabilitiesDeltaDto? = null,
)

@Serializable
data class MessageSummaryDto(
    val kind: String,
    val text: String,
    val tokensBefore: Long? = null,
    val tokensAfter: Long? = null,
    val fromId: String? = null,
)

@Serializable
data class MessageDto(
    val id: Long,
    val role: String,
    val text: String,
    val streaming: Boolean = false,
    val status: String,
    val startedAt: Long = 0L,
    val finishedAt: Long? = null,
    val runId: String = "",
    val error: String? = null,
    val reminder: String? = null,
    val retrying: Boolean = false,
    val notice: String? = null,
    val capabilitiesDelta: CapabilitiesDeltaDto? = null,
    val summary: MessageSummaryDto? = null,
    val customType: String? = null,
    val customPayload: String? = null,
    val injectedSource: String? = null,
    val steps: List<MessageStepDto> = emptyList(),
)

@Serializable
data class SessionModelDto(
    val providerId: String,
    val modelId: String,
    val thinkingLevel: String,
)

@Serializable
data class SessionUsageDto(
    val contextTokens: Long = 0L,
    val contextWindow: Long = 0L,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val cost: Double = 0.0,
    val compactionTriggerPercent: Int = 75,
)

@Serializable
data class CompactResponse(
    val ok: Boolean,
    val status: String,
    val tokensBefore: Long? = null,
    val tokensAfter: Long? = null,
    val message: String? = null,
)

@Serializable
data class QueuedInputDto(
    val kind: String,
    val text: String,
)

@Serializable
data class RemoveQueueItemRequest(
    val kind: String? = null,
    val text: String? = null,
    val clearAll: Boolean = false,
)

@Serializable
data class PromoteQueueItemRequest(
    val text: String,
)

@Serializable
data class ImageAttachmentDto(
    val data: String,
    val mimeType: String,
    val name: String? = null,
)

@Serializable
data class StageAttachmentRequest(
    val name: String,
    val mimeType: String = "",
    val dataBase64: String,
)

@Serializable
data class StagedAttachmentDto(
    val id: String,
    val name: String,
    val mime: String,
    val size: Long,
    val path: String,
    val relativePath: String,
    val kind: String,
)

@Serializable
data class ActiveRunSnapshotDto(
    val runId: String,
    val startedAt: Long,
    val text: String = "",
    val reasoning: String = "",
    val activity: String? = null,
    val tools: List<ToolTraceDto> = emptyList(),
)

@Serializable
data class InterruptedRunDto(
    val runId: String,
    val sessionId: String,
    val startedAt: Long,
    val updatedAt: Long = startedAt,
    val lastPhase: String? = null,
    val lastToolName: String? = null,
    val promptPreview: String? = null,
)

@Serializable
data class SessionDetailDto(
    val sessionId: String,
    val botId: String? = null,
    val title: String? = null,
    val cwd: String? = null,
    val busy: Boolean = false,
    val model: SessionModelDto? = null,
    val usage: SessionUsageDto? = null,
    val messages: List<MessageDto> = emptyList(),
    val totalMessages: Int = messages.size,
    val hasMore: Boolean = false,
    val nextBefore: Int? = null,
    val userTurnOffset: Int = 0,
    val queuedInputs: List<QueuedInputDto> = emptyList(),
    val pendingQuestion: PendingQuestionDto? = null,
    val activeRunSnapshot: ActiveRunSnapshotDto? = null,
    val interruptedRun: InterruptedRunDto? = null,
)

@Serializable
data class PromptRequest(
    val text: String = "",
    val steer: Boolean = false,
    val images: List<ImageAttachmentDto> = emptyList(),
)

@Serializable
data class StageFolderAttachmentRequest(
    val path: String = "",
)

@Serializable
data class SetModelRequest(
    val providerId: String,
    val modelId: String,
    val thinkingLevel: String = ThinkingLevel.OFF.name,
)

@Serializable
data class WorkspaceFileEntryDto(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L,
    val modifiedAt: Long = 0L,
)

@Serializable
data class WorkspaceFileListResponse(
    val botId: String,
    val root: String,
    val path: String,
    val entries: List<WorkspaceFileEntryDto>,
)

@Serializable
data class WorkspaceFileReadResponse(
    val botId: String,
    val path: String,
    val content: String = "",
    val sizeBytes: Long = 0L,
    val truncated: Boolean = false,
    val isBinary: Boolean = false,
    val mtimeMs: Long? = null,
)

@Serializable
data class UploadWorkspaceFileRequest(
    val path: String,
    val dataBase64: String,
    val overwrite: Boolean = true,
    val expectedMtimeMs: Long? = null,
)

@Serializable
data class UploadWorkspaceFileResponse(
    val ok: Boolean = true,
    val mtimeMs: Long? = null,
)

@Serializable
data class WorkspaceMkdirRequest(
    val path: String,
)

@Serializable
data class WorkspaceRenameRequest(
    val from: String,
    val to: String,
)

@Serializable
data class WorkspaceSearchResponse(
    val botId: String,
    val query: String,
    val entries: List<WorkspaceFileEntryDto> = emptyList(),
)

@Serializable
data class GitChangedFileDto(
    val path: String,
    val indexStatus: String,
    val workTreeStatus: String,
)

@Serializable
data class GitStatusResponse(
    val isGitRepo: Boolean,
    val branch: String? = null,
    val files: List<GitChangedFileDto> = emptyList(),
)

@Serializable
data class GitDiffResponse(
    val path: String? = null,
    val diff: String,
    val truncated: Boolean = false,
)

@Serializable
data class DeviceFsRootDto(
    val id: String,
    val label: String,
    val path: String,
    val kind: String,
)

@Serializable
data class DeviceFsRootsResponse(
    val deviceId: String,
    val roots: List<DeviceFsRootDto> = emptyList(),
)

@Serializable
data class FsListResponse(
    val root: String,
    val path: String,
    val entries: List<WorkspaceFileEntryDto>,
)

@Serializable
data class FsReadResponse(
    val root: String,
    val path: String,
    val content: String = "",
    val sizeBytes: Long = 0L,
    val truncated: Boolean = false,
    val isBinary: Boolean = false,
    val mtimeMs: Long? = null,
)

@Serializable
data class FsUploadRequest(
    val root: String = "",
    val path: String,
    val dataBase64: String,
    val overwrite: Boolean = true,
    val expectedMtimeMs: Long? = null,
    val deviceId: String? = null,
)

@Serializable
data class FsMkdirRequest(
    val root: String = "",
    val path: String,
    val deviceId: String? = null,
)

@Serializable
data class FsRenameRequest(
    val root: String = "",
    val from: String,
    val to: String,
    val deviceId: String? = null,
)

@Serializable
data class FsSearchResponse(
    val root: String,
    val query: String,
    val entries: List<WorkspaceFileEntryDto> = emptyList(),
)

@Serializable
data class BotDispatchDto(
    val dispatchId: String,
    val botRef: String,
    val botId: String,
    val botName: String,
    val botAvatar: String? = null,
    val deviceId: String,
    val deviceName: String = "",
    val isRemote: Boolean = false,
    val isLocalDevice: Boolean = true,
    val status: String,
    val promptPreview: String,
    val activeStepText: String? = null,
    val pendingQuestion: PendingQuestionDto? = null,
    val startedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val lastProgressAt: Long = 0L,
    val linkOffline: Boolean = false,
)

@Serializable
data class BotInspectDto(
    val botRef: String,
    val botId: String,
    val botName: String,
    val deviceId: String,
    val busy: Boolean = false,
    val activeStepText: String? = null,
    val messages: List<MessageDto> = emptyList(),
    val pendingQuestion: PendingQuestionDto? = null,
    val usage: SessionUsageDto? = null,
    val activeDispatch: BotDispatchDto? = null,
)

@Serializable
data class SuperTeamBotDto(
    val ref: String,
    val botId: String,
    val name: String,
    val avatar: String? = null,
    val intro: String = "",
    val deviceId: String? = null,
    val deviceName: String = "",
    val isRemote: Boolean = false,
    val isLocalDevice: Boolean = false,
    val online: Boolean = true,
    val enabledInSuper: Boolean = true,
    val busy: Boolean = false,
    val skills: List<String> = emptyList(),
    val plugins: List<String> = emptyList(),
    val mcpServers: List<String> = emptyList(),
    val screenTools: Boolean = false,
    val miniappTools: Boolean = false,
    val browserTools: Boolean = false,
    val memoryDispatch: Boolean = false,
    val memoryScope: String = "personal",
    val disabledBaseTools: List<String> = emptyList(),
)

@Serializable
data class SetSuperTeamRequest(
    val botRef: String,
    val enabled: Boolean,
)

@Serializable
data class SuperSettingsDto(
    val stallTimeoutMinutes: Int = 10,
    val questionTimeoutMinutes: Int = 3,
    val coalesceWindowMs: Long = 1500L,
    val receiptMaxChars: Int = 1500,
)

@Serializable
data class UpdateSuperSettingsRequest(
    val stallTimeoutMinutes: Int? = null,
    val questionTimeoutMinutes: Int? = null,
    val coalesceWindowMs: Long? = null,
    val receiptMaxChars: Int? = null,
)

@Serializable
data class SuperHostStatusDto(
    val mode: String,
    val selfDeviceId: String = io.github.sadami3066.sora.runtime.SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
    val hostDeviceId: String? = null,
    val hostDeviceName: String = "",
    val hostPlatform: String = "",
    val epoch: Long = 0L,
    val hostOnline: Boolean = true,
    val lastSyncedAt: Long? = null,
    val notice: String? = null,
    val noticeKind: String? = null,
    val noticeArg: String? = null,
    val error: String? = null,
)

@Serializable
data class SuperHostCandidateDto(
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

@Serializable
data class SuperHostResponseDto(
    val status: SuperHostStatusDto,
    val candidates: List<SuperHostCandidateDto> = emptyList(),
)

@Serializable
data class SwitchSuperHostRequest(
    val targetDeviceId: String,
    val abortIfBusy: Boolean = false,
)

@Serializable
data class SwitchSuperHostResponse(
    val ok: Boolean,
    val needsBusyConfirmation: Boolean = false,
    val busyHostName: String? = null,
    val hostDeviceId: String? = null,
    val epoch: Long? = null,
    val modelFallbackNotice: String? = null,
    val error: String? = null,
    val code: String? = null,
)

@Serializable
data class DispatchedCardDto(
    val cardId: String,
    val botRef: String,
    val toolName: String,
    val title: String? = null,
    val payload: JsonElement? = null,
    val outputText: String = "",
    val createdAt: Long = 0L,
)

@Serializable
data class SuperStateResponse(
    val busy: Boolean,
    val ready: Boolean,
    val providerId: String,
    val modelId: String,
    val modelLabel: String,
    val thinkingLevel: String,
    val thinkingLevels: List<String> = listOf("OFF"),
    val usage: SessionUsageDto? = null,
    val archivedCount: Int = 0,
    val activeToolText: String? = null,
    val streamingText: String = "",
    val streamingReasoning: String = "",
    val streamingSteps: List<MessageStepDto> = emptyList(),
    val presentedCards: Map<String, JsonElement> = emptyMap(),
    val error: String? = null,
    val pendingQuestion: PendingQuestionDto? = null,
    val messages: List<MessageDto> = emptyList(),
    val activeDispatches: List<BotDispatchDto> = emptyList(),
    val pendingBotQuestions: List<PendingQuestionDto> = emptyList(),
    val hostStatus: SuperHostStatusDto? = null,
)

@Serializable
data class MemoryOverviewDto(
    val activeBlocks: Int,
    val archivedBlocks: Int,
    val activeEvents: Int,
    val entityCount: Int,
    val relationCount: Int,
    val pendingProposals: Int,
    val pendingDispatchJobs: Int,
    val lastConsolidationAt: Long? = null,
)

@Serializable
data class MemoryBlockDto(
    val id: String,
    val slug: String,
    val title: String,
    val purpose: String,
    val content: String,
    val domain: String,
    val pinned: Boolean,
    val owner: String,
    val status: String,
    val updatedAt: Long,
)

@Serializable
data class MemoryEntityDto(
    val id: String,
    val canonicalName: String,
    val entityType: String,
    val aliases: List<String> = emptyList(),
    val summary: String? = null,
    val domain: String,
    val pinned: Boolean,
    val updatedAt: Long,
)

@Serializable
data class MemoryRelationDto(
    val id: String,
    val fromEntityId: String,
    val fromEntityName: String,
    val relationType: String,
    val toEntityId: String,
    val toEntityName: String,
    val label: String? = null,
    val isActive: Boolean,
)

@Serializable
data class MemoryEventDto(
    val id: String,
    val eventKind: String,
    val content: String,
    val summary: String? = null,
    val tags: List<String> = emptyList(),
    val entityNames: List<String> = emptyList(),
    val domain: String,
    val importance: Int,
    val pinned: Boolean,
    val eventTime: Long,
    val createdAt: Long,
    val status: String = "ACTIVE",
    val epistemicTier: String = "OBSERVED",
    val sourceSessionId: String? = null,
    val sourceQuote: String? = null,
)

@Serializable
data class MemoryEntityDetailDto(
    val entity: MemoryEntityDto,
    val outgoingRelations: List<MemoryRelationDto> = emptyList(),
    val incomingRelations: List<MemoryRelationDto> = emptyList(),
    val linkedEvents: List<MemoryEventDto> = emptyList(),
)

@Serializable
data class MemorySyncPromptDto(
    val accountKey: String,
    val accountIdentity: String,
    val localRecordCount: Int,
)

@Serializable
data class MemorySyncStatusDto(
    val status: String = "idle",
    val lastSyncedAt: Long? = null,
    val lastErrorCode: String? = null,
    val accountSwitchPrompt: MemorySyncPromptDto? = null,
)

@Serializable
data class ResolveMemorySyncRequest(
    val mode: String,
)

@Serializable
data class MemoryAuditDto(
    val id: String,
    val actor: String,
    val actionType: String,
    val targetTable: String,
    val targetId: String,
    val summaryUserText: String,
    val reason: String? = null,
    val createdAt: Long,
    val revertedAt: Long? = null,
    val canRevert: Boolean,
)

@Serializable
data class MemorySnapshotResponse(
    val overview: MemoryOverviewDto,
    val blocks: List<MemoryBlockDto>,
    val entities: List<MemoryEntityDto>,
    val relations: List<MemoryRelationDto>,
    val events: List<MemoryEventDto>,
    val auditLog: List<MemoryAuditDto>,
)

@Serializable
data class UpdateMemoryBlockRequest(
    val title: String? = null,
    val content: String? = null,
    val pinned: Boolean? = null,
)

@Serializable
data class GoalDto(
    val id: String,
    val objective: String,
    val phase: String,
    val roundsStarted: Int,
    val maxRounds: Int,
    val blockedReason: String? = null,
    val armed: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

@Serializable
data class GoalResponse(
    val goal: GoalDto? = null,
)

@Serializable
data class CreateGoalRequest(
    val objective: String,
    val maxRounds: Int? = null,
)

@Serializable
data class ResumeGoalRequest(
    val extraRounds: Int? = null,
)

@Serializable
data class JobSnapshotDto(
    val id: String,
    val sessionId: String,
    val label: String,
    val command: String,
    val status: String,
    val startedAt: Long,
    val finishedAt: Long? = null,
    val exitCode: Int? = null,
    val detail: String? = null,
    val outputBytes: Long = 0L,
    val logPath: String? = null,
)

@Serializable
data class JobOutputDto(
    val jobId: String,
    val output: String,
    val status: String,
    val exitCode: Int? = null,
    val truncated: Boolean = false,
    val logPath: String? = null,
)

@Serializable
data class SettingsDto(
    val deviceName: String,
    val defaultProvider: String,
    val defaultModel: String,
    val defaultThinkingLevel: String,
    val compactionTriggerPercent: Int,
    val servePort: Int,
    val language: String = "system",
    val sendKey: String = "enter",
    val sendWhileRunning: String = "steer",
    val chatFontScale: Int = 100,
    val processDetail: String = "detailed",
    val autoRetry: Boolean = true,
    val backgroundJobWake: Boolean = true,
    val userNickname: String = "",
    val userAvatar: String = "",
    val customSystemInstruction: String = "",
    val osName: String,
    val arch: String,
    val shellName: String,
    val homeDir: String,
)

@Serializable
data class PatchSettingsRequest(
    val deviceName: String? = null,
    val defaultProvider: String? = null,
    val defaultModel: String? = null,
    val defaultThinkingLevel: String? = null,
    val compactionTriggerPercent: Int? = null,
    val servePort: Int? = null,
    val language: String? = null,
    val sendKey: String? = null,
    val sendWhileRunning: String? = null,
    val chatFontScale: Int? = null,
    val processDetail: String? = null,
    val autoRetry: Boolean? = null,
    val backgroundJobWake: Boolean? = null,
    val userNickname: String? = null,
    val userAvatar: String? = null,
    val clearUserAvatar: Boolean = false,
    val customSystemInstruction: String? = null,
)

@Serializable
data class ModelOptionDto(
    val id: String,
    val displayName: String,
    val thinkingLevels: List<String>,
)

@Serializable
data class ProviderDto(
    val id: String,
    val name: String,
    val baseUrl: String? = null,
    val supportsApiKey: Boolean,
    val hasOAuth: Boolean,
    val isCustom: Boolean = false,
    val configured: Boolean,
    val keyHint: String? = null,
    val hasEnvKey: Boolean = false,
    val models: List<ModelOptionDto> = emptyList(),
)

@Serializable
data class SaveProviderKeyRequest(
    val apiKey: String,
)

@Serializable
data class McpServerDto(
    val name: String,
    val transport: String,
    val target: String,
    val enabled: Boolean,
    val url: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val command: String? = null,
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val cwd: String? = null,
    val hasAuthToken: Boolean = false,
    val probeState: String? = null,
    val toolCount: Int? = null,
    val error: String? = null,
)

@Serializable
data class SseEventPayload(
    val type: String,
    val sessionId: String? = null,
    val botId: String? = null,
    val botRef: String? = null,
    val dispatchId: String? = null,
    val runId: String? = null,
    val text: String? = null,
    val callId: String? = null,
    val toolName: String? = null,
    val arguments: Map<String, String>? = null,
    val output: String? = null,
    val images: List<ToolImageDto>? = null,
    val isError: Boolean? = null,
    val durationMs: Long? = null,
    val status: String? = null,
    val activity: String? = null,
    val customType: String? = null,
    val payload: String? = null,
    val steering: List<String>? = null,
    val followUp: List<String>? = null,
    val archived: Boolean? = null,
    val deviceId: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
    val thinkingLevel: String? = null,
    val usage: SessionUsageDto? = null,
    val capabilitiesDelta: CapabilitiesDeltaDto? = null,
    val groupId: String? = null,
    val messageId: String? = null,
    val delta: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

internal fun io.github.sadami3066.sora.runtime.CapabilityDelta.toDto(): CapabilitiesDeltaDto = CapabilitiesDeltaDto(
    toolsAdded = toolsAdded,
    toolsRemoved = toolsRemoved,
    skillsAdded = skillsAdded,
    skillsRemoved = skillsRemoved,
)

internal fun SessionUsage.toDto(compactionTriggerPercent: Int): SessionUsageDto = SessionUsageDto(
    contextTokens = contextTokens,
    contextWindow = contextWindow,
    inputTokens = inputTokens,
    outputTokens = outputTokens,
    cacheReadTokens = cacheReadTokens,
    cacheWriteTokens = cacheWriteTokens,
    cost = cost,
    compactionTriggerPercent = compactionTriggerPercent,
)

private const val MAX_TOOL_IMAGE_DTO_COUNT = 4
private const val MAX_TOOL_IMAGE_BASE64_CHARS = 8 * 1024 * 1024

internal fun io.github.sadami3066.sora.runtime.ToolResultPayload?.toToolImageDtos(): List<ToolImageDto> {
    val blocks = (this as? io.github.sadami3066.sora.runtime.ToolResultPayload.Blocks)?.blocks ?: return emptyList()
    return blocks
        .filterIsInstance<io.github.sadami3066.sora.runtime.ToolResultPayload.Block.Image>()
        .asSequence()
        .filter { it.data.isNotBlank() && it.data.length <= MAX_TOOL_IMAGE_BASE64_CHARS }
        .take(MAX_TOOL_IMAGE_DTO_COUNT)
        .map { block ->
            val mime = block.mimeType.trim().ifBlank { "image/png" }
            val trimmed = block.data.trim()
            val dataUrl = if (trimmed.startsWith("data:")) trimmed else "data:$mime;base64,$trimmed"
            ToolImageDto(mimeType = mime, dataUrl = dataUrl)
        }
        .toList()
}

internal fun ToolTrace.toDto(): ToolTraceDto = ToolTraceDto(
    id = id,
    callId = toolCallId,
    name = name,
    arguments = arguments,
    status = status.name.lowercase(),
    output = output,
    error = error,
    startedAt = startedAt,
    durationMs = durationMs,
    images = resultPayload.toToolImageDtos(),
)

internal fun ActiveRunSnapshot.toDto(): ActiveRunSnapshotDto = ActiveRunSnapshotDto(
    runId = runId,
    startedAt = startedAt,
    text = text,
    reasoning = reasoning,
    activity = formatRuntimeActivity(activity),
    tools = tools.map { it.toDto() },
)

internal fun InterruptedRun.toDto(): InterruptedRunDto = InterruptedRunDto(
    runId = runId,
    sessionId = sessionId,
    startedAt = startedAt,
    updatedAt = updatedAt,
    lastPhase = lastPhase,
    lastToolName = lastToolName,
    promptPreview = promptPreview,
)

internal fun AssistantStep.toDto(): MessageStepDto = when (this) {
    is AssistantStep.Reasoning -> MessageStepDto(kind = "reasoning", id = id, text = text)
    is AssistantStep.Tool -> MessageStepDto(kind = "tool", id = id, tool = trace.toDto())
    is AssistantStep.Text -> MessageStepDto(kind = "text", id = id, text = text)
    is AssistantStep.Notice -> MessageStepDto(
        kind = "notice",
        id = id,
        text = formatTurnNotice(notice),
        capabilitiesDelta = (notice as? TurnNotice.CapabilitiesChanged)?.delta?.toDto(),
    )
    is AssistantStep.CustomCard -> MessageStepDto(
        kind = "custom_card",
        id = id,
        text = text,
        customType = customType,
        payload = payload,
    )
}

internal fun AssistantMessage.toDto(): MessageDto = MessageDto(
    id = id,
    role = role.name.lowercase(),
    text = text,
    streaming = streaming,
    status = status.name.lowercase(),
    startedAt = startedAt,
    finishedAt = finishedAt,
    runId = runId,
    error = error?.takeIf { it.isNotBlank() } ?: rawError?.takeIf { it.isNotBlank() },
    reminder = reminder?.takeIf { it.isNotBlank() },
    retrying = retrying,
    notice = notice?.let(::formatTurnNotice),
    capabilitiesDelta = (notice as? TurnNotice.CapabilitiesChanged)?.delta?.toDto(),
    summary = summary?.let { s ->
        MessageSummaryDto(
            kind = s.kind.name.lowercase(),
            text = s.text,
            tokensBefore = s.tokensBefore,
            tokensAfter = s.tokensAfter,
            fromId = s.fromId,
        )
    },
    customType = customType?.takeIf { it.isNotBlank() },
    customPayload = customPayload?.takeIf { it.isNotBlank() },
    injectedSource = injectedSource?.name?.lowercase(),
    steps = steps.map { it.toDto() },
)

internal fun BotDispatchRecord.toDto(
    selfDeviceId: String = io.github.sadami3066.sora.runtime.SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
): BotDispatchDto {
    val local = isOnDevice(selfDeviceId)
    return BotDispatchDto(
        dispatchId = dispatchId,
        botRef = botRef,
        botId = botId,
        botName = botName,
        botAvatar = botAvatar,
        deviceId = deviceId,
        deviceName = deviceName,
        isRemote = !local,
        isLocalDevice = local,
        status = status.name.lowercase(),
        promptPreview = promptPreview,
        activeStepText = activeStepText,
        pendingQuestion = pendingQuestion?.toDto(),
        startedAt = startedAt,
        updatedAt = updatedAt,
        lastProgressAt = lastProgressAt,
        linkOffline = linkOffline,
    )
}

internal fun BotInspectResult.toDto(
    selfDeviceId: String = io.github.sadami3066.sora.runtime.SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
    compactionTriggerPercent: Int = 75,
): BotInspectDto = BotInspectDto(
    botRef = botRef,
    botId = botId,
    botName = botName,
    deviceId = deviceId,
    busy = busy,
    activeStepText = activeStepText,
    messages = historyMessages.map { it.toDto() },
    pendingQuestion = pendingQuestion?.toDto(),
    usage = usage?.toDto(compactionTriggerPercent),
    activeDispatch = activeDispatch?.toDto(selfDeviceId),
)

internal fun PendingQuestion.toDto(): PendingQuestionDto = PendingQuestionDto(
    requestId = requestId,
    sessionId = sessionId,
    toolCallId = toolCallId,
    questions = questions.map { q ->
        UserQuestionDto(
            id = q.id,
            header = q.header,
            question = q.question,
            options = q.options.map { QuestionOptionDto(label = it.label, description = it.description) },
            multiSelect = q.multiSelect,
        )
    },
)

internal fun QuestionAnswerDto.toDomain(): QuestionAnswer = QuestionAnswer(
    questionId = questionId,
    selected = selected,
    custom = custom,
    skipped = skipped,
)

internal fun QueuedInput.toDto(): QueuedInputDto = QueuedInputDto(
    kind = when (kind) {
        InputQueueKind.STEER -> "steer"
        InputQueueKind.FOLLOW_UP -> "follow_up"
    },
    text = text,
)

internal fun BotBlueprint.toTeamDto(
    selfDeviceId: String = io.github.sadami3066.sora.runtime.SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
): SuperTeamBotDto {
    val local = isOnDevice(selfDeviceId)
    return SuperTeamBotDto(
        ref = ref,
        botId = botId,
        name = name,
        avatar = avatar,
        intro = intro,
        deviceId = deviceId,
        deviceName = deviceName,
        isRemote = !local,
        isLocalDevice = local,
        online = online,
        enabledInSuper = enabledInSuper,
        busy = busy,
        skills = capabilities.skills,
        plugins = capabilities.plugins,
        mcpServers = capabilities.mcpServers,
        screenTools = capabilities.screenTools,
        miniappTools = capabilities.miniappTools,
        browserTools = capabilities.browserTools,
        memoryDispatch = capabilities.memoryDispatch,
        memoryScope = capabilities.memoryScope.wire.lowercase(),
        disabledBaseTools = capabilities.disabledBaseTools,
    )
}

internal fun HostSuperSettings.toDto(): SuperSettingsDto = SuperSettingsDto(
    stallTimeoutMinutes = stallTimeoutMinutes,
    questionTimeoutMinutes = questionTimeoutMinutes,
    coalesceWindowMs = coalesceWindowMs,
    receiptMaxChars = receiptMaxChars,
)

internal fun io.github.sadami3066.sora.runtime.SuperRuntimeSettings.toDto(): SuperSettingsDto = SuperSettingsDto(
    stallTimeoutMinutes = (stallTimeoutMs / 60_000L).toInt().coerceIn(0, 60),
    questionTimeoutMinutes = (questionTimeoutMs / 60_000L).toInt().coerceIn(0, 180),
    coalesceWindowMs = coalesceWindowMs,
    receiptMaxChars = receiptMaxChars,
)

internal fun io.github.sadami3066.sora.runtime.SuperHostStatus.toDto(): SuperHostStatusDto = SuperHostStatusDto(
    mode = mode.name.lowercase(),
    selfDeviceId = selfDeviceId,
    hostDeviceId = hostDeviceId,
    hostDeviceName = hostDeviceName,
    hostPlatform = hostPlatform,
    epoch = epoch,
    hostOnline = hostOnline,
    lastSyncedAt = lastSyncedAt,
    notice = notice,
    noticeKind = noticeKind?.name?.lowercase(),
    noticeArg = noticeArg,
    error = error,
)

internal fun io.github.sadami3066.sora.runtime.SuperHostCandidate.toDto(): SuperHostCandidateDto = SuperHostCandidateDto(
    deviceId = deviceId,
    name = name,
    platform = platform,
    online = online,
    supportsSuperHost = supportsSuperHost,
    isSelf = isSelf,
    isCurrentHost = isCurrentHost,
    lastSeen = lastSeen,
    remoteAccessDisabled = remoteAccessDisabled,
)

private val ALLOWED_IMAGE_MIMES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")
private const val MAX_DECODED_IMAGE_BYTES = 10 * 1024 * 1024
private const val MAX_TOTAL_IMAGE_BYTES = 20 * 1024 * 1024

private fun matchesImageMagic(mime: String, bytes: ByteArray): Boolean = when (mime) {
    "image/png" -> bytes.size >= 8 &&
        bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
    "image/jpeg" -> bytes.size >= 3 &&
        bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
    "image/gif" -> bytes.size >= 6 &&
        bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte()
    "image/webp" -> bytes.size >= 12 &&
        bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
        bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
    else -> false
}

internal fun List<ImageAttachmentDto>.toImageParts(): List<ImagePart> {
    if (isEmpty()) return emptyList()
    if (size > 8) throw IllegalArgumentException("At most 8 images can be attached per message.")
    val maxEncodedLen = ((MAX_DECODED_IMAGE_BYTES + 2) / 3) * 4
    var totalDecoded = 0
    return map { item ->
        val mime = item.mimeType.trim().lowercase()
        if (mime !in ALLOWED_IMAGE_MIMES) {
            throw IllegalArgumentException("Unsupported image type: ${item.mimeType}")
        }
        val cleanData = item.data.substringAfter("base64,", item.data).trim()
        if (cleanData.isEmpty()) {
            throw IllegalArgumentException("Image payload must not be empty.")
        }
        if (cleanData.length > maxEncodedLen) {
            throw IllegalArgumentException("Image exceeds maximum size of 10 MB.")
        }
        val decoded = try {
            Base64.getDecoder().decode(cleanData)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid base64 image payload.")
        }
        if (decoded.size > MAX_DECODED_IMAGE_BYTES) {
            throw IllegalArgumentException("Image exceeds maximum size of 10 MB.")
        }
        totalDecoded += decoded.size
        if (totalDecoded > MAX_TOTAL_IMAGE_BYTES) {
            throw IllegalArgumentException("Total attached images exceed maximum size of 20 MB.")
        }
        if (!matchesImageMagic(mime, decoded)) {
            throw IllegalArgumentException("Image content does not match declared MIME type: $mime")
        }
        ImagePart(
            data = cleanData,
            mimeType = mime,
            path = item.name?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

internal fun formatTurnNotice(notice: TurnNotice): String = when (notice) {
    is TurnNotice.Compacted -> "已整理较早上下文"
    is TurnNotice.GoalRound -> if (notice.maxRounds > 0) {
        "目标推进第 ${notice.round}/${notice.maxRounds} 轮：${notice.objective}"
    } else {
        "目标推进第 ${notice.round} 轮：${notice.objective}"
    }
    is TurnNotice.GoalFinished -> when {
        notice.completed -> if (notice.objective.isNotBlank()) "目标已完成：${notice.objective}" else "目标已完成"
        notice.reason == io.github.sadami3066.sora.runtime.GoalService.ROUND_LIMIT_REASON ->
            if (notice.objective.isNotBlank()) "目标已达轮次上限：${notice.objective}" else "目标已达轮次上限"
        !notice.reason.isNullOrBlank() -> "目标已暂停等待处理：${notice.reason}"
        else -> "目标已结束"
    }
    is TurnNotice.JobFinished -> if (notice.failed) "后台任务失败：${notice.label}" else "后台任务完成：${notice.label}"
    is TurnNotice.InterruptedQuestions -> "存在 ${notice.count} 个未完成的确认请求"
    is TurnNotice.InterruptedRun -> "上次运行已中断"
    is TurnNotice.CapabilitiesChanged -> {
        val d = notice.delta
        val parts = buildList {
            if (d.toolsAdded.isNotEmpty()) add("+工具 ${d.toolsAdded.take(4).joinToString(", ")}${if (d.toolsAdded.size > 4) " 等${d.toolsAdded.size}项" else ""}")
            if (d.toolsRemoved.isNotEmpty()) add("-工具 ${d.toolsRemoved.take(4).joinToString(", ")}${if (d.toolsRemoved.size > 4) " 等${d.toolsRemoved.size}项" else ""}")
            if (d.skillsAdded.isNotEmpty()) add("+技能 ${d.skillsAdded.take(4).joinToString(", ")}${if (d.skillsAdded.size > 4) " 等${d.skillsAdded.size}项" else ""}")
            if (d.skillsRemoved.isNotEmpty()) add("-技能 ${d.skillsRemoved.take(4).joinToString(", ")}${if (d.skillsRemoved.size > 4) " 等${d.skillsRemoved.size}项" else ""}")
        }
        if (parts.isEmpty()) "工具能力已更新" else "工具能力已更新：${parts.joinToString("；")}"
    }
}

internal fun MemoryOverview.toDto() = MemoryOverviewDto(
    activeBlocks = activeBlocks,
    archivedBlocks = archivedBlocks,
    activeEvents = activeEvents,
    entityCount = entityCount,
    relationCount = relationCount,
    pendingProposals = pendingProposals,
    pendingDispatchJobs = pendingDispatchJobs,
    lastConsolidationAt = lastConsolidationAt,
)

internal fun MemoryBlock.toDto() = MemoryBlockDto(
    id = id,
    slug = slug,
    title = title,
    purpose = purpose,
    content = content,
    domain = domain,
    pinned = pinned,
    owner = owner.wire,
    status = status.wire,
    updatedAt = updatedAt,
)

internal fun MemoryEntity.toDto() = MemoryEntityDto(
    id = id,
    canonicalName = canonicalName,
    entityType = entityType,
    aliases = aliases,
    summary = summary,
    domain = domain,
    pinned = pinned,
    updatedAt = updatedAt,
)

internal fun MemoryEntityRelation.toDto() = MemoryRelationDto(
    id = id,
    fromEntityId = fromEntityId,
    fromEntityName = fromEntityName,
    relationType = relationType,
    toEntityId = toEntityId,
    toEntityName = toEntityName,
    label = label,
    isActive = isActive,
)

internal fun MemoryEvent.toDto() = MemoryEventDto(
    id = id,
    eventKind = eventKind.wire,
    content = content,
    summary = summary,
    tags = tags,
    entityNames = entityNames,
    domain = domain,
    importance = importance,
    pinned = pinned,
    eventTime = eventTime,
    createdAt = createdAt,
    status = status.wire,
    epistemicTier = epistemicTier.wire,
    sourceSessionId = sourceSessionId,
    sourceQuote = sourceQuote,
)

internal fun MemoryAuditEntry.toDto() = MemoryAuditDto(
    id = id,
    actor = actor.name,
    actionType = actionType,
    targetTable = targetTable,
    targetId = targetId,
    summaryUserText = summaryUserText,
    reason = reason,
    createdAt = createdAt,
    revertedAt = revertedAt,
    canRevert = canRevert,
)

@Serializable
data class UpdateInboxStatusRequest(
    val status: String,
)

internal fun parseControlModelSpec(raw: String): ModelConfig? {
    val slash = raw.indexOf('/')
    if (slash <= 0 || slash >= raw.lastIndex) return null
    return ModelConfig(
        providerId = raw.substring(0, slash).trim(),
        modelId = raw.substring(slash + 1).trim(),
        thinkingLevel = ThinkingLevel.OFF,
    )
}

@Serializable
data class GroupWorkingDirDto(
    val deviceId: String,
    val path: String,
)

@Serializable
data class ProjectGroupDto(
    val id: String,
    val name: String,
    val projectBrief: String = "",
    val workingDir: GroupWorkingDirDto? = null,
    val memberBotRefs: List<String> = emptyList(),
    val enabledInSuper: Boolean = true,
    val version: Long = 1L,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val lastMessagePreview: String? = null,
    val lastMessageAt: Long? = null,
)

@Serializable
data class GroupReplyQuestionOptionDto(
    val label: String,
    val description: String? = null,
)

@Serializable
data class GroupReplyUserQuestionDto(
    val id: String,
    val header: String? = null,
    val question: String,
    val options: List<GroupReplyQuestionOptionDto> = emptyList(),
    val multiSelect: Boolean = false,
)

@Serializable
data class GroupReplyQuestionDto(
    val requestId: String,
    val sessionId: String,
    val toolCallId: String = "",
    val questions: List<GroupReplyUserQuestionDto> = emptyList(),
)

@Serializable
data class GroupReplyDto(
    val messageId: String,
    val groupId: String,
    val botRef: String,
    val botName: String,
    val botAvatar: String? = null,
    val deviceId: String,
    val sessionId: String? = null,
    val runId: String? = null,
    val status: String,
    val text: String = "",
    val cards: List<kotlinx.serialization.json.JsonElement> = emptyList(),
    val pendingQuestion: GroupReplyQuestionDto? = null,
    val error: String? = null,
    val updatedAt: Long = 0L,
    val attempt: Int = 1,
    val revision: Long = 0L,
    val stage: String? = null,
)

@Serializable
data class GroupMessageImageDto(
    val data: String,
    val mimeType: String,
    val name: String? = null,
)

@Serializable
data class GroupAttachmentMetaDto(
    val id: String,
    val name: String,
    val mimeType: String,
    val size: Long,
    val sha256: String,
    val sourceDeviceId: String,
    val sourcePath: String,
    val kind: String = "file",
    val stagedDevices: Map<String, String> = emptyMap(),
)

@Serializable
data class GroupMessageDto(
    val id: String,
    val groupId: String,
    val seq: Long = 0L,
    val senderDeviceId: String,
    val text: String = "",
    val images: List<GroupMessageImageDto> = emptyList(),
    val attachments: List<GroupAttachmentMetaDto> = emptyList(),
    val targetBotRefs: List<String> = emptyList(),
    val isBroadcast: Boolean = true,
    val createdAt: Long = 0L,
    val replies: List<GroupReplyDto> = emptyList(),
)

@Serializable
data class GroupFeedPageDto(
    val messages: List<GroupMessageDto> = emptyList(),
    val hasMore: Boolean = false,
    val nextBefore: Long? = null,
)

@Serializable
data class CreateGroupRequest(
    val name: String,
    val projectBrief: String = "",
    val workingDir: GroupWorkingDirDto? = null,
    val memberBotRefs: List<String> = emptyList(),
    val enabledInSuper: Boolean = true,
)

@Serializable
data class UpdateGroupRequest(
    val name: String? = null,
    val projectBrief: String? = null,
    val workingDir: GroupWorkingDirDto? = null,
    val clearWorkingDir: Boolean = false,
    val enabledInSuper: Boolean? = null,
)

@Serializable
data class InviteGroupMembersRequest(
    val botRefs: List<String> = emptyList(),
)

@Serializable
data class SendGroupMessageRequest(
    val text: String = "",
    val images: List<GroupMessageImageDto> = emptyList(),
    val attachments: List<GroupAttachmentMetaDto> = emptyList(),
    val targetBotRefs: List<String> = emptyList(),
    val mode: String? = null,
)

@Serializable
data class StopGroupRequest(
    val botRef: String? = null,
    val messageId: String? = null,
    val cancelQueued: Boolean = false,
)

@Serializable
data class RetryGroupReplyRequest(
    val botRef: String,
)

@Serializable
data class AnswerGroupQuestionRequest(
    val botRef: String,
    val answers: List<QuestionAnswerDto> = emptyList(),
)

@Serializable
data class CancelGroupQuestionRequest(
    val botRef: String,
)

internal fun io.github.sadami3066.sora.runtime.ProjectGroup.toDto(): ProjectGroupDto = ProjectGroupDto(
    id = id,
    name = name,
    projectBrief = projectBrief,
    workingDir = workingDir?.let { GroupWorkingDirDto(deviceId = it.deviceId, path = it.path) },
    memberBotRefs = memberBotRefs,
    enabledInSuper = enabledInSuper,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    lastMessagePreview = lastMessagePreview,
    lastMessageAt = lastMessageAt,
)

internal fun io.github.sadami3066.sora.runtime.GroupReplyQuestion.toDto(): GroupReplyQuestionDto = GroupReplyQuestionDto(
    requestId = requestId,
    sessionId = sessionId,
    toolCallId = toolCallId,
    questions = questions.map { q ->
        GroupReplyUserQuestionDto(
            id = q.id,
            header = q.header,
            question = q.question,
            options = q.options.map { o -> GroupReplyQuestionOptionDto(label = o.label, description = o.description) },
            multiSelect = q.multiSelect,
        )
    },
)

internal fun io.github.sadami3066.sora.runtime.GroupReply.toDto(): GroupReplyDto = GroupReplyDto(
    messageId = messageId,
    groupId = groupId,
    botRef = botRef,
    botName = botName,
    botAvatar = botAvatar,
    deviceId = deviceId,
    sessionId = sessionId,
    runId = runId,
    status = status.wireValue(),
    text = text,
    cards = cards,
    pendingQuestion = pendingQuestion?.toDto(),
    error = error,
    updatedAt = updatedAt,
    attempt = attempt,
    revision = revision,
    stage = stage,
)

internal fun io.github.sadami3066.sora.runtime.GroupAttachmentMeta.toDto(): GroupAttachmentMetaDto = GroupAttachmentMetaDto(
    id = id,
    name = name,
    mimeType = mimeType,
    size = size,
    sha256 = sha256,
    sourceDeviceId = sourceDeviceId,
    sourcePath = sourcePath,
    kind = kind,
    stagedDevices = stagedDevices,
)

internal fun io.github.sadami3066.sora.runtime.GroupMessage.toDto(): GroupMessageDto = GroupMessageDto(
    id = id,
    groupId = groupId,
    seq = seq,
    senderDeviceId = senderDeviceId,
    text = text,
    images = images.map { GroupMessageImageDto(data = it.data, mimeType = it.mimeType, name = it.name) },
    attachments = attachments.map { it.toDto() },
    targetBotRefs = targetBotRefs,
    isBroadcast = isBroadcast,
    createdAt = createdAt,
    replies = replies.map { it.toDto() },
)

internal fun io.github.sadami3066.sora.runtime.GroupFeedPage.toDto(): GroupFeedPageDto = GroupFeedPageDto(
    messages = messages.map { it.toDto() },
    hasMore = hasMore,
    nextBefore = nextBefore,
)
