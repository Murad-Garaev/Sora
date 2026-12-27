<div align="center">

<img src="docs/media/mascot.webp" width="92" alt="Sora" />

# Sora

### A personal agent that runs across your phone, desktop, and servers

Shared local memory, a single entry point, and dedicated Bots for different jobs.<br />
Link the devices you already use so every task runs where it makes the most sense.

English · [简体中文](README.md)

<p>
  <a href="https://github.com/Sadami3066/Sora/releases/latest"><img src="https://img.shields.io/github/v/release/Sadami3066/Sora?style=for-the-badge&logo=github&label=Download&color=2563EB" alt="Download the latest release" /></a>
  <a href="https://sadami3066.github.io/Sora/"><img src="https://img.shields.io/badge/Docs_%26_Plugin_API-Read_online-141A24?style=for-the-badge&logo=vitepress&logoColor=white" alt="Docs and plugin API" /></a>
  <a href="https://github.com/Sadami3066/Sora/stargazers"><img src="https://img.shields.io/github/stars/Sadami3066/Sora?style=for-the-badge&logo=github&label=Star&color=F59E0B" alt="Stars" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-2563EB?style=for-the-badge" alt="Apache-2.0" /></a>
</p>

<p>
  <img src="https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+" />
  <img src="https://img.shields.io/badge/Desktop-Windows%20%7C%20macOS%20%7C%20Linux-444F63?style=flat-square" alt="Windows, macOS, Linux" />
  <img src="https://img.shields.io/badge/Relay-Self--hostable-6366F1?style=flat-square" alt="Relay can be self-hosted" />
  <img src="https://img.shields.io/badge/Data-Local--first-0F766E?style=flat-square" alt="Local-first data" />
</p>

[Overview](#overview) · [What it can do](#what-it-can-do) · [Supported platforms](#supported-platforms) · [Groups](#groups) · [Memory & privacy](#memory-and-privacy) · [Install](#install) · [Plugins & ecosystem](#plugins-and-ecosystem) · [FAQ](#faq)

<br />

<img src="docs/media/hero-cover.webp" width="100%" alt="The Sora workbench: Bots on the left, the conversation in the middle, and the active Bot's files and terminal on the right" />
<br />
<sub>Desktop workbench: switch between Bots and Groups across your devices on the left, chat in the middle, and inspect the active Bot's files, browser, and terminal on the right.</sub>

</div>

---

## Overview

Sora is a local-first personal agent you install directly on your own devices:

- On your **phone**, it can operate apps, manage your calendar, and organize local files.
- On your **desktop**, it can read and edit code, run shell commands, and automate a browser.
- On a **server**, it stays online 24/7 for long-running jobs and scheduled tasks.

Once paired, your devices share the same memory. You can talk to **Sora** in one main thread and let it route requests to the right **Bot** on the right machine—or open any Bot and message it directly.

| Concept | What it does |
| --- | --- |
| **Sora** | Your main thread. Holds your personal memory, interprets requests, and routes tasks to the right Bot or Group. |
| **Bot** | A persistent agent on a specific device, with its own model settings, tools, working directory, and instructions. |
| **Group** | Multiple Bots—even across different devices—working together in a shared project directory. |

A few design principles:

- **Built to take action**: It doesn't stop at chat—it edits files, runs commands, controls browsers, and interacts with mobile apps.
- **Local-first**: No user accounts and no cloud database. Bring your own API keys or OAuth credentials.
- **Human in the loop**: Whenever a decision, captcha, or confirmation is needed, it hands control back to you instead of guessing.
- **One continuous session per Bot**: Each Bot remembers prior context and past work. You can archive a session anytime to start fresh while keeping the old thread read-only.

---

## How it works in practice

A few everyday workflows Sora is built for:

- **Morning roundup**: A scheduled task pulls together today's calendar, emails that need replies, and notes from articles you saved the night before. Reply from your phone to reschedule an afternoon meeting, and it updates the event and reminds you to message the attendees.
- **Remote coding**: Ask Sora to fix a login bug in a repo and run the test suite. It dispatches the work to your desktop coding Bot. Even if you step away from your desk, you can follow progress from your phone and chime in with follow-up tweaks.
- **Cross-device handoff**: Snap a few photos on your phone and ask for edits and copy. Your phone sends the images to a desktop Bot for retouching and layout, then the finished files land right back in your mobile chat ready to post.

The work can span several machines, while you stay in a single conversation.

---

## What it can do

### On Android

- **Background app automation**: Opens apps on a background virtual display to tap, type, and fill forms without taking over your foreground screen.
- **Calendar & reminders**: Add events, to-dos, and reminders in plain language; notification handling can be extended via plugins.
- **Local file management**: Sort, rename, and archive screenshots, voice recordings, and downloads.
- **On-the-fly miniapps**: Ask for a quick expense tracker or calculator and it builds a lightweight miniapp you can pin to your home screen.
- **Quick entry points**: Voice input, Android share sheet integration, or long-press the power button to summon the floating overlay.

### On desktop

- **Coding & testing**: Read repositories, edit files, and run commands. Long tasks run in the background and report back when finished.
- **Browser automation**: Research, fill forms, scrape pages, or work inside web dashboards. If a captcha or checkout screen pops up, take over the tab yourself and hand it back when done.
- **Documents & spreadsheets**: Turn scattered notes and files into structured docs, sheets, or outlines.
- **Local CLI integration**: Run your existing scripts, CLI tools, and build pipelines directly in the terminal.

### On servers

- **24/7 background jobs**: Scraping, batch processing, training runs, and backups that survive disconnects and resume cleanly.
- **Timers & long-term goals**: Set recurring briefings (e.g., an 8 AM summary) or multi-step goals that progress automatically on a schedule.

### Cross-device workflows

- Take photos on your phone, retouch them on your desktop, and send the finished files back to your phone.
- Record a voice memo on your phone, transcribe and summarize it on your desktop, and read the result on mobile.
- Build an artifact or report on your computer and preview or share it straight from your phone.

### Group projects

- Put specialized Bots into one workspace—for example, frontend, backend, and QA Bots sharing a codebase, or copy, design, and scheduling Bots for a launch.
- Mentioning `@bot` routes the message directly to that Bot without others jumping in; every reply and artifact shows who produced it.
- Configure per-member schedules so individual Bots report back to the group on their own cadence.

### Inspectable long-term memory

- Gradually picks up your preferences, key contacts, ongoing projects, and lessons from past tasks.
- Everything is stored locally and can be browsed, edited, or rolled back—no black box.
- Set memory scope per Bot: full shared memory, isolated work memory, or off.

### Plugins, Skills, and MCP

- **Official plugins**: Built-in integrations for Amap, Feishu, China Railway 12306, DiDi, hotel booking, email, WeCom, and Xiaomi Cloud.
- **Skills**: Package a reusable prompt, toolset, and workflow into a skill any Bot can invoke.
- **MCP**: Connect your own MCP servers with Streamable HTTP and OAuth support.
- **Flexible model backends**: 43 built-in providers, plus any OpenAI-compatible local endpoint (Ollama, LM Studio, vLLM, etc.).

---

## Supported platforms

| Platform | Package | Strengths | Best for |
| --- | --- | --- | --- |
| **Android** | Sora Android (Android 10+) | App automation, notifications, camera, mic, location | On the go, quick capture, checking progress |
| **Desktop** | Sora Desktop (Windows / macOS / Linux) | Full screen, dev tools, local files, browser | Coding, writing docs, managing multi-device work |
| **CLI** | `sora` CLI | Scripting, SSH workflows, CI pipelines | Servers and headless automation |
| **Server** | `sora` Host (headless) | Always-on execution and heavier compute | Long jobs, cron tasks, data pipelines |

Sora works fine on a single device. When you want multiple devices to talk to each other, spin up the self-hosted **Relay** with a single command and pair by scanning a QR code.

On desktop, each Bot gets its own isolated workbench: switching Bots automatically switches the right sidebar to that Bot's files, browser, and terminal.

---

## How Sora, Bots, and Groups fit together

```mermaid
flowchart LR
    U["You"] --> S["Sora main thread"]
    S --> B1["Phone Bot"]
    S --> B2["Desktop Bot"]
    S --> G["Group"]
    G --> B2
    G --> B3["Server Bot"]
    B1 --> R["Results return to the same thread"]
    B2 --> R
    B3 --> R
```

- **Sora is the coordinator**: It reads your request, decides which Bot on which device should handle it, and dispatches the task directly.
- **Bots are the workers**: Each Bot keeps a continuous session with its own model, tools, skills, memory scope, and working directory.
- **Groups handle parallel work**: Multiple Bots share one project folder and post updates and artifacts into the same group thread.
- Whichever machine executes the task, progress and outputs come back to the conversation where you started.

---

## Quick start

**1. Install Sora**
Grab the Android APK or the desktop installer. One device is all you need to start.

**2. Connect a model**
Add an API key or sign in via OAuth in Settings—or point it at a local OpenAI-compatible server.

**3. Create your first Bot**
A few good starting templates to tweak:

- **Research assistant**: Read documents, extract key points, and generate notes or study questions.
- **Coding partner**: Browse a repo, edit files, and run tests.
- **Content helper**: Draft copy, edit images, and prepare posts.

**4. Pair a second device (optional)**
Start Relay on any machine (via Docker or from source) and scan the QR code from your other device. Once paired, you can dispatch tasks across devices.

**5. Automate recurring work (optional)**
Set up a timer or a long-term goal if you want a Bot to run on a schedule and report back.

For step-by-step instructions, see [Getting started](https://sadami3066.github.io/Sora/guide/getting-started).

---

## Screenshots

### Desktop

<table>
<tr>
<td width="33%" valign="top">
<img src="docs/media/screenshots/desktop-bot.webp" width="100%" alt="A single Bot conversation with tool calls and artifacts" />
<br />
<sub><b>Dedicated Bot threads</b><br />Tool calls and generated files stay inline in the conversation</sub>
</td>
<td width="33%" valign="top">
<img src="docs/media/screenshots/desktop-group.webp" width="100%" alt="Several Bots replying in parallel inside a group" />
<br />
<sub><b>Group collaboration</b><br />Multiple Bots in one project, @ mentions for routing, queued replies</sub>
</td>
<td width="34%" valign="top">
<img src="docs/media/screenshots/desktop-terminal.webp" width="100%" alt="A remote terminal in the right sidebar" />
<br />
<sub><b>Remote terminal</b><br />Open a shell on another paired device directly from desktop</sub>
</td>
</tr>
</table>

### Android

<table>
<tr>
<td align="center" width="25%">
<img src="docs/media/screenshots/android-group.jpg" width="100%" alt="Groups on mobile" />
<br />
<sub><b>Mobile groups</b><br />Mention Bots on any paired device from your phone</sub>
</td>
<td align="center" width="25%">
<img src="docs/media/screenshots/android-virtual-screen.jpg" width="100%" alt="Driving an app on the background virtual screen" />
<br />
<sub><b>Background app control</b><br />Tap, type, and swipe inside a background virtual display</sub>
</td>
<td align="center" width="25%">
<img src="docs/media/screenshots/android-plugins.jpg" width="100%" alt="The signed plugin market" />
<br />
<sub><b>Signed plugins</b><br />Amap, Feishu, 12306, DiDi, hotels, email, and more</sub>
</td>
<td align="center" width="25%">
<img src="docs/media/screenshots/android-home.jpg" width="100%" alt="Sora for Android home screen" />
<br />
<sub><b>Always within reach</b><br />Main app, floating overlay, or long-press power button</sub>
</td>
</tr>
</table>

---

## Groups

A Group represents a shared project: one working directory and a team of Bots that can live on different devices.

- **Shared workspace**: All Bots in the group read and write the same folder—no manual file handoffs.
- **Targeted `@` mentions**: Tag `@frontend` and only that Bot replies; leave out mentions to broadcast to everyone in the group.
- **Parallel execution**: Multiple Bots can work at the same time and stream their progress independently.
- **Inline artifacts**: Preview and download images, docs, and reports right inside the thread.
- **Per-member timers**: Give a specific Bot its own recurring schedule (e.g., check build status every morning at 9).
- **Let Sora coordinate**: Hand the overall task to Sora and let it divide the work, follow up, and summarize the outcome.

---

## Memory and privacy

### What Sora remembers

Sora keeps track of your preferences, important people and relationships, active tasks, and lessons learned from past runs.

Memory is stored in a local SQLite database and maintained in the background (deduplicating entries, archiving stale items, and filling gaps). You can inspect, edit, or revert any change at any time.

### Where data is stored

| Data | Location |
| --- | --- |
| Bot workspaces | `~/.sora/bots/<id>/workspace` |
| Conversation logs | One local JSONL file per Bot |
| Long-term memory | `~/.sora/memory/memory.db` |
| Groups, timers, skills, MCP config | `~/.sora/groups`, `timers`, `skills`, `mcp.json` |

### What leaves your device

- Conversation context and tool outputs sent to **the model provider you configured**.
- Network requests made by **plugins or MCP servers you explicitly enable**.
- Encrypted traffic forwarded through your **self-hosted Relay** (Relay forwards frames without storing conversation history).

There are no user accounts, no analytics, and no telemetry.

### Security boundaries

A few practical caveats to keep in mind:

- Cloud model inference requires an internet connection; for a fully offline setup, connect a local model.
- The bundled Alpine Linux environment on Android is a user-space container, **not a security sandbox**. Enabling the Root tier grants actual root access.
- Plugins are signature-verified at install time, but they run inside the app process—only install from the official market or sources you trust.
- Remote terminal access gives paired devices a live shell on your machine, so only pair devices you trust.
- File access uses path sandboxing that blocks sensitive directories like `.ssh` and `.git`.

---

## Install

Download official builds from [GitHub Releases](https://github.com/Sadami3066/Sora/releases/latest). Checksums are provided in `SHA256SUMS.txt` on the same page.

| Platform | Artifact | Requirements |
| --- | --- | --- |
| Android | Signed universal `.apk` | Android 10+ (bundled Alpine requires `arm64-v8a`) |
| Windows | `*-setup.exe` / `*-portable.exe` | Windows 10/11 (`x64`) |
| macOS | `.dmg` / `.zip` (`arm64` / `x64`) | macOS 12+ |
| Linux | `AppImage` / `.deb` / `.rpm` / `.tar.gz` | Linux `x86-64` |
| Host CLI | `sora-host-<version>-<platform>.tar.gz` / `.zip` | Bundled slim JVM |
| Self-hosted Relay | `ghcr.io/sadami3066/sora-relay:latest` or source | Container: `x86-64`; Source: Node.js 24+ |

<details>
<summary>Self-hosting Relay & upgrading from older Android builds</summary>

1. Start Relay with Docker (for public deployments, configure TLS following the [self-hosting guide](https://sadami3066.github.io/Sora/guide/self-hosting-relay)):

```bash
docker run -d --name sora-relay \
  -p 8443:8443 -v sora-relay-data:/data \
  ghcr.io/sadami3066/sora-relay:latest
```

2. Or run from source (automatically generates a LAN certificate and prints a pairing QR code):

```bash
pnpm install
./apps/relay/scripts/dev-relay.sh
```

- Upgrading from an early Android build? Check the [install and upgrade notes](https://sadami3066.github.io/Sora/guide/getting-started#install-on-android).

</details>

---

## Plugins and ecosystem

- **`.ddp` plugins**: Lightweight packages that add tools, skills, and UI cards. Packages are verified with Ed25519 signatures, and the market catalog is ECDSA-signed.
- **Official plugins**: Nine packages in total, covering Amap, Feishu, 12306, DiDi, hotels, email, WeCom, Xiaomi Cloud, and a sample demo.
- **Skills**: Reusable bundles of prompts, tools, and steps that work across any Bot.
- **MCP**: Connect your own tool servers with per-Bot authorization.
- **Model providers**: 43 built-in providers plus local OpenAI-compatible servers.

To build your own plugin, check out the [plugin development docs](https://sadami3066.github.io/Sora/plugins/overview).

Related repositories: [Sora-KotlinSDK](https://github.com/Sadami3066/Sora-KotlinSDK) (core agent SDK) · [Sora-Market](https://github.com/Sadami3066/Sora-Market) (signed plugin catalog) · [Sora-Maven](https://github.com/Sadami3066/Sora-Maven) (Maven artifacts).

---

## Roadmap

These are planned directions, **not yet implemented**:

- **Messenger integrations**: Chat with Sora directly from WeChat, Feishu, or Telegram without switching apps.
- **Context awareness**: Use phone notifications, wearable activity/sleep data, and the active app to decide when to interrupt and when to wait.
- **Proactive check-ins**: Surface upcoming deadlines or server alerts automatically instead of waiting for you to ask.

---

## FAQ

**Do I need an account?**
No. Install the app, add your own model API key, and you're ready to go.

**Do I need a server or Relay?**
No. A single device gives you the full feature set. You only need Relay when connecting multiple devices, and you can start it with one command.

**Are my conversations uploaded anywhere?**
No—they stay on your device. Only the context sent to your chosen model provider leaves the machine.

**Which models are supported?**
43 built-in providers plus any OpenAI-compatible local model. Each Bot can use its own default model and reasoning effort.

**Does Android require root?**
No. App automation, calendar management, file handling, miniapps, and voice all work without root. Wireless ADB and Root tiers are optional if you want deeper system access.

**Is iOS supported?**
Not yet. Currently Sora supports Android, Windows, macOS, Linux, and CLI.

**Are plugins safe?**
Plugins are signature-verified on install, though they run inside the app process. Only install from the official market or sources you trust.

**Can I stop it from touching sensitive things?**
Yes. Permissions are tiered, sensitive directories are blocked by default, and you can take over the browser, terminal, or phone screen at any time.

**How do I link multiple devices?**
Run Relay on one machine and scan the QR code from another. Once paired, devices can dispatch tasks, browse files, and open remote terminals across each other.

**How do I back up my data?**
Everything lives under `~/.sora`. Copying that directory gives you a complete backup.

---

## Community

<table>
<tr>
<td width="200" align="center">
<img src="docs/media/wechat-group-qr.jpg" width="168" alt="QR code for the Sora WeChat group" />
<br />
<sub><b>WeChat group</b></sub>
</td>
<td valign="middle">

- **WeChat group**: Scan to share setups, report bugs, or suggest features.
- **LINUX DO**: Many early ideas and improvements came from the [LINUX DO](https://linux.do) community—feel free to join the discussion there.
- **Documentation**: [Docs](https://sadami3066.github.io/Sora/) · [Plugin API](https://sadami3066.github.io/Sora/plugins/overview) · [Architecture overview](https://sadami3066.github.io/Sora/architecture/overview)

</td>
</tr>
</table>

<p align="center">
  <img src="docs/media/star-history.svg" alt="Sora star growth" width="720" />
</p>

---

## Contributing and license

- See [CONTRIBUTING.md](CONTRIBUTING.md) for contribution guidelines, and [SECURITY.md](SECURITY.md) for private security disclosures.
- Release history is tracked in [CHANGELOG.md](CHANGELOG.md) and [plugins/CHANGELOG.md](plugins/CHANGELOG.md).
- Licensed under [Apache License 2.0](LICENSE). Third-party notices are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

<details>
<summary>Technical details: architecture, modules, and building from source</summary>

### Runtime topology

```mermaid
flowchart LR
    subgraph Client["Clients"]
        AND["Android (Compose)"]
        DESK["Desktop (Electron + React)"]
        CLI["sora CLI"]
    end

    subgraph Host["JVM host (apps/host · Ktor)"]
        API["HTTP / SSE · Bots / groups / terminal"]
    end

    subgraph Core["Shared KMP runtime"]
        RT["core/runtime · sessions / memory / timers / groups"]
        RELAYC["core/relay · cross-device dispatch / fs / terminal"]
    end

    subgraph Relay["Optional self-hosted relay"]
        RLY["@sora/relay (Node 24 · SQLite)"]
        PROTO["@sora/protocol · 89 methods"]
    end

    AND --> RT
    DESK <--> API
    CLI --> API
    API --> RT
    RT --> RELAYC
    AND <-->|"WSS · CA pinning"| RLY
    RELAYC <-->|"WSS · bot.dispatch / group.* / fs.* / terminal.*"| RLY
    RLY --- PROTO
```

### Repository modules

| Path | Stack | Responsibility |
| --- | --- | --- |
| `core/runtime-api/` | Kotlin JVM | Pure contracts: tools, memory, runtime interfaces |
| `core/runtime/` | Kotlin Multiplatform | JSONL session engine, Sora/group dispatch, Memory v3, `goal`/`job`, timers, Skills, MCP |
| `core/relay/` | Kotlin Multiplatform | Relay client, cross-device Bot/group routing, remote terminal streams, artifact transfer, failover |
| `apps/android/` | Kotlin · Compose | Android client, floating assistant, Alpine/proot, wireless ADB, virtual screen, `:design`, `:plugin-api` |
| `apps/host/` | Kotlin · Ktor · Clikt | JVM host, `sora` CLI, REST/SSE API, PTY and browser bridging |
| `apps/web/` | React 19 · TypeScript · Vite | Desktop and web workbench, per-Bot side panels, group views |
| `apps/desktop/` | Electron · TypeScript | Native window shell, tray, `sora://` deep links, multi-scope browser host |
| `apps/relay/` | Node.js 24 · TypeScript · SQLite | Self-hosted relay: pairing, routing, failover, memory sync |
| `packages/protocol/` | TypeScript | Relay wire protocol and cross-language test vectors (89 methods, `PROTOCOL_VERSION=2`) |
| `plugins/` | Kotlin · `.ddp` | Official plugins, the `mcpui-demo` sample and templates |
| `docs-site/` | VitePress | Bilingual docs and the plugin API |

### Building from source

Requires **JDK 21** (plus **Android SDK 36** for Android or plugin builds), **Node.js 24+**, and the **pnpm** version specified in the root `package.json`.

```bash
# Desktop workbench (host + web + Electron)
pnpm install
pnpm build:web
./scripts/gradlew-locked -Psora.hostOnly=true :apps:host:installDist --no-daemon
pnpm dev:desktop

# TypeScript type check and tests
pnpm check:ts

# Shared core and host tests (no Android SDK needed)
./scripts/gradlew-locked -Psora.hostOnly=true \
  :verifyModuleBoundaries :core:runtime:jvmTest :core:relay:jvmTest :apps:host:check

# Preview the docs site locally
pnpm dev:docs
```

To develop against a sibling `../Sora-KotlinSDK`, pass `-Psora.localSdk=true` or set `SORA_LOCAL_SDK=1`.

</details>
