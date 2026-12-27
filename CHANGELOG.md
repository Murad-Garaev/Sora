# Changelog

## 0.1.5

- **SDK `0.8.0` & Built-in Model Catalog**: Upgraded `pi` SDK (`sora-sdk`) to `0.8.0` (`pi-mono v1.11.0`), expanding built-in providers from 42 to 43 (adding `qwen-token-plan-individual-cn` with light/dark icons), syncing preset models (`gpt-6.3-astra`, `claude-opus-5-6`, `gemini-helium`, and updated thinking levels), and updating `THIRD_PARTY_NOTICES.md`.
- **Full-Parity Custom Third-Party Providers & Models**: Unified `ProviderModelDiscovery` into `:core:relay` with safe same-host, no-downgrade redirect handling (max 3 hops) and added duplicate model ID deduplication in `CustomProviderStore` (plus HTTP 400 validation in `ProviderExtensionRoutes`). Upgraded Desktop/Web custom provider & model modals to parity with Android (protocol, custom headers, `authHeader`, structured `compat` controls plus raw JSON preservation, per-model vision/reasoning/thinking levels/context window/max tokens/cost/overrides, and remote `/models` discovery). Enhanced Android with a searchable multi-select discovered-model picker, duplicate ID guards, invalid `compat` JSON preservation, and pending API key persistence on Back.
- **Agent-First Programmatic `sora` CLI & Cross-Device Control**: Rebuilt `:apps:host` CLI over the daemon HTTP/SSE control plane (`DaemonApiClient`, `DaemonTurnRunner`, auto-attach/standalone lifecycle, Relay sync wait, `--json` output, and deterministic exit codes) with local and cross-device coverage across `bot`, `group`, `super`, `fs`, `terminal`/`exec`, `question`, `memory`, `timer`, `provider`, `skill`, `mcp`, `relay`, `config`, and `session` commands. Added concurrent `rpc` request dispatch with domain SSE event forwarding, improved `repl` deferred/inline question prompts, and updated bilingual Desktop/CLI guides.

## 0.1.4

- **Memory v6 & Memory Agent Overhaul**: Upgraded SQLite schema seamlessly from v5 to v6, streamlining default living profile blocks to 5 (`self_profile`, `communication_style`, `preferences_boundaries`, `life_rhythm_health`, `work_study`) and retiring empty `relationships`/`active_threads` blocks with a Relay sync resurrection guard. Refined Memory Agent prompts and 6-tool HOT mode with clean-commit early stop, `patch_block` `max_chars` enforcement, a 30-day dismissed proposal cooldown, hub-node filtering in local graph retrieval, immediate cache invalidation on writes while keeping unchanged `<memory>` blocks byte-identical, and retryable Relay sync push handling.
- **Sora SuperAgent Reliability & Multi-Device Parity**: Added Relay `super-host` capability-drop failover/clear and revoked-device filtering; implemented `abortSuper()` on host demotion, `forceTakeoverWithoutSnapshot()` recovery from `SYNC_FAILED`, 28 MiB inline-image stripping during snapshot export, rich `cards` persistence with `/api/v1/super/cards/{cardId}` lookup, and remote-host model catalog & compaction delegation across Android and PC Web. Expanded Group orchestration with `steer`, `answer`, `dismiss`, member `stop`, enriched `inspect`, structured `isError` responses, grouped-bot exclusion from standalone dispatch, `group:<id>` timers, attachment fail-fast, and heartbeat/timeout protection.
- **Tool Harness & Prompt Engineering**: Migrated `grep` (`LocalQueryTools`) to RE2J (`com.google.re2j:re2j`) to prevent native crashes on ultra-long single lines (such as `session.jsonl`) with explicit error surfacing; decoupled `system_shell` from screen tools so it follows permission levels alongside `bash`; upgraded `pi` SDK to `0.7.2` and hardened `SoraBashTool`, `JobRegistry`, `RepeatToolGuard`, `ToolOutputSpillGuard`, `PresentTool`, `PiSessionEngine`, and `GoalService`; synced `docs/contributing/context/`.
- **Client UX, Smart Mirrors & Modernized Updates**: Added multi-mirror automatic route selection (`DownloadRouteSelector`) for Android Alpine/APK/market downloads and improved Linux `resolv.conf` DNS handling; modernized startup and foreground auto-update checks on Desktop and Android; replaced PC Web's auto-popup selection bar with clean right-click copy/quote actions on the selected text; fixed Android market pagination overlap.

## 0.1.3

- **Sora & Bot Avatar Consistency**: Synced custom Sora avatars (`soraAvatarPresetId`) across Web, Desktop dock/titlebar icons, and Android surfaces (header, chat empty states, drawer, floating bubble, onboarding); updated Bot empty states across PC and Android to display each bot's own avatar instead of Sora's avatar and removed stale `"Message Sora…"` fallbacks.
- **Per-Bot PC Right Sidebar & Remote Terminal**: Isolated right-sidebar state (open panel, active tabs, Files path/drafts, Desktop embedded browser tabs with LRU eviction, and terminal sessions) per bot/group/Super scope; added Relay v2 `remote-terminal` (`terminal.list`/`open`/`subscribe`/`unsubscribe`/`input`/`resize`/`close`) streaming PTY support so PC can open interactive remote terminals on paired devices, while scoping local bot terminals to each bot's working directory.
- **Unified Remote `present` Delivery**: Fixed remote Bot and Super `present` artifact preview/download across Android and PC Host (resolving "File unavailable", PC inline image preview errors, and HTTP 404s) with deterministic lazy re-hydration across active/archived sessions, live passive run propagation, relaxed safe path allowlisting (blocking `.git`/`.ssh`/credential files), and a unified `artifact.read_chunk -> fs.read_chunk -> file.read_chunk` fallback chain.

## 0.1.2

- **Relay Protocol v2 & Stable Device Identity**: Added required persistent `installId` on `/v1/pair/enroll` so leaving and rejoining Relay on the same installation cleanly replaces its previous device record instead of leaving offline duplicate bots. Added Relay-broadcast `device_removed` frames (both online and offline revokes/replacements), nullable monotonic `super_host` epochs, and automatic cleanup of orphaned group memberships, working directory bindings, pending dispatches, and remote sessions.
- **Cross-Device Sync & Safety Hardening**: Enforced fail-closed SHA-256 verification and `scopeRoot` confinement across workspace and device file handlers, protected OS home/system/Sora roots from accidental deletion or rename, symlink-safe recursive deletion, 32 MiB decompressed cap on Super host snapshot import, `super.cancel_handover` with a 30 s fallback resume timer, and atomic `REPLACE_LOCAL` memory resets across all sync tables.
- **Groups, Timers & UI Consistency**: Filtered removed group members out of timer drafts and pruned group timers automatically on member kick or disband; preserved timer metadata across Super host migrations without aborting batches on expired `Once` triggers; cleared stale UI state across Android, Web, and Desktop stores on sign-out or device removal; and refined dark-mode surface elevation and desktop updater platform matching.

## 0.1.1

- **Single-Session Direct Bots**: One continuous direct chat session per bot with archived snapshot inspection (`bot.archives` & `bot.history`).
- **Multi-Device Groups & Team Orchestration**: Cross-device bot groups with `@` mentions, copy/quote/forward, cross-device `present` artifact access, structured lifecycle prompts, and optional Sora team orchestration.
- **Group Scheduled Timers & Unified File Views**: Target-specific group member delivery with last-delivery persistence, custom bot working directories, compact Android floating overlay with live Sora avatar sync, and `Minimal` set as the default theme.

## 0.1.0

Initial release. Sora is one product line at `0.1.0`: the Android app, the Desktop client, the self-hosted Relay, the shared Kotlin Multiplatform runtime, `@sora/protocol`, and the signed `.ddp` plugin platform.

### Platform

- **Android app `0.1.0`** (`io.github.sadami3066.sora`, `versionCode` 100, Android 10+/API 29+): Jetpack Compose assistant with the fluid Nebula Aura overlay, local JSONL sessions, the shared agent runtime, Alpine/`proot` Linux, Wireless ADB and Root system-access tiers, background virtual display, mini-apps, and an in-app updater that verifies the APK against the GitHub asset SHA-256 digest when available.
- **Desktop client `0.1.0`**: Electron shell with the React 19 + Vite workbench and a local JVM `sora` Host sidecar; multi-bot chat, file/code preview and diff editing, integrated terminal, git worktrees and checkpoints, `sora://` deep links, and the Built-in Desktop Browser with live agent control, take-over/resume, and visual element capture.
- **Shared KMP runtime `0.1.0`** (`core/runtime-api`, `core/runtime`, `core/relay`): one agent engine for Android and JVM hosts, with JSONL session authority, tool approvals, jobs and timers, skills and MCP, compaction, CA-pinned Relay transport, and `mesh-v2` Orch host handover.
- **Self-hosted Relay `0.1.0`** (`apps/relay`, Node.js 24): HTTPS/WSS pairing, device presence, bot/worker routing, workspace file transfer, and Memory v3 sync; SQLite storage, CA-fingerprint pinning, per-device revocable tokens, a published Docker image, and `SORA_*` environment configuration.
- **Memory v3**: four budgets (living profile, people and relations, timeline and to-dos, deep FTS5 index), per-bot memory scope, reversible activity history, consolidation leases, and incremental cross-device sync over the Relay.
- **Orch / Super Mode**: multi-device orchestration with persistent local and remote workers, inline progress cards and artifacts, queued steering and follow-ups, and live Orch host handover across paired devices.
- **Models**: 42 built-in providers (API key or OAuth) plus custom OpenAI-compatible endpoints, per-session model and thinking level (`off` through `max`), context compaction, and automatic retries.
- **Bilingual UI**: English and Simplified Chinese across Android, Web, and Desktop; light and dark design tokens shared through the `design` module.

### Plugins

- **Plugin platform**: external plugins are Kotlin/Android modules compiled against the public SDK, packaged as Ed25519-signed `.ddp` bundles, verified before install and before every load, and pinned to the first-seen publisher `keyId`.
- **11 market plugins reset to `0.1.0`**: `amap`, `feishu`, `hotel`, `mail`, `micloud`, `rail`, `ride`, `wecom`, `sysu`, `wechat`, and `zanao`, all at API level 7 with `minHostVersion` `0.1.0`; the `mcpui-demo` module ships as a development sample rather than a market listing.
- **Official plugin suite**: nine modules in `plugins/official/` (Amap Maps, Feishu, RollingGo Hotels, Mail, MCP UI Demo, Xiaomi Cloud, 12306 Railway, DiDi Ride, WeCom) with a shared `cli-common` internal module, plus the standalone `plugins/template/` starter and the `plugins/sample/` E2E fixture.
- **SDK artifacts**: `plugin-api` `2.0.2` (API level 7, host UI API level 3) and `design` `1.1.0` published to Sora-Maven and consumed with `compileOnly`; the plugin ABI is checked against committed baselines.
- **Themes retired**: theme switching is part of the in-app design system, so no theme plugin is published or listed.

### Infrastructure and Docs

- **`@sora/protocol` `0.1.0`**: canonical client/server frame types and validators, bot/worker/`super.*`/`mesh-v2` route methods, Memory v3 wire schemas, and shared JSON test vectors.
- **Sora-Market**: the plugin, skill, and remote MCP catalog is served as an ECDSA-signed `registry.json` from GitHub Pages, with per-entry validation and checksum verification of published artifacts.
- **Sora-Maven**: static Maven repository for `plugin-api`, `design`, and the Kotlin SDK artifacts used by plugin builds.
- **Documentation site**: a bilingual VitePress site under `docs-site/` covering the user guide, plugin development, architecture, and contributing, deployed to GitHub Pages.
- **CI and releases**: `vX.Y.Z` publishes the Android app, desktop installers, Host bundles, and Relay in one GitHub Release. Plugin API and official plugins have separate publishing workflows.
- **Repository docs**: `README.md`/`README.cn.md`, `docs/` guides, `CONTRIBUTING.md`, and `SECURITY.md` rewritten for the `0.1.0` layout and version scheme.
