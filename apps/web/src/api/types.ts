export type ThinkingLevel = "off" | "minimal" | "low" | "medium" | "high" | "xhigh" | "max";

export interface HostHealthDto {
  ok: boolean;
  version: string;
}

export interface HostStatusDto {
  version: string;
  homeDir: string;
  pid: number;
  port: number;
  relayState: string;
  relayOrigin?: string | null;
  relayDeviceId?: string | null;
  relayDeviceName?: string | null;
  botsCount: number;
  busySessionsCount: number;
  mcpServersCount: number;
  memoryEntities: number;
  memoryEvents: number;
  activeTimersCount: number;
}

export interface HostBotDto {
  id: string;
  name: string;
  cwd: string;
  customCwd?: string | null;
  isHome: boolean;
  avatar?: string | null;
  intro?: string | null;
  defaultModel?: string | null;
  defaultThinkingLevel?: string | null;
  hasAgentsDoc?: boolean;
  memoryScope?: string;
  memoryDispatch?: boolean;
  enabledInSuper?: boolean;
  busy?: boolean;
  isRemote?: boolean;
  deviceId?: string | null;
  deviceName?: string | null;
  remoteBotId?: string | null;
  online?: boolean;
  capabilities?: string[];
  groupId?: string | null;
  groupName?: string | null;
  lastMessagePreview?: string | null;
  lastMessageAt?: number | null;
}

export interface HostSlashCommandDto {
  name: string;
  description: string;
  source: string;
}

export interface HostModelOptionDto {
  id: string;
  displayName: string;
  thinkingLevels: string[];
}

export interface HostProviderDto {
  id: string;
  name: string;
  baseUrl?: string | null;
  supportsApiKey: boolean;
  hasOAuth: boolean;
  isCustom?: boolean;
  configured: boolean;
  keyHint?: string | null;
  hasEnvKey?: boolean;
  models: HostModelOptionDto[];
}

export interface HostBotModelsResponse {
  providers: HostProviderDto[];
  currentProviderId?: string | null;
  currentModelId?: string | null;
  currentThinkingLevel?: string | null;
}

export interface HostAgentDocDto {
  exists: boolean;
  fileName: string;
  content: string;
  isOverride: boolean;
}

export interface HostBotPluginDto {
  id: string;
  name: string;
}

export interface HostBaseToolDescriptorDto {
  id: string;
  group: string;
  tier: string;
  kind: string;
  risk: string;
  platform: string;
  available: boolean;
}

export interface HostSkillSummaryDto {
  name: string;
  description?: string;
}

export interface HostBotPolicyDto {
  allCapabilities: boolean;
  skills: string[];
  plugins?: string[];
  mcpServers: string[];
  availableSkills: string[];
  availableSkillItems?: HostSkillSummaryDto[];
  availablePlugins?: HostBotPluginDto[];
  availableMcpServers: string[];
  screenTools?: boolean;
  screenToolsSupported?: boolean;
  screenToolsReady?: boolean;
  miniappTools?: boolean;
  miniappToolsSupported?: boolean;
  browserTools?: boolean;
  browserToolsSupported?: boolean;
  browserToolsReady?: boolean;
  memoryScope: string;
  memoryDispatch: boolean;
  superEnabled: boolean;
  disabledBaseTools?: string[];
  availableBaseTools?: HostBaseToolDescriptorDto[];
}

export interface HostResetBotSessionResponse {
  botId: string;
  newSessionId: string;
  archivedId?: string | null;
}

export interface HostArchivedSessionSummaryDto {
  archiveId: string;
  botId: string;
  archivedAt: number;
  messageCount: number;
  preview: string;
}

export interface HostArchivedSessionDetailDto {
  archiveId: string;
  botId: string;
  messages: HostMessageDto[];
}

export interface ToolImageItem {
  mimeType: string;
  dataUrl: string;
}

export interface HostToolTraceDto {
  id: number;
  callId: string;
  name: string;
  arguments: Record<string, string>;
  status: string;
  output?: string | null;
  error?: string | null;
  startedAt: number;
  durationMs?: number | null;
  images?: ToolImageItem[] | null;
}

export interface HostCapabilitiesDeltaDto {
  toolsAdded: string[];
  toolsRemoved: string[];
  skillsAdded: string[];
  skillsRemoved: string[];
}

export interface HostMessageStepDto {
  kind: string;
  id: number;
  text?: string | null;
  tool?: HostToolTraceDto | null;
  customType?: string | null;
  payload?: string | null;
  capabilitiesDelta?: HostCapabilitiesDeltaDto | null;
}

export interface HostMessageSummaryDto {
  kind: string;
  text: string;
  tokensBefore?: number | null;
  tokensAfter?: number | null;
  fromId?: string | null;
}

export interface HostMessageDto {
  id: number;
  role: string;
  text: string;
  streaming: boolean;
  status: string;
  startedAt: number;
  finishedAt?: number | null;
  runId: string;
  error?: string | null;
  reminder?: string | null;
  retrying: boolean;
  notice?: string | null;
  capabilitiesDelta?: HostCapabilitiesDeltaDto | null;
  summary?: HostMessageSummaryDto | null;
  customType?: string | null;
  customPayload?: string | null;
  injectedSource?: string | null;
  steps: HostMessageStepDto[];
}

export interface HostUsageDto {
  contextTokens: number;
  contextWindow: number;
  inputTokens: number;
  outputTokens: number;
  cacheReadTokens: number;
  cacheWriteTokens: number;
  cost: number;
  compactionTriggerPercent: number;
}

export interface HostQueuedInputDto {
  kind: "steer" | "follow_up";
  text: string;
}

export interface HostQuestionOptionDto {
  label: string;
  description?: string | null;
}

export interface HostUserQuestionDto {
  id: string;
  header?: string | null;
  question: string;
  options: HostQuestionOptionDto[];
  multiSelect: boolean;
}

export interface HostPendingQuestionDto {
  requestId: string;
  sessionId: string;
  toolCallId: string;
  questions: HostUserQuestionDto[];
}

export interface HostActiveRunSnapshotDto {
  runId: string;
  startedAt: number;
  text: string;
  reasoning: string;
  activity?: string | null;
  tools: HostToolTraceDto[];
}

export interface HostInterruptedRunDto {
  runId: string;
  sessionId: string;
  startedAt: number;
  updatedAt?: number;
  lastPhase?: string | null;
  lastToolName?: string | null;
  promptPreview?: string | null;
}

export interface HostSessionDetailDto {
  sessionId: string;
  botId?: string | null;
  title?: string | null;
  cwd?: string | null;
  busy: boolean;
  model?: {
    providerId: string;
    modelId: string;
    thinkingLevel: string;
  } | null;
  usage?: HostUsageDto | null;
  messages: HostMessageDto[];
  totalMessages?: number;
  hasMore?: boolean;
  nextBefore?: number | null;
  userTurnOffset?: number;
  queuedInputs: HostQueuedInputDto[];
  pendingQuestion?: HostPendingQuestionDto | null;
  activeRunSnapshot?: HostActiveRunSnapshotDto | null;
  interruptedRun?: HostInterruptedRunDto | null;
}

export interface HostCompactResponse {
  ok: boolean;
  status: string;
  tokensBefore?: number | null;
  tokensAfter?: number | null;
  message?: string | null;
}

export interface HostStagedAttachmentDto {
  id: string;
  name: string;
  mime: string;
  size: number;
  path: string;
  relativePath: string;
  kind: string;
}

export interface HostSettingsDto {
  deviceName: string;
  defaultProvider: string;
  defaultModel: string;
  defaultThinkingLevel: string;
  compactionTriggerPercent: number;
  servePort: number;
  language: string;
  sendKey: string;
  sendWhileRunning: string;
  chatFontScale: number;
  processDetail: string;
  autoRetry: boolean;
  backgroundJobWake: boolean;
  userNickname: string;
  userAvatar: string;
  customSystemInstruction: string;
  osName: string;
  arch: string;
  shellName: string;
  homeDir: string;
}

export interface HostCustomModelCostDto {
  input: number;
  output: number;
  cacheRead: number;
  cacheWrite: number;
}

export interface HostCustomModelDto {
  id: string;
  name: string;
  contextWindow?: number | null;
  maxTokens?: number | null;
  supportsImages: boolean;
  reasoning: boolean;
  thinkingLevels: string[];
  api?: string | null;
  baseUrl?: string | null;
  cost?: HostCustomModelCostDto | null;
  headers?: Record<string, string>;
  compat?: Record<string, unknown> | null;
}

export interface HostCustomProviderDto {
  id: string;
  name: string;
  api: string;
  baseUrl: string;
  keyHint?: string | null;
  hasApiKey?: boolean;
  headers?: Record<string, string>;
  authHeader?: boolean;
  compat?: Record<string, unknown> | null;
  models: HostCustomModelDto[];
}

export interface SaveCustomProviderPayload {
  id?: string;
  name: string;
  api: string;
  baseUrl: string;
  apiKey: string;
  clearApiKey?: boolean;
  headers?: Record<string, string>;
  authHeader?: boolean;
  compat?: Record<string, unknown> | null;
  models: HostCustomModelDto[];
}

export interface DiscoverCustomModelsPayload {
  providerId?: string;
  baseUrl: string;
  apiKey: string;
  api: string;
  headers?: Record<string, string>;
  authHeader?: boolean;
}

export interface HostOAuthStatusDto {
  providerId: string;
  status: string;
  url?: string | null;
  instructions?: string | null;
  message?: string | null;
  promptLabel?: string | null;
  promptPlaceholder?: string | null;
  promptSecret: boolean;
  options: Array<{ id: string; label: string; description?: string | null }>;
  error?: string | null;
}

export interface HostRelayStatusDto {
  enrolled: boolean;
  state: string;
  origin?: string | null;
  deviceId?: string | null;
  deviceName?: string | null;
  allowRemote: boolean;
  superHostDeviceId?: string | null;
}

export interface HostRelayDeviceDto {
  deviceId: string;
  name: string;
  platform: string;
  online: boolean;
  lastSeen: number;
  botCount: number;
  capabilities: string[];
  isSelf: boolean;
  isSuperHost?: boolean;
}

export interface HostSseEvent {
  type: string;
  sessionId?: string | null;
  botId?: string | null;
  botRef?: string | null;
  dispatchId?: string | null;
  runId?: string | null;
  text?: string | null;
  callId?: string | null;
  toolName?: string | null;
  arguments?: Record<string, string> | null;
  output?: string | null;
  images?: ToolImageItem[] | null;
  isError?: boolean | null;
  durationMs?: number | null;
  status?: string | null;
  activity?: string | null;
  customType?: string | null;
  payload?: string | null;
  steering?: string[] | null;
  followUp?: string[] | null;
  deviceId?: string | null;
  providerId?: string | null;
  modelId?: string | null;
  thinkingLevel?: string | null;
  usage?: HostUsageDto | null;
  capabilitiesDelta?: HostCapabilitiesDeltaDto | null;
  groupId?: string | null;
  messageId?: string | null;
  delta?: string | null;
  timestamp?: number;
}

export interface GroupWorkingDirDto {
  deviceId: string;
  path: string;
}

export interface ProjectGroupDto {
  id: string;
  name: string;
  projectBrief: string;
  workingDir?: GroupWorkingDirDto | null;
  memberBotRefs: string[];
  enabledInSuper?: boolean;
  version: number;
  createdAt: number;
  updatedAt: number;
  lastMessagePreview?: string | null;
  lastMessageAt?: number | null;
}

export type GroupReplyStatus =
  | "pending"
  | "queued"
  | "running"
  | "done"
  | "offline"
  | "error"
  | "aborted";

export interface GroupReplyQuestionOptionDto {
  label: string;
  description?: string | null;
}

export interface GroupReplyUserQuestionDto {
  id: string;
  header?: string | null;
  question: string;
  options: GroupReplyQuestionOptionDto[];
  multiSelect?: boolean;
}

export interface GroupReplyQuestionDto {
  requestId: string;
  sessionId: string;
  toolCallId?: string;
  questions: GroupReplyUserQuestionDto[];
}

export interface GroupReplyDto {
  messageId: string;
  groupId: string;
  botRef: string;
  botName: string;
  botAvatar?: string | null;
  deviceId: string;
  sessionId?: string | null;
  runId?: string | null;
  status: GroupReplyStatus;
  text: string;
  cards: unknown[];
  pendingQuestion?: GroupReplyQuestionDto | null;
  error?: string | null;
  updatedAt: number;
  attempt?: number;
  revision?: number;
  stage?: string | null;
}

export interface GroupMessageImageDto {
  data: string;
  mimeType: string;
  name?: string | null;
}

export interface GroupAttachmentMetaDto {
  id: string;
  name: string;
  mimeType: string;
  size: number;
  sha256: string;
  sourceDeviceId: string;
  sourcePath: string;
  kind?: string;
  stagedDevices?: Record<string, string>;
}

export interface GroupAttachmentProgressEvent {
  groupId: string;
  messageId: string;
  attachmentId: string;
  targetDeviceId: string;
  transferred: number;
  total: number;
  status: string;
  error?: string | null;
}

export interface GroupMessageDto {
  id: string;
  groupId: string;
  seq: number;
  senderDeviceId: string;
  text: string;
  images: GroupMessageImageDto[];
  attachments?: GroupAttachmentMetaDto[];
  targetBotRefs: string[];
  isBroadcast: boolean;
  createdAt: number;
  replies: GroupReplyDto[];
}

export interface GroupFeedPageDto {
  messages: GroupMessageDto[];
  hasMore: boolean;
  nextBefore?: number | null;
}

export interface CreateGroupRequest {
  name: string;
  projectBrief?: string;
  workingDir?: GroupWorkingDirDto | null;
  memberBotRefs?: string[];
  enabledInSuper?: boolean;
}

export interface UpdateGroupRequest {
  name?: string;
  projectBrief?: string;
  workingDir?: GroupWorkingDirDto | null;
  clearWorkingDir?: boolean;
  enabledInSuper?: boolean;
}

export interface SendGroupMessageRequest {
  text: string;
  images?: GroupMessageImageDto[];
  attachments?: GroupAttachmentMetaDto[];
  targetBotRefs?: string[];
  mode?: "queue" | "steer";
}

export interface StopGroupRequest {
  botRef?: string;
  messageId?: string;
  cancelQueued?: boolean;
}

export interface ToolTraceItem {
  id: string;
  name: string;
  summary: string;
  rawArgs: Record<string, string>;
  argsText: string;
  output: string;
  images?: ToolImageItem[];
  status: "running" | "done" | "failed";
  durationMs: number;
}

export type ActivityStep =
  | { id: string; kind: "thinking"; text: string }
  | { id: string; kind: "tool"; tool: ToolTraceItem };

export interface PresentedItem {
  type: "file" | "image" | "video" | "html" | "miniapp" | "card";
  path?: string;
  id?: string;
  artifactId?: string;
  artifactSize?: number;
  name: string;
  mime?: string;
  title?: string;
}

export interface AnsweredQuestionEntry {
  id: string;
  header?: string;
  question: string;
  selected: string[];
  custom?: string;
  skipped: boolean;
}

export interface CustomCardItem {
  id: string;
  customType: string;
  payload: string;
  text: string;
}

export type TurnBlock =
  | { key: string; kind: "activity"; steps: ActivityStep[]; durationMs?: number }
  | { key: string; kind: "text"; text: string }
  | { key: string; kind: "present"; items: PresentedItem[] }
  | { key: string; kind: "answered_ask"; entries: AnsweredQuestionEntry[] }
  | { key: string; kind: "custom_card"; card: CustomCardItem };

export interface AttachmentChip {
  id: string;
  name: string;
  mime: string;
  size: number;
  path: string;
  kind: "image" | "text" | "folder" | "other";
  previewUrl?: string;
}

export interface ComposerAttachment {
  id: string;
  name: string;
  mimeType: string;
  size: number;
  kind: "image" | "text" | "folder" | "other";
  isInlineImage: boolean;
  dataBase64?: string;
  file?: File;
  folderPath?: string;
  previewUrl?: string;
}

export interface BrowserElementComment {
  id: string;
  url: string;
  title: string;
  selector: string;
  tagName: string;
  text: string;
  comment: string;
  screenshotBase64: string;
  screenshotMimeType: "image/png";
  createdAt: number;
}

export interface ParsedBrowserCommentItem {
  selector: string;
  text: string;
  imageIndex?: number;
  comment: string;
}

export interface ParsedBrowserComments {
  url: string;
  title: string;
  items: ParsedBrowserCommentItem[];
}

export interface ParsedGoalRound {
  objective: string;
  round: string;
}

export interface ParsedTimerReminder {
  title: string;
  items: Array<{ name?: string; prompt: string }>;
}

export interface ParsedJobFinished {
  jobId: string;
  label: string;
  status: string;
}

export interface StructuredUserContent {
  browserComments?: ParsedBrowserComments;
  goalRound?: ParsedGoalRound;
  timerReminder?: ParsedTimerReminder;
  jobFinished?: ParsedJobFinished;
  userText: string;
}

export interface ChatTurn {
  id: string;
  runId: string;
  role: "user" | "assistant";
  rawText: string;
  timestamp: string;
  timestampMs?: number;
  durationMs?: number;
  status: "done" | "stopped" | "failed";
  failed: boolean;
  error?: string;
  reminder?: string;
  notices: string[];
  summary?: {
    kind: string;
    text: string;
    tokensBefore?: number;
  };
  attachments: AttachmentChip[];
  blocks: TurnBlock[];
}

export interface SessionTranscript {
  sessionId: string;
  botId: string;
  turns: ChatTurn[];
  model?: string;
  thinking?: ThinkingLevel;
  usage: HostUsageDto | null;
  contextPercent: number;
  queuedInputs: HostQueuedInputDto[];
  pendingQuestion: HostPendingQuestionDto | null;
  interruptedRun?: HostInterruptedRunDto | null;
  totalMessages?: number;
  hasMore?: boolean;
  nextBefore?: number | null;
  userTurnOffset?: number;
  loadedAt: number;
}

export interface QuestionAnswerInput {
  questionId: string;
  selected: string[];
  custom?: string;
  skipped?: boolean;
}

export interface HostWorkspaceFileEntryDto {
  name: string;
  path: string;
  isDirectory: boolean;
  sizeBytes: number;
  modifiedAt: number;
}

export interface HostWorkspaceFileListResponse {
  botId: string;
  root: string;
  path: string;
  entries: HostWorkspaceFileEntryDto[];
}

export interface HostWorkspaceFileReadResponse {
  botId: string;
  path: string;
  content: string;
  sizeBytes: number;
  truncated: boolean;
  isBinary: boolean;
  mtimeMs?: number;
}

export interface HostWorkspaceSearchResponse {
  botId: string;
  query: string;
  entries: HostWorkspaceFileEntryDto[];
}

export type DeviceFsRootKind = "home" | "sora" | "shared" | "root" | "drive" | "mount";

export interface HostDeviceFsRootDto {
  id: string;
  label: string;
  path: string;
  kind: DeviceFsRootKind;
}

export interface HostDeviceFsRootsResponse {
  deviceId: string;
  roots: HostDeviceFsRootDto[];
}

export interface HostFsListResponse {
  root: string;
  path: string;
  entries: HostWorkspaceFileEntryDto[];
}

export interface HostFsReadResponse {
  root: string;
  path: string;
  content: string;
  sizeBytes: number;
  truncated: boolean;
  isBinary: boolean;
  mtimeMs?: number;
}

export interface HostFsSearchResponse {
  root: string;
  query: string;
  entries: HostWorkspaceFileEntryDto[];
}

export interface HostGitChangedFileDto {
  path: string;
  indexStatus: string;
  workTreeStatus: string;
}

export interface HostGitStatusResponse {
  isGitRepo: boolean;
  branch?: string | null;
  files: HostGitChangedFileDto[];
}

export interface HostGitDiffResponse {
  path?: string | null;
  diff: string;
  truncated: boolean;
}

export interface HostTerminalInfoDto {
  id: string;
  botId?: string;
  cwd: string;
  shell: string;
  alive: boolean;
  createdAt: number;
  history: string;
  isRemote?: boolean;
  deviceId?: string | null;
}

export interface HostTerminalStreamFrame {
  type: "history" | "chunk" | "output" | "exit" | string;
  data?: string;
  exitCode?: number | null;
}

export type OpenPreviewTarget =
  | {
      source: "fs";
      deviceId?: string | null;
      root: string;
      path: string;
      name: string;
    }
  | {
      source: "workspace";
      botId: string;
      path: string;
      name: string;
    }
  | {
      source: "artifact";
      sessionId: string;
      artifactId?: string;
      path: string;
      name: string;
      mime?: string;
    }
  | {
      source: "group-artifact";
      groupId: string;
      botRef: string;
      artifactId?: string;
      path: string;
      name: string;
      mime?: string;
    };

export interface HostBotDispatchDto {
  dispatchId: string;
  botRef: string;
  botId: string;
  botName: string;
  botAvatar?: string | null;
  deviceId: string;
  deviceName: string;
  isRemote: boolean;
  isLocalDevice: boolean;
  status: string;
  promptPreview: string;
  activeStepText?: string | null;
  pendingQuestion?: HostPendingQuestionDto | null;
  startedAt: number;
  updatedAt: number;
  lastProgressAt: number;
  linkOffline?: boolean;
}

export interface HostBotInspectDto {
  botRef: string;
  botId: string;
  botName: string;
  deviceId: string;
  busy: boolean;
  activeStepText?: string | null;
  messages: HostMessageDto[];
  pendingQuestion?: HostPendingQuestionDto | null;
  usage?: HostUsageDto | null;
  activeDispatch?: HostBotDispatchDto | null;
}

export interface HostSuperTeamBotDto {
  ref: string;
  botId: string;
  name: string;
  avatar?: string | null;
  intro: string;
  deviceId?: string | null;
  deviceName: string;
  isRemote: boolean;
  isLocalDevice?: boolean;
  online: boolean;
  enabledInSuper: boolean;
  busy?: boolean;
  skills: string[];
  plugins?: string[];
  mcpServers: string[];
  screenTools?: boolean;
  miniappTools?: boolean;
  browserTools?: boolean;
  memoryScope: string;
}

export interface HostSuperSettingsDto {
  stallTimeoutMinutes: number;
  questionTimeoutMinutes: number;
  coalesceWindowMs: number;
  receiptMaxChars: number;
}

export interface HostSuperHostStatusDto {
  mode: "local_standalone" | "local_host" | "remote_client" | "remote_offline" | "handover_switching" | string;
  hostDeviceId?: string | null;
  hostDeviceName: string;
  hostPlatform: string;
  epoch: number;
  hostOnline: boolean;
  lastSyncedAt?: number | null;
  notice?: string | null;
  noticeKind?: "model_fallback" | "mesh_upgrade" | "syncing_snapshot" | "sync_failed" | string | null;
  noticeArg?: string | null;
  error?: string | null;
}

export interface HostSuperHostCandidateDto {
  deviceId: string;
  name: string;
  platform: string;
  online: boolean;
  supportsSuperHost: boolean;
  isSelf: boolean;
  isCurrentHost: boolean;
  lastSeen: number;
  remoteAccessDisabled?: boolean;
}

export interface HostSuperHostResponseDto {
  status: HostSuperHostStatusDto;
  candidates: HostSuperHostCandidateDto[];
}

export interface HostSwitchSuperHostResponse {
  ok: boolean;
  needsBusyConfirmation?: boolean;
  busyHostName?: string | null;
  hostDeviceId?: string | null;
  epoch?: number | null;
  modelFallbackNotice?: string | null;
  error?: string | null;
  code?: string | null;
}

export interface HostDispatchedCardDto {
  cardId: string;
  botRef: string;
  toolName: string;
  title?: string | null;
  payload?: unknown;
  outputText?: string;
  createdAt?: number;
}

export interface HostSuperStateResponse {
  busy: boolean;
  ready: boolean;
  providerId: string;
  modelId: string;
  modelLabel: string;
  thinkingLevel: string;
  thinkingLevels: string[];
  usage?: HostUsageDto | null;
  archivedCount: number;
  activeToolText?: string | null;
  streamingText?: string;
  streamingReasoning?: string;
  streamingSteps?: HostMessageStepDto[];
  presentedCards?: Record<string, unknown>;
  error?: string | null;
  pendingQuestion?: HostPendingQuestionDto | null;
  messages: HostMessageDto[];
  activeDispatches: HostBotDispatchDto[];
  pendingBotQuestions: HostPendingQuestionDto[];
  hostStatus?: HostSuperHostStatusDto | null;
}

export interface HostMemoryOverviewDto {
  activeBlocks: number;
  archivedBlocks: number;
  activeEvents: number;
  entityCount: number;
  relationCount: number;
  pendingProposals: number;
  pendingDispatchJobs: number;
  lastConsolidationAt?: number | null;
}

export interface HostMemoryBlockDto {
  id: string;
  slug: string;
  title: string;
  purpose: string;
  content: string;
  domain: string;
  pinned: boolean;
  owner: string;
  status: string;
  updatedAt: number;
}

export interface HostMemoryProposalDto {
  id: string;
  slug: string;
  title: string;
  purpose: string;
  domain: string;
  seedContent: string;
  reason: string;
  status: string;
  createdAt: number;
}

export interface HostMemoryEntityDto {
  id: string;
  canonicalName: string;
  entityType: string;
  aliases: string[];
  summary?: string | null;
  domain: string;
  pinned: boolean;
  updatedAt: number;
}

export interface HostMemoryRelationDto {
  id: string;
  fromEntityId: string;
  fromEntityName: string;
  relationType: string;
  toEntityId: string;
  toEntityName: string;
  label?: string | null;
  isActive: boolean;
}

export interface HostMemoryEventDto {
  id: string;
  eventKind: string;
  content: string;
  summary?: string | null;
  tags: string[];
  entityNames: string[];
  domain: string;
  importance: number;
  pinned: boolean;
  eventTime: number;
  createdAt: number;
  status: string;
  epistemicTier: string;
  sourceSessionId?: string | null;
  sourceQuote?: string | null;
}

export interface HostMemoryEntityDetailDto {
  entity: HostMemoryEntityDto;
  outgoingRelations: HostMemoryRelationDto[];
  incomingRelations: HostMemoryRelationDto[];
  linkedEvents: HostMemoryEventDto[];
}

export interface HostMemoryAuditDto {
  id: string;
  actor: string;
  actionType: string;
  targetTable: string;
  targetId: string;
  summaryUserText: string;
  reason?: string | null;
  createdAt: number;
  revertedAt?: number | null;
  canRevert: boolean;
}

export interface HostMemoryPreferencesDto {
  mode: string;
  hotProviderId?: string | null;
  hotModelId?: string | null;
  coldProviderId?: string | null;
  coldModelId?: string | null;
  hotIdleDebounceSeconds: number;
  coldConsolidationHours: number;
  injectionMaxChars: number;
  profileBudgetChars?: number | null;
  relationsBudgetChars?: number | null;
  eventsBudgetChars?: number | null;
  directoryBudgetChars?: number | null;
  guidance: string;
}

export interface HostMemorySyncPromptDto {
  accountKey: string;
  accountIdentity: string;
  localRecordCount: number;
}

export interface HostMemorySyncStatusDto {
  status: string;
  lastSyncedAt?: number | null;
  lastErrorCode?: string | null;
  accountSwitchPrompt?: HostMemorySyncPromptDto | null;
}

export interface HostMemoryFullSnapshotResponse {
  overview: HostMemoryOverviewDto;
  blocks: HostMemoryBlockDto[];
  proposals: HostMemoryProposalDto[];
  entities: HostMemoryEntityDto[];
  relations: HostMemoryRelationDto[];
  events: HostMemoryEventDto[];
  auditLog: HostMemoryAuditDto[];
  preferences: HostMemoryPreferencesDto;
  consolidating: boolean;
  syncStatus: HostMemorySyncStatusDto;
}

export interface HostInstalledSkillDto {
  id: string;
  name: string;
  description: string;
  enabled: boolean;
  installedAt: number;
  source: string;
  removable: boolean;
}

export interface HostSkillContentResponse {
  id: string;
  content: string;
}

export interface HostMcpServerDto {
  name: string;
  transport: string;
  target: string;
  enabled: boolean;
  url?: string | null;
  headers?: Record<string, string>;
  command?: string | null;
  args?: string[];
  env?: Record<string, string>;
  cwd?: string | null;
  hasAuthToken?: boolean;
  probeState?: string | null;
  toolCount?: number | null;
  error?: string | null;
}

export interface HostUpsertMcpRequest {
  transport: "http" | "stdio";
  url?: string;
  headers?: Record<string, string>;
  command?: string;
  args?: string[];
  env?: Record<string, string>;
  cwd?: string;
  enabled?: boolean;
}

export interface HostTimerDto {
  id: string;
  name: string;
  prompt: string;
  triggerType: "once" | "daily" | "weekly" | "cron";
  date?: string | null;
  time?: string | null;
  days: number[];
  cronExpression?: string | null;
  enabled: boolean;
  targetBotId: string;
  targetMemberBotRefs?: string[];
  nextRunAt?: number | null;
  lastDeliveredAt?: number | null;
  lastError?: string | null;
  deviceId?: string | null;
  deviceName?: string | null;
  isRemote?: boolean;
  targetBotRef?: string | null;
}

export interface HostSaveTimerRequest {
  name: string;
  prompt: string;
  triggerType: "once" | "daily" | "weekly" | "cron";
  date?: string;
  time?: string;
  days?: number[];
  cronExpression?: string;
  enabled?: boolean;
  targetBotId?: string;
  targetMemberBotRefs?: string[];
  deviceId?: string;
  sourceDeviceId?: string;
}

export interface HostInboxItemDto {
  id: string;
  source: "timer" | "dispatch" | "goal" | string;
  title: string;
  summary: string;
  botId?: string | null;
  sessionId?: string | null;
  dispatchId?: string | null;
  status: "unread" | "approved" | "dismissed" | string;
  createdAt: number;
}

export interface HostGoalDto {
  id: string;
  objective: string;
  phase: string;
  roundsStarted: number;
  maxRounds: number;
  blockedReason?: string | null;
  armed: boolean;
  createdAt: number;
  updatedAt: number;
}

export interface HostJobSnapshotDto {
  id: string;
  sessionId: string;
  label: string;
  command: string;
  status: string;
  startedAt: number;
  finishedAt?: number | null;
  exitCode?: number | null;
  detail?: string | null;
  outputBytes: number;
  logPath?: string | null;
}

export interface HostJobOutputDto {
  jobId: string;
  output: string;
  status: string;
  exitCode?: number | null;
  truncated: boolean;
  logPath?: string | null;
}

export interface HostWebSearchProviderDto {
  id: string;
  name: string;
  configured: boolean;
  keyHint?: string | null;
}

export interface HostDoctorCheckItemDto {
  category: string;
  name: string;
  status: "PASS" | "WARN" | "FAIL";
  summary: string;
  fixHint?: string | null;
}

export interface HostDoctorReportDto {
  version: string;
  homeDir: string;
  os: string;
  checks: HostDoctorCheckItemDto[];
}

export interface HostMarketMcpAuthDto {
  type: "none" | "apiKey" | "oauth" | string;
  header?: string | null;
  prefix?: string | null;
  placeholder?: Record<string, string>;
  helpUrl?: string | null;
}

export interface HostMarketMcpMetaDto {
  url: string;
  transport: string;
  authHint?: Record<string, string>;
  auth?: HostMarketMcpAuthDto | null;
}

export interface HostMarketEntryDto {
  id: string;
  type: "skill" | "mcp" | string;
  category?: string | null;
  name: Record<string, string>;
  summary: Record<string, string>;
  description: Record<string, string>;
  icon?: string | null;
  tags?: Record<string, string[]>;
  version: string;
  license?: string | null;
  sourceUrl?: string | null;
  mcp?: HostMarketMcpMetaDto | null;
  installState: "not_installed" | "installed" | "update_available" | string;
  installedVersion?: string | null;
  installedName?: string | null;
}

export interface HostMarketCatalogResponse {
  entries: HostMarketEntryDto[];
  source: string;
  fetchedAt: number;
  stale: boolean;
  warning?: string | null;
}

export interface HostMarketInstallResponse {
  ok: boolean;
  entryId: string;
  type: string;
  installedName: string;
  requiresOAuth: boolean;
}
