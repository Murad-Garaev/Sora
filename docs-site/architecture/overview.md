---
title: Architecture Overview
description: How the Sora monorepo is organized — Android app, Desktop client, JVM Host, self-hosted Relay, shared KMP core, protocol package, and plugin platform.
outline: deep
---

# Architecture Overview

Sora is a local-first personal AI agent with several surfaces that share one runtime. The Android app and the Desktop client run the same Kotlin Multiplatform agent core, so Bots, sessions, Memory v3, and timers behave identically on a phone and on a workstation. A self-hosted Relay connects devices, and every capability beyond the core ships as a signed plugin.

## From Bot to Sora

A Bot's session is executed by the assistant you picked, inside that Bot's workspace and tool policy. Sora is a separate coordinator conversation: it dispatches work, follows progress, and collects results. Every dispatched Bot runs in its own single session, on its own device or on a paired one. The split between coordinating and executing follows the DeepSeek Super-agent design — see the [DeepSeek prototype notes](https://github.com/deepseek-ai/dsh-superagent-prototype/blob/main/docs/000-philosophy.md) — applied here to a personal assistant and personal devices.

```mermaid
flowchart LR
    subgraph Mobile["Android · apps/android"]
        APP[":app · Compose client"]
        SHELL[":shell · Alpine proot / Root"]
        PAPI[":plugin-api · SDK 2.0.2"]
        DESIGN[":design · 1.1.0"]
    end

    subgraph Desktop["Desktop · apps/desktop + apps/web"]
        ELECTRON["Electron shell"]
        WEB["React 19 workbench"]
    end

    subgraph JVM["JVM Host · apps/host"]
        HOST["Ktor + SSE + sora CLI"]
    end

    subgraph Core["Shared KMP core"]
        RUNTIME["core/runtime · agent loop, sessions, Memory v3"]
        API["core/runtime-api · contracts"]
        RELAYC["core/relay · CA-pinned client"]
    end

    subgraph Server["Self-hosted Relay · apps/relay"]
        RELAY["Node 24 HTTPS/WSS"]
        DB[("SQLite · relay.db")]
    end

    subgraph Wire["Protocol"]
        PROTO["@sora/protocol · frames + vectors"]
    end

    APP --> RUNTIME
    APP --> RELAYC
    APP --> SHELL
    APP --> PAPI
    APP --> DESIGN
    HOST --> RUNTIME
    HOST --> RELAYC
    RUNTIME --> API
    RELAYC --> RUNTIME
    WEB --> HOST
    ELECTRON --> WEB
    ELECTRON --> HOST
    RELAYC <-->|"WSS / HTTPS · CA pinning"| RELAY
    RELAY --- DB
    RELAY --- PROTO
    RELAYC --- PROTO
```

## Repository layout

| Path | Stack | Responsibility |
|---|---|---|
| `core/runtime-api/` | Kotlin JVM | Contracts only: session and run types, tool catalog, memory scopes, jobs, goals, groups, Sora dispatch records and timers |
| `core/runtime/` | Kotlin Multiplatform (`JvmCommon` + `Android`) | Agent loop, JSONL session engine, Memory v3 SQLite/FTS5, skills, MCP, jobs, timers, compaction, Sora dispatch and group runtime |
| `core/relay/` | Kotlin Multiplatform | Relay WebSocket/HTTP client, memory sync, remote dispatch, group coordination, device files, remote terminal, Sora host handover |
| `apps/android/` | Kotlin · Compose · Gradle | Android client (`:app`), shell (`:shell`), design system (`:design`), plugin SDK (`:plugin-api`) |
| `apps/host/` | Kotlin JVM · Ktor · Clikt | Local HTTP/SSE daemon and `sora` CLI; bridges the Desktop browser and exposes the workspace API |
| `apps/web/` | React 19 · TypeScript · Vite | UI workbench used by the Desktop client and a browser |
| `apps/desktop/` | Electron · TypeScript · esbuild | Native window shell, tray, `sora://` deep links, sidecar lifecycle, embedded browser host |
| `apps/relay/` | Node 24 · TypeScript | Self-hosted HTTPS/WSS service: pairing, presence, routing, Memory v3 sync |
| `packages/protocol/` | TypeScript | Canonical frames, validators, Memory v3 schemas, JSON vectors (`@sora/protocol`) |
| `plugins/` | Kotlin · `.ddp` | Official modules, third-party template, and E2E sample |
| `docs/` · `docs-site/` | Markdown · VitePress | Repository docs and the bilingual public documentation site |

## Module boundaries

The Gradle graph is enforced at build time by `:verifyModuleBoundaries` and `:verifyPackageBoundaries`:

```mermaid
flowchart TD
    APP[":apps:android:app"]
    HOST[":apps:host"]
    SHELL[":apps:android:shell"]
    PAPI[":apps:android:plugin-api"]
    DESIGN[":apps:android:design"]
    RLYC[":core:relay"]
    RTM[":core:runtime"]
    RAPI[":core:runtime-api"]

    APP --> RLYC
    APP --> RTM
    APP --> RAPI
    APP --> SHELL
    APP --> DESIGN
    APP --> PAPI
    HOST --> RLYC
    HOST --> RTM
    HOST --> RAPI
    RLYC --> RTM
    RLYC --> RAPI
    RTM --> RAPI
    PAPI --> DESIGN
```

- `core/runtime-api` depends on nothing but Kotlin and serialization. It is the contract seam used by both hosts and by plugins.
- `core/runtime` owns state and execution; it must not depend on Android or Ktor. Android-specific pieces live in `androidMain`, JVM pieces in `jvmMain`.
- `core/relay` provides the Relay client and remote gateways. The Android app and the JVM Host open Relay connections on behalf of their devices.
- `apps/host` is one JVM process: Ktor server, CLI, background jobs, and the Desktop browser bridge. The Web UI has no direct filesystem or process access; it talks HTTP/SSE to the Host.
- The TypeScript workspace has its own boundaries: `@sora/protocol` has no runtime dependencies and is imported by `@sora/relay`; `@sora/web` and `@sora/desktop` communicate with the JVM Host, never with the Relay directly.

## Shared Kotlin core

`core/runtime-api` defines the vocabulary every host shares: `RuntimeTypes` (sessions, runs, workspaces, dispatch results, messages), `SuperTypes` (`BotBlueprint`, `BotDispatchRecord`, `SuperRuntimeSettings`), `GroupModels` (`ProjectGroup`, `GroupMessage`, `GroupReply`), `QuestionContracts`, `MemoryContracts`, `JobContracts`, `GoalContracts`, `BaseToolCatalog`, `ToolPayloads`, `ModelConfig`, and provider defaults.

`core/runtime` implements the engine:

- **Agent loop** — built on the Sora Kotlin SDK (`pi-ai`, `pi-agent`, `pi-coding-agent`, `pi-mcp`). `SessionEngine` and `PiSessionEngine` turn model responses and tool calls into session events.
- **JSONL sessions** — `SessionJsonlHistoryOps`, `SessionCatalog`, `SessionIndex`, and `SessionMetaStore`. Session JSONL files under `~/.sora` are the single source of truth; lists, pins, archives, and unread counts are projections.
- **Memory v3** — `MemoryDatabase` (SQLite WAL + FTS5), `MemoryBlockStorage`, `MemoryGraphStorage`, `MemoryRetriever`, `MemoryContextRenderer`, `MemoryAgentService`, and `MemorySyncStorage`. Four budgets, proposals, audit history, consolidation leases, and incremental sync cursors.
- **Coordination** — `SuperOrchestrator`, `BotDispatchTracker`, `SuperThreadEngine`, and `RemoteBotDispatchClient` dispatch tasks directly to single-session local or remote bots.
- **Execution plumbing** — `JobRegistry`, `TimerService`/`TimerCron`, `RuntimeMcp`/`McpServices`, `SkillCatalog`, and compaction live here so every surface gets the same semantics.
- **Host environments** — `HostEnvironmentProvider` and `DynamicHostAccess` resolve the execution tier (`LOCAL`, `ADB`, `ROOT`) and the matching file system and shell executor for each tool call instead of caching a snapshot at session creation.

`core/relay` adds `RelayClient`, `RelaySocket` (WSS with CA pinning and per-device tokens), `RelayController`, `RelayMemorySync`, `GroupCoordinator`, `RemoteBotDispatchClient`, `RemoteTerminalHandler`/`RemoteTerminalClient`, `RelayFederatedTimerGateway`, and the device file gateway. `RelayFrames.kt` mirrors the TypeScript protocol shapes for the Kotlin side.

## Android app modules

`:apps:android:app` is the Compose client, application id `io.github.sadami3066.sora`, `minSdk` 29, `compileSdk`/`targetSdk` 36. Its packages map to surfaces rather than layers:

| Package | Surface |
|---|---|
| `conversation/`, `ui/chat/` | Sessions, streaming turns, tool cards, queue and steering |
| `floating/` | Nebula Aura overlay and floating bubble |
| `ui/superagent/` | Sora coordinator and task dispatch monitor |
| `screen/`, `vscreen/` | Screen capture/control and the background virtual display |
| `adb/` | Wireless-debugging shell daemon client with HMAC-SHA256 challenge-response |
| `plugin/` | Plugin loading, API-level checks, `.ddp` install and lifecycle |
| `market/` | Signed registry parsing, catalog, install/update |
| `arrange/`, `voice/`, `theme/`, `service/` | Mini-apps, voice, design tokens, foreground services |

The sibling modules are shared with the published SDK:

- `:shell` — bundled Alpine Linux in user space through `proot`, with `LinuxEnvironment`, `PRootExecutor`, and Root chroot support. `LOCAL` mode runs here; `ADB` routes through the shell daemon; `ROOT` uses a native root shell. Mode selection has explicit fallbacks (`ADB_UNAVAILABLE`, `ROOT_UNAVAILABLE`) so a tool never claims a privilege it does not have.
- `:design` — typography, light/dark tokens, icons, and components, published as `design 1.1.0`.
- `:plugin-api` — the binary-stable host-to-plugin ABI (API level 7, host UI API level 3), published as `plugin-api 2.0.2`.

## Desktop stack

The Desktop client is three processes:

1. **Electron shell (`apps/desktop`)** — window state, tray, `sora://` deep links, auto-start, crash logging, auto-update checks, and the `EmbeddedBrowserManager` (`WebContentsView` tabs, persistent/ephemeral partitions, element picker, CDP gate). The renderer is isolated (`contextIsolation: true`, `nodeIntegration: false`, `sandbox: true`) and served with a strict CSP.
2. **React workbench (`apps/web`)** — React 19 + Vite. It renders chat, previews, per-Bot workbench panels (files, terminal, browser), management pages, and built-in browser controls from the Host API.
3. **JVM Host sidecar (`apps/host`)** — Ktor CIO server on loopback plus the `sora` CLI. The Electron main process starts it (`host-manager.ts`), waits for `/api/v1/health`, and passes the Bearer token from `~/.sora/cache/serve.lock`.

Communication is HTTP + SSE on `127.0.0.1`: REST under `/api/v1/*` for state and actions, and the `/api/v1/events` stream for turns, tool calls, and run state. SSE connections authenticate with single-use tickets issued by `/api/v1/auth/sse-ticket`. Desktop browser tools are requested over a local endpoint implemented by Electron, so the agent never receives raw CDP access.

## Self-hosted Relay

`apps/relay` is a small Node.js 24 service with no model or tool execution:

- **HTTP** — `/v1/health`, `/v1/ca`, pairing (`/v1/pair/enroll`, `/v1/pair/code`), devices, profile, and the `super` host/snapshot records. Memory v3 uses `/v3/memory/push`, `/v3/memory/pull`, and `/v3/memory/consolidation-lease`.
- **WebSocket** — `hello`/`hello_ok`, `presence`, routed frames, sync events, heartbeat, and capability negotiation. Payloads are bounded (8 MiB frames, 4 MiB route results).
- **Storage** — `node:sqlite` `relay.db`: accounts, hashed device tokens, pair codes, the memory graph, sequence counters, and leases.
- **Security** — HTTPS/WSS only, CA fingerprint advertised so clients can pin it, revocable per-device bearer tokens, rate-limited enrollment, and bounded request bodies.

Configuration is entirely `SORA_*` environment variables (`SORA_PORT`, `SORA_DATA_DIR`, `SORA_CERT`, `SORA_KEY`, `SORA_CA`, `SORA_PUBLIC_ORIGIN`, `SORA_LAN_ORIGIN`). See [Self-Hosting Relay](/guide/self-hosting-relay).

## Protocol package

`@sora/protocol` `0.1.4` is the canonical wire definition: client/server frame types and validators (`frames.ts`), Memory v3 sync schemas (`memory.ts`), HTTP DTOs (`http.ts`), and shared JSON vectors under `vectors/`. The Relay and both Kotlin clients validate against the same shapes, and the vector files are used by both TypeScript and Kotlin tests. Details are on the [Wire Protocol](/architecture/protocol) page.

## Plugin platform

A plugin is an Android Kotlin module that is never compiled into the app. It is compiled against `plugin-api` + `design`, packaged into a signed `.ddp` archive, and loaded in the host process after verification:

- `assets/plugin.json` declares `id`, `version`, `apiLevel`, `minHostVersion`, capabilities, permissions, components, and the entry class.
- `META-INF/plugin-signature.json` carries an Ed25519 signature over a canonical entry digest; the publisher identity is the signing key's `keyId`.
- The host verifies the signature and recomputes the `keyId` before install, pins the publisher on first install, re-checks the package hash before each load, and requires the same key for updates.
- Plugins contribute tools, skills, prompt sections, hooks, and Compose UI. They run with the host UID and app permissions — signatures prove integrity and publisher continuity, not sandboxing.

Official plugins live in `plugins/official/`, third-party starters in `plugins/template/`, and the E2E fixture in `plugins/sample/`. Distribution goes through the ECDSA-signed Sora-Market registry. Start with [Plugin Overview](/plugins/overview).

## Request lifecycle

A single prompt crosses these boundaries:

```mermaid
sequenceDiagram
    participant UI as "Android UI / Web UI"
    participant Host as "Runtime host (Android app or apps/host)"
    participant Engine as "SessionEngine + Agent loop"
    participant Model as "Provider endpoint"
    participant Tools as "Tool harness"
    participant Store as "JSONL + Memory v3"

    UI->>Host: prompt / steer / stop
    Host->>Engine: run or resume session
    Engine->>Model: messages + system prompt + tool list
    Model-->>Engine: streamed text, reasoning, tool calls
    Engine->>Tools: execute with hooks and guards
    Tools-->>Engine: tool results, artifacts, cards
    Engine->>Store: append JSONL entries, memory writes
    Engine-->>Host: session events (text, tools, questions)
    Host-->>UI: SSE / Compose state
```

- **Sessions** are appended as JSONL first; UI projections read from that log.
- **Tool calls** execute straight away under the Bot's own tool policy; the guard is what the Bot is allowed to use, plus the workspace path rules, not an interactive dialog.
- **Memory** is written asynchronously: per-turn context is rendered from storage, and consolidation runs as its own agent with a cross-device lease.
- **Multi-device** traffic is the same event flow wrapped in Relay frames; remote Bots run directly on the device that owns them, and Sora host handover transfers coordination ownership with a snapshot and a monotonic epoch.

## Invariants worth preserving

- **JSONL authority**: never treat a session index, UI cache, or memory copy as the source of truth.
- **Dynamic environment**: resolve shell mode and filesystem per tool call; fallbacks must be visible to the user and the model.
- **Process steps are not answers**: tool calls stream as execution records; deliverables render as cards or artifacts.
- **Browser safety**: Desktop browser actions respect site policy (`allow` / `ask` / `deny`), pause/take-over state, and never trust an `approved` flag supplied by the model.
- **Sora isolation**: coordinator state (`super/router`) dispatches directly to single-session Bots (`BotDispatchTracker`); handover exports a bounded snapshot (6 MiB gzip in the codec, 8 MiB body at the Relay) and `super.cancel_handover` restores the previous host if switching aborts.
- **Update contract**: unified `vX.Y.Z` app releases promote Android, Desktop, Host, and Relay together under "Latest", with SHA-256 verification on APK updates.

Continue with the [Tool Harness](/architecture/tool-harness), [Wire Protocol](/architecture/protocol), or [Contributing](/architecture/contributing) pages.
