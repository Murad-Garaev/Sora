---
title: Desktop Guide
description: Use the Sora desktop workbench — chats, Bots and groups, files, local and remote terminals, and the built-in browser the agent can control.
outline: deep
---

# Desktop Guide

The desktop app is an Electron shell around a local JVM host daemon and a React workbench. The workbench places chats alongside files, diffs, a terminal, and a browser. Paired devices work in both directions: the desktop can run tasks delegated from your phone, and its terminal panel can open a shell on a paired device.

## What runs where

| Layer | Responsibility |
| --- | --- |
| **Electron shell** (`apps/desktop`) | Window lifecycle, native menus and tray, `sora://` deep links, IPC bridge, and the embedded browser host. |
| **Workbench** (`apps/web`) | React UI: chats, Bots, groups, files, previews, per-Bot workbench panels (files, terminal, browser), and the management center. |
| **Host daemon** (`apps/host`) | Kotlin/JVM sidecar managed by the app: session engine, tools, Memory v3, timers, Relay client, and a loopback HTTP/SSE API. |

The shell starts and stops the sidecar for you. If you run the UI separately, start the daemon first:

```bash
sora serve --port 18789
sora web
```

`sora serve` prints the loopback URL and keeps its access token under `~/.sora`; `sora web` opens the workbench already authenticated.

## Install

Download the package for your platform from [GitHub Releases](https://github.com/Sadami3066/Sora/releases/latest).

| Platform | Packages |
| --- | --- |
| Linux | `AppImage`, `deb`, `rpm`, or `tar.gz` (x86-64) |
| macOS | `dmg` or `zip` for Apple silicon (`arm64`) or Intel (`x64`) |
| Windows | `*-setup.exe` installer or `*-portable.exe` (x64) |

User data lives in `~/.sora` and is shared by all bots and sessions. Maintainer secrets are read from `~/.config/sora/secrets`.

### Run from source

```bash
pnpm install
./gradlew :apps:host:installDist --no-daemon
pnpm --filter @sora/web build
pnpm dev:desktop
```

## The workbench

The left sidebar holds:

- **Sora** — the coordinator conversation, pinned at the top.
- **Groups** — shared projects with their member Bots, a shared working folder, and project notes.
- **Bots** — local assistant identities, each with avatar, instructions, workspace folder, tool policy, and memory scope. Bots from paired devices appear in the same list with their device label.
- **Chats** — sessions grouped by Bot, with pin, archive, rename, export, and delete.
- **Features** — schedules, skills, and MCP connectors.
- **Settings** — appearance, providers and models, pairing, archived chats, memory, schedules, skills, MCP, and diagnostics.

The right workbench is a set of panels, and each Bot, group, and Sora has its own set:

| Panel | What it does |
| --- | --- |
| **Files** | Browse, search, upload, rename, and delete files in the scope's working folder; when the folder is a git repository the header also shows its branch and changed-file count. |
| **Preview** | View or edit text, code, images, and PDFs with syntax highlighting and source/preview modes; quote a file into chat. |
| **Terminal** | A real shell for this scope, with restart and clear controls. For a Bot on a paired device the panel opens a PTY there instead of a local shell. |
| **Browser** | The built-in desktop browser described below; it stays local, so it is hidden for remote scopes. |

Workbench state is per scope: tabs, the file browser's folder, drafts, browser tabs, and terminal sessions do not leak between two Bots. Settings and Bot configuration save automatically, and the save badge reports when a change is still in flight.

Tool calls from the agent stream into chat as live process cards, so you can follow commands, edits, and browser actions as they happen.

## The built-in browser

Open the **Browser** panel to browse alongside the conversation — a local dev server, documentation, or any live page.

- Enter a URL or a search query in the address bar, with tabs, history, downloads, bookmarks, find-in-page, and zoom.
- **Agent control** — when Sora drives the page (`navigate`, `click`, `type`, `scroll`, `screenshot`), a banner reads *Sora is controlling this page*.
- **Take over / Resume** — click **Take over** to pause automation immediately and drive the page yourself; click **Resume Sora** to hand it back.
- **Element capture** — activate the element picker, click any part of the page, optionally add a comment, and send the element with a screenshot straight into a bot chat or Sora.
- **Site rules** — per-site rules support `allow`, `ask`, and `deny`; a `deny` site blocks automation entirely.
- **Quote page to chat** sends the current page context into the conversation.

This makes the browser useful for scenarios like filling a repeatable form, checking a deployment you just built, or collecting visual references — with the agent and the person able to switch control at any moment.

## Sessions and context

- Session logs on disk are the source of truth; lists, pins, archives, and unread counts are derived from them.
- `/compact` compresses long sessions; the context ring shows the token and cost breakdown per turn.
- **Rewind** takes a session back to just before one of your earlier turns, so you can re-ask with more context; the Bot itself keeps one continuous session and can archive and reset it.
- Up to 20 files can be attached to a single message.

## CLI

The same host binary ships an **agent-first, programmatic CLI** (`sora`). Commands automatically attach to a running `sora serve` / desktop daemon via `~/.sora/cache/serve.lock` (so Relay, remote Bots, Groups, and Super stay online without split-brain), and fall back to an ephemeral in-process loopback server when no daemon is running (`--daemon auto|attach|standalone`).

| Command | Purpose |
| --- | --- |
| `sora init` | Initialize `~/.sora`, choose a default provider and model, store a key, optionally pair a Relay. |
| `sora serve` / `sora web` | Run the background host daemon or open the web workbench backed by it. |
| `sora daemon status / reload / stop` | Inspect, reload, or stop the active daemon. |
| `sora status` / `sora doctor [--json] [--export]` | Inspect daemon status or run diagnostics (JSON or redacted Markdown). |
| `sora bot list / show / add / update / rm / config` | Manage local and remote Bots. |
| `sora bot policy / instructions / models / set-model` | Inspect or update Bot policies, `AGENTS.md`, and models. |
| `sora bot send / steer / followup / abort / retry / compact / reset / rewind` | Drive single-session Bot turns (local or remote), queue follow-ups, rewind, or reset. |
| `sora bot history / archives / archive-read / export / goal / jobs` | Read history/archives, export JSONL, control goals and background jobs. |
| `sora group list / show / create / update / delete / invite / kick / messages / send / stop / retry` | Create and drive cross-device Groups with `@mention` routing and attachments. |
| `sora super status / host / models / set-model / team / send / abort / compact / reset / inspect / stop-bot / settings / instructions / card` | Control the Super coordinator, host failover, team, and dispatched Bots. |
| `sora term list / open / send / read / close` & `sora exec` | Manage local/remote PTY terminals or run one-shot commands with exit codes. |
| `sora fs roots / ls / read / download / upload / mkdir / mv / rm / search / git-status / git-diff` | Operate on local/remote Bot workspaces or device filesystem roots. |
| `sora artifact fetch` | Download presented artifacts from Bot sessions or Groups. |
| `sora question list / answer / dismiss` | List and resolve pending `ask_user_question` confirmations across Bot, Super, and Group scopes. |
| `sora provider list / set-key / rm-key / default` | Manage built-in providers, API keys, and global defaults. |
| `sora provider custom list / add / update / rm / discover` & `web-search` | Manage full custom third-party providers (headers, compat, models) and web search keys. |
| `sora config list / get / set` | Read or update host settings (including `servePort`, defaults, and behavior). |
| `sora relay pair / login / status / allow-remote / logout` & `devices list / rename / revoke` | Pair and manage Relay accounts and paired devices. |
| `sora mcp list / add / toggle / import / rm / test` | Manage stdio and HTTP MCP connectors. |
| `sora skill list / show / install / toggle / rm` & `sora market list / install` | Manage skills and install catalog entries. |
| `sora timer list / add / toggle / run-now / rm` & `sora inbox list / mark / clear / rm` | Manage federated timers and review inbox items. |
| `sora memory status / snapshot / blocks / entities / events / event-add / event-rm / consolidate / sync / export` | Inspect, update, consolidate, export, and synchronize Memory. |
| `sora service install / start / stop / status / logs` | Install the daemon as an OS background service. |

Programmatic options include `--json` (clean stdout JSON/JSONL with stray logs redirected to stderr), `--mode text|json|rpc` (`--mode rpc` exposes JSON-RPC 2.0 over stdio backed by the daemon + SSE events), `--daemon auto|attach|standalone`, `--relay-wait <sec>`, `--bot`, `--group`, `--mention`, `--super`, `--attach <file>`, `--image <file>`, `@file` tokens, `--steer`, `--followup`, `--async`, `--timeout <sec>`, `--on-question fail|dismiss|wait`, `-p/--print`, `-c/--continue`, `-r/--resume`, `--model provider/model`, and `--thinking off|low|medium|high|xhigh|max`.

Exit codes: `0` success, `1` runtime/remote error, `2` usage/validation error, `3` daemon unavailable/busy/conflict, `4` timeout, `5` pending question requires input (`--on-question fail`).

## Pairing with a Relay

With a self-hosted Relay, desktop becomes one device in a mesh:

1. Deploy a Relay — see [Self-Hosting Relay](/guide/self-hosting-relay).
2. In the app, open the pairing screen and paste the pairing link; the CA fingerprint in the link is enforced.
3. Bots on paired devices appear in the same sidebar with their device label: open one directly, add it to a group, or let Sora dispatch to it.

Presence is derived from live WebSocket connections. When the daemon is stopped, the device simply appears offline to its peers.

## Schedules, skills, and connectors

- **Schedules** run prompts against a chat on a cadence: once, daily, weekdays, weekends, or weekly.
- **Skills** are packaged capability instructions — built in, imported, or provided by a plugin — that a bot can invoke with `/skill:<name>`.
- **MCP** servers add external tools through the Model Context Protocol; the diagnostics page can test each connection.

## Troubleshooting

- **Workbench cannot reach the local service** — check with `sora status` that the host daemon is running; if the access token was rotated, restart with `sora serve --rotate-token` and reopen the workbench.
- **No terminal for a remote Bot** — the terminal panel needs the peer device to advertise `remote-terminal` with remote access enabled; a device that has remote access switched off only offers read-only capabilities.
- **Browser actions are paused** — check the take-over banner and the site's permission rule; a `deny` rule blocks automation entirely.
- **Port already in use** — pass `--port 0` to `sora serve` to pick a free port.
