---
title: Wire Protocol
description: The @sora/protocol frames, route methods, bot events, Memory v3 HTTP endpoints, limits, and versioning used between Sora clients and the self-hosted Relay.
outline: deep
---

# Wire Protocol

`@sora/protocol` (`packages/protocol`, version `0.1.4`) is the single definition of how Sora devices, the Desktop client, and the self-hosted Relay talk to each other. The package holds frame types, runtime validators, route-method validation, Memory v3 sync schemas, HTTP DTOs, and shared JSON vectors. The Kotlin clients mirror the same shapes in `core/relay/src/jvmCommonMain/.../RelayFrames.kt`.

## Transport and handshake

- **WebSocket over TLS** at `/v1/ws` (default `wss://<relay-host>:8443/v1/ws`). Every message is a JSON object in a text frame; the relay does not batch multiple frames per message.
- **HTTP over TLS** for pairing, device management, and Memory v3 sync. Plain HTTP is only used in local development.
- The client authenticates the WebSocket upgrade with `Authorization: Bearer <device-token>`.
- First frame from the client is `hello` (`protocolVersion: 2`); the Relay answers `hello_ok`. A version mismatch or an unauthorized token closes the connection. The client gives the handshake a bounded timeout and reconnects with backoff.
- TLS identity is pinned: the Relay advertises its CA at `GET /v1/ca`, and pairing links carry the CA SHA-256 fingerprint as `#fp=...`. Clients pin that CA instead of trusting the system store alone.

Values fixed by the schema:

| Constant | Value |
|---|---|
| `PROTOCOL_VERSION` | `2` |
| `RELAY_CAPABILITIES` count | 17 (`remote-bot`, `groups-v1`, `device-fs`, `remote-terminal`, `mesh-v2`, `memory-v3`, …) |
| Memory access scopes | `PERSONAL`, `WORK_ONLY`, `OFF` |
| Route methods | 89 |
| Error codes | 14 |

::: tip Naming history — legacy wire names
The wire keeps names from the removed tool-permission dialog era: the `bot.approval` route, the `bot-approval` capability, the `approval_request` event, the `approval_changed` sync kind, and the `pendingApprovals` sync field. The dialog was removed from the product; these names now only carry a Bot's pending questions (`questions[]`) and the reply to them. Read them by behaviour, not by name.
:::

## Frame types

### Client → Relay

| Type | Purpose | Key fields |
|---|---|---|
| `hello` | Register a device | `protocolVersion`, `deviceId`, `platform` (`android`/`desktop`/`cli`/`unknown`), `appVersion`, `bots[]`, `capabilities[]` |
| `route` | Send a method call to another device | `id`, `to`, `method`, `params` |
| `route_ok` | Successful response to an inbound route | `id`, `result` |
| `route_error` | Failed response to an inbound route | `id`, `code`, `message` |
| `route_event` | Streaming event for an inbound route | `id`, `seq`, `event` |
| `sync_event` | Coarse change notification | `kind`, `botId`, `sessionId?`, `busy?`, pending-question count (see naming history), `ts` |
| `ping` | Keepalive | — |

### Relay → Client

| Type | Purpose | Key fields |
|---|---|---|
| `hello_ok` | Accepted device + account snapshot | `accountId`, `devices[]`, `memoryVersion`, `capabilities[]?`, `superHost?`, `profile?` |
| `presence` | A device came online/offline or changed bots | `deviceId`, `online`, `lastSeen`, `bots?`, `capabilities?` |
| `device_removed` | A device was revoked or replaced | `deviceId`, `reason` (`revoked` / `replaced`), `replacedByDeviceId?` |
| `route` | Inbound route from another device | adds `from` to the client route shape |
| `route_ok` / `route_error` / `route_event` | Responses and streamed events | as above |
| `sync_event` | Change notification from another device | `deviceId` required |
| `memory_changed` | Memory graph version changed | `version` |
| `groups_changed` | Group list or membership changed | `groups[]` |
| `group_message_changed` | Group message updated or added | `groupId`, `message` |
| `group_reply_changed` | Group bot reply updated | `groupId`, `reply` |
| `super_host_changed` | Sora host owner changed | `superHost`, `reason` (`init` / `switch` / `failover_revoke`) |
| `profile_changed` | Account profile updated | `profile` |
| `pong` | Keepalive reply | — |

`encodeFrame` / `decodeFrameLine` provide the newline-delimited JSON form used by the shared vectors and tests; live WebSocket traffic carries one parsed JSON object per message.

## Route methods

A route is addressed to a device (`to`), validated against a fixed method list, and forwarded only if the target device is online. Responses and streamed events match the route `id`. A pending route is dropped after 30 minutes without activity and never lives longer than two hours (an accepted persistent subscription is exempt while both peers stay connected); a result larger than 4 MiB is rejected with `payload_too_large` without dropping the connection.

| Family | Count | Examples |
|---|---|---|
| `bot.*` | 32 | `bot.prompt`, `bot.dispatch`, `bot.steer`, `bot.follow_up`, `bot.abort`, `bot.state`, `bot.resume`, `bot.history`, `bot.archive_reset`, `bot.archives`, `bot.rewind`, `bot.set_model`, `bot.capabilities.set`, `bot.timers.*` |
| `group.*` | 4 | `group.prompt` (broadcast or targeted, `queue` / `steer`), `group.stop`, `group.queue.cancel`, `group.queue.promote` |
| `file.*` | 8 | `file.list`, `file.stat`, `file.read_chunk`, `file.write_chunk`, `file.write_cancel`, `file.mkdir`, `file.rename`, `file.delete` |
| `fs.*` | 9 | `fs.roots`, `fs.list`, `fs.stat`, `fs.read_chunk`, `fs.write_chunk`, `fs.write_cancel`, `fs.mkdir`, `fs.rename`, `fs.delete` |
| `artifact.*` | 1 | `artifact.read_chunk` |
| `super.*` | 28 | `super.prompt`, `super.state`, `super.subscribe`, `super.settings.set`, `super.question`, `super.prepare_handover`, `super.cancel_handover`, `super.bot.inspect`, `super.timers.*`, `super.settings.*` |
| `terminal.*` | 7 | `terminal.list`, `terminal.open`, `terminal.subscribe`, `terminal.unsubscribe`, `terminal.input`, `terminal.resize`, `terminal.close` |

Validation is method-aware, not generic. Examples:

- `bot.prompt` requires `provider` and `modelId` together; images are validated by magic bytes (JPEG/PNG/WebP/GIF), at most 4 per call and with a bounded total payload.
- `bot.instructions.set` and `super.instructions.set` cap content at 64 KiB.
- File and artifact chunks cap at 256 KiB per chunk and 50 MiB per transfer; `file.*` rejects escapes, and `fs.*` enforces optional `scopeRoot` confinement plus protected system/home roots.
- `super.*` mutable calls accept an optional `expectedEpoch` to reject writes from a stale Sora host, and `super.cancel_handover` restores a paused host if switching aborts.
- `group.prompt` takes `groupId`, `groupMessageId`, an optional `attempt` and `mode`; the text budget is 64 000 characters, images follow the same magic-byte rules as `bot.prompt`.
- `bot.dispatch` requires `dispatchId` and caps the text at 32 KiB; the dispatch id is the idempotency key for `bot.state` reconciliation after a reconnect.
- `terminal.open`/`terminal.resize` bound `cols` and `rows` to 1–500, `terminal.input` accepts at most 64 KiB per call, and `terminal.open`'s `cwd` must be an absolute device path.

## Bot events

Streamed work inside a route is carried as `BotEvent` in `route_event.event`:

| Category | Event types |
|---|---|
| Lifecycle | `agent_start`, `agent_end`, `agent_settled`, `error` |
| Text/reasoning | `message_update` (`text_delta` / `reasoning_delta`) |
| Tools | `tool_call`, `tool_result` |
| Interaction | pending question (carries `questions[]`, legacy event name in the naming history above), `user_message`, `queue_update` |
| Plugins | `plugin_custom_message` |
| Maintenance | `compaction_start` / `compaction_end`, `retry_start` / `retry_end` |
| Sora | `super_event` (`kind` ≤ 64 chars) |
| Dispatch | `dispatch_event` (`dispatchId`, `kind` = status / completed / failed / aborted) |
| Terminal | `terminal_event` (`terminalId`, `kind` = `chunk` / `exit`, `data`, `exitCode`) |

## Sync events

`sync_event.kind` is one of `sessions_changed`, `bot_activity`, `model_changed`, `capabilities_changed`, `super_changed`, plus a pending-question counter kind (legacy name in the naming history above). Sync events are rate-limited per connection window; they tell peers to refresh state, not to replicate it.

## Error codes

`route_error.code` and HTTP `ApiErrorBody.code` share one enum:

```text
unauthorized · protocol_mismatch · device_offline · bot_not_found · session_not_found
memory_conflict · rate_limited · bad_request · not_found · permission_denied
already_exists · payload_too_large · conflict · internal
```

## Memory v3 HTTP endpoints

Memory sync is HTTP on the same TLS origin, authenticated with the device bearer token. Expectations are mergeable records, not full documents.

| Method | Path | Request | Response | Notes |
|---|---|---|---|---|
| `POST` | `/v3/memory/push` | `MemoryV3PushRequest`: `ops[]` (`block` / `entity` / `event` / `relation` / `proposal`) + optional `consolidationCompletedAt` | `serverSeq`, `appliedCount`, `skippedCount`, `lastConsolidationAt`, `rejected[]` | Max 200 ops per batch, 4 MiB body; idempotent by `opId`; failed ops are reported, not silently dropped |
| `GET` | `/v3/memory/pull?since=<seq>&limit=<n>` | — | `serverSeq`, `hasMore`, `nextSince`, `entries[]` | Default limit 200, max 500; entries carry their `kind`, `deviceId`, and typed record |
| `POST` | `/v3/memory/consolidation-lease` | optional `ttlMs`, `minIntervalMs` | `acquired`, `leaseId?`, `holderDeviceId?`, `expiresAt`, `lastConsolidationAt`, `serverSeq` | TTL 30 s – 30 min (default 10 min); prevents two devices consolidating the same memory at once |
| `DELETE` | `/v3/memory/consolidation-lease?leaseId=<id>` | — | `released` | Only the holder can release |

Record kinds are `block`, `entity`, `event`, `relation`, and `proposal`. Every replicated record carries `id`, `revision`, `updatedAt`, `deletedAt`, and `updatedByDeviceId`; the Relay merges last-writer-wins per record and rejects malformed ops. Limits are per-field (for example block content 32 KiB, event content 8 KiB, summaries 2 KiB, IDs 128 chars).

## Relay HTTP endpoints

| Method | Path | Auth | Purpose |
|---|---|---|---|
| `GET` | `/v1/health` | none | Version, protocol version, CA fingerprint, capabilities |
| `GET` | `/v1/ca` | none | CA PEM used for pinning |
| `POST` | `/v1/pair/enroll` | login secret or pair code | Device enrollment (`installId` replaces any prior device from the same installation) |
| `POST` | `/v1/pair/code` | device token | Short-lived pairing code (10 min TTL) for another device |
| `GET` | `/v1/devices` | device token | Device list with presence and bots |
| `PATCH`/`DELETE` | `/v1/devices/:id` | device token | Rename or revoke a device (broadcasts `device_removed`) |
| `GET`/`PUT` | `/v1/profile` | device token | Account profile |
| `GET`/`POST`/`PUT`/`DELETE` | `/v1/groups*` | device token | Shared group CRUD, member invite/kick, and message/reply sync |
| `GET`/`PUT` | `/v1/super/host` | device token | Current Sora host owner (monotonic epoch) |
| `POST`/`GET` | `/v1/super/snapshot` | device token | Push/read the Sora handover snapshot (8 MiB limit) |

Body limits: 64 KiB for normal JSON, 4 MiB for memory push, 8 MiB for Sora snapshots; enrollment bodies time out after 15 s and failed enrollment is rate-limited (10 failures per 15 min window by default).

## Limits and constraints

| Constraint | Value |
|---|---|
| WebSocket payload | 8 MiB |
| Route result | 4 MiB (`payload_too_large` on overflow) |
| Route lifetime | 2 hours max, 30 minutes without activity |
| Pending sockets / routes | 256 / 2048 global, 8 pending and 64 active routes per device |
| Resumable routes per device | 12 |
| Sync events | 30 per connection window |
| File chunk / transfer | 256 KiB / 50 MiB |
| Image attachments | 4 per call, bounded per-image and total base64 size |
| Terminal input | 64 KiB per call |
| Identity lengths | identifiers 128 chars, bot names 128, avatars 64 KiB base64 |

## Versioning and compatibility

- `PROTOCOL_VERSION` is an integer bumped only for breaking frame changes. A `hello` with a different version is rejected with `protocol_mismatch`.
- Within one protocol version, changes are additive: new optional frame fields, new route methods, new event types, new error codes. Unknown route methods are rejected explicitly (`UnknownRouteMethodError`), never silently ignored.
- Capabilities (`RELAY_CAPABILITIES`, `hello.capabilities`, `hello_ok.capabilities`) let peers discover features instead of branching on versions.
- `memoryVersion` in `hello_ok` and `memory_changed` gives a cheap "did memory change" signal before pulling.
- Plugin compatibility is a separate axis: `.ddp` plugins use plugin `apiLevel` (currently 7) and `minHostVersion`, not the wire protocol version.

## Test vectors

`packages/protocol/vectors/` contains canonical frames parsed by the TypeScript test suite and mirrored by Kotlin tests:

| Vector | Covers |
|---|---|
| `client-hello.json` | Device registration with bots and capabilities |
| `client-route.json` | A `bot.prompt` route to another device |
| `server-hello-ok.json` | Account snapshot with two devices and memory version |
| `server-presence.json` | Device presence update |
| `server-route-event.json` | A streamed `message_update` event |

Run `pnpm test` in the repository root to validate vectors and validators together.
