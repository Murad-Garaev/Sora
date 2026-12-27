---
title: Tool Harness
description: How Sora registers, dispatches, and observes agent tool calls across Android, Desktop, plugins, MCP, groups, and shell tiers.
outline: deep
---

# Tool Harness

Every capability an agent can use — file editing, shell execution, plugins, MCP servers, browser control, memory, group folders — enters through one tool harness. The harness decides which tools exist in a session, what the Bot is allowed to use, and how the call is observed.

## Execution pipeline

```mermaid
flowchart LR
    A["Session prompt"] --> B["SessionEngine + Agent loop"]
    B --> C["Tool list assembly"]
    C --> D["Model selects a tool"]
    D --> E["beforeToolCall hooks"]
    E --> F["Per-Bot tool policy + path guards"]
    F --> G["Tool execute(arguments, signal, onUpdate)"]
    G --> H["afterToolCall / result post-processing"]
    H --> I["Session events + JSONL"]
```

The runtime builds a tool list per session, streams model turns, executes tool calls one at a time or in parallel depending on the SDK tool mode, and emits `ToolExecutionStart`, `ToolExecutionUpdate`, and `ToolExecutionEnd` events. Every call carries a `RunSignal`; cancellation propagates through the shell executor and the tool itself, and cancelled runs are never retried automatically.

## Tool catalog

`core/runtime-api` defines the catalog in `BaseToolCatalog`. Each tool has an id, group, tier, kind, risk, platform, and availability flag.

| Tier | Meaning |
|---|---|
| `CORE_LOCKED` | Always enabled, cannot be turned off per bot: `read`, `write`, `edit`, `ls`, `grep`, `find`, `bash`, `ask_user_question` |
| `CONFIGURABLE` | Users can toggle it per bot: `web_search`, `web_fetch`, `todo_write`, `goal`, `job`, `timer`, `present`, `calendar` (Android), `system_shell` (Android, requires the system shell) |

Groups are `web`, `planning`, `delivery`, and `platform`. Kinds are `read`, `write`, `execute`, `network`, `planning`, `interaction`, `platform`. Risks are `safe`, `mutating`, and `privileged`; the Bot capabilities panel marks `privileged` tools as elevated before you enable them.

Beside built-in tools, a session can contain:

- **Plugin tools** — returned by `contributionsFor(host, session)` from `.ddp` plugins. `DIRECT` tools are resident; `DEFERRED` tools are searchable but not directly callable.
- **MCP tools** — loaded from configured MCP servers and named `mcp__<server>__<tool>`.
- **Deferred tools** — MCP/plugin tools hidden from the resident list. The model calls `tool_search` to inspect parameters and `tool_execute` to run one by name.
- **Platform tools** — screen control, mini-app tools, browser tools, and memory dispatch, enabled by their own per-bot settings.
- **Group tools** — `group_dir_list`, `group_dir_search`, `group_dir_read`, `group_dir_pull`, `group_dir_push` appear only for a member whose group folder lives on another device.

Tool assembly lives in `AppTools.kt` (`AppToolContext`, `appTools`) and in the host/session wiring that adds built-in tools, plugin tools, deferred tools, and platform factories.

## Tool contract

A tool is an SDK `CodingTool` (which is exposed to the agent as `AgentTool`) with:

| Field | Purpose |
|---|---|
| `name` | Stable snake_case identifier |
| `description` | What it does, when to use it, and its limits |
| `parameters` | JSON Schema object passed to the model as-is |
| `label`, `promptSnippet`, `promptGuidelines` | UI title and system-prompt hints |
| `execute` | `suspend` function receiving the call id, parsed arguments, a `RunSignal`, and an optional partial-update callback |

Rules the runtime relies on:

- Arguments are validated against the schema before execution; a validation failure becomes an error result, not a crash.
- `onUpdate` streams partial progress to the UI (`ToolExecutionUpdate`); it never substitutes for the final result.
- Cancellation must throw, not be swallowed. Shell tools stop the process; file tools stop at safe boundaries.
- Results are bounded. `bash` keeps the last 2000 lines or 50 KB, appends an `[exit: N]` marker, and can spill a full log for oversized output.
- Long commands run in the background through the `job` tool, which returns a job id and log path; `job(list/status/output/kill)` inspects or stops them.

## Tool policy per Bot

Sora has no interactive permission dialog: what a tool may do is settled by the Bot's configuration before the turn starts, and the turn then executes it.

| Layer | Where it lives | Effect |
|---|---|---|
| Base tool tier | `BaseToolCatalog` | `CORE_LOCKED` tools cannot be switched off; `CONFIGURABLE` ones can be disabled per Bot and are reported as `disabledBaseTools` |
| Capability allowlists | Bot policy | Skills, plugins, and MCP servers are enabled per Bot; anything not allowed is simply absent from the list |
| Platform switches | Bot policy | Screen tools, mini apps, browser tools, and memory dispatch each have their own flag and availability probe |
| Model and thinking | Bot policy | A dispatched task keeps the target Bot's model and thinking level unless you change them |
| Sora visibility | `~/.sora/super/whitelist.json` | Each Bot has a switch that hides it from Sora dispatch; visible is the default, and the choice is stored per Bot |

- This panel is the contract: the Bot capabilities panel labels a base tool as elevated when its risk is `privileged` (`bash`, `system_shell`), so enabling it is a conscious choice.
- On a paired device, the same policy is read and written over `bot.capabilities.get` / `bot.capabilities.set`; a remote Bot is configured exactly like a local one.
- A dispatch never widens a Bot: the task runs with that Bot's instructions, model, and tool list, in that Bot's session.
- Because nothing prompts mid-run, the limits you have are structural — see the guards below. If you do not want the agent to have a capability, turn it off rather than relying on a confirmation.

## Path and read guards

What remains between a tool call and your files is narrower than a permission system, and worth knowing exactly:

- **Read before edit** (`ReadBeforeEditDecorator`): `edit` requires that the file was read earlier in the same session, and an overwriting `write` requires a prior read of an existing file; a file that changed on disk since that read must be read again. Creating a new file needs no prior read.
- **Per-Bot working directory**: file tools take absolute paths, and the Bot's own working directory is the default root and the scope its workspace API is served from.
- **Device file scope**: `fs.*` on a paired device accepts absolute device paths but supports optional `scopeRoot` confinement and protects system and home roots; group folder tools (`group_dir_*`) only accept relative paths and reject `..`, drive letters, and backslashes.
- **Host workspace root**: the Host's own file routes are resolved against the workspace root of the Bot (or group) being viewed, so a panel never reads another Bot's files.
- **Plugins and MCP** run in the host process with the app UID; signatures and allowlists decide what loads, not what it can touch.

## Hooks

Two hook layers can observe or transform a call:

- **SDK hooks** (`ToolCallHooks` on the agent): `beforeToolCall` and `afterToolCall` receive the call context and result. The runtime bridges its own `RuntimeHooks` into them.
- **Plugin hooks** (`PluginHooks.beforeToolCall`, `afterToolExecution`): plugins can continue, block with a reason, rewrite arguments, or replace a result. Built-ins run first, then plugins in registration order.
  - `beforeToolCall` is **fail-closed**: a timeout or exception blocks the call.
  - `afterToolExecution` keeps the previous result on timeout or failure.
- **Prompt/input/context transforms** (`promptTransform`, `inputTransform`, `context`) run on the same dispatch path. `context` injects retrieval or memory text into the system prompt; transforms run serially with short timeouts and must not block on network or human input.

A run freezes its hook set when it starts: enabling or disabling plugins mid-run takes effect on the next run, and a frozen plugin may still receive the remaining events of the current run.

## Dispatched Bots and groups

There is no sub-agent hierarchy: a dispatch is a route into an existing Bot's own session. Sora's coordinator thread calls `BotDispatchTracker` and `RemoteBotDispatchClient`, which reach a local Bot through the runtime host and a remote one through `bot.dispatch`, so any paired device can run a task on behalf of Sora. The target keeps its own tool list; the dispatch adds no tools and removes none.

The tools a Bot gains from coordination are explicit:

- A Bot that is a member of a group whose shared folder lives on another device also gets the five `group_dir_*` tools, scoped to that folder.
- Sora's own conversation is the only place with the `bot` tool (`list` / `send` / `steer` / `stop` / `inspect` / `compact` / `answer` / `dismiss`) and the `group` tool (`list` / `send` / `inspect` / `stop`).
- Host handover (`mesh-v2`) moves Sora's thread, not the Bots: their sessions stay where they run.

## Shell modes and isolation boundaries

Shell execution is resolved per call by `HostEnvironmentProvider` / `DynamicHostAccess` in `core/runtime`, using the selected access tier:

| Tier | Execution | Notes |
|---|---|---|
| `LOCAL` | Bundled Alpine Linux through `proot` in app user space | Default; no root, no real kernel isolation |
| `ADB` | Shell daemon reached over wireless debugging | HMAC-SHA256 challenge-response with a per-restart key; two-way shell, UI automation, virtual display |
| `ROOT` | Native `chroot` / root shell | Full device privileges; only for users who granted root |

Selection falls back explicitly: `ADB` unavailable drops to `LOCAL`; `ROOT` unavailable drops to `ADB` (or `LOCAL`) with a `ROOT_UNAVAILABLE` marker. The UI and the model are told which tier is actually in effect, and tools that require the system shell are unavailable without it.

Important boundaries:

- `proot` is a convenience, **not a security sandbox**. It shares the app UID and cannot contain hostile code.
- `ROOT` mode is fully trusted local execution.
- Plugins run in-process with the app UID; `.ddp` signatures prove integrity and publisher continuity, not isolation. See [Security](/architecture/overview#invariants-worth-preserving) and the repository `SECURITY.md`.
- On the JVM Host, Linux shell backends are per-platform (`LinuxShellBackend`, PTY sessions) and shell sessions are scoped to the workspace root of the Bot they belong to. Browser tools are gated by site policy and user take-over state, and never accept a flag the model supplies itself.

## Provider and model layer

Models are resolved through `ProviderCatalog` / `ProviderDirectory` in `core/runtime`:

- **43 built-in providers** come from the Kotlin SDK's model catalog (API key or OAuth), plus arbitrary OpenAI-compatible endpoints configured by the user.
- `ModelConfig` carries `providerId`, `modelId`, and `thinkingLevel` (`off`, `low`, `medium`, `high`, `xhigh`, `max`). The catalog resolves a requested config to a valid provider/model and falls back safely when a model disappears.
- Credentials are read through a `CredentialStore` backed by the platform secret store (Android AES/GCM with an Android Keystore key; Host encrypted vault). OAuth flows are persisted separately from API keys.
- The same layer serves memory consolidation and title naming with their own model routing, so auxiliary calls never block the main turn.
- Provider failures surface as retryable errors with backoff; abandoned calls abort cleanly and never leave a run marked as completed.

## Writing a tool

- Declare precise JSON Schema, a short `description`, and a `promptSnippet`; the resident tool list is prompt budget.
- Return text plus optional structured details for cards; never dump secrets, tokens, or raw credentials into a result.
- Use `onUpdate` for progress and keep the final result concise and bounded.
- Respect `signal`: check it before expensive work, and let `CancellationException` propagate.
- Prefer the deferred path for rarely used tools: declare `PluginToolExposure.DEFERRED` so the model finds it with `tool_search` and runs it with `tool_execute`.
- Do not attempt to widen your own access from inside a tool; the Bot's policy and the path guards wrap the tool, not the other way around.

See [Plugin Runtime API](/plugins/runtime-api) for plugin-side tools, hooks, and host services.
