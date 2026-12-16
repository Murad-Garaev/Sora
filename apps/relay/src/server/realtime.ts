import type { Server } from 'node:http'
import type { Duplex } from 'node:stream'
import { WebSocketServer, WebSocket } from 'ws'
import {
  ERROR_CODES,
  PROTOCOL_VERSION,
  ProtocolError,
  RELAY_CAPABILITIES,
  RouteValidationError,
  UnknownRouteMethodError,
  decodeFrameLine,
  encodeFrame,
  type BotInfo,
  type ClientFrame,
  type DeviceInfo,
  type DevicePlatform,
  type DeviceRemovedFrame,
  type DeviceRemovedReason,
  type GroupMessageWire,
  type GroupRecordWire,
  type GroupReplyWire,
  type HelloFrame,
  type HelloOkFrame,
  type InboundRouteFrame,
  type PresenceFrame,
  type RouteErrorFrame,
  type ServerFrame,
  type SuperHostChangeReason,
  type SuperHostInfo,
  type SyncEventFrame,
  type UserProfileDto,
} from '@sora/protocol'
import type { RelayStore } from './store.ts'
import { sha256 } from './auth.ts'

export interface RealtimeHub {
  attach(server: Server): void
  close(): Promise<void>
  isOnline(deviceId: string): boolean
  botsOf(deviceId: string): BotInfo[]
  capabilitiesOf(deviceId: string): string[] | undefined
  broadcastMemoryChanged(version: number, excludeDeviceId?: string): void
  broadcastSuperHostChanged(superHost: SuperHostInfo | null, reason: SuperHostChangeReason): void
  broadcastProfileChanged(profile: UserProfileDto): void
  broadcastGroupsChanged(groups: GroupRecordWire[]): void
  broadcastGroupMessageChanged(groupId: string, message: GroupMessageWire, excludeDeviceId?: string): void
  broadcastGroupReplyChanged(groupId: string, messageId: string, reply: GroupReplyWire, excludeDeviceId?: string): void
  removeDevice(deviceId: string, reason: DeviceRemovedReason, replacedByDeviceId?: string): void
  notifyDeviceRenamed(deviceId: string, name: string): void
}

export interface RealtimeHubOptions {
  heartbeatIntervalMs?: number
  heartbeatTimeoutMs?: number
  sweeperIntervalMs?: number
}

interface Connection {
  deviceId: string
  bots: BotInfo[]
  capabilities: string[]
  socket: WebSocket
  state: 'pending' | 'active' | 'closed'
  lastActivityAt: number
  lastHelloDigest: string
  lastHelloBroadcastAt: number
  syncEventTimestamps: number[]
}

interface PendingRoute {
  key: string
  responderKey: string
  id: string
  from: string
  requester: Connection
  to: string
  responder: Connection
  method: InboundRouteFrame['method']
  sessionKey?: string
  at: number
  createdAt: number
  streaming: boolean
  accepted: boolean
}

const HELLO_TIMEOUT_MS = 10_000
const ROUTE_TTL_MS = 30 * 60 * 1000
const MAX_ROUTE_LIFETIME_MS = 2 * 60 * 60 * 1000
const DEFAULT_HEARTBEAT_INTERVAL_MS = 25_000
const DEFAULT_HEARTBEAT_TIMEOUT_MS = 10_000
const MAX_WS_PAYLOAD_BYTES = 8 * 1024 * 1024
const MAX_WS_BUFFERED_BYTES = 16 * 1024 * 1024
const MAX_ROUTE_RESULT_BYTES = 4 * 1024 * 1024
const ALLOWED_ERROR_CODES = new Set<string>(ERROR_CODES)
const MAX_PENDING_SOCKETS = 256
const MAX_PENDING_PER_DEVICE = 8
const MAX_PENDING_ROUTES = 2048
const MAX_ROUTES_PER_DEVICE = 64
const MAX_RESUME_ROUTES_PER_DEVICE = 12
const MIN_IDENTICAL_HELLO_INTERVAL_MS = 1_000
const SYNC_EVENT_WINDOW_MS = 1_000
const MAX_SYNC_EVENTS_PER_WINDOW = 30
const SHUTDOWN_TERMINATE_MS = 300

export function createRealtimeHub(
  store: RelayStore,
  memoryVersion: () => number = () => 0,
  now: () => number = Date.now,
  options: RealtimeHubOptions = {},
): RealtimeHub {
  const wss = new WebSocketServer({ noServer: true, maxPayload: MAX_WS_PAYLOAD_BYTES })
  const connections = new Map<string, Connection>()
  const pendingSockets = new Map<WebSocket, string>()
  const pendingRoutes = new Map<string, PendingRoute>()
  const pendingByResponder = new Map<string, PendingRoute>()
  const heartbeatIntervalMs = options.heartbeatIntervalMs ?? DEFAULT_HEARTBEAT_INTERVAL_MS
  const heartbeatTimeoutMs = options.heartbeatTimeoutMs ?? DEFAULT_HEARTBEAT_TIMEOUT_MS
  const heartbeatDeadlineMs = heartbeatIntervalMs + heartbeatTimeoutMs

  function routeKey(requesterId: string, id: string): string {
    return `${requesterId}\u0000${id}`
  }

  function deletePendingRoute(pending: PendingRoute): void {
    pendingRoutes.delete(pending.key)
    if (pendingByResponder.get(pending.responderKey) === pending) {
      pendingByResponder.delete(pending.responderKey)
    }
  }

  function terminateConnection(connection: Connection, code: number, reason: string, dropReason?: string): void {
    if (connection.state === 'closed' && connections.get(connection.deviceId) !== connection) return
    connection.state = 'closed'
    const wasActive = connections.get(connection.deviceId) === connection
    if (wasActive) {
      connections.delete(connection.deviceId)
    }
    safeClose(connection.socket, code, reason)
    const forceTimer = setTimeout(() => {
      try {
        if (connection.socket.readyState !== WebSocket.CLOSED) connection.socket.terminate()
      } catch {}
    }, 250)
    forceTimer.unref?.()
    if (wasActive) {
      dropConnection(connection, dropReason ?? reason, { emitPresence: true, touchStore: true })
    }
  }

  const sweeper = setInterval(() => {
    const current = now()
    const idleCutoff = current - ROUTE_TTL_MS
    const hardCutoff = current - MAX_ROUTE_LIFETIME_MS
    for (const pending of [...pendingRoutes.values()]) {
      if (isPersistentSubscriptionMethod(pending.method) && pending.accepted) {
        const requesterAlive = pending.requester.state === 'active' && connections.get(pending.from) === pending.requester
        const targetAlive = pending.responder.state === 'active' && connections.get(pending.to) === pending.responder
        if (requesterAlive && targetAlive) continue
      }
      if (pending.at > idleCutoff && pending.createdAt > hardCutoff) continue
      deletePendingRoute(pending)
      if (pending.streaming && pending.accepted && pending.at <= idleCutoff) continue
      if (pending.requester.state === 'active') {
        send(pending.requester, { type: 'route_error', id: pending.id, code: 'internal', message: 'request timed out' })
      }
    }
  }, options.sweeperIntervalMs ?? 60_000)
  sweeper.unref?.()

  const heartbeat = setInterval(() => {
    const current = now()
    for (const connection of [...connections.values()]) {
      if (current - connection.lastActivityAt > heartbeatDeadlineMs) {
        connection.state = 'closed'
        if (connections.get(connection.deviceId) === connection) {
          connections.delete(connection.deviceId)
          dropConnection(connection, `device ${connection.deviceId} timed out`, { emitPresence: true, touchStore: true })
        }
        try {
          connection.socket.terminate()
        } catch {}
        continue
      }
      if (connection.socket.readyState === WebSocket.OPEN) {
        try {
          connection.socket.ping()
        } catch {}
      }
    }
  }, heartbeatIntervalMs)
  heartbeat.unref?.()

  function deviceList(): DeviceInfo[] {
    return store
      .listDevices()
      .filter((device) => !device.revoked)
      .map((device) => {
        const connection = connections.get(device.id)
        const info: DeviceInfo = {
          deviceId: device.id,
          name: device.name,
          platform: device.platform as DeviceInfo['platform'],
          online: connection !== undefined,
          lastSeen: device.lastSeen,
          bots: connection?.bots ?? [],
        }
        if (connection) info.capabilities = connection.capabilities
        return info
      })
  }

  function send(connection: Connection, frame: ServerFrame): boolean {
    if (connection.state === 'closed') return false
    if (connection.socket.readyState !== WebSocket.OPEN) return false
    if (connection.socket.bufferedAmount > MAX_WS_BUFFERED_BYTES) {
      terminateConnection(connection, 1001, 'backpressure exceeded', `device ${connection.deviceId} backpressure exceeded`)
      return false
    }
    try {
      connection.socket.send(encodeFrame(frame))
      return true
    } catch {
      terminateConnection(connection, 1006, 'send failed', `device ${connection.deviceId} disconnected`)
      return false
    }
  }

  function dropConnection(
    connection: Connection,
    reason: string,
    opts: { emitPresence: boolean; touchStore: boolean },
  ): void {
    const deviceId = connection.deviceId
    const seenAt = now()
    if (opts.touchStore) {
      try {
        store.touchDevice(deviceId, seenAt)
      } catch {}
    }
    if (opts.emitPresence) {
      const device = store.listDevices().find((entry) => entry.id === deviceId)
      const offline: PresenceFrame = {
        type: 'presence',
        deviceId,
        online: false,
        lastSeen: seenAt,
        ...(device?.name ? { name: device.name } : {}),
        ...(device?.platform ? { platform: device.platform as DevicePlatform } : {}),
      }
      for (const entry of connections.values()) send(entry, offline)
    }
    for (const pending of [...pendingRoutes.values()]) {
      if (pending.requester === connection || pending.responder === connection) {
        deletePendingRoute(pending)
        if (pending.responder === connection && pending.requester.state === 'active') {
          send(pending.requester, {
            type: 'route_error',
            id: pending.id,
            code: 'device_offline',
            message: reason,
          })
        }
      }
    }
  }

  function broadcastPresence(
    deviceId: string,
    online: boolean,
    bots?: BotInfo[],
    capabilities?: string[],
    reconnected?: boolean,
  ): void {
    const device = store.listDevices().find((entry) => entry.id === deviceId)
    const frame: PresenceFrame = {
      type: 'presence',
      deviceId,
      online,
      lastSeen: device?.lastSeen ?? now(),
    }
    if (device?.name) frame.name = device.name
    if (device?.platform) frame.platform = device.platform as DevicePlatform
    if (reconnected) frame.reconnected = true
    if (bots) frame.bots = bots
    if (capabilities) frame.capabilities = capabilities
    for (const connection of connections.values()) {
      if (connection.deviceId !== deviceId) send(connection, frame)
    }
  }

  function handleHello(connection: Connection, frame: HelloFrame): void {
    if (connection.state === 'closed' || connection.socket.readyState !== WebSocket.OPEN) return
    if (frame.deviceId !== connection.deviceId) {
      terminateConnection(connection, 1008, 'device mismatch')
      return
    }
    if (frame.protocolVersion !== PROTOCOL_VERSION) {
      terminateConnection(connection, 1008, 'protocol mismatch')
      return
    }
    const record = store.listDevices().find((entry) => entry.id === connection.deviceId)
    if (!record || record.revoked) {
      terminateConnection(connection, 4001, 'device revoked')
      return
    }
    const seenAt = now()
    try {
      store.touchDevice(connection.deviceId, seenAt)
    } catch {}
    pendingSockets.delete(connection.socket)
    connection.bots = frame.bots
    connection.capabilities = frame.capabilities
    connection.lastActivityAt = seenAt
    connection.state = 'active'
    const previous = connections.get(connection.deviceId)
    const replacedPrevious = Boolean(previous && previous !== connection)
    connections.set(connection.deviceId, connection)
    if (previous && previous !== connection) {
      previous.state = 'closed'
      safeClose(previous.socket, 1000, 'replaced by new connection')
      for (const pending of [...pendingRoutes.values()]) {
        if (pending.requester === previous) {
          deletePendingRoute(pending)
        } else if (pending.responder === previous) {
          if (isPersistentSubscriptionMethod(pending.method)) {
            deletePendingRoute(pending)
          } else {
            pending.responder = connection
          }
        }
      }
    }
    const digest = JSON.stringify({ bots: frame.bots, capabilities: frame.capabilities })
    const isReplacementOrFirst = previous !== connection
    const shouldBroadcast =
      isReplacementOrFirst ||
      digest !== connection.lastHelloDigest ||
      seenAt - connection.lastHelloBroadcastAt >= MIN_IDENTICAL_HELLO_INTERVAL_MS
    connection.lastHelloDigest = digest
    if (shouldBroadcast) connection.lastHelloBroadcastAt = seenAt
    let assignedHost: { superHost: SuperHostInfo; assigned: boolean } | null = null
    let hostUpdateBroadcast: { superHost: SuperHostInfo | null; reason: SuperHostChangeReason } | null = null
    const existingHost = store.superHost()
    if (!frame.capabilities.includes('super-host') && existingHost?.deviceId === connection.deviceId) {
      const fallbackPeer = [...connections.values()].find(
        (other) =>
          other.state === 'active' &&
          other.deviceId !== connection.deviceId &&
          other.capabilities.includes('super-host'),
      )
      const res = store.failoverOrClearSuperHost(connection.deviceId, fallbackPeer?.deviceId ?? null, seenAt)
      if (res.changed) {
        hostUpdateBroadcast = {
          superHost: res.superHost,
          reason: res.superHost ? 'failover' : 'cleared',
        }
      }
    } else if (frame.capabilities.includes('super-host') && existingHost === null) {
      assignedHost = store.ensureSuperHostIfUnset(connection.deviceId, seenAt)
      if (assignedHost?.assigned) {
        hostUpdateBroadcast = {
          superHost: assignedHost.superHost,
          reason: 'init',
        }
      }
    }
    const currentSuperHost = hostUpdateBroadcast ? hostUpdateBroadcast.superHost : (assignedHost?.superHost ?? existingHost)
    const body: HelloOkFrame = {
      type: 'hello_ok',
      accountId: store.account()?.id ?? '',
      devices: deviceList(),
      memoryVersion: memoryVersion(),
      capabilities: [...RELAY_CAPABILITIES],
      superHost: currentSuperHost,
      profile: store.getUserProfile(),
      groups: store.listGroups(),
    }
    send(connection, body)
    if (hostUpdateBroadcast) {
      for (const other of connections.values()) {
        if (other.deviceId !== connection.deviceId) {
          send(other, {
            type: 'super_host_changed',
            superHost: hostUpdateBroadcast.superHost,
            reason: hostUpdateBroadcast.reason,
          })
        }
      }
    }
    if (shouldBroadcast) {
      broadcastPresence(connection.deviceId, true, frame.bots, frame.capabilities, replacedPrevious)
    }
  }

  function handleRoute(connection: Connection, frame: { id: string; to: string; method: string; params: Record<string, unknown> }): void {
    if (frame.to === connection.deviceId) {
      send(connection, {
        type: 'route_error',
        id: frame.id,
        code: 'bad_request',
        message: 'cannot route to self',
      })
      return
    }
    const reqKey = routeKey(connection.deviceId, frame.id)
    const respKey = routeKey(frame.to, frame.id)
    if (pendingRoutes.has(reqKey) || pendingByResponder.has(respKey)) {
      send(connection, {
        type: 'route_error',
        id: frame.id,
        code: 'bad_request',
        message: 'duplicate route id',
      })
      return
    }
    const target = connections.get(frame.to)
    if (!target || target.state !== 'active') {
      send(connection, {
        type: 'route_error',
        id: frame.id,
        code: 'device_offline',
        message: `device ${frame.to} is offline`,
      })
      return
    }
    const sessionKey =
      frame.method === 'bot.resume'
        ? `${typeof frame.params.botId === 'string' ? frame.params.botId : ''}${typeof frame.params.sessionId === 'string' ? `:${frame.params.sessionId}` : ''}`
        : frame.method === 'super.subscribe'
          ? 'super:thread'
          : frame.method === 'terminal.subscribe' && typeof frame.params.terminalId === 'string'
            ? `term:${frame.params.terminalId}`
            : undefined

    const toReplace: PendingRoute[] = []
    const evictableResume: PendingRoute[] = []
    let senderCount = 0
    for (const existingRoute of pendingRoutes.values()) {
      if (existingRoute.requester !== connection) continue
      senderCount += 1
      if (sessionKey === undefined || existingRoute.method !== frame.method) continue
      if (
        frame.method === 'super.subscribe' ||
        (existingRoute.to === frame.to && existingRoute.sessionKey === sessionKey)
      ) {
        toReplace.push(existingRoute)
      } else {
        evictableResume.push(existingRoute)
      }
    }
    const willEvictResumeCount =
      frame.method === 'bot.resume' && evictableResume.length >= MAX_RESUME_ROUTES_PER_DEVICE
        ? evictableResume.length - MAX_RESUME_ROUTES_PER_DEVICE + 1
        : 0
    const projectedTotal = pendingRoutes.size - toReplace.length - willEvictResumeCount
    const projectedSender = senderCount - toReplace.length - willEvictResumeCount
    if (projectedTotal >= MAX_PENDING_ROUTES) {
      send(connection, {
        type: 'route_error',
        id: frame.id,
        code: 'rate_limited',
        message: 'relay route capacity exceeded',
      })
      return
    }
    if (projectedSender >= MAX_ROUTES_PER_DEVICE) {
      send(connection, {
        type: 'route_error',
        id: frame.id,
        code: 'rate_limited',
        message: 'too many active requests',
      })
      return
    }
    for (const item of toReplace) deletePendingRoute(item)
    if (frame.method === 'bot.resume') {
      evictableResume.sort((a, b) => a.at - b.at)
      for (let i = 0; i < willEvictResumeCount; i += 1) {
        deletePendingRoute(evictableResume[i]!)
      }
    }

    const streaming =
      frame.method === 'bot.prompt' ||
      frame.method === 'bot.dispatch' ||
      frame.method === 'bot.resume' ||
      frame.method === 'bot.retry' ||
      frame.method === 'super.subscribe' ||
      frame.method === 'terminal.subscribe'
    const current = now()
    const pending: PendingRoute = {
      key: reqKey,
      responderKey: respKey,
      id: frame.id,
      from: connection.deviceId,
      requester: connection,
      to: frame.to,
      responder: target,
      method: frame.method as InboundRouteFrame['method'],
      ...(sessionKey !== undefined ? { sessionKey } : {}),
      at: current,
      createdAt: current,
      streaming,
      accepted: false,
    }
    pendingRoutes.set(reqKey, pending)
    pendingByResponder.set(respKey, pending)
    const inbound: InboundRouteFrame = {
      type: 'route',
      id: frame.id,
      from: connection.deviceId,
      to: frame.to,
      method: frame.method as InboundRouteFrame['method'],
      params: frame.params,
    }
    send(target, inbound)
  }

  function forwardRouteResult(connection: Connection, frame: { type: string; id: string } & Record<string, unknown>): void {
    const respKey = routeKey(connection.deviceId, frame.id)
    const pending = pendingByResponder.get(respKey)
    if (!pending) {
      send(connection, {
        type: 'route_error',
        id: frame.id,
        code: 'internal',
        message: 'no pending request for this response',
      })
      return
    }
    if (pending.responder !== connection) {
      send(connection, {
        type: 'route_error',
        id: frame.id,
        code: 'internal',
        message: 'response did not come from the active target connection',
      })
      return
    }
    const requester = pending.requester.state === 'active' ? pending.requester : null
    pending.at = now()
    if (frame.type === 'route_event') {
      if (!pending.streaming) {
        send(connection, {
          type: 'route_error',
          id: frame.id,
          code: 'bad_request',
          message: 'route_event is only valid for streaming routes',
        })
        return
      }
      if (Buffer.byteLength(encodeFrame(frame as unknown as ServerFrame), 'utf8') > MAX_ROUTE_RESULT_BYTES) {
        deletePendingRoute(pending)
        if (requester) {
          send(requester, {
            type: 'route_error',
            id: frame.id,
            code: 'payload_too_large',
            message: 'route event exceeds maximum size',
          })
        }
        return
      }
      if (requester) send(requester, frame as unknown as ServerFrame)
      const event = (frame as { event?: { type?: string } }).event
      if (
        event?.type === 'agent_settled' &&
        (pending.method === 'terminal.subscribe' || !isPersistentSubscriptionMethod(pending.method))
      ) {
        deletePendingRoute(pending)
      }
      return
    }
    if (frame.type === 'route_ok') {
      if (pending.streaming && pending.accepted) {
        send(connection, {
          type: 'route_error',
          id: frame.id,
          code: 'bad_request',
          message: 'duplicate route_ok for route',
        })
        return
      }
      const outFrame: ServerFrame = { type: 'route_ok', id: frame.id, result: frame.result }
      if (Buffer.byteLength(encodeFrame(outFrame), 'utf8') > MAX_ROUTE_RESULT_BYTES) {
        deletePendingRoute(pending)
        if (requester) {
          send(requester, {
            type: 'route_error',
            id: frame.id,
            code: 'payload_too_large',
            message: 'route result exceeds maximum size',
          })
        }
        return
      }
      pending.accepted = true
      if (requester) {
        send(requester, outFrame)
      }
      if (!pending.streaming) deletePendingRoute(pending)
      return
    }
    deletePendingRoute(pending)
    if (!requester) return
    const code = ALLOWED_ERROR_CODES.has(String(frame.code)) ? (frame.code as RouteErrorFrame['code']) : 'internal'
    send(requester, {
      type: 'route_error',
      id: frame.id,
      code,
      message: String(frame.message),
    })
  }

  function handleSyncEvent(connection: Connection, frame: SyncEventFrame): void {
    const current = now()
    const cutoff = current - SYNC_EVENT_WINDOW_MS
    while (connection.syncEventTimestamps.length > 0 && connection.syncEventTimestamps[0]! <= cutoff) {
      connection.syncEventTimestamps.shift()
    }
    if (connection.syncEventTimestamps.length >= MAX_SYNC_EVENTS_PER_WINDOW) {
      return
    }
    connection.syncEventTimestamps.push(current)
    const outbound: SyncEventFrame = {
      type: 'sync_event',
      deviceId: connection.deviceId,
      kind: frame.kind,
      botId: frame.botId,
      ts: Number.isFinite(frame.ts) && frame.ts > 0 ? frame.ts : current,
    }
    if (frame.sessionId !== undefined) outbound.sessionId = frame.sessionId
    if (frame.busy !== undefined) outbound.busy = frame.busy
    if (frame.pendingApprovals !== undefined) outbound.pendingApprovals = frame.pendingApprovals
    if (frame.provider !== undefined) outbound.provider = frame.provider
    if (frame.modelId !== undefined) outbound.modelId = frame.modelId
    if (frame.thinkingLevel !== undefined) outbound.thinkingLevel = frame.thinkingLevel
    if (frame.lastMessagePreview !== undefined) outbound.lastMessagePreview = frame.lastMessagePreview
    if (frame.lastMessageAt !== undefined) outbound.lastMessageAt = frame.lastMessageAt
    if (frame.lastMessagePreview !== undefined || frame.lastMessageAt !== undefined || frame.busy !== undefined) {
      connection.bots = connection.bots.map((bot) => {
        if (bot.id !== frame.botId) return bot
        return {
          ...bot,
          ...(frame.busy !== undefined ? { busy: frame.busy } : {}),
          ...(frame.lastMessagePreview !== undefined ? { lastMessagePreview: frame.lastMessagePreview } : {}),
          ...(frame.lastMessageAt !== undefined ? { lastMessageAt: frame.lastMessageAt } : {}),
        }
      })
    }
    for (const target of connections.values()) {
      if (
        target !== connection &&
        target.deviceId !== connection.deviceId &&
        target.state === 'active' &&
        target.capabilities.includes('sync-events')
      ) {
        send(target, outbound)
      }
    }
  }

  function handleConnection(socket: WebSocket, deviceId: string): void {
    const connection: Connection = {
      deviceId,
      bots: [],
      capabilities: [],
      socket,
      state: 'pending',
      lastActivityAt: now(),
      lastHelloDigest: '',
      lastHelloBroadcastAt: 0,
      syncEventTimestamps: [],
    }
    pendingSockets.set(socket, deviceId)
    const helloTimer = setTimeout(() => {
      connection.state = 'closed'
      pendingSockets.delete(socket)
      try {
        socket.terminate()
      } catch {}
    }, HELLO_TIMEOUT_MS)
    helloTimer.unref?.()

    socket.on('pong', () => {
      connection.lastActivityAt = now()
    })

    socket.on('message', (raw) => {
      if (connection.state === 'closed') return
      connection.lastActivityAt = now()
      let frame: ClientFrame
      try {
        frame = decodeFrameLine('client', raw.toString()) as ClientFrame
      } catch (error) {
        if (error instanceof UnknownRouteMethodError && connections.get(deviceId) === connection) {
          send(connection, {
            type: 'route_error',
            id: error.routeId,
            code: 'bad_request',
            message: `unknown method ${error.method}`,
          })
          return
        }
        if (error instanceof RouteValidationError && connections.get(deviceId) === connection) {
          send(connection, {
            type: 'route_error',
            id: error.routeId,
            code: error.code,
            message: error.message,
          })
          return
        }
        if (error instanceof ProtocolError && connections.get(deviceId) === connection) {
          let rawObj: unknown = null
          try {
            rawObj = JSON.parse(raw.toString())
          } catch {}
          if (
            rawObj !== null &&
            typeof rawObj === 'object' &&
            !Array.isArray(rawObj) &&
            (rawObj as Record<string, unknown>).type === 'route_error' &&
            typeof (rawObj as Record<string, unknown>).id === 'string' &&
            (rawObj as Record<string, unknown>).id !== '' &&
            typeof (rawObj as Record<string, unknown>).message === 'string'
          ) {
            const rec = rawObj as Record<string, unknown>
            const normalizedCode = ALLOWED_ERROR_CODES.has(String(rec.code))
              ? (rec.code as RouteErrorFrame['code'])
              : 'internal'
            forwardRouteResult(connection, {
              type: 'route_error',
              id: (rec.id as string).slice(0, 128),
              code: normalizedCode,
              message: (rec.message as string).slice(0, 2048),
            })
            return
          }
        }
        terminateConnection(connection, 1008, 'protocol error')
        return
      }
      if (frame.type === 'hello') {
        clearTimeout(helloTimer)
        handleHello(connection, frame)
        return
      }
      if (connections.get(deviceId) !== connection) return
      if (frame.type === 'ping') {
        send(connection, { type: 'pong' })
        return
      }
      if (frame.type === 'sync_event') {
        handleSyncEvent(connection, frame)
        return
      }
      if (frame.type === 'route') {
        handleRoute(connection, frame)
        return
      }
      if (frame.type === 'route_ok' || frame.type === 'route_error' || frame.type === 'route_event') {
        forwardRouteResult(connection, frame as unknown as { type: string; id: string } & Record<string, unknown>)
      }
    })

    socket.on('close', () => {
      clearTimeout(helloTimer)
      connection.state = 'closed'
      pendingSockets.delete(socket)
      if (connections.get(deviceId) === connection) {
        connections.delete(deviceId)
        dropConnection(connection, `device ${deviceId} disconnected`, { emitPresence: true, touchStore: true })
      }
    })

    socket.on('error', () => {
      terminateConnection(connection, 1006, '')
    })
  }

  return {
    attach(server: Server) {
      server.on('upgrade', (request, socket, head) => {
        let pathname: string
        try {
          pathname = new URL(request.url ?? '/', 'http://relay.local').pathname
        } catch {
          rejectUpgrade(socket, 400, 'bad request')
          return
        }
        if (pathname !== '/v1/ws') {
          rejectUpgrade(socket, 404, 'not found')
          return
        }
        const device = authenticate(store, request.headers.authorization)
        if (!device) {
          rejectUpgrade(socket, 401, 'unauthorized')
          return
        }
        if (pendingSockets.size >= MAX_PENDING_SOCKETS) {
          rejectUpgrade(socket, 503, 'too many pending connections')
          return
        }
        let pendingForDevice = 0
        for (const pendingId of pendingSockets.values()) {
          if (pendingId === device.id) pendingForDevice += 1
        }
        if (pendingForDevice >= MAX_PENDING_PER_DEVICE) {
          rejectUpgrade(socket, 429, 'too many pending connections')
          return
        }
        wss.handleUpgrade(request, socket, head, (ws) => {
          wss.emit('connection', ws, request)
          handleConnection(ws, device.id)
        })
      })
    },
    close() {
      clearInterval(sweeper)
      clearInterval(heartbeat)
      const allSockets: WebSocket[] = [...pendingSockets.keys(), ...[...connections.values()].map((c) => c.socket)]
      for (const connection of connections.values()) connection.state = 'closed'
      pendingSockets.clear()
      connections.clear()
      pendingRoutes.clear()
      pendingByResponder.clear()
      for (const socket of allSockets) safeClose(socket, 1001, 'server shutting down')
      const terminator = setTimeout(() => {
        for (const socket of allSockets) {
          try {
            if (socket.readyState !== WebSocket.CLOSED) socket.terminate()
          } catch {}
        }
      }, SHUTDOWN_TERMINATE_MS)
      terminator.unref?.()
      return new Promise((resolve) =>
        wss.close(() => {
          clearTimeout(terminator)
          resolve()
        }),
      )
    },
    isOnline(deviceId: string) {
      return connections.has(deviceId)
    },
    botsOf(deviceId: string) {
      return connections.get(deviceId)?.bots ?? []
    },
    capabilitiesOf(deviceId: string) {
      return connections.get(deviceId)?.capabilities
    },
    broadcastMemoryChanged(version: number, excludeDeviceId?: string) {
      for (const connection of connections.values()) {
        if (excludeDeviceId !== undefined && connection.deviceId === excludeDeviceId) continue
        send(connection, { type: 'memory_changed', version })
      }
    },
    broadcastSuperHostChanged(superHost: SuperHostInfo | null, reason: SuperHostChangeReason) {
      for (const connection of connections.values()) {
        send(connection, { type: 'super_host_changed', superHost, reason })
      }
    },
    broadcastProfileChanged(profile: { nickname: string; avatarDataUrl: string | null; updatedAt: number }) {
      for (const connection of connections.values()) {
        send(connection, { type: 'profile_changed', profile })
      }
    },
    broadcastGroupsChanged(groups: GroupRecordWire[]) {
      for (const connection of connections.values()) {
        send(connection, { type: 'groups_changed', groups })
      }
    },
    broadcastGroupMessageChanged(groupId: string, message: GroupMessageWire, excludeDeviceId?: string) {
      for (const connection of connections.values()) {
        if (excludeDeviceId !== undefined && connection.deviceId === excludeDeviceId) continue
        send(connection, { type: 'group_message_changed', groupId, message })
      }
    },
    broadcastGroupReplyChanged(groupId: string, messageId: string, reply: GroupReplyWire, excludeDeviceId?: string) {
      for (const connection of connections.values()) {
        if (excludeDeviceId !== undefined && connection.deviceId === excludeDeviceId) continue
        send(connection, { type: 'group_reply_changed', groupId, messageId, reply })
      }
    },
    removeDevice(deviceId: string, reason: DeviceRemovedReason, replacedByDeviceId?: string) {
      for (const [socket, pendingDeviceId] of [...pendingSockets.entries()]) {
        if (pendingDeviceId !== deviceId) continue
        pendingSockets.delete(socket)
        safeClose(socket, 4001, 'device revoked')
      }
      const connection = connections.get(deviceId)
      if (connection) {
        connection.state = 'closed'
        connections.delete(deviceId)
        safeClose(connection.socket, 4001, 'device revoked')
        const forceTimer = setTimeout(() => {
          try {
            if (connection.socket.readyState !== WebSocket.CLOSED) connection.socket.terminate()
          } catch {}
        }, 250)
        forceTimer.unref?.()
        dropConnection(connection, `device ${deviceId} ${reason}`, { emitPresence: false, touchStore: false })
      }
      const removedFrame: DeviceRemovedFrame = {
        type: 'device_removed',
        deviceId,
        reason,
        ...(replacedByDeviceId !== undefined ? { replacedByDeviceId } : {}),
      }
      for (const other of connections.values()) {
        if (other.deviceId !== deviceId) {
          send(other, removedFrame)
        }
      }
    },
    notifyDeviceRenamed(deviceId: string, name: string) {
      const device = store.listDevices().find((entry) => entry.id === deviceId && !entry.revoked)
      const activeConn = connections.get(deviceId)
      const frame: PresenceFrame = {
        type: 'presence',
        deviceId,
        name,
        ...(device?.platform ? { platform: device.platform as DevicePlatform } : {}),
        online: activeConn !== undefined,
        lastSeen: device?.lastSeen ?? now(),
      }
      if (activeConn) {
        frame.bots = activeConn.bots
        frame.capabilities = activeConn.capabilities
      }
      for (const connection of connections.values()) {
        send(connection, frame)
      }
    },
  }
}

function safeClose(socket: WebSocket, code: number, reason: string): void {
  try {
    if (socket.readyState === WebSocket.CLOSING || socket.readyState === WebSocket.CLOSED) return
    if (socket.readyState === WebSocket.CONNECTING) {
      socket.terminate()
      return
    }
    const truncated = truncateUtf8(reason, 120)
    if (code === 1006) {
      socket.terminate()
      return
    }
    socket.close(code, truncated)
  } catch {
    try {
      socket.terminate()
    } catch {}
  }
}

function truncateUtf8(text: string, maxBytes: number): string {
  const buf = Buffer.from(text, 'utf8')
  if (buf.byteLength <= maxBytes) return text
  let end = maxBytes
  while (end > 0 && (buf[end]! & 0xc0) === 0x80) end -= 1
  return buf.subarray(0, end).toString('utf8')
}

function authenticate(store: RelayStore, header: string | undefined): { id: string } | null {
  if (typeof header !== 'string' || !header.startsWith('Bearer ')) return null
  const token = header.slice('Bearer '.length).trim()
  if (token === '') return null
  const device = store.deviceByTokenHash(sha256(token))
  if (!device || device.revoked) return null
  return { id: device.id }
}

function rejectUpgrade(socket: Duplex, status: number, message: string): void {
  socket.write(`HTTP/1.1 ${status} ${message}\r\nConnection: close\r\n\r\n`)
  socket.destroy()
}

function isPersistentSubscriptionMethod(method: InboundRouteFrame['method']): boolean {
  return method === 'bot.resume' || method === 'super.subscribe' || method === 'terminal.subscribe'
}
