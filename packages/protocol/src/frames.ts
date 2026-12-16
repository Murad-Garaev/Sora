export const PROTOCOL_VERSION = 2

export const RELAY_CAPABILITIES = [
  'remote-bot',
  'bot-images',
  'bot-approval',
  'bot-live-sync',
  'bot-manage',
  'workspace-files',
  'sync-events',
  'bot-controls',
  'bot-capabilities',
  'bot-timers',
  'present-artifacts',
  'groups-v1',
  'memory-v3',
  'super-host',
  'mesh-v2',
  'device-fs',
  'remote-terminal',
] as const
export type RelayCapability = (typeof RELAY_CAPABILITIES)[number]

export const MEMORY_ACCESS_SCOPES = ['PERSONAL', 'WORK_ONLY', 'OFF'] as const
export type MemoryAccessScopeWire = (typeof MEMORY_ACCESS_SCOPES)[number]

export const ERROR_CODES = [
  'unauthorized',
  'protocol_mismatch',
  'device_offline',
  'bot_not_found',
  'session_not_found',
  'memory_conflict',
  'rate_limited',
  'bad_request',
  'not_found',
  'permission_denied',
  'already_exists',
  'payload_too_large',
  'conflict',
  'internal',
] as const

export type ErrorCode = (typeof ERROR_CODES)[number]

export const ROUTE_METHODS = [
  'bot.prompt',
  'group.prompt',
  'group.stop',
  'group.queue.cancel',
  'group.queue.promote',
  'bot.dispatch',
  'bot.steer',
  'bot.follow_up',
  'bot.abort',
  'bot.state',
  'bot.resume',
  'bot.approval',
  'bot.history',
  'bot.archive_reset',
  'bot.archives',
  'bot.archive_history',
  'bot.rewind',
  'bot.compact',
  'bot.retry',
  'bot.create',
  'bot.update',
  'bot.delete',
  'bot.models',
  'bot.set_model',
  'bot.set_thinking',
  'bot.commands',
  'bot.instructions.get',
  'bot.instructions.set',
  'bot.reload',
  'bot.capabilities.get',
  'bot.capabilities.set',
  'bot.timers.list',
  'bot.timers.save',
  'bot.timers.toggle',
  'bot.timers.delete',
  'bot.timers.run_now',
  'file.list',
  'file.stat',
  'file.read_chunk',
  'file.write_chunk',
  'file.write_cancel',
  'file.mkdir',
  'file.rename',
  'file.delete',
  'fs.roots',
  'fs.list',
  'fs.stat',
  'fs.read_chunk',
  'fs.write_chunk',
  'fs.write_cancel',
  'fs.mkdir',
  'fs.rename',
  'fs.delete',
  'artifact.read_chunk',
  'super.state',
  'super.subscribe',
  'super.prompt',
  'super.abort',
  'super.compact',
  'super.reset',
  'super.question',
  'super.models',
  'super.set_model',
  'super.set_thinking',
  'super.team.list',
  'super.team.set',
  'super.settings.get',
  'super.settings.set',
  'super.instructions.get',
  'super.instructions.set',
  'super.upload_attachment',
  'super.artifact.read_chunk',
  'super.prepare_handover',
  'super.cancel_handover',
  'super.timers.list',
  'super.timers.save',
  'super.timers.delete',
  'super.timers.toggle',
  'super.timers.run_now',
  'super.bot.stop',
  'super.bot.question',
  'super.bot.inspect',
  'terminal.list',
  'terminal.open',
  'terminal.subscribe',
  'terminal.unsubscribe',
  'terminal.input',
  'terminal.resize',
  'terminal.close',
] as const

export type RouteMethod = (typeof ROUTE_METHODS)[number]

export type DevicePlatform = 'android' | 'desktop' | 'cli' | 'unknown'

export interface BotCapabilitiesSummary {
  skills: string[]
  plugins: string[]
  mcpServers: string[]
  screenTools?: boolean
  miniappTools?: boolean
  browserTools?: boolean
  memoryScope?: MemoryAccessScopeWire
  memoryDispatch?: boolean
  disabledBaseTools?: string[]
}

export const MAX_PREVIEW_TEXT_LENGTH = 120

export interface BotInfo {
  id: string
  name: string
  customCwd?: string | null
  avatar?: string
  intro?: string
  enabledInSuper?: boolean
  busy?: boolean
  lastMessagePreview?: string
  lastMessageAt?: number
  capabilities?: BotCapabilitiesSummary
}

export interface RemoteSessionSummary {
  id: string
  title: string
  updatedAt: number
  messageCount?: number
  pinned?: boolean
  archived?: boolean
  busy?: boolean
}

export interface RemoteFileEntry {
  name: string
  path: string
  type: 'file' | 'directory'
  size: number
  modifiedAt: number
  mimeType?: string
}

export type DeviceFsRootKind = 'home' | 'sora' | 'shared' | 'root' | 'drive' | 'mount'

export interface DeviceFsRoot {
  id: string
  label: string
  path: string
  kind: DeviceFsRootKind
}

export const SYNC_EVENT_KINDS = [
  'sessions_changed',
  'bot_activity',
  'approval_changed',
  'model_changed',
  'capabilities_changed',
  'super_changed',
] as const
export type SyncEventKind = (typeof SYNC_EVENT_KINDS)[number]

export interface SyncEventFrame {
  type: 'sync_event'
  deviceId?: string
  kind: SyncEventKind
  botId: string
  sessionId?: string
  busy?: boolean
  pendingApprovals?: number
  provider?: string
  modelId?: string
  thinkingLevel?: string
  lastMessagePreview?: string
  lastMessageAt?: number
  ts: number
}

export interface BotQuestionOption {
  label: string
  description?: string
}

export interface BotQuestionItem {
  id: string
  header?: string
  question: string
  multiSelect?: boolean
  options?: BotQuestionOption[]
}

export interface BotQuestionAnswer {
  id: string
  selected?: string[]
  custom?: string
  skipped?: boolean
}

export interface RouteImagePart {
  data: string
  mimeType: 'image/jpeg' | 'image/png' | 'image/webp' | 'image/gif'
  name?: string
}

export interface DeviceInfo {
  deviceId: string
  name: string
  platform: DevicePlatform
  online: boolean
  lastSeen: number
  bots: BotInfo[]
  capabilities?: string[]
}

export interface TextDeltaEvent {
  type: 'text_delta' | 'reasoning_delta'
  delta: string
}

export interface BotUserMessagePayload {
  text: string
  images?: RouteImagePart[]
}

export type BotEvent =
  | {
      type: 'agent_start'
      runId?: string
      sessionId?: string
      title?: string
      userMessage?: BotUserMessagePayload
      originRouteId?: string
    }
  | { type: 'message_update'; assistantMessageEvent: TextDeltaEvent }
  | { type: 'tool_call'; callId: string; name: string; args?: unknown }
  | { type: 'tool_result'; callId: string; result?: string; isError?: boolean; details?: unknown }
  | {
      type: 'approval_request'
      approvalId: string
      kind: string
      summary: string
      title?: string
      message?: string
      options?: string[]
      placeholder?: string
      prefill?: string
      toolCallId?: string
      questions?: BotQuestionItem[]
      resolved?: boolean
    }
  | { type: 'user_message'; text: string; images?: RouteImagePart[]; sessionId?: string }
  | { type: 'queue_update'; steering: string[]; followUp: string[]; sessionId?: string; userMessage?: BotUserMessagePayload }
  | { type: 'agent_end'; status?: string }
  | { type: 'agent_settled' }
  | { type: 'error'; message: string }
  | { type: 'plugin_custom_message'; customType: string; payload: string; text: string; display?: boolean }
  | { type: 'compaction_start' }
  | { type: 'compaction_end' }
  | { type: 'retry_start' }
  | { type: 'retry_end' }
  | { type: 'super_event'; kind: string; payload?: unknown }
  | { type: 'dispatch_event'; dispatchId: string; kind: string; payload?: unknown }
  | {
      type: 'terminal_event'
      terminalId: string
      kind: 'chunk' | 'exit'
      data?: string
      exitCode?: number
    }

export interface HelloFrame {
  type: 'hello'
  protocolVersion: number
  deviceId: string
  platform: DevicePlatform
  appVersion: string
  bots: BotInfo[]
  capabilities: string[]
}

export interface RouteFrame {
  type: 'route'
  id: string
  to: string
  method: RouteMethod
  params: Record<string, unknown>
}

export interface RouteOkFrame {
  type: 'route_ok'
  id: string
  result: unknown
}

export interface RouteErrorFrame {
  type: 'route_error'
  id: string
  code: ErrorCode
  message: string
}

export interface RouteEventFrame {
  type: 'route_event'
  id: string
  seq: number
  event: BotEvent
}

export interface PingFrame {
  type: 'ping'
}

export type ClientFrame =
  | HelloFrame
  | RouteFrame
  | RouteOkFrame
  | RouteErrorFrame
  | RouteEventFrame
  | SyncEventFrame
  | PingFrame

export type SuperHostChangeReason = 'init' | 'switch' | 'failover_revoke' | 'failover' | 'cleared'

export interface SuperHostInfo {
  deviceId: string
  epoch: number
  updatedAt: number
  updatedBy?: string | null
  snapshotRevision?: number
  snapshotUpdatedAt?: number | null
}

export interface SuperHostChangedFrame {
  type: 'super_host_changed'
  superHost: SuperHostInfo | null
  reason: SuperHostChangeReason
}

export interface UserProfileDto {
  nickname: string
  avatarDataUrl: string | null
  updatedAt: number
}

export interface ProfileChangedFrame {
  type: 'profile_changed'
  profile: UserProfileDto
}

export interface GroupWorkingDirWire {
  deviceId: string
  path: string
}

export interface GroupRecordWire {
  id: string
  name: string
  projectBrief: string
  workingDir?: GroupWorkingDirWire | null
  memberBotRefs: string[]
  enabledInSuper?: boolean
  version: number
  createdAt: number
  updatedAt: number
  lastMessagePreview?: string | null
  lastMessageAt?: number | null
}

export const GROUP_REPLY_STATUSES = [
  'pending',
  'queued',
  'running',
  'done',
  'offline',
  'error',
  'aborted',
] as const
export type GroupReplyStatusWire = (typeof GROUP_REPLY_STATUSES)[number]

export interface GroupReplyWire {
  messageId: string
  groupId: string
  botRef: string
  botName: string
  botAvatar?: string | null
  deviceId: string
  sessionId?: string | null
  runId?: string | null
  status: GroupReplyStatusWire
  text: string
  cards?: unknown[]
  pendingQuestion?: unknown | null
  error?: string | null
  updatedAt: number
  attempt?: number
  revision?: number
  stage?: string | null
}

export interface GroupAttachmentMetaWire {
  id: string
  name: string
  mimeType: string
  size: number
  sha256: string
  sourceDeviceId: string
  sourcePath: string
  kind?: string
  stagedDevices?: Record<string, string>
}

export interface GroupMessageWire {
  id: string
  groupId: string
  seq: number
  senderDeviceId: string
  text: string
  images?: unknown[]
  attachments?: GroupAttachmentMetaWire[]
  targetBotRefs: string[]
  isBroadcast: boolean
  createdAt: number
  replies: GroupReplyWire[]
}

export interface GroupsChangedFrame {
  type: 'groups_changed'
  groups: GroupRecordWire[]
}

export interface GroupMessageChangedFrame {
  type: 'group_message_changed'
  groupId: string
  message: GroupMessageWire
}

export interface GroupReplyChangedFrame {
  type: 'group_reply_changed'
  groupId: string
  messageId: string
  reply: GroupReplyWire
}

export interface HelloOkFrame {
  type: 'hello_ok'
  accountId: string
  devices: DeviceInfo[]
  memoryVersion: number
  capabilities?: string[]
  superHost?: SuperHostInfo | null
  profile?: UserProfileDto | null
  groups?: GroupRecordWire[]
}

export interface PresenceFrame {
  type: 'presence'
  deviceId: string
  name?: string
  platform?: DevicePlatform
  online: boolean
  lastSeen: number
  reconnected?: boolean
  bots?: BotInfo[]
  capabilities?: string[]
}

export type DeviceRemovedReason = 'revoked' | 'replaced'

export interface DeviceRemovedFrame {
  type: 'device_removed'
  deviceId: string
  reason: DeviceRemovedReason
  replacedByDeviceId?: string
}

export interface InboundRouteFrame extends RouteFrame {
  from: string
}

export interface MemoryChangedFrame {
  type: 'memory_changed'
  version: number
}

export interface PongFrame {
  type: 'pong'
}

export type ServerFrame =
  | HelloOkFrame
  | PresenceFrame
  | DeviceRemovedFrame
  | InboundRouteFrame
  | RouteOkFrame
  | RouteErrorFrame
  | RouteEventFrame
  | SyncEventFrame
  | MemoryChangedFrame
  | SuperHostChangedFrame
  | ProfileChangedFrame
  | GroupsChangedFrame
  | GroupMessageChangedFrame
  | GroupReplyChangedFrame
  | PongFrame

export class ProtocolError extends Error {
  constructor(message: string) {
    super(message)
    this.name = 'ProtocolError'
  }
}

export class UnknownRouteMethodError extends ProtocolError {
  readonly routeId: string
  readonly method: string

  constructor(routeId: string, method: string) {
    super(`method must be a known route method: ${method.slice(0, 48)}`)
    this.name = 'UnknownRouteMethodError'
    this.routeId = routeId
    this.method = method
  }
}

export class RouteValidationError extends ProtocolError {
  readonly routeId: string
  readonly code: ErrorCode

  constructor(routeId: string, message: string, code: ErrorCode = 'bad_request') {
    super(message)
    this.name = 'RouteValidationError'
    this.routeId = routeId
    this.code = code
  }
}

export type FrameDirection = 'client' | 'server'

export function isBotEvent(value: unknown): value is BotEvent {
  if (!isRecord(value) || typeof value.type !== 'string') return false
  switch (value.type) {
    case 'agent_start':
      return (
        (value.runId === undefined || typeof value.runId === 'string') &&
        (value.sessionId === undefined || typeof value.sessionId === 'string') &&
        (value.title === undefined || typeof value.title === 'string') &&
        (value.originRouteId === undefined || typeof value.originRouteId === 'string') &&
        (value.userMessage === undefined || isBotUserMessagePayload(value.userMessage))
      )
    case 'message_update': {
      const update = value.assistantMessageEvent
      if (!isRecord(update)) return false
      return (update.type === 'text_delta' || update.type === 'reasoning_delta') && typeof update.delta === 'string'
    }
    case 'tool_call':
      return typeof value.callId === 'string' && typeof value.name === 'string'
    case 'tool_result':
      return typeof value.callId === 'string'
    case 'approval_request':
      return (
        isNonEmptyString(value.approvalId) &&
        isNonEmptyString(value.kind) &&
        isNonEmptyString(value.summary) &&
        (value.title === undefined || typeof value.title === 'string') &&
        (value.message === undefined || typeof value.message === 'string') &&
        (value.options === undefined || isStringArray(value.options)) &&
        (value.placeholder === undefined || typeof value.placeholder === 'string') &&
        (value.prefill === undefined || typeof value.prefill === 'string') &&
        (value.toolCallId === undefined || typeof value.toolCallId === 'string') &&
        (value.resolved === undefined || typeof value.resolved === 'boolean') &&
        (value.kind === 'question' && value.resolved !== true
          ? isBotQuestionItems(value.questions)
          : value.questions === undefined || isBotQuestionItems(value.questions))
      )
    case 'user_message':
      return (
        (value.sessionId === undefined || typeof value.sessionId === 'string') &&
        isBotUserMessagePayload(value)
      )
    case 'queue_update':
      return (
        isStringArray(value.steering) &&
        isStringArray(value.followUp) &&
        (value.sessionId === undefined || typeof value.sessionId === 'string') &&
        (value.userMessage === undefined || isBotUserMessagePayload(value.userMessage))
      )
    case 'agent_end':
      return value.status === undefined || typeof value.status === 'string'
    case 'agent_settled':
      return true
    case 'error':
      return typeof value.message === 'string'
    case 'plugin_custom_message':
      return (
        isNonEmptyString(value.customType) &&
        typeof value.payload === 'string' &&
        typeof value.text === 'string' &&
        (value.display === undefined || typeof value.display === 'boolean')
      )
    case 'compaction_start':
    case 'compaction_end':
    case 'retry_start':
    case 'retry_end':
      return true
    case 'super_event':
      return isNonEmptyString(value.kind) && value.kind.length <= 64
    case 'dispatch_event':
      return (
        isNonEmptyString(value.dispatchId) &&
        value.dispatchId.length <= MAX_IDENTIFIER_LENGTH &&
        isNonEmptyString(value.kind) &&
        value.kind.length <= 64
      )
    case 'terminal_event':
      return (
        isNonEmptyString(value.terminalId) &&
        value.terminalId.length <= MAX_IDENTIFIER_LENGTH &&
        (value.kind === 'chunk' || value.kind === 'exit') &&
        (value.data === undefined || typeof value.data === 'string') &&
        (value.exitCode === undefined || (typeof value.exitCode === 'number' && Number.isInteger(value.exitCode)))
      )
    default:
      return false
  }
}

export function parseClientFrame(value: unknown): ClientFrame {
  if (!isRecord(value)) throw new ProtocolError('frame must be an object')
  switch (value.type) {
    case 'hello':
      return parseHello(value)
    case 'route':
      return parseRoute(value, false) as RouteFrame
    case 'route_ok':
      return { type: 'route_ok', id: requireIdentifier(value, 'id'), result: value.result }
    case 'route_error':
      return {
        type: 'route_error',
        id: requireIdentifier(value, 'id'),
        code: requireErrorCode(value, 'code'),
        message: requireString(value, 'message').slice(0, 2048),
      }
    case 'route_event':
      return parseRouteEvent(value)
    case 'sync_event':
      return parseSyncEvent(value, false)
    case 'ping':
      return { type: 'ping' }
    default:
      throw new ProtocolError('unknown client frame type')
  }
}

export function parseServerFrame(value: unknown): ServerFrame {
  if (!isRecord(value)) throw new ProtocolError('frame must be an object')
  switch (value.type) {
    case 'hello_ok': {
      const capabilities = optionalCapabilities(value.capabilities)
      const frame: HelloOkFrame = {
        type: 'hello_ok',
        accountId: requireString(value, 'accountId'),
        devices: requireDevices(value.devices, true),
        memoryVersion: requireNumber(value, 'memoryVersion'),
      }
      if (capabilities) frame.capabilities = capabilities
      if (value.superHost !== undefined) {
        frame.superHost = value.superHost === null ? null : parseSuperHostInfo(value.superHost)
      }
      if (value.profile !== undefined) {
        frame.profile = value.profile === null ? null : parseUserProfile(value.profile)
      }
      if (value.groups !== undefined) {
        if (!Array.isArray(value.groups)) throw new ProtocolError('hello_ok.groups must be an array')
        frame.groups = value.groups.map((item) => parseGroupRecord(item))
      }
      return frame
    }
    case 'presence': {
      const bots = value.bots === undefined ? undefined : requireBots(value.bots, true)
      const capabilities = optionalCapabilities(value.capabilities)
      const frame: PresenceFrame = {
        type: 'presence',
        deviceId: requireIdentifier(value, 'deviceId'),
        online: requireBoolean(value, 'online'),
        lastSeen: requireNumber(value, 'lastSeen'),
      }
      if (value.name !== undefined) {
        frame.name = requireBoundedString(value, 'name', 128, true)
      }
      if (value.platform !== undefined) {
        frame.platform = requirePlatform(value, 'platform')
      }
      if (value.reconnected !== undefined) {
        frame.reconnected = requireBoolean(value, 'reconnected')
      }
      if (bots) frame.bots = bots
      if (capabilities) frame.capabilities = capabilities
      return frame
    }
    case 'device_removed': {
      const reason = value.reason
      if (reason !== 'revoked' && reason !== 'replaced') {
        throw new ProtocolError('device_removed.reason must be revoked or replaced')
      }
      const frame: DeviceRemovedFrame = {
        type: 'device_removed',
        deviceId: requireIdentifier(value, 'deviceId'),
        reason,
      }
      if (value.replacedByDeviceId !== undefined) {
        frame.replacedByDeviceId = requireIdentifier(value, 'replacedByDeviceId')
      }
      return frame
    }
    case 'route':
      return parseRoute(value, true) as InboundRouteFrame
    case 'route_ok':
      return { type: 'route_ok', id: requireIdentifier(value, 'id'), result: value.result }
    case 'route_error':
      return {
        type: 'route_error',
        id: requireIdentifier(value, 'id'),
        code: requireErrorCode(value, 'code'),
        message: requireString(value, 'message').slice(0, 2048),
      }
    case 'route_event':
      return parseRouteEvent(value)
    case 'sync_event':
      return parseSyncEvent(value, true)
    case 'memory_changed':
      return { type: 'memory_changed', version: requireNumber(value, 'version') }
    case 'super_host_changed': {
      const reason = value.reason
      if (
        reason !== 'init' &&
        reason !== 'switch' &&
        reason !== 'failover_revoke' &&
        reason !== 'failover' &&
        reason !== 'cleared'
      ) {
        throw new ProtocolError('super_host_changed.reason is invalid')
      }
      return {
        type: 'super_host_changed',
        superHost: value.superHost === null || value.superHost === undefined ? null : parseSuperHostInfo(value.superHost),
        reason,
      }
    }
    case 'profile_changed':
      return {
        type: 'profile_changed',
        profile: parseUserProfile(value.profile),
      }
    case 'groups_changed': {
      if (!Array.isArray(value.groups)) throw new ProtocolError('groups_changed.groups must be an array')
      return {
        type: 'groups_changed',
        groups: value.groups.map((item) => parseGroupRecord(item)),
      }
    }
    case 'group_message_changed': {
      const groupId = requireIdentifier(value, 'groupId')
      return {
        type: 'group_message_changed',
        groupId,
        message: parseGroupMessage(value.message),
      }
    }
    case 'group_reply_changed': {
      const groupId = requireIdentifier(value, 'groupId')
      const messageId = requireIdentifier(value, 'messageId')
      return {
        type: 'group_reply_changed',
        groupId,
        messageId,
        reply: parseGroupReply(value.reply),
      }
    }
    case 'pong':
      return { type: 'pong' }
    default:
      throw new ProtocolError('unknown server frame type')
  }
}

export function encodeFrame(frame: ClientFrame | ServerFrame): string {
  return `${JSON.stringify(frame)}\n`
}

export function decodeFrameLine(direction: FrameDirection, line: string): unknown {
  let parsed: unknown
  try {
    parsed = JSON.parse(line)
  } catch {
    throw new ProtocolError('frame is not valid JSON')
  }
  return direction === 'client' ? parseClientFrame(parsed) : parseServerFrame(parsed)
}

function parseHello(value: Record<string, unknown>): HelloFrame {
  const protocolVersion = requireNumber(value, 'protocolVersion')
  if (protocolVersion !== PROTOCOL_VERSION) {
    throw new ProtocolError(`protocol version mismatch: expected ${PROTOCOL_VERSION}`)
  }
  return {
    type: 'hello',
    protocolVersion,
    deviceId: requireIdentifier(value, 'deviceId'),
    platform: requirePlatform(value, 'platform'),
    appVersion: requireBoundedString(value, 'appVersion', 64),
    bots: requireBots(value.bots, false),
    capabilities: requireCapabilities(value, 'capabilities'),
  }
}

function parseRoute(value: Record<string, unknown>, inbound: boolean): RouteFrame | InboundRouteFrame {
  const id = requireIdentifier(value, 'id')
  const to = requireIdentifier(value, 'to')
  const from = inbound ? requireIdentifier(value, 'from') : undefined
  const params = requireRecord(value, 'params')
  const method = requireRouteMethod(value, 'method', id)
  let nextParams = params
  if (params.images !== undefined) {
    try {
      const sanitized = validateRouteImages(params.images)
      nextParams = { ...params, images: sanitized }
    } catch (error) {
      throw new RouteValidationError(id, error instanceof Error ? error.message : 'invalid route images')
    }
  }
  nextParams = validateRouteParams(method, nextParams, id)
  const base: RouteFrame = { type: 'route', id, to, method, params: nextParams }
  if (!inbound) return base
  return { ...base, from: from as string }
}

function parseSyncEvent(value: Record<string, unknown>, requireDeviceId: boolean): SyncEventFrame {
  let deviceId: string | undefined
  if (requireDeviceId || value.deviceId !== undefined) {
    deviceId = requireIdentifier(value, 'deviceId')
  }
  const kind = requireSyncEventKind(value, 'kind')
  const botId = requireBoundedString(value, 'botId', MAX_BOT_ID_LENGTH, true)
  const ts = requireNumber(value, 'ts')
  if (ts < 0) throw new ProtocolError('ts must be non-negative')
  const frame: SyncEventFrame = { type: 'sync_event', kind, botId, ts }
  if (deviceId !== undefined) frame.deviceId = deviceId
  if (value.sessionId !== undefined) {
    frame.sessionId = requireBoundedString(value, 'sessionId', MAX_IDENTIFIER_LENGTH, true)
  }
  if (value.busy !== undefined) {
    frame.busy = requireBoolean(value, 'busy')
  }
  if (value.pendingApprovals !== undefined) {
    const count = requireNumber(value, 'pendingApprovals')
    if (!Number.isInteger(count) || count < 0) {
      throw new ProtocolError('pendingApprovals must be a non-negative integer')
    }
    frame.pendingApprovals = count
  }
  if (value.provider !== undefined) {
    frame.provider = requireBoundedString(value, 'provider', 128, true)
  }
  if (value.modelId !== undefined) {
    frame.modelId = requireBoundedString(value, 'modelId', 256, true)
  }
  if (value.thinkingLevel !== undefined) {
    frame.thinkingLevel = requireBoundedString(value, 'thinkingLevel', 32, true)
  }
  if (typeof value.lastMessagePreview === 'string') {
    const clean = value.lastMessagePreview.trim().slice(0, MAX_PREVIEW_TEXT_LENGTH)
    if (clean !== '') frame.lastMessagePreview = clean
  }
  if (typeof value.lastMessageAt === 'number' && Number.isFinite(value.lastMessageAt) && value.lastMessageAt >= 0) {
    frame.lastMessageAt = value.lastMessageAt
  }
  return frame
}

function parseRouteEvent(value: Record<string, unknown>): RouteEventFrame {
  const event = value.event
  if (!isBotEvent(event)) throw new ProtocolError('route_event.event is not a valid bot event')
  let normalizedEvent: BotEvent = event
  if (event.type === 'user_message' && event.images !== undefined) {
    normalizedEvent = { ...event, images: validateRouteImages(event.images) }
  } else if (
    (event.type === 'agent_start' || event.type === 'queue_update') &&
    event.userMessage?.images !== undefined
  ) {
    normalizedEvent = {
      ...event,
      userMessage: {
        ...event.userMessage,
        images: validateRouteImages(event.userMessage.images),
      },
    }
  }
  return {
    type: 'route_event',
    id: requireIdentifier(value, 'id'),
    seq: requireNumber(value, 'seq'),
    event: normalizedEvent,
  }
}

function requireDevices(value: unknown, tolerantAvatars: boolean): DeviceInfo[] {
  if (!Array.isArray(value)) throw new ProtocolError('devices must be an array')
  return value.map((entry) => {
    if (!isRecord(entry)) throw new ProtocolError('device must be an object')
    const capabilities = optionalCapabilities(entry.capabilities)
    const device: DeviceInfo = {
      deviceId: requireIdentifier(entry, 'deviceId'),
      name: requireBoundedString(entry, 'name', 128),
      platform: requirePlatform(entry, 'platform'),
      online: requireBoolean(entry, 'online'),
      lastSeen: requireNumber(entry, 'lastSeen'),
      bots: requireBots(entry.bots, tolerantAvatars),
    }
    if (capabilities) device.capabilities = capabilities
    return device
  })
}

export const MAX_FILE_CHUNK_BYTES = 256 * 1024
export const MAX_FILE_CHUNK_BASE64_CHARS = 360_000
export const MAX_FILE_TRANSFER_BYTES = 50 * 1024 * 1024
export const MAX_RELATIVE_PATH_LENGTH = 512
export const MAX_DEVICE_PATH_LENGTH = 4096

const MAX_BOTS_PER_DEVICE = 64
const MAX_BOT_ID_LENGTH = 128
const MAX_BOT_NAME_LENGTH = 128
const MAX_BOT_INTRO_LENGTH = 256
const MAX_BOT_CAPABILITY_ITEMS = 64
const MAX_BOT_CAPABILITY_NAME_LENGTH = 128
const MAX_BOT_AVATAR_LENGTH = 65_536
const MAX_TOTAL_AVATAR_CHARS_PER_DEVICE = 512 * 1024
const MAX_CAPABILITIES = 32
const MAX_CAPABILITY_LENGTH = 64
const MAX_IDENTIFIER_LENGTH = 128
const MAX_ROUTE_IMAGES = 4
const MAX_ROUTE_IMAGE_BASE64_LENGTH = 2_000_000
const MAX_ROUTE_IMAGES_TOTAL_LENGTH = 3_000_000
const STRICT_BASE64_PATTERN = /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/
const SHA256_HEX_PATTERN = /^[a-fA-F0-9]{64}$/
const SAFE_TRANSFER_ID_PATTERN = /^[A-Za-z0-9_-]{1,128}$/

function decodeAndCheckImageMagic(
  subtype: string,
  payload: string,
): 'image/jpeg' | 'image/png' | 'image/webp' | 'image/gif' | null {
  if (!payload || payload.length % 4 !== 0 || !STRICT_BASE64_PATTERN.test(payload)) return null
  let binary: string
  try {
    binary = atob(payload.slice(0, 16))
  } catch {
    return null
  }
  if (subtype === 'jpeg' || subtype === 'jpg') {
    if (binary.length < 3) return null
    if (binary.charCodeAt(0) !== 0xff || binary.charCodeAt(1) !== 0xd8 || binary.charCodeAt(2) !== 0xff) return null
    return 'image/jpeg'
  }
  if (subtype === 'png') {
    const pngSig = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]
    if (binary.length < pngSig.length) return null
    for (let i = 0; i < pngSig.length; i += 1) {
      if (binary.charCodeAt(i) !== pngSig[i]) return null
    }
    return 'image/png'
  }
  if (subtype === 'webp') {
    if (binary.length < 12) return null
    const ok =
      binary.charCodeAt(0) === 0x52 &&
      binary.charCodeAt(1) === 0x49 &&
      binary.charCodeAt(2) === 0x46 &&
      binary.charCodeAt(3) === 0x46 &&
      binary.charCodeAt(8) === 0x57 &&
      binary.charCodeAt(9) === 0x45 &&
      binary.charCodeAt(10) === 0x42 &&
      binary.charCodeAt(11) === 0x50
    return ok ? 'image/webp' : null
  }
  if (subtype === 'gif') {
    if (binary.length < 6) return null
    const sig = binary.slice(0, 6)
    return sig === 'GIF87a' || sig === 'GIF89a' ? 'image/gif' : null
  }
  return null
}

function normalizeBotAvatar(raw: string): string | null {
  if (raw.length > MAX_BOT_AVATAR_LENGTH) return null
  const match = /^data:image\/(jpeg|jpg|png|webp);base64,([A-Za-z0-9+/=]+)$/.exec(raw)
  if (!match) return null
  const subtype = match[1]
  const payload = match[2]
  if (!subtype || !payload) return null
  const mime = decodeAndCheckImageMagic(subtype, payload)
  return mime && mime !== 'image/gif' ? `data:${mime};base64,${payload}` : null
}

export function validateRouteImages(raw: unknown): RouteImagePart[] {
  if (!Array.isArray(raw)) throw new ProtocolError('images must be an array')
  if (raw.length > MAX_ROUTE_IMAGES) throw new ProtocolError('too many images')
  let totalChars = 0
  return raw.map((item) => {
    if (!isRecord(item)) throw new ProtocolError('image must be an object')
    const data = requireString(item, 'data')
    const mimeRaw = requireString(item, 'mimeType')
    if (data.length === 0 || data.length > MAX_ROUTE_IMAGE_BASE64_LENGTH) {
      throw new ProtocolError('image payload is invalid or too large')
    }
    totalChars += data.length
    if (totalChars > MAX_ROUTE_IMAGES_TOTAL_LENGTH) {
      throw new ProtocolError('total image payload exceeds limit')
    }
    const subtypeMatch = /^image\/(jpeg|jpg|png|webp|gif)$/.exec(mimeRaw.toLowerCase())
    const mime = subtypeMatch?.[1] ? decodeAndCheckImageMagic(subtypeMatch[1], data) : null
    if (!mime) throw new ProtocolError('image format or data is invalid')
    const part: RouteImagePart = { data, mimeType: mime }
    if (typeof item.name === 'string' && item.name.trim() !== '') {
      part.name = item.name.trim().slice(0, 128)
    }
    return part
  })
}

function requireBots(value: unknown, tolerantAvatars: boolean): BotInfo[] {
  if (!Array.isArray(value)) throw new ProtocolError('bots must be an array')
  let totalAvatarChars = 0
  return value.slice(0, MAX_BOTS_PER_DEVICE).map((entry) => {
    if (!isRecord(entry)) throw new ProtocolError('bot must be an object')
    const bot: BotInfo = {
      id: requireBoundedString(entry, 'id', MAX_BOT_ID_LENGTH, true),
      name: requireBoundedString(entry, 'name', MAX_BOT_NAME_LENGTH, true),
    }
    if (typeof entry.avatar === 'string' && entry.avatar !== '') {
      const normalized = normalizeBotAvatar(entry.avatar)
      if (!normalized) {
        if (!tolerantAvatars) throw new ProtocolError('bot.avatar is invalid')
      } else if (totalAvatarChars + normalized.length <= MAX_TOTAL_AVATAR_CHARS_PER_DEVICE) {
        totalAvatarChars += normalized.length
        bot.avatar = normalized
      }
    } else if (entry.avatar !== undefined && entry.avatar !== null && entry.avatar !== '' && !tolerantAvatars) {
      throw new ProtocolError('bot.avatar is invalid')
    }
    if (typeof entry.intro === 'string') {
      const trimmed = entry.intro.trim().slice(0, MAX_BOT_INTRO_LENGTH)
      if (trimmed !== '') {
        bot.intro = trimmed
      }
    } else if (entry.intro !== undefined && entry.intro !== null && !tolerantAvatars) {
      throw new ProtocolError('bot.intro must be a string')
    }
    if (entry.capabilities !== undefined && entry.capabilities !== null) {
      const summary = normalizeBotCapabilities(entry.capabilities, tolerantAvatars)
      if (summary) {
        bot.capabilities = summary
      }
    }
    if (typeof entry.enabledInSuper === 'boolean') {
      bot.enabledInSuper = entry.enabledInSuper
    } else if (entry.enabledInSuper !== undefined && entry.enabledInSuper !== null && !tolerantAvatars) {
      throw new ProtocolError('bot.enabledInSuper must be a boolean')
    }
    if (typeof entry.busy === 'boolean') {
      bot.busy = entry.busy
    } else if (entry.busy !== undefined && entry.busy !== null && !tolerantAvatars) {
      throw new ProtocolError('bot.busy must be a boolean')
    }
    if (typeof entry.lastMessagePreview === 'string') {
      const clean = entry.lastMessagePreview.trim().slice(0, MAX_PREVIEW_TEXT_LENGTH)
      if (clean !== '') bot.lastMessagePreview = clean
    }
    if (typeof entry.lastMessageAt === 'number' && Number.isFinite(entry.lastMessageAt) && entry.lastMessageAt >= 0) {
      bot.lastMessageAt = entry.lastMessageAt
    }
    if (typeof entry.customCwd === 'string' && entry.customCwd.trim() !== '') {
      try {
        bot.customCwd = validateAbsoluteDevicePath(entry.customCwd)
      } catch (err) {
        if (!tolerantAvatars) throw err
      }
    } else if (entry.customCwd !== undefined && entry.customCwd !== null && entry.customCwd !== '' && !tolerantAvatars) {
      throw new ProtocolError('bot.customCwd must be a valid absolute path')
    }
    return bot
  })
}

function normalizeBotCapabilities(raw: unknown, tolerant: boolean): BotCapabilitiesSummary | null {
  if (!isRecord(raw)) {
    if (tolerant) return null
    throw new ProtocolError('bot.capabilities must be an object')
  }
  const summary: BotCapabilitiesSummary = {
    skills: normalizeCapabilityList(raw.skills, 'skills', tolerant),
    plugins: normalizeCapabilityList(raw.plugins, 'plugins', tolerant),
    mcpServers: normalizeCapabilityList(raw.mcpServers, 'mcpServers', tolerant),
  }
  if (typeof raw.screenTools === 'boolean') {
    summary.screenTools = raw.screenTools
  } else if (raw.screenTools !== undefined && raw.screenTools !== null && !tolerant) {
    throw new ProtocolError('bot.capabilities.screenTools must be a boolean')
  }
  if (typeof raw.miniappTools === 'boolean') {
    summary.miniappTools = raw.miniappTools
  } else if (raw.miniappTools !== undefined && raw.miniappTools !== null && !tolerant) {
    throw new ProtocolError('bot.capabilities.miniappTools must be a boolean')
  }
  if (typeof raw.browserTools === 'boolean') {
    summary.browserTools = raw.browserTools
  } else if (raw.browserTools !== undefined && raw.browserTools !== null && !tolerant) {
    throw new ProtocolError('bot.capabilities.browserTools must be a boolean')
  }
  if (typeof raw.memoryScope === 'string') {
    const scope = raw.memoryScope.trim().toUpperCase()
    if ((MEMORY_ACCESS_SCOPES as readonly string[]).includes(scope)) {
      summary.memoryScope = scope as MemoryAccessScopeWire
    } else if (!tolerant) {
      throw new ProtocolError('bot.capabilities.memoryScope is invalid')
    }
  } else if (raw.memoryScope !== undefined && raw.memoryScope !== null && !tolerant) {
    throw new ProtocolError('bot.capabilities.memoryScope is invalid')
  }
  if (typeof raw.memoryDispatch === 'boolean') {
    summary.memoryDispatch = raw.memoryDispatch
  } else if (raw.memoryDispatch !== undefined && raw.memoryDispatch !== null && !tolerant) {
    throw new ProtocolError('bot.capabilities.memoryDispatch must be a boolean')
  }
  if (raw.disabledBaseTools !== undefined && raw.disabledBaseTools !== null) {
    const disabled = normalizeCapabilityList(raw.disabledBaseTools, 'disabledBaseTools', tolerant)
    if (disabled.length > 0) {
      summary.disabledBaseTools = disabled
    }
  }
  return summary
}

function normalizeCapabilityList(raw: unknown, field: string, tolerant: boolean): string[] {
  if (raw === undefined || raw === null) return []
  if (!isStringArray(raw)) {
    if (tolerant) return []
    throw new ProtocolError(`bot.capabilities.${field} must be an array of strings`)
  }
  return raw
    .map((entry) => entry.trim())
    .filter((entry) => entry !== '')
    .slice(0, MAX_BOT_CAPABILITY_ITEMS)
    .map((entry) => entry.slice(0, MAX_BOT_CAPABILITY_NAME_LENGTH))
}

function requireIdentifier(record: Record<string, unknown>, key: string): string {
  const value = record[key]
  if (typeof value !== 'string' || value.trim() === '' || value.length > MAX_IDENTIFIER_LENGTH) {
    throw new ProtocolError(`${key} must be a non-empty identifier`)
  }
  return value
}

function requireBoundedString(record: Record<string, unknown>, key: string, maxLength: number, nonEmpty = false): string {
  const value = record[key]
  if (typeof value !== 'string') throw new ProtocolError(`${key} must be a string`)
  if (nonEmpty && value.trim() === '') throw new ProtocolError(`${key} must not be empty`)
  return value.slice(0, maxLength)
}

function requireCapabilities(record: Record<string, unknown>, key: string): string[] {
  const arr = requireStringArray(record, key)
  return arr
    .filter((entry) => entry.trim() !== '')
    .slice(0, MAX_CAPABILITIES)
    .map((entry) => entry.slice(0, MAX_CAPABILITY_LENGTH))
}

function optionalCapabilities(value: unknown): string[] | undefined {
  if (value === undefined || value === null) return undefined
  if (!isStringArray(value)) return undefined
  return value
    .filter((entry) => entry.trim() !== '')
    .slice(0, MAX_CAPABILITIES)
    .map((entry) => entry.slice(0, MAX_CAPABILITY_LENGTH))
}

export function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

export function requireString(record: Record<string, unknown>, key: string): string {
  const value = record[key]
  if (typeof value !== 'string') throw new ProtocolError(`${key} must be a string`)
  return value
}

export function requireNumber(record: Record<string, unknown>, key: string): number {
  const value = record[key]
  if (typeof value !== 'number' || !Number.isFinite(value)) throw new ProtocolError(`${key} must be a number`)
  return value
}

export function requireBoolean(record: Record<string, unknown>, key: string): boolean {
  const value = record[key]
  if (typeof value !== 'boolean') throw new ProtocolError(`${key} must be a boolean`)
  return value
}

export function requireRecord(record: Record<string, unknown>, key: string): Record<string, unknown> {
  const value = record[key]
  if (!isRecord(value)) throw new ProtocolError(`${key} must be an object`)
  return value
}

export function requireStringArray(record: Record<string, unknown>, key: string): string[] {
  const value = record[key]
  if (!isStringArray(value)) throw new ProtocolError(`${key} must be an array of strings`)
  return value
}

export function isStringArray(value: unknown): value is string[] {
  return Array.isArray(value) && value.every((entry) => typeof entry === 'string')
}

function isNonEmptyString(value: unknown): value is string {
  return typeof value === 'string' && value.trim() !== ''
}

function isBotUserMessagePayload(value: unknown): value is BotUserMessagePayload {
  if (!isRecord(value) || typeof value.text !== 'string') return false
  if (value.images === undefined) return value.text.trim() !== ''
  try {
    const sanitized = validateRouteImages(value.images)
    return value.text.trim() !== '' || sanitized.length > 0
  } catch {
    return false
  }
}

function isBotQuestionOption(value: unknown): value is BotQuestionOption {
  if (!isRecord(value)) return false
  if (!isNonEmptyString(value.label)) return false
  return value.description === undefined || typeof value.description === 'string'
}

function isBotQuestionItem(value: unknown): value is BotQuestionItem {
  if (!isRecord(value)) return false
  if (!isNonEmptyString(value.id) || !isNonEmptyString(value.question)) return false
  if (value.header !== undefined && typeof value.header !== 'string') return false
  if (value.multiSelect !== undefined && typeof value.multiSelect !== 'boolean') return false
  if (
    value.options !== undefined &&
    (!Array.isArray(value.options) || value.options.length > 16 || !value.options.every(isBotQuestionOption))
  ) {
    return false
  }
  return true
}

function isBotQuestionItems(value: unknown): value is BotQuestionItem[] {
  if (!Array.isArray(value) || value.length === 0 || value.length > 16) return false
  const seen = new Set<string>()
  for (const item of value) {
    if (!isBotQuestionItem(item)) return false
    const key = item.id.trim()
    if (seen.has(key)) return false
    seen.add(key)
  }
  return true
}

function isBotQuestionAnswer(value: unknown): value is BotQuestionAnswer {
  if (!isRecord(value)) return false
  if (!isNonEmptyString(value.id)) return false
  if (value.selected !== undefined && !isStringArray(value.selected)) return false
  if (value.custom !== undefined && typeof value.custom !== 'string') return false
  if (value.skipped !== undefined && typeof value.skipped !== 'boolean') return false
  return true
}

function validateBotApprovalParams(params: Record<string, unknown>, routeId: string): void {
  if (!isNonEmptyString(params.approvalId)) {
    throw new RouteValidationError(routeId, 'approvalId is required')
  }
  if (params.answers !== undefined) {
    if (!Array.isArray(params.answers) || params.answers.length > 16 || !params.answers.every(isBotQuestionAnswer)) {
      throw new RouteValidationError(routeId, 'invalid approval answers')
    }
  }
  if (params.dismissed !== undefined && typeof params.dismissed !== 'boolean') {
    throw new RouteValidationError(routeId, 'dismissed must be a boolean')
  }
  const hasResolution =
    params.dismissed === true ||
    params.cancelled === true ||
    typeof params.confirmed === 'boolean' ||
    typeof params.value === 'string' ||
    params.answers !== undefined
  if (!hasResolution) {
    throw new RouteValidationError(routeId, 'approval response payload is required')
  }
}

export function validateRelativeWorkspacePath(raw: string, allowEmpty = false): string {
  if (typeof raw !== 'string') {
    throw new ProtocolError('path must be a string')
  }
  if (raw.length > MAX_RELATIVE_PATH_LENGTH) {
    throw new ProtocolError('path exceeds maximum length')
  }
  if (raw.includes('\u0000') || raw.includes('\\') || raw.includes(':')) {
    throw new ProtocolError('path contains invalid characters')
  }
  if (raw.startsWith('/')) {
    throw new ProtocolError('path must be relative')
  }
  const segments = raw.split('/').filter((segment) => segment !== '')
  if (segments.length === 0) {
    if (allowEmpty) return ''
    throw new ProtocolError('path must not be empty')
  }
  for (const segment of segments) {
    if (segment === '.' || segment === '..') {
      throw new ProtocolError('path traversal is not allowed')
    }
  }
  return segments.join('/')
}

export function validateAbsoluteDevicePath(raw: string): string {
  if (typeof raw !== 'string') {
    throw new ProtocolError('path must be a string')
  }
  const trimmed = raw.trim()
  if (trimmed === '') {
    throw new ProtocolError('path must not be empty')
  }
  if (trimmed.length > MAX_DEVICE_PATH_LENGTH) {
    throw new ProtocolError('path exceeds maximum length')
  }
  if (trimmed.includes('\u0000')) {
    throw new ProtocolError('path contains null byte')
  }
  const slashNormalized = trimmed.replace(/\\/g, '/')
  const winDriveMatch = /^([A-Za-z]):(?:\/(.*))?$/.exec(slashNormalized)
  if (winDriveMatch) {
    const drive = winDriveMatch[1]!.toUpperCase()
    const rest = winDriveMatch[2] ?? ''
    const segments = rest.split('/').filter((segment) => segment !== '')
    for (const segment of segments) {
      if (segment === '.' || segment === '..') {
        throw new ProtocolError('path traversal is not allowed')
      }
    }
    return segments.length === 0 ? `${drive}:/` : `${drive}:/${segments.join('/')}`
  }
  if (!slashNormalized.startsWith('/')) {
    throw new ProtocolError('path must be absolute')
  }
  const segments = slashNormalized.split('/').filter((segment) => segment !== '')
  for (const segment of segments) {
    if (segment === '.' || segment === '..') {
      throw new ProtocolError('path traversal is not allowed')
    }
  }
  return segments.length === 0 ? '/' : `/${segments.join('/')}`
}

function validateRouteParams(
  method: RouteMethod,
  params: Record<string, unknown>,
  routeId: string,
): Record<string, unknown> {
  switch (method) {
    case 'bot.prompt': {
      const hasProvider = params.provider !== undefined && params.provider !== null
      const hasModelId = params.modelId !== undefined && params.modelId !== null
      if (hasProvider) {
        requireRouteBoundedNonEmpty(params, 'provider', 128, routeId)
      }
      if (hasModelId) {
        requireRouteBoundedNonEmpty(params, 'modelId', 256, routeId)
      }
      if (hasProvider !== hasModelId) {
        throw new RouteValidationError(routeId, 'provider and modelId must both be specified')
      }
      if (params.thinkingLevel !== undefined && params.thinkingLevel !== null) {
        requireRouteBoundedNonEmpty(params, 'thinkingLevel', 32, routeId)
      }
      if (params.groupId !== undefined && params.groupId !== null) {
        requireRouteIdentifier(params, 'groupId', routeId)
      }
      if (params.groupMessageId !== undefined && params.groupMessageId !== null) {
        requireRouteIdentifier(params, 'groupMessageId', routeId)
      }
      return params
    }
    case 'group.prompt': {
      requireRouteBotId(params, routeId)
      requireRouteIdentifier(params, 'groupId', routeId)
      requireRouteIdentifier(params, 'groupMessageId', routeId)
      if (params.attempt !== undefined && params.attempt !== null) {
        if (typeof params.attempt !== 'number' || !Number.isInteger(params.attempt) || params.attempt < 1) {
          throw new RouteValidationError(routeId, 'attempt must be a positive integer')
        }
      }
      if (params.mode !== undefined && params.mode !== null) {
        if (params.mode !== 'queue' && params.mode !== 'steer') {
          throw new RouteValidationError(routeId, 'mode must be queue or steer')
        }
      }
      return requireRouteBoundedTextOrImages(params, 'text', 64_000, routeId)
    }
    case 'group.stop': {
      requireRouteIdentifier(params, 'groupId', routeId)
      if (params.botId !== undefined && params.botId !== null) {
        requireRouteBotId(params, routeId)
      }
      if (params.messageId !== undefined && params.messageId !== null) {
        requireRouteIdentifier(params, 'messageId', routeId)
      }
      if (params.cancelQueued !== undefined && typeof params.cancelQueued !== 'boolean') {
        throw new RouteValidationError(routeId, 'cancelQueued must be a boolean')
      }
      return params
    }
    case 'group.queue.cancel':
    case 'group.queue.promote': {
      requireRouteIdentifier(params, 'groupId', routeId)
      requireRouteIdentifier(params, 'groupMessageId', routeId)
      requireRouteBotId(params, routeId)
      if (params.attempt !== undefined && params.attempt !== null) {
        if (typeof params.attempt !== 'number' || !Number.isInteger(params.attempt) || params.attempt < 1) {
          throw new RouteValidationError(routeId, 'attempt must be a positive integer')
        }
      }
      return params
    }
    case 'bot.steer': {
      if (params.botId !== undefined && params.botId !== null) {
        requireRouteBotId(params, routeId)
      }
      if (params.sessionId !== undefined && params.sessionId !== null) {
        requireRouteIdentifier(params, 'sessionId', routeId)
      }
      return requireRouteBoundedTextOrImages(params, 'text', 64_000, routeId)
    }
    case 'bot.follow_up': {
      if (params.groupId !== undefined && params.groupId !== null) {
        requireRouteIdentifier(params, 'groupId', routeId)
      }
      if (params.groupMessageId !== undefined && params.groupMessageId !== null) {
        requireRouteIdentifier(params, 'groupMessageId', routeId)
      }
      return params
    }
    case 'bot.dispatch': {
      requireRouteBotId(params, routeId)
      requireRouteIdentifier(params, 'dispatchId', routeId)
      return requireRouteBoundedTextOrImages(params, 'text', 32_768, routeId)
    }
    case 'bot.abort':
      if (params.botId !== undefined) {
        requireRouteBotId(params, routeId)
      }
      if (params.cancelQueuedDispatches !== undefined && typeof params.cancelQueuedDispatches !== 'boolean') {
        throw new RouteValidationError(routeId, 'cancelQueuedDispatches must be a boolean')
      }
      return params
    case 'bot.state': {
      const hasBotId = typeof params.botId === 'string' && params.botId.trim() !== ''
      const hasSessionId = typeof params.sessionId === 'string' && params.sessionId.trim() !== ''
      if (hasBotId) {
        requireRouteBotId(params, routeId)
      }
      if (hasSessionId) {
        requireRouteIdentifier(params, 'sessionId', routeId)
      }
      if (!hasBotId && !hasSessionId) {
        throw new RouteValidationError(routeId, 'botId or sessionId is required')
      }
      return params
    }
    case 'bot.resume': {
      const hasBotId = typeof params.botId === 'string' && params.botId.trim() !== ''
      const hasSessionId = typeof params.sessionId === 'string' && params.sessionId.trim() !== ''
      if (hasBotId) {
        requireRouteBotId(params, routeId)
      }
      if (hasSessionId) {
        requireRouteIdentifier(params, 'sessionId', routeId)
      }
      if (!hasBotId && !hasSessionId) {
        throw new RouteValidationError(routeId, 'botId or sessionId is required')
      }
      if (
        params.afterSeq !== undefined &&
        (typeof params.afterSeq !== 'number' || !Number.isInteger(params.afterSeq) || params.afterSeq < 0)
      ) {
        throw new RouteValidationError(routeId, 'afterSeq must be a non-negative integer')
      }
      return params
    }
    case 'bot.approval':
      validateBotApprovalParams(params, routeId)
      return params
    case 'bot.create':
      return validateBotCreateParams(params, routeId)
    case 'bot.update':
      return validateBotUpdateParams(params, routeId)
    case 'bot.delete':
    case 'bot.commands':
    case 'bot.instructions.get':
    case 'bot.capabilities.get':
    case 'bot.archive_reset':
    case 'bot.archives':
    case 'bot.retry':
      requireRouteBotId(params, routeId)
      return params
    case 'bot.archive_history':
      requireRouteBotId(params, routeId)
      requireRouteIdentifier(params, 'archiveId', routeId)
      return params
    case 'bot.rewind':
      requireRouteBotId(params, routeId)
      if (
        typeof params.beforeUserTurnIndex !== 'number' ||
        !Number.isInteger(params.beforeUserTurnIndex) ||
        params.beforeUserTurnIndex < 0
      ) {
        throw new RouteValidationError(routeId, 'beforeUserTurnIndex must be a non-negative integer')
      }
      return params
    case 'bot.history':
      requireRouteBotId(params, routeId)
      if (params.sessionId !== undefined) {
        requireRouteIdentifier(params, 'sessionId', routeId)
      }
      if (
        params.tail !== undefined &&
        (typeof params.tail !== 'number' || !Number.isInteger(params.tail) || params.tail < 1 || params.tail > 500)
      ) {
        throw new RouteValidationError(routeId, 'tail must be an integer between 1 and 500')
      }
      return params
    case 'bot.capabilities.set':
      return validateBotCapabilitiesSetParams(params, routeId)
    case 'bot.models':
    case 'bot.reload':
      requireRouteBotId(params, routeId)
      if (params.sessionId !== undefined) {
        requireRouteIdentifier(params, 'sessionId', routeId)
      }
      return params
    case 'bot.set_model':
      requireRouteBotId(params, routeId)
      requireRouteBoundedNonEmpty(params, 'provider', 128, routeId)
      requireRouteBoundedNonEmpty(params, 'modelId', 256, routeId)
      if (params.sessionId !== undefined) {
        requireRouteIdentifier(params, 'sessionId', routeId)
      }
      if (params.thinkingLevel !== undefined) {
        requireRouteBoundedNonEmpty(params, 'thinkingLevel', 32, routeId)
      }
      return params
    case 'bot.set_thinking':
      requireRouteBotId(params, routeId)
      requireRouteBoundedNonEmpty(params, 'thinkingLevel', 32, routeId)
      if (params.sessionId !== undefined) {
        requireRouteIdentifier(params, 'sessionId', routeId)
      }
      return params
    case 'bot.instructions.set':
      requireRouteBotId(params, routeId)
      if (typeof params.content !== 'string') {
        throw new RouteValidationError(routeId, 'content must be a string')
      }
      if (Buffer.byteLength(params.content, 'utf8') > 65536) {
        throw new RouteValidationError(routeId, 'instructions exceed 64 KiB limit', 'payload_too_large')
      }
      return params
    case 'bot.compact':
      requireRouteBotId(params, routeId)
      if (params.sessionId !== undefined) {
        requireRouteIdentifier(params, 'sessionId', routeId)
      }
      if (
        params.customInstructions !== undefined &&
        (typeof params.customInstructions !== 'string' || params.customInstructions.length > 2000)
      ) {
        throw new RouteValidationError(routeId, 'customInstructions must be a string within 2000 characters')
      }
      return params
    case 'file.list':
      return validateFileListParams(params, routeId)
    case 'file.stat':
      requireRouteBotId(params, routeId)
      if (params.includeSha256 !== undefined && typeof params.includeSha256 !== 'boolean') {
        throw new RouteValidationError(routeId, 'includeSha256 must be a boolean')
      }
      return { ...params, path: requireRoutePath(params.path, false, routeId) }
    case 'file.read_chunk':
      return validateFileReadChunkParams(params, routeId)
    case 'file.write_chunk':
      return validateFileWriteChunkParams(params, routeId)
    case 'file.write_cancel':
      requireRouteBotId(params, routeId)
      if (!SAFE_TRANSFER_ID_PATTERN.test(requireRouteIdentifier(params, 'transferId', routeId))) {
        throw new RouteValidationError(routeId, 'transferId must match ^[A-Za-z0-9_-]{1,128}$')
      }
      return params
    case 'file.mkdir':
      requireRouteBotId(params, routeId)
      return { ...params, path: requireRoutePath(params.path, false, routeId) }
    case 'file.rename':
      requireRouteBotId(params, routeId)
      return {
        ...params,
        from: requireRoutePath(params.from, false, routeId),
        to: requireRoutePath(params.to, false, routeId),
      }
    case 'file.delete':
      requireRouteBotId(params, routeId)
      if (params.recursive !== undefined && typeof params.recursive !== 'boolean') {
        throw new RouteValidationError(routeId, 'recursive must be a boolean')
      }
      return { ...params, path: requireRoutePath(params.path, false, routeId) }
    case 'fs.roots':
      return params
    case 'fs.list': {
      const next = validateDeviceFsListParams(params, routeId)
      return withValidatedScopeRoot(next, routeId)
    }
    case 'fs.stat':
      if (params.includeSha256 !== undefined && typeof params.includeSha256 !== 'boolean') {
        throw new RouteValidationError(routeId, 'includeSha256 must be a boolean')
      }
      return withValidatedScopeRoot({ ...params, path: requireDeviceRoutePath(params.path, routeId) }, routeId)
    case 'fs.read_chunk':
      return withValidatedScopeRoot(validateFileReadChunkParams(params, routeId, { deviceScope: true }), routeId)
    case 'fs.write_chunk':
      return withValidatedScopeRoot(validateFileWriteChunkParams(params, routeId, { deviceScope: true }), routeId)
    case 'fs.write_cancel':
      if (!SAFE_TRANSFER_ID_PATTERN.test(requireRouteIdentifier(params, 'transferId', routeId))) {
        throw new RouteValidationError(routeId, 'transferId must match ^[A-Za-z0-9_-]{1,128}$')
      }
      return params
    case 'fs.mkdir':
      return withValidatedScopeRoot({ ...params, path: requireDeviceRoutePath(params.path, routeId) }, routeId)
    case 'fs.rename':
      return withValidatedScopeRoot(
        {
          ...params,
          from: requireDeviceRoutePath(params.from, routeId),
          to: requireDeviceRoutePath(params.to, routeId),
        },
        routeId,
      )
    case 'fs.delete':
      if (params.recursive !== undefined && typeof params.recursive !== 'boolean') {
        throw new RouteValidationError(routeId, 'recursive must be a boolean')
      }
      return withValidatedScopeRoot({ ...params, path: requireDeviceRoutePath(params.path, routeId) }, routeId)
    case 'artifact.read_chunk':
      return validateArtifactReadChunkParams(params, routeId)
    case 'super.state':
    case 'super.abort':
    case 'super.compact':
    case 'super.reset':
    case 'super.models':
    case 'super.team.list':
    case 'super.settings.get':
    case 'super.instructions.get':
      validateOptionalExpectedEpoch(params, routeId)
      return params
    case 'super.subscribe':
      validateOptionalExpectedEpoch(params, routeId)
      if (
        params.afterSeq !== undefined &&
        (typeof params.afterSeq !== 'number' || !Number.isInteger(params.afterSeq) || params.afterSeq < 0)
      ) {
        throw new RouteValidationError(routeId, 'afterSeq must be a non-negative integer')
      }
      return params
    case 'super.prompt': {
      validateOptionalExpectedEpoch(params, routeId)
      const next = requireRouteBoundedTextOrImages(params, 'text', 65_536, routeId)
      if (next.steer !== undefined && typeof next.steer !== 'boolean') {
        throw new RouteValidationError(routeId, 'steer must be a boolean')
      }
      if (next.callerDeviceId !== undefined) {
        requireRouteBoundedNonEmpty(next, 'callerDeviceId', 128, routeId)
      }
      if (next.callerDeviceName !== undefined && (typeof next.callerDeviceName !== 'string' || next.callerDeviceName.length > 128)) {
        throw new RouteValidationError(routeId, 'callerDeviceName must be a string within 128 characters')
      }
      if (next.callerPlatform !== undefined && (typeof next.callerPlatform !== 'string' || next.callerPlatform.length > 32)) {
        throw new RouteValidationError(routeId, 'callerPlatform must be a string within 32 characters')
      }
      return next
    }
    case 'super.question':
      validateOptionalExpectedEpoch(params, routeId)
      requireRouteIdentifier(params, 'requestId', routeId)
      if (params.answers !== undefined) {
        if (!Array.isArray(params.answers) || params.answers.length > 16 || !params.answers.every(isBotQuestionAnswer)) {
          throw new RouteValidationError(routeId, 'invalid question answers')
        }
      }
      if (params.dismissed !== undefined && typeof params.dismissed !== 'boolean') {
        throw new RouteValidationError(routeId, 'dismissed must be a boolean')
      }
      if (params.dismissed !== true && params.answers === undefined) {
        throw new RouteValidationError(routeId, 'answers or dismissed=true is required')
      }
      return params
    case 'super.set_model':
      validateOptionalExpectedEpoch(params, routeId)
      requireRouteBoundedNonEmpty(params, 'providerId', 128, routeId)
      requireRouteBoundedNonEmpty(params, 'modelId', 256, routeId)
      if (params.thinkingLevel !== undefined) {
        requireRouteBoundedNonEmpty(params, 'thinkingLevel', 32, routeId)
      }
      return params
    case 'super.set_thinking':
      validateOptionalExpectedEpoch(params, routeId)
      requireRouteBoundedNonEmpty(params, 'thinkingLevel', 32, routeId)
      return params
    case 'super.team.set':
      validateOptionalExpectedEpoch(params, routeId)
      requireRouteBoundedNonEmpty(params, 'botRef', 256, routeId)
      if (typeof params.enabled !== 'boolean') {
        throw new RouteValidationError(routeId, 'enabled must be a boolean')
      }
      return params
    case 'super.settings.set':
      validateOptionalExpectedEpoch(params, routeId)
      if (!isRecord(params.settings) && !isRecord(params.patch)) {
        throw new RouteValidationError(routeId, 'settings or patch must be an object')
      }
      return params
    case 'super.instructions.set':
      validateOptionalExpectedEpoch(params, routeId)
      if (typeof params.content !== 'string') {
        throw new RouteValidationError(routeId, 'content must be a string')
      }
      if (Buffer.byteLength(params.content, 'utf8') > 65536) {
        throw new RouteValidationError(routeId, 'instructions exceed 64 KiB limit', 'payload_too_large')
      }
      return params
    case 'super.upload_attachment':
      validateOptionalExpectedEpoch(params, routeId)
      return validateSuperUploadAttachmentParams(params, routeId)
    case 'super.artifact.read_chunk':
      validateOptionalExpectedEpoch(params, routeId)
      return validateSuperArtifactReadChunkParams(params, routeId)
    case 'super.prepare_handover':
      validateOptionalExpectedEpoch(params, routeId)
      if (params.abortIfBusy !== undefined && typeof params.abortIfBusy !== 'boolean') {
        throw new RouteValidationError(routeId, 'abortIfBusy must be a boolean')
      }
      return params
    case 'super.cancel_handover':
      validateOptionalExpectedEpoch(params, routeId)
      return params
    case 'super.bot.stop':
      validateOptionalExpectedEpoch(params, routeId)
      requireRouteBoundedNonEmpty(params, 'botRef', 256, routeId)
      return params
    case 'super.bot.inspect':
      validateOptionalExpectedEpoch(params, routeId)
      requireRouteBoundedNonEmpty(params, 'botRef', 256, routeId)
      if (
        params.tail !== undefined &&
        (typeof params.tail !== 'number' || !Number.isInteger(params.tail) || params.tail < 1 || params.tail > 200)
      ) {
        throw new RouteValidationError(routeId, 'tail must be an integer between 1 and 200')
      }
      return params
    case 'super.bot.question':
      validateOptionalExpectedEpoch(params, routeId)
      requireRouteBoundedNonEmpty(params, 'botRef', 256, routeId)
      requireRouteIdentifier(params, 'requestId', routeId)
      if (params.answers !== undefined) {
        if (!Array.isArray(params.answers) || params.answers.length > 16 || !params.answers.every(isBotQuestionAnswer)) {
          throw new RouteValidationError(routeId, 'invalid bot question answers')
        }
      }
      if (params.dismissed !== undefined && typeof params.dismissed !== 'boolean') {
        throw new RouteValidationError(routeId, 'dismissed must be a boolean')
      }
      if (params.dismissed !== true && params.answers === undefined) {
        throw new RouteValidationError(routeId, 'answers or dismissed=true is required')
      }
      return params
    case 'super.timers.list':
      validateOptionalExpectedEpoch(params, routeId)
      return params
    case 'super.timers.save':
      validateOptionalExpectedEpoch(params, routeId)
      if (!isRecord(params.timer)) {
        throw new RouteValidationError(routeId, 'timer must be an object')
      }
      if (params.id !== undefined) {
        requireRouteIdentifier(params, 'id', routeId)
      }
      return params
    case 'super.timers.toggle':
      validateOptionalExpectedEpoch(params, routeId)
      requireRouteIdentifier(params, 'id', routeId)
      if (typeof params.enabled !== 'boolean') {
        throw new RouteValidationError(routeId, 'enabled must be a boolean')
      }
      return params
    case 'super.timers.delete':
    case 'super.timers.run_now':
      validateOptionalExpectedEpoch(params, routeId)
      requireRouteIdentifier(params, 'id', routeId)
      return params
    case 'bot.timers.list':
      return params
    case 'bot.timers.save':
      if (!isRecord(params.timer)) {
        throw new RouteValidationError(routeId, 'timer must be an object')
      }
      if (params.id !== undefined) {
        requireRouteIdentifier(params, 'id', routeId)
      }
      return params
    case 'bot.timers.toggle':
      requireRouteIdentifier(params, 'id', routeId)
      if (typeof params.enabled !== 'boolean') {
        throw new RouteValidationError(routeId, 'enabled must be a boolean')
      }
      return params
    case 'bot.timers.delete':
    case 'bot.timers.run_now':
      requireRouteIdentifier(params, 'id', routeId)
      return params
    case 'terminal.list': {
      let next = params
      if (params.botId !== undefined && params.botId !== null) {
        requireRouteBoundedNonEmpty(params, 'botId', MAX_IDENTIFIER_LENGTH, routeId)
      }
      if (params.cwd !== undefined && params.cwd !== null) {
        if (typeof params.cwd === 'string' && params.cwd.trim() === '') {
          next = { ...next, cwd: undefined }
        } else {
          next = { ...next, cwd: requireDeviceRoutePath(params.cwd, routeId) }
        }
      }
      return next
    }
    case 'terminal.open': {
      let next = params
      if (params.botId !== undefined && params.botId !== null) {
        requireRouteBoundedNonEmpty(params, 'botId', MAX_IDENTIFIER_LENGTH, routeId)
      }
      if (params.cwd !== undefined && params.cwd !== null) {
        if (typeof params.cwd === 'string' && params.cwd.trim() === '') {
          next = { ...next, cwd: undefined }
        } else {
          next = { ...next, cwd: requireDeviceRoutePath(params.cwd, routeId) }
        }
      }
      if (params.fresh !== undefined && typeof params.fresh !== 'boolean') {
        throw new RouteValidationError(routeId, 'fresh must be a boolean')
      }
      if (params.cols !== undefined && params.cols !== null) {
        if (typeof params.cols !== 'number' || !Number.isInteger(params.cols) || params.cols < 1 || params.cols > 500) {
          throw new RouteValidationError(routeId, 'cols must be an integer between 1 and 500')
        }
      }
      if (params.rows !== undefined && params.rows !== null) {
        if (typeof params.rows !== 'number' || !Number.isInteger(params.rows) || params.rows < 1 || params.rows > 500) {
          throw new RouteValidationError(routeId, 'rows must be an integer between 1 and 500')
        }
      }
      return next
    }
    case 'terminal.subscribe':
      requireRouteIdentifier(params, 'terminalId', routeId)
      if (params.includeHistory !== undefined && typeof params.includeHistory !== 'boolean') {
        throw new RouteValidationError(routeId, 'includeHistory must be a boolean')
      }
      return params
    case 'terminal.unsubscribe':
    case 'terminal.close':
      requireRouteIdentifier(params, 'terminalId', routeId)
      return params
    case 'terminal.input':
      requireRouteIdentifier(params, 'terminalId', routeId)
      if (typeof params.data !== 'string') {
        throw new RouteValidationError(routeId, 'data must be a string')
      }
      if (Buffer.byteLength(params.data, 'utf8') > 64 * 1024) {
        throw new RouteValidationError(routeId, 'data exceeds 64 KiB limit', 'payload_too_large')
      }
      return params
    case 'terminal.resize':
      requireRouteIdentifier(params, 'terminalId', routeId)
      if (typeof params.cols !== 'number' || !Number.isInteger(params.cols) || params.cols < 1 || params.cols > 500) {
        throw new RouteValidationError(routeId, 'cols must be an integer between 1 and 500')
      }
      if (typeof params.rows !== 'number' || !Number.isInteger(params.rows) || params.rows < 1 || params.rows > 500) {
        throw new RouteValidationError(routeId, 'rows must be an integer between 1 and 500')
      }
      return params
    default:
      return params
  }
}

function validateBotCapabilitiesSetParams(
  params: Record<string, unknown>,
  routeId: string,
): Record<string, unknown> {
  requireRouteBotId(params, routeId)
  const policy = params.policy
  if (!isRecord(policy)) {
    throw new RouteValidationError(routeId, 'policy must be an object')
  }
  if (policy.allCapabilities !== undefined && typeof policy.allCapabilities !== 'boolean') {
    throw new RouteValidationError(routeId, 'policy.allCapabilities must be a boolean')
  }
  for (const field of ['skills', 'plugins', 'mcpServers', 'disabledBaseTools'] as const) {
    const arr = policy[field]
    if (arr !== undefined) {
      if (!isStringArray(arr) || arr.length > 500 || arr.some((entry) => entry.length > 256)) {
        throw new RouteValidationError(routeId, `policy.${field} must be a valid string array`)
      }
    }
  }
  if (policy.screenTools !== undefined && typeof policy.screenTools !== 'boolean') {
    throw new RouteValidationError(routeId, 'policy.screenTools must be a boolean')
  }
  if (policy.miniappTools !== undefined && typeof policy.miniappTools !== 'boolean') {
    throw new RouteValidationError(routeId, 'policy.miniappTools must be a boolean')
  }
  if (policy.browserTools !== undefined && policy.browserTools !== null && typeof policy.browserTools !== 'boolean') {
    throw new RouteValidationError(routeId, 'policy.browserTools must be a boolean')
  }
  if (policy.memoryScope !== undefined && policy.memoryScope !== null) {
    if (
      typeof policy.memoryScope !== 'string' ||
      !(MEMORY_ACCESS_SCOPES as readonly string[]).includes(policy.memoryScope.trim().toUpperCase())
    ) {
      throw new RouteValidationError(routeId, 'policy.memoryScope is invalid')
    }
  }
  if (
    policy.memoryDispatch !== undefined &&
    policy.memoryDispatch !== null &&
    typeof policy.memoryDispatch !== 'boolean'
  ) {
    throw new RouteValidationError(routeId, 'policy.memoryDispatch must be a boolean')
  }
  return params
}

function validateArtifactReadChunkParams(
  params: Record<string, unknown>,
  routeId: string,
): Record<string, unknown> {
  requireRouteBotId(params, routeId)
  const artifactId = params.artifactId
  if (typeof artifactId !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(artifactId)) {
    throw new RouteValidationError(routeId, 'artifactId must be a safe identifier')
  }
  const offset = params.offset
  if (typeof offset !== 'number' || !Number.isInteger(offset) || offset < 0) {
    throw new RouteValidationError(routeId, 'offset must be a non-negative integer')
  }
  const length = params.length
  if (typeof length !== 'number' || !Number.isInteger(length) || length < 1 || length > MAX_FILE_CHUNK_BYTES) {
    const code = typeof length === 'number' && length > MAX_FILE_CHUNK_BYTES ? 'payload_too_large' : 'bad_request'
    throw new RouteValidationError(routeId, `length must be an integer between 1 and ${MAX_FILE_CHUNK_BYTES}`, code)
  }
  return params
}

function validateBotCreateParams(params: Record<string, unknown>, routeId: string): Record<string, unknown> {
  requireRouteBoundedNonEmpty(params, 'name', MAX_BOT_NAME_LENGTH, routeId)
  let next = params
  if (params.cwd !== undefined && params.cwd !== null) {
    if (typeof params.cwd !== 'string') {
      throw new RouteValidationError(routeId, 'cwd must be a string or null')
    }
    if (params.cwd.trim() === '') {
      next = { ...next, cwd: null }
    } else {
      next = { ...next, cwd: requireDeviceRoutePath(params.cwd, routeId) }
    }
  }
  if (
    next.intro !== undefined &&
    next.intro !== null &&
    (typeof next.intro !== 'string' || next.intro.length > 256)
  ) {
    throw new RouteValidationError(routeId, 'intro must be a string within 256 characters')
  }
  if (next.enabledInSuper !== undefined && typeof next.enabledInSuper !== 'boolean') {
    throw new RouteValidationError(routeId, 'enabledInSuper must be a boolean')
  }
  if (next.avatar !== undefined && next.avatar !== null) {
    if (typeof next.avatar !== 'string') {
      throw new RouteValidationError(routeId, 'avatar must be a valid data URL')
    }
    const normalized = normalizeBotAvatar(next.avatar)
    if (!normalized) {
      throw new RouteValidationError(routeId, 'avatar image format or size is invalid')
    }
    return { ...next, avatar: normalized }
  }
  return next
}

function validateBotUpdateParams(params: Record<string, unknown>, routeId: string): Record<string, unknown> {
  requireRouteBotId(params, routeId)
  let next = params
  if (params.name !== undefined) {
    requireRouteBoundedNonEmpty(params, 'name', MAX_BOT_NAME_LENGTH, routeId)
  }
  if (params.cwd !== undefined) {
    if (params.cwd === null || (typeof params.cwd === 'string' && params.cwd.trim() === '')) {
      next = { ...next, cwd: null }
    } else {
      next = { ...next, cwd: requireDeviceRoutePath(params.cwd, routeId) }
    }
  }
  if (
    next.intro !== undefined &&
    next.intro !== null &&
    (typeof next.intro !== 'string' || next.intro.length > 256)
  ) {
    throw new RouteValidationError(routeId, 'intro must be a string within 256 characters')
  }
  if (next.enabledInSuper !== undefined && typeof next.enabledInSuper !== 'boolean') {
    throw new RouteValidationError(routeId, 'enabledInSuper must be a boolean')
  }
  if (next.avatar !== undefined && next.avatar !== null) {
    if (typeof next.avatar !== 'string') {
      throw new RouteValidationError(routeId, 'avatar must be a valid data URL or null')
    }
    const normalized = normalizeBotAvatar(next.avatar)
    if (!normalized) {
      throw new RouteValidationError(routeId, 'avatar image format or size is invalid')
    }
    return { ...next, avatar: normalized }
  }
  return next
}

function validateFileListParams(params: Record<string, unknown>, routeId: string): Record<string, unknown> {
  requireRouteBotId(params, routeId)
  let next = params
  if (params.path !== undefined) {
    next = { ...next, path: requireRoutePath(params.path, true, routeId) }
  }
  return validateListQueryAndLimit(next, routeId)
}

function validateDeviceFsListParams(params: Record<string, unknown>, routeId: string): Record<string, unknown> {
  let next = params
  if (params.path !== undefined) {
    next = { ...next, path: requireDeviceRoutePath(params.path, routeId) }
  }
  return validateListQueryAndLimit(next, routeId)
}

function validateListQueryAndLimit(params: Record<string, unknown>, routeId: string): Record<string, unknown> {
  if (params.query !== undefined && (typeof params.query !== 'string' || params.query.length > 256)) {
    throw new RouteValidationError(routeId, 'query must be a string within 256 characters')
  }
  if (params.limit !== undefined) {
    if (typeof params.limit !== 'number' || !Number.isInteger(params.limit) || params.limit < 1 || params.limit > 500) {
      throw new RouteValidationError(routeId, 'limit must be an integer between 1 and 500')
    }
  }
  return params
}

function validateFileReadChunkParams(
  params: Record<string, unknown>,
  routeId: string,
  opts: { deviceScope?: boolean } = {},
): Record<string, unknown> {
  if (!opts.deviceScope) {
    requireRouteBotId(params, routeId)
  }
  const safePath = opts.deviceScope
    ? requireDeviceRoutePath(params.path, routeId)
    : requireRoutePath(params.path, false, routeId)
  const offset = params.offset
  if (typeof offset !== 'number' || !Number.isInteger(offset) || offset < 0) {
    throw new RouteValidationError(routeId, 'offset must be a non-negative integer')
  }
  const length = params.length
  if (typeof length !== 'number' || !Number.isInteger(length) || length < 1 || length > MAX_FILE_CHUNK_BYTES) {
    const code = typeof length === 'number' && length > MAX_FILE_CHUNK_BYTES ? 'payload_too_large' : 'bad_request'
    throw new RouteValidationError(routeId, `length must be an integer between 1 and ${MAX_FILE_CHUNK_BYTES}`, code)
  }
  return { ...params, path: safePath }
}

function validateFileWriteChunkParams(
  params: Record<string, unknown>,
  routeId: string,
  opts: { deviceScope?: boolean } = {},
): Record<string, unknown> {
  if (!opts.deviceScope) {
    requireRouteBotId(params, routeId)
  }
  const safePath = opts.deviceScope
    ? requireDeviceRoutePath(params.path, routeId)
    : requireRoutePath(params.path, false, routeId)
  if (params.transferId !== undefined) {
    const transferId = requireRouteIdentifier(params, 'transferId', routeId)
    if (!SAFE_TRANSFER_ID_PATTERN.test(transferId)) {
      throw new RouteValidationError(routeId, 'transferId must match ^[A-Za-z0-9_-]{1,128}$')
    }
  }
  const offset = params.offset
  if (typeof offset !== 'number' || !Number.isInteger(offset) || offset < 0) {
    throw new RouteValidationError(routeId, 'offset must be a non-negative integer')
  }
  if (offset > MAX_FILE_TRANSFER_BYTES) {
    throw new RouteValidationError(routeId, 'file exceeds maximum transfer size', 'payload_too_large')
  }
  if (typeof params.eof !== 'boolean') {
    throw new RouteValidationError(routeId, 'eof must be a boolean')
  }
  if (typeof params.data !== 'string') {
    throw new RouteValidationError(routeId, 'data must be a base64 string')
  }
  if (params.data.length > MAX_FILE_CHUNK_BASE64_CHARS) {
    throw new RouteValidationError(routeId, 'chunk payload exceeds limit', 'payload_too_large')
  }
  let decodedBytes = 0
  if (params.data === '') {
    if (!params.eof) {
      throw new RouteValidationError(routeId, 'data must not be empty before eof')
    }
  } else {
    decodedBytes = base64DecodedLength(params.data)
    if (decodedBytes < 0) {
      throw new RouteValidationError(routeId, 'data must be valid base64')
    }
    if (decodedBytes > MAX_FILE_CHUNK_BYTES) {
      throw new RouteValidationError(routeId, 'chunk exceeds maximum byte size', 'payload_too_large')
    }
  }
  if (offset + decodedBytes > MAX_FILE_TRANSFER_BYTES) {
    throw new RouteValidationError(routeId, 'file exceeds maximum transfer size', 'payload_too_large')
  }
  if (params.overwrite !== undefined && typeof params.overwrite !== 'boolean') {
    throw new RouteValidationError(routeId, 'overwrite must be a boolean')
  }
  if (params.createOnly !== undefined && typeof params.createOnly !== 'boolean') {
    throw new RouteValidationError(routeId, 'createOnly must be a boolean')
  }
  if (
    params.expectedBaseSha256 !== undefined &&
    (typeof params.expectedBaseSha256 !== 'string' || !SHA256_HEX_PATTERN.test(params.expectedBaseSha256))
  ) {
    throw new RouteValidationError(routeId, 'expectedBaseSha256 must be a 64-character hex digest')
  }
  if (
    params.expectedSha256 !== undefined &&
    (typeof params.expectedSha256 !== 'string' || !SHA256_HEX_PATTERN.test(params.expectedSha256))
  ) {
    throw new RouteValidationError(routeId, 'expectedSha256 must be a 64-character hex digest')
  }
  return { ...params, path: safePath }
}

function base64DecodedLength(data: string): number {
  if (data.length % 4 !== 0 || !STRICT_BASE64_PATTERN.test(data)) return -1
  let padding = 0
  if (data.endsWith('==')) padding = 2
  else if (data.endsWith('=')) padding = 1
  return (data.length * 3) / 4 - padding
}

function requireRouteBotId(params: Record<string, unknown>, routeId: string): string {
  return requireRouteBoundedNonEmpty(params, 'botId', MAX_BOT_ID_LENGTH, routeId)
}

function requireRouteIdentifier(params: Record<string, unknown>, key: string, routeId: string): string {
  return requireRouteBoundedNonEmpty(params, key, MAX_IDENTIFIER_LENGTH, routeId)
}

function requireRouteBoundedNonEmpty(
  params: Record<string, unknown>,
  key: string,
  maxLength: number,
  routeId: string,
): string {
  const value = params[key]
  if (typeof value !== 'string' || value.trim() === '' || value.length > maxLength) {
    throw new RouteValidationError(routeId, `${key} must be a non-empty string within ${maxLength} characters`)
  }
  return value
}

function requireRouteBoundedTextOrImages(
  params: Record<string, unknown>,
  key: string,
  maxLength: number,
  routeId: string,
): Record<string, unknown> {
  const value = params[key]
  if (typeof value !== 'string' || value.length > maxLength) {
    throw new RouteValidationError(routeId, `${key} must be a string within ${maxLength} characters`)
  }
  if (params.images !== undefined) {
    let images: RouteImagePart[]
    try {
      images = validateRouteImages(params.images)
    } catch (error) {
      throw new RouteValidationError(
        routeId,
        error instanceof Error ? error.message : 'invalid images',
      )
    }
    if (value.trim() === '' && images.length === 0) {
      throw new RouteValidationError(routeId, `${key} or images is required`)
    }
    return { ...params, images }
  }
  if (value.trim() === '') {
    throw new RouteValidationError(routeId, `${key} must be a non-empty string within ${maxLength} characters`)
  }
  return params
}

function requireRoutePath(value: unknown, allowEmpty: boolean, routeId: string): string {
  if (typeof value !== 'string') {
    throw new RouteValidationError(routeId, 'path must be a string')
  }
  try {
    return validateRelativeWorkspacePath(value, allowEmpty)
  } catch (error) {
    throw new RouteValidationError(routeId, error instanceof Error ? error.message : 'invalid workspace path')
  }
}

function requireDeviceRoutePath(value: unknown, routeId: string): string {
  if (typeof value !== 'string') {
    throw new RouteValidationError(routeId, 'path must be a string')
  }
  try {
    return validateAbsoluteDevicePath(value)
  } catch (error) {
    throw new RouteValidationError(routeId, error instanceof Error ? error.message : 'invalid device path')
  }
}

function withValidatedScopeRoot(params: Record<string, unknown>, routeId: string): Record<string, unknown> {
  if (params.scopeRoot === undefined || params.scopeRoot === null) return params
  return { ...params, scopeRoot: requireDeviceRoutePath(params.scopeRoot, routeId) }
}

function requireSyncEventKind(record: Record<string, unknown>, key: string): SyncEventKind {
  const value = record[key]
  if (typeof value !== 'string' || !(SYNC_EVENT_KINDS as readonly string[]).includes(value)) {
    throw new ProtocolError(`${key} must be a known sync event kind`)
  }
  return value as SyncEventKind
}

function requireErrorCode(record: Record<string, unknown>, key: string): ErrorCode {
  const value = record[key]
  if (typeof value !== 'string' || !(ERROR_CODES as readonly string[]).includes(value)) {
    throw new ProtocolError(`${key} must be a known error code`)
  }
  return value as ErrorCode
}

function requireRouteMethod(record: Record<string, unknown>, key: string, routeId?: string): RouteMethod {
  const value = record[key]
  if (typeof value !== 'string' || !(ROUTE_METHODS as readonly string[]).includes(value)) {
    if (routeId) {
      throw new UnknownRouteMethodError(routeId, typeof value === 'string' ? value : 'invalid')
    }
    throw new ProtocolError(`${key} must be a known route method`)
  }
  return value as RouteMethod
}

function requirePlatform(record: Record<string, unknown>, key: string): DevicePlatform {
  const value = record[key]
  switch (value) {
    case 'android':
    case 'desktop':
    case 'cli':
    case 'unknown':
      return value
    default:
      throw new ProtocolError(`${key} must be a known platform`)
  }
}

function parseSuperHostInfo(value: unknown): SuperHostInfo {
  if (!isRecord(value)) throw new ProtocolError('superHost must be an object')
  const epoch = requireNumber(value, 'epoch')
  if (!Number.isInteger(epoch) || epoch < 1) {
    throw new ProtocolError('superHost.epoch must be a positive integer')
  }
  const info: SuperHostInfo = {
    deviceId: requireIdentifier(value, 'deviceId'),
    epoch,
    updatedAt: requireNumber(value, 'updatedAt'),
  }
  if (value.updatedBy !== undefined && value.updatedBy !== null) {
    info.updatedBy = requireIdentifier(value, 'updatedBy')
  } else if (value.updatedBy === null) {
    info.updatedBy = null
  }
  if (value.snapshotRevision !== undefined && value.snapshotRevision !== null) {
    const rev = requireNumber(value, 'snapshotRevision')
    if (!Number.isInteger(rev) || rev < 0) {
      throw new ProtocolError('superHost.snapshotRevision must be a non-negative integer')
    }
    info.snapshotRevision = rev
  }
  if (value.snapshotUpdatedAt !== undefined && value.snapshotUpdatedAt !== null) {
    info.snapshotUpdatedAt = requireNumber(value, 'snapshotUpdatedAt')
  } else if (value.snapshotUpdatedAt === null) {
    info.snapshotUpdatedAt = null
  }
  return info
}

function parseUserProfile(value: unknown): UserProfileDto {
  if (!isRecord(value)) throw new ProtocolError('profile must be an object')
  const nickname = requireBoundedString(value, 'nickname', 64, true)
  let avatarDataUrl: string | null = null
  if (value.avatarDataUrl !== undefined && value.avatarDataUrl !== null) {
    if (typeof value.avatarDataUrl !== 'string') {
      throw new ProtocolError('profile.avatarDataUrl must be a string or null')
    }
    const clean = value.avatarDataUrl.trim()
    if (clean.length > 0) {
      if (!/^data:image\/(?:png|jpe?g|webp|gif);base64,[A-Za-z0-9+/=]+$/i.test(clean) || clean.length > 65_536) {
        throw new ProtocolError('profile.avatarDataUrl is invalid or too large')
      }
      avatarDataUrl = clean
    }
  }
  const updatedAt = requireNumber(value, 'updatedAt')
  return { nickname, avatarDataUrl, updatedAt }
}

function parseGroupWorkingDir(value: unknown): GroupWorkingDirWire {
  if (!isRecord(value)) throw new ProtocolError('workingDir must be an object')
  return {
    deviceId: requireIdentifier(value, 'deviceId'),
    path: requireBoundedString(value, 'path', 4096),
  }
}

export function parseGroupRecord(value: unknown): GroupRecordWire {
  if (!isRecord(value)) throw new ProtocolError('group must be an object')
  const id = requireIdentifier(value, 'id')
  const name = requireBoundedString(value, 'name', 64)
  const projectBrief =
    typeof value.projectBrief === 'string'
      ? value.projectBrief.slice(0, 32 * 1024)
      : ''
  let workingDir: GroupWorkingDirWire | null = null
  if (value.workingDir !== undefined && value.workingDir !== null) {
    workingDir = parseGroupWorkingDir(value.workingDir)
  }
  if (!Array.isArray(value.memberBotRefs)) {
    throw new ProtocolError('group.memberBotRefs must be an array')
  }
  const memberBotRefs = value.memberBotRefs.map((ref, idx) => {
    if (typeof ref !== 'string' || ref.trim() === '' || ref.length > 256) {
      throw new ProtocolError(`group.memberBotRefs[${idx}] must be a non-empty string`)
    }
    return ref.trim()
  })
  let enabledInSuper = true
  if (value.enabledInSuper !== undefined && value.enabledInSuper !== null) {
    if (typeof value.enabledInSuper !== 'boolean') {
      throw new ProtocolError('group.enabledInSuper must be a boolean')
    }
    enabledInSuper = value.enabledInSuper
  }
  const version = requireNumber(value, 'version')
  const createdAt = requireNumber(value, 'createdAt')
  const updatedAt = requireNumber(value, 'updatedAt')
  const out: GroupRecordWire = {
    id,
    name,
    projectBrief,
    workingDir,
    memberBotRefs,
    enabledInSuper,
    version,
    createdAt,
    updatedAt,
  }
  if (typeof value.lastMessagePreview === 'string' && value.lastMessagePreview.trim() !== '') {
    out.lastMessagePreview = value.lastMessagePreview.trim().slice(0, MAX_PREVIEW_TEXT_LENGTH)
  }
  if (typeof value.lastMessageAt === 'number' && Number.isFinite(value.lastMessageAt) && value.lastMessageAt >= 0) {
    out.lastMessageAt = value.lastMessageAt
  }
  return out
}

export function parseGroupReply(value: unknown): GroupReplyWire {
  if (!isRecord(value)) throw new ProtocolError('groupReply must be an object')
  const messageId = requireIdentifier(value, 'messageId')
  const groupId = requireIdentifier(value, 'groupId')
  const botRef = requireBoundedString(value, 'botRef', 256)
  const botName = requireBoundedString(value, 'botName', 128, true)
  const deviceId = requireIdentifier(value, 'deviceId')
  const status = value.status
  if (typeof status !== 'string' || !(GROUP_REPLY_STATUSES as readonly string[]).includes(status)) {
    throw new ProtocolError('groupReply.status is invalid')
  }
  const text = typeof value.text === 'string' ? value.text.slice(0, 2_000_000) : ''
  const updatedAt = requireNumber(value, 'updatedAt')
  const reply: GroupReplyWire = {
    messageId,
    groupId,
    botRef,
    botName,
    deviceId,
    status: status as GroupReplyStatusWire,
    text,
    updatedAt,
  }
  if (value.botAvatar !== undefined) {
    reply.botAvatar = typeof value.botAvatar === 'string' && value.botAvatar.length <= 512 ? value.botAvatar : null
  }
  if (value.sessionId !== undefined) {
    reply.sessionId = typeof value.sessionId === 'string' ? value.sessionId.slice(0, 128) : null
  }
  if (value.runId !== undefined) {
    reply.runId = typeof value.runId === 'string' ? value.runId.slice(0, 128) : null
  }
  if (Array.isArray(value.cards)) {
    reply.cards = value.cards
  }
  if (value.pendingQuestion !== undefined) {
    reply.pendingQuestion = value.pendingQuestion
  }
  if (value.error !== undefined) {
    reply.error = typeof value.error === 'string' ? value.error.slice(0, 4096) : null
  }
  if (typeof value.attempt === 'number' && Number.isInteger(value.attempt) && value.attempt >= 1) {
    reply.attempt = value.attempt
  }
  if (typeof value.revision === 'number' && Number.isInteger(value.revision) && value.revision >= 0) {
    reply.revision = value.revision
  }
  if (value.stage !== undefined) {
    reply.stage = typeof value.stage === 'string' && value.stage.trim() !== '' ? value.stage.trim().slice(0, 32) : null
  }
  return reply
}

export function parseGroupAttachmentMeta(value: unknown): GroupAttachmentMetaWire {
  if (!isRecord(value)) throw new ProtocolError('groupAttachment must be an object')
  const id = requireIdentifier(value, 'id')
  const name = requireBoundedString(value, 'name', 256, true)
  const mimeType = typeof value.mimeType === 'string' && value.mimeType.trim() !== ''
    ? value.mimeType.trim().slice(0, 128)
    : 'application/octet-stream'
  const size = requireNumber(value, 'size')
  const sha256 = typeof value.sha256 === 'string' && SHA256_HEX_PATTERN.test(value.sha256.trim())
    ? value.sha256.trim().toLowerCase()
    : (() => { throw new ProtocolError('groupAttachment.sha256 must be a 64-char hex digest') })()
  const sourceDeviceId = requireIdentifier(value, 'sourceDeviceId')
  const sourcePath = requireBoundedString(value, 'sourcePath', 2048, true)
  const out: GroupAttachmentMetaWire = {
    id,
    name,
    mimeType,
    size,
    sha256,
    sourceDeviceId,
    sourcePath,
  }
  if (typeof value.kind === 'string' && value.kind.trim() !== '') {
    out.kind = value.kind.trim().slice(0, 32)
  }
  if (isRecord(value.stagedDevices)) {
    const staged: Record<string, string> = {}
    for (const [k, v] of Object.entries(value.stagedDevices)) {
      if (typeof v === 'string' && k.trim() !== '' && v.trim() !== '') {
        staged[k.trim()] = v
      }
    }
    if (Object.keys(staged).length > 0) {
      out.stagedDevices = staged
    }
  }
  return out
}

export function parseGroupMessage(value: unknown): GroupMessageWire {
  if (!isRecord(value)) throw new ProtocolError('groupMessage must be an object')
  const id = requireIdentifier(value, 'id')
  const groupId = requireIdentifier(value, 'groupId')
  const seq = requireNumber(value, 'seq')
  const senderDeviceId = requireIdentifier(value, 'senderDeviceId')
  const text = typeof value.text === 'string' ? value.text : ''
  if (!Array.isArray(value.targetBotRefs)) {
    throw new ProtocolError('groupMessage.targetBotRefs must be an array')
  }
  const targetBotRefs = value.targetBotRefs.map((ref, idx) => {
    if (typeof ref !== 'string' || ref.trim() === '' || ref.length > 256) {
      throw new ProtocolError(`groupMessage.targetBotRefs[${idx}] must be a non-empty string`)
    }
    return ref.trim()
  })
  const isBroadcast = requireBoolean(value, 'isBroadcast')
  const createdAt = requireNumber(value, 'createdAt')
  const replies = Array.isArray(value.replies) ? value.replies.map((r) => parseGroupReply(r)) : []
  const msg: GroupMessageWire = {
    id,
    groupId,
    seq,
    senderDeviceId,
    text,
    targetBotRefs,
    isBroadcast,
    createdAt,
    replies,
  }
  if (Array.isArray(value.images)) {
    msg.images = value.images
  }
  if (Array.isArray(value.attachments)) {
    msg.attachments = value.attachments.map((att) => parseGroupAttachmentMeta(att))
  }
  return msg
}

function validateOptionalExpectedEpoch(params: Record<string, unknown>, routeId: string): void {
  if (params.expectedEpoch === undefined || params.expectedEpoch === null) return
  if (typeof params.expectedEpoch !== 'number' || !Number.isInteger(params.expectedEpoch) || params.expectedEpoch < 1) {
    throw new RouteValidationError(routeId, 'expectedEpoch must be a positive integer')
  }
}

function validateSuperUploadAttachmentParams(
  params: Record<string, unknown>,
  routeId: string,
): Record<string, unknown> {
  const transferId = requireRouteIdentifier(params, 'transferId', routeId)
  if (!SAFE_TRANSFER_ID_PATTERN.test(transferId)) {
    throw new RouteValidationError(routeId, 'transferId must match ^[A-Za-z0-9_-]{1,128}$')
  }
  const safeName = requireRoutePath(params.name, false, routeId)
  const offset = params.offset
  if (typeof offset !== 'number' || !Number.isInteger(offset) || offset < 0) {
    throw new RouteValidationError(routeId, 'offset must be a non-negative integer')
  }
  const maxSuperAttachmentBytes = 20 * 1024 * 1024
  if (offset > maxSuperAttachmentBytes) {
    throw new RouteValidationError(routeId, 'attachment exceeds 20 MiB limit', 'payload_too_large')
  }
  if (typeof params.eof !== 'boolean') {
    throw new RouteValidationError(routeId, 'eof must be a boolean')
  }
  if (typeof params.data !== 'string') {
    throw new RouteValidationError(routeId, 'data must be a base64 string')
  }
  if (params.data.length > MAX_FILE_CHUNK_BASE64_CHARS) {
    throw new RouteValidationError(routeId, 'chunk payload exceeds limit', 'payload_too_large')
  }
  let decodedBytes = 0
  if (params.data === '') {
    if (!params.eof) {
      throw new RouteValidationError(routeId, 'data must not be empty before eof')
    }
  } else {
    decodedBytes = base64DecodedLength(params.data)
    if (decodedBytes < 0) {
      throw new RouteValidationError(routeId, 'data must be valid base64')
    }
    if (decodedBytes > MAX_FILE_CHUNK_BYTES) {
      throw new RouteValidationError(routeId, 'chunk exceeds maximum byte size', 'payload_too_large')
    }
  }
  if (offset + decodedBytes > maxSuperAttachmentBytes) {
    throw new RouteValidationError(routeId, 'attachment exceeds 20 MiB limit', 'payload_too_large')
  }
  return { ...params, name: safeName }
}

function validateSuperArtifactReadChunkParams(
  params: Record<string, unknown>,
  routeId: string,
): Record<string, unknown> {
  requireRouteBoundedNonEmpty(params, 'ref', 512, routeId)
  const offset = params.offset
  if (typeof offset !== 'number' || !Number.isInteger(offset) || offset < 0) {
    throw new RouteValidationError(routeId, 'offset must be a non-negative integer')
  }
  const length = params.length
  if (typeof length !== 'number' || !Number.isInteger(length) || length < 1 || length > MAX_FILE_CHUNK_BYTES) {
    const code = typeof length === 'number' && length > MAX_FILE_CHUNK_BYTES ? 'payload_too_large' : 'bad_request'
    throw new RouteValidationError(routeId, `length must be an integer between 1 and ${MAX_FILE_CHUNK_BYTES}`, code)
  }
  return params
}
