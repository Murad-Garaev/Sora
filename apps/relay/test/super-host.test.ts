import { afterEach, describe, expect, it } from 'vitest'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { gzipSync } from 'node:zlib'
import { WebSocket } from 'ws'
import {
  PROTOCOL_VERSION,
  RELAY_CAPABILITIES,
  decodeFrameLine,
  encodeFrame,
  type EnrollResponse,
  type ServerFrame,
  type SuperHostResponse,
  type SuperSnapshotPushResponse,
} from '@sora/protocol'
import { createRelayServer, type RelayServer } from '../src/server/http.ts'
import { createRealtimeHub, type RealtimeHub } from '../src/server/realtime.ts'
import { RelayStore } from '../src/server/store.ts'
import { hashSecret, newAccountId } from '../src/server/auth.ts'
import type { RelayConfig } from '../src/server/config.ts'

const LOGIN_SECRET = 'super-host-test-secret'

interface Harness {
  relay: RelayServer
  hub: RealtimeHub
  store: RelayStore
  storeDir: string
  baseUrl: string
  wsUrl: string
  sockets: WebSocket[]
}

const harnesses: Harness[] = []

afterEach(async () => {
  while (harnesses.length > 0) {
    const h = harnesses.pop()
    if (!h) continue
    for (const sock of h.sockets) {
      try {
        sock.terminate()
      } catch {}
    }
    await h.hub.close()
    await h.relay.close()
    h.store.close()
    rmSync(h.storeDir, { recursive: true, force: true })
  }
})

async function startHarness(): Promise<Harness> {
  const storeDir = mkdtempSync(path.join(tmpdir(), 'sora-super-host-'))
  const store = new RelayStore(storeDir)
  store.createAccount(newAccountId(), hashSecret(LOGIN_SECRET), Date.now())
  const hub = createRealtimeHub(store)
  const config: RelayConfig = {
    host: '127.0.0.1',
    port: 0,
    dataDir: storeDir,
    certPath: null,
    keyPath: null,
    caPath: null,
    version: '0.3.0',
    entries: [{ kind: 'public', origin: 'https://relay.test:8443' }],
  }
  const relay = createRelayServer({
    config,
    store,
    fingerprint: 'fp-test',
    entries: config.entries,
    onSuperHostChanged: (superHost, reason) => hub.broadcastSuperHostChanged(superHost, reason),
    onProfileChanged: (profile) => hub.broadcastProfileChanged(profile),
    onDeviceRevoked: (id, reason, replacedBy) => hub.removeDevice(id, reason, replacedBy),
    online: (deviceId) => hub.isOnline(deviceId),
    botsOf: (deviceId) => hub.botsOf(deviceId),
    capabilitiesOf: (deviceId) => hub.capabilitiesOf(deviceId),
  })
  hub.attach(relay.server)
  const address = await relay.listen()
  const harness: Harness = {
    relay,
    hub,
    store,
    storeDir,
    baseUrl: `http://127.0.0.1:${address.port}`,
    wsUrl: `ws://127.0.0.1:${address.port}/v1/ws`,
    sockets: [],
  }
  harnesses.push(harness)
  return harness
}

let superEnrollSeq = 0

async function enrollDevice(
  h: Harness,
  name: string,
  platform: 'android' | 'desktop' = 'android',
  installId = `super-inst-${platform}-${++superEnrollSeq}`,
): Promise<EnrollResponse> {
  const res = await fetch(`${h.baseUrl}/v1/pair/enroll`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ loginSecret: LOGIN_SECRET, deviceName: name, platform, installId }),
  })
  expect(res.status).toBe(200)
  return (await res.json()) as EnrollResponse
}

interface WsClient {
  ws: WebSocket
  frames: ServerFrame[]
  nextFrame(predicate?: (frame: ServerFrame) => boolean, timeoutMs?: number): Promise<ServerFrame>
}

async function connectWs(
  h: Harness,
  enrolled: EnrollResponse,
  capabilities: string[] = [...RELAY_CAPABILITIES],
): Promise<{ client: WsClient; helloOk: Extract<ServerFrame, { type: 'hello_ok' }> }> {
  const ws = new WebSocket(h.wsUrl, {
    headers: { authorization: `Bearer ${enrolled.token}` },
  })
  h.sockets.push(ws)
  const frames: ServerFrame[] = []
  const waiters: Array<{
    predicate: (frame: ServerFrame) => boolean
    resolve: (frame: ServerFrame) => void
  }> = []

  ws.on('message', (raw) => {
    const frame = decodeFrameLine('server', raw.toString()) as ServerFrame
    const idx = waiters.findIndex((w) => w.predicate(frame))
    if (idx >= 0) {
      const [waiter] = waiters.splice(idx, 1)
      waiter!.resolve(frame)
    } else {
      frames.push(frame)
    }
  })

  await new Promise<void>((resolve, reject) => {
    ws.once('open', () => resolve())
    ws.once('error', reject)
  })

  const client: WsClient = {
    ws,
    frames,
    nextFrame(predicate = () => true, timeoutMs = 3_000) {
      const existingIdx = frames.findIndex(predicate)
      if (existingIdx >= 0) {
        const [found] = frames.splice(existingIdx, 1)
        return Promise.resolve(found!)
      }
      return new Promise<ServerFrame>((resolve, reject) => {
        const timer = setTimeout(() => {
          reject(new Error('timed out waiting for frame'))
        }, timeoutMs)
        waiters.push({
          predicate,
          resolve: (frame) => {
            clearTimeout(timer)
            resolve(frame)
          },
        })
      })
    },
  }

  ws.send(
    encodeFrame({
      type: 'hello',
      protocolVersion: PROTOCOL_VERSION,
      deviceId: enrolled.deviceId,
      platform: 'android',
      appVersion: '1.0.0',
      bots: [],
      capabilities,
    }),
  )
  const helloOk = (await client.nextFrame((f) => f.type === 'hello_ok')) as Extract<ServerFrame, { type: 'hello_ok' }>
  return { client, helloOk }
}

describe('Super Host coordination and snapshots', () => {
  it('auto-assigns first online super-host device and skips read-only or offline devices', async () => {
    const h = await startHarness()
    const devReadOnly = await enrollDevice(h, 'ReadOnly Client', 'android')
    const devA = await enrollDevice(h, 'Phone A', 'android')
    const devB = await enrollDevice(h, 'Desktop B', 'desktop')

    // Read-only / non-hosting device connecting first must NOT become super host
    await connectWs(h, devReadOnly, ['remote-bot'])
    const beforeHost = await fetch(`${h.baseUrl}/v1/super/host`, {
      headers: { authorization: `Bearer ${devB.token}` },
    })
    expect(beforeHost.status).toBe(200)
    expect(((await beforeHost.json()) as SuperHostResponse).superHost).toBeNull()

    // First eligible online device with super-host capability becomes epoch 1 host
    const { helloOk } = await connectWs(h, devA)
    expect(helloOk.superHost?.deviceId).toBe(devA.deviceId)
    expect(helloOk.superHost?.epoch).toBe(1)
    expect(helloOk.capabilities).toContain('super-host')

    const res = await fetch(`${h.baseUrl}/v1/super/host`, {
      headers: { authorization: `Bearer ${devB.token}` },
    })
    expect(res.status).toBe(200)
    const body = (await res.json()) as SuperHostResponse
    expect(body.superHost?.deviceId).toBe(devA.deviceId)
    expect(body.superHost?.epoch).toBe(1)
  })

  it('enforces online, capability, and epoch checks when switching super host, and broadcasts change', async () => {
    const h = await startHarness()
    const devA = await enrollDevice(h, 'Phone A', 'android')
    const devB = await enrollDevice(h, 'Desktop B', 'desktop')
    const devLegacy = await enrollDevice(h, 'Old Phone', 'android')

    const { client: wsA } = await connectWs(h, devA)

    // Offline target B must fail with 409 device_offline
    const offlineSwitch = await fetch(`${h.baseUrl}/v1/super/host`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${devA.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ targetDeviceId: devB.deviceId, expectedEpoch: 1 }),
    })
    expect(offlineSwitch.status).toBe(409)

    // Online target without super-host capability must fail with 400
    await connectWs(h, devLegacy, ['remote-bot'])
    const legacySwitch = await fetch(`${h.baseUrl}/v1/super/host`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${devA.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ targetDeviceId: devLegacy.deviceId, expectedEpoch: 1 }),
    })
    expect(legacySwitch.status).toBe(400)

    // Bring B online with super-host capability
    const { client: wsB } = await connectWs(h, devB)

    // Wrong epoch fails with 409 conflict
    const staleSwitch = await fetch(`${h.baseUrl}/v1/super/host`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${devA.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ targetDeviceId: devB.deviceId, expectedEpoch: 99 }),
    })
    expect(staleSwitch.status).toBe(409)

    // Valid switch succeeds and broadcasts super_host_changed to both A and B
    const okSwitch = await fetch(`${h.baseUrl}/v1/super/host`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${devA.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ targetDeviceId: devB.deviceId, expectedEpoch: 1 }),
    })
    expect(okSwitch.status).toBe(200)
    const switched = (await okSwitch.json()) as SuperHostResponse
    expect(switched.superHost?.deviceId).toBe(devB.deviceId)
    expect(switched.superHost?.epoch).toBe(2)

    const notifA = await wsA.nextFrame((f) => f.type === 'super_host_changed')
    const notifB = await wsB.nextFrame((f) => f.type === 'super_host_changed')
    expect(notifA.type === 'super_host_changed' && notifA.superHost?.deviceId).toBe(devB.deviceId)
    expect(notifA.type === 'super_host_changed' && notifA.reason).toBe('switch')
    expect(notifB.type === 'super_host_changed' && notifB.superHost?.epoch).toBe(2)
  })

  it('fences snapshot pushes by host + epoch, scopes snapshotRevision to epoch, and allows reads', async () => {
    const h = await startHarness()
    const devA = await enrollDevice(h, 'Phone A', 'android')
    const devB = await enrollDevice(h, 'Desktop B', 'desktop')
    await connectWs(h, devA)
    await connectWs(h, devB)

    // Initially 204
    const emptyGet = await fetch(`${h.baseUrl}/v1/super/snapshot`, {
      headers: { authorization: `Bearer ${devB.token}` },
    })
    expect(emptyGet.status).toBe(204)

    const payload = gzipSync(Buffer.from(JSON.stringify({ schemaVersion: 1, test: 'hello' }), 'utf8'))

    // Non-host B rejected
    const nonHostPush = await fetch(`${h.baseUrl}/v1/super/snapshot`, {
      method: 'POST',
      headers: {
        authorization: `Bearer ${devB.token}`,
        'content-type': 'application/gzip',
        'x-super-epoch': '1',
      },
      body: payload,
    })
    expect(nonHostPush.status).toBe(409)

    // Wrong epoch from host A rejected
    const wrongEpochPush = await fetch(`${h.baseUrl}/v1/super/snapshot`, {
      method: 'POST',
      headers: {
        authorization: `Bearer ${devA.token}`,
        'content-type': 'application/gzip',
        'x-super-epoch': '2',
      },
      body: payload,
    })
    expect(wrongEpochPush.status).toBe(409)

    // Valid push from host A at epoch 1
    const okPush = await fetch(`${h.baseUrl}/v1/super/snapshot`, {
      method: 'POST',
      headers: {
        authorization: `Bearer ${devA.token}`,
        'content-type': 'application/gzip',
        'x-super-epoch': '1',
      },
      body: payload,
    })
    expect(okPush.status).toBe(200)
    const pushed = (await okPush.json()) as SuperSnapshotPushResponse
    expect(pushed.epoch).toBe(1)
    expect(pushed.revision).toBe(1)

    // Client B can pull latest snapshot
    const pull = await fetch(`${h.baseUrl}/v1/super/snapshot`, {
      headers: { authorization: `Bearer ${devB.token}` },
    })
    expect(pull.status).toBe(200)
    expect(pull.headers.get('x-super-epoch')).toBe('1')
    expect(pull.headers.get('x-super-revision')).toBe('1')
    expect(pull.headers.get('x-super-host-device-id')).toBe(devA.deviceId)
    const pulledBytes = Buffer.from(await pull.arrayBuffer())
    expect(pulledBytes.equals(payload)).toBe(true)

    // Switch host -> new epoch must NOT expose previous epoch's snapshotRevision
    const sw = await fetch(`${h.baseUrl}/v1/super/host`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${devA.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ targetDeviceId: devB.deviceId, expectedEpoch: 1 }),
    })
    expect(sw.status).toBe(200)
    const swBody = (await sw.json()) as SuperHostResponse
    expect(swBody.superHost?.epoch).toBe(2)
    expect(swBody.superHost?.snapshotRevision).toBeUndefined()
  })

  it('auto-fails over only to online eligible device on revoke and restores idempotent delete', async () => {
    const h = await startHarness()
    const devA = await enrollDevice(h, 'Phone A', 'android')
    const devOffline = await enrollDevice(h, 'Offline B', 'desktop')
    const devLegacy = await enrollDevice(h, 'ReadOnly C', 'desktop')
    const devD = await enrollDevice(h, 'Phone D', 'android')

    await connectWs(h, devA)
    await connectWs(h, devLegacy, ['remote-bot'])
    const { client: wsD } = await connectWs(h, devD)

    const del = await fetch(`${h.baseUrl}/v1/devices/${devA.deviceId}`, {
      method: 'DELETE',
      headers: { authorization: `Bearer ${devD.token}` },
    })
    expect(del.status).toBe(200)

    // Idempotent repeat DELETE returns 200
    const delRepeat = await fetch(`${h.baseUrl}/v1/devices/${devA.deviceId}`, {
      method: 'DELETE',
      headers: { authorization: `Bearer ${devD.token}` },
    })
    expect(delRepeat.status).toBe(200)

    // Skips offline B and read-only C -> picks online eligible D
    const notifD = await wsD.nextFrame((f) => f.type === 'super_host_changed')
    expect(notifD.type === 'super_host_changed' && notifD.superHost?.deviceId).toBe(devD.deviceId)
    expect(notifD.type === 'super_host_changed' && notifD.superHost?.epoch).toBe(2)
    expect(notifD.type === 'super_host_changed' && notifD.reason).toBe('failover_revoke')

    // Revoking last eligible online device sets superHost to null
    const delD = await fetch(`${h.baseUrl}/v1/devices/${devD.deviceId}`, {
      method: 'DELETE',
      headers: { authorization: `Bearer ${devOffline.token}` },
    })
    expect(delD.status).toBe(200)
    const afterHost = (await (
      await fetch(`${h.baseUrl}/v1/super/host`, { headers: { authorization: `Bearer ${devOffline.token}` } })
    ).json()) as SuperHostResponse
    expect(afterHost.superHost).toBeNull()
  })

  it('routes super.subscribe persistent streaming route and forwards super_event frames', async () => {
    const h = await startHarness()
    const devA = await enrollDevice(h, 'Phone A', 'android')
    const devB = await enrollDevice(h, 'Desktop B', 'desktop')

    const { client: wsA } = await connectWs(h, devA)
    const { client: wsB } = await connectWs(h, devB)

    wsB.ws.send(
      encodeFrame({
        type: 'route',
        id: 'rt-super-sub',
        to: devA.deviceId,
        method: 'super.subscribe',
        params: { afterSeq: 0, expectedEpoch: 1 },
      }),
    )

    const inbound = await wsA.nextFrame((f) => f.type === 'route')
    expect(inbound.type === 'route' && inbound.method).toBe('super.subscribe')

    wsA.ws.send(
      encodeFrame({
        type: 'route_ok',
        id: 'rt-super-sub',
        result: { seq: 1, epoch: 1 },
      }),
    )
    const ok = await wsB.nextFrame((f) => f.type === 'route_ok')
    expect(ok.type === 'route_ok' && ok.id).toBe('rt-super-sub')

    wsA.ws.send(
      encodeFrame({
        type: 'route_event',
        id: 'rt-super-sub',
        seq: 2,
        event: { type: 'super_event', kind: 'thread_state', payload: { busy: true } },
      }),
    )
    const ev = await wsB.nextFrame((f) => f.type === 'route_event')
    expect(ev.type === 'route_event' && ev.event.type === 'super_event' && ev.event.kind).toBe('thread_state')
  })

  it('syncs user profile via GET/PUT /v1/profile with LWW, hello_ok.profile, and profile_changed broadcast', async () => {
    const h = await startHarness()
    const devA = await enrollDevice(h, 'Phone A', 'android')
    const devB = await enrollDevice(h, 'Desktop B', 'desktop')

    const initialGet = await fetch(`${h.baseUrl}/v1/profile`, {
      headers: { authorization: `Bearer ${devA.token}` },
    })
    expect(initialGet.status).toBe(200)
    expect(await initialGet.json()).toEqual({ profile: null })

    const { client: wsB } = await connectWs(h, devB)

    const avatar = 'data:image/jpeg;base64,/9j/4AAQ'
    const putNew = await fetch(`${h.baseUrl}/v1/profile`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${devA.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ nickname: 'SoraUser', avatarDataUrl: avatar, updatedAt: 2000 }),
    })
    expect(putNew.status).toBe(200)
    const putBody = (await putNew.json()) as { profile: { nickname: string; avatarDataUrl: string | null; updatedAt: number } }
    expect(putBody.profile).toEqual({ nickname: 'SoraUser', avatarDataUrl: avatar, updatedAt: 2000 })

    const notif = await wsB.nextFrame((f) => f.type === 'profile_changed')
    expect(notif).toMatchObject({ type: 'profile_changed', profile: { nickname: 'SoraUser', avatarDataUrl: avatar, updatedAt: 2000 } })

    // Stale updatedAt must NOT overwrite newer profile (LWW)
    const putStale = await fetch(`${h.baseUrl}/v1/profile`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${devB.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ nickname: 'StaleName', updatedAt: 1500 }),
    })
    expect(putStale.status).toBe(200)
    const staleBody = (await putStale.json()) as { profile: { nickname: string; updatedAt: number } }
    expect(staleBody.profile.nickname).toBe('SoraUser')
    expect(staleBody.profile.updatedAt).toBe(2000)

    // Fresh WS connection receives current profile in hello_ok
    const { helloOk } = await connectWs(h, devA)
    expect(helloOk.profile).toEqual({ nickname: 'SoraUser', avatarDataUrl: avatar, updatedAt: 2000 })

    // Reject empty nickname and image/svg+xml
    const badNick = await fetch(`${h.baseUrl}/v1/profile`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${devA.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ nickname: '   ' }),
    })
    expect(badNick.status).toBe(400)

    const badSvg = await fetch(`${h.baseUrl}/v1/profile`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${devA.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ avatarDataUrl: 'data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=' }),
    })
    expect(badSvg.status).toBe(400)
  })

  it('keeps super_host epoch monotonic even after failover leaves no online host', async () => {
    const h = await startHarness()
    const devA = await enrollDevice(h, 'Phone A', 'android', 'mono-inst-a')
    const { helloOk } = await connectWs(h, devA)
    expect(helloOk.superHost?.epoch).toBe(1)

    const devB = await enrollDevice(h, 'Phone B', 'android', 'mono-inst-b')
    await fetch(`${h.baseUrl}/v1/devices/${devA.deviceId}`, {
      method: 'DELETE',
      headers: { authorization: `Bearer ${devB.token}` },
    })
    expect(h.store.superHost()).toBeNull()

    // Stale expectedEpoch 1 must conflict even when superHost is currently null
    await connectWs(h, devB)
    const stalePut = await fetch(`${h.baseUrl}/v1/super/host`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${devB.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ targetDeviceId: devB.deviceId, expectedEpoch: 1 }),
    })
    expect(stalePut.status).toBe(409)

    // devB connecting with super-host got epoch 3 (> 2 when devA revoked)
    const hostAfter = (await (
      await fetch(`${h.baseUrl}/v1/super/host`, { headers: { authorization: `Bearer ${devB.token}` } })
    ).json()) as SuperHostResponse
    expect(hostAfter.superHost?.deviceId).toBe(devB.deviceId)
    expect(hostAfter.superHost?.epoch).toBeGreaterThanOrEqual(3)
  })

  it('fails over or clears super host when current host drops super-host capability on re-hello', async () => {
    const h = await startHarness()
    const devA = await enrollDevice(h, 'Phone A', 'android', 'cap-drop-a')
    const devB = await enrollDevice(h, 'Desktop B', 'desktop', 'cap-drop-b')

    const { client: wsA, helloOk: helloA } = await connectWs(h, devA, [...RELAY_CAPABILITIES])
    expect(helloA.superHost?.deviceId).toBe(devA.deviceId)
    const { client: wsB } = await connectWs(h, devB, [...RELAY_CAPABILITIES])

    // devA reconnects/re-hellos without 'super-host': must fail over to online devB
    const wsA2 = await connectWs(h, devA, ['remote-bot'])
    expect(wsA2.helloOk.superHost?.deviceId).toBe(devB.deviceId)
    expect(wsA2.helloOk.superHost?.epoch).toBe(helloA.superHost!.epoch + 1)
    const failoverBroadcast = await wsB.nextFrame((f) => f.type === 'super_host_changed')
    expect(failoverBroadcast.type === 'super_host_changed' && failoverBroadcast.superHost?.deviceId).toBe(devB.deviceId)

    // devB then drops 'super-host' with no other eligible host online: superHost becomes null
    const wsB2 = await connectWs(h, devB, ['remote-bot'])
    expect(wsB2.helloOk.superHost).toBeNull()
    const clearedBroadcast = await wsA2.client.nextFrame(
      (f) => f.type === 'super_host_changed' && f.superHost === null,
    )
    expect(clearedBroadcast.type === 'super_host_changed' && clearedBroadcast.superHost).toBeNull()
    void wsA
  })
})
