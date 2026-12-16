---
title: 架构总览
description: Sora 单仓库的组织方式——Android 客户端、桌面端、JVM Host、自部署中继、共享 KMP 核心、协议包与插件平台。
outline: deep
---

# 架构总览

Android 与桌面宿主运行同一套 Kotlin Multiplatform 运行时，因此 Bot、会话、Memory v3 与定时任务在手机和电脑上表现一致。自部署中继负责配对、远程任务路由与记忆同步；核心之外的能力都以签名插件形式提供。

## 从 Bot 到 Sora

Bot 的会话由选定的助手直接执行，使用该助手的工作区和工具策略。Sora 使用独立的协调会话，负责分派任务、跟进进展、汇总结果。每个被调度的成员Bot 在各自本机或所属已配对设备的单会话中执行。这个分工借鉴了 DeepSeek Super-agent 将协调和执行分开的设计，Sora 将它用在个人助手与个人设备协作上。详见 [DeepSeek 原型设计说明](https://github.com/deepseek-ai/dsh-superagent-prototype/blob/main/docs/000-philosophy.md)。

```mermaid
flowchart LR
    subgraph Mobile["Android · apps/android"]
        APP[":app · Compose 客户端"]
        SHELL[":shell · Alpine proot / Root"]
        PAPI[":plugin-api · SDK 2.0.2"]
        DESIGN[":design · 1.1.0"]
    end

    subgraph Desktop["桌面端 · apps/desktop + apps/web"]
        ELECTRON["Electron 外壳"]
        WEB["React 19 工作台"]
    end

    subgraph JVM["JVM Host · apps/host"]
        HOST["Ktor + SSE + sora CLI"]
    end

    subgraph Core["共享 KMP 核心"]
        RUNTIME["core/runtime · Agent 循环、会话、Memory v3"]
        API["core/runtime-api · 契约"]
        RELAYC["core/relay · CA 固定客户端"]
    end

    subgraph Server["自部署中继 · apps/relay"]
        RELAY["Node 24 HTTPS/WSS"]
        DB[("SQLite · relay.db")]
    end

    subgraph Wire["协议"]
        PROTO["@sora/protocol · 帧与向量"]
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
    RELAYC <-->|"WSS / HTTPS · CA 固定"| RELAY
    RELAY --- DB
    RELAY --- PROTO
    RELAYC --- PROTO
```

## 仓库结构

| 路径 | 技术栈 | 职责 |
|---|---|---|
| `core/runtime-api/` | Kotlin JVM | 只放契约：会话与运行类型、工具目录、记忆作用域、任务、目标、群组、Sora 派发记录与定时器 |
| `core/runtime/` | Kotlin Multiplatform（`JvmCommon` + `Android`） | Agent 循环、JSONL 会话引擎、Memory v3 SQLite/FTS5、技能、MCP、任务、定时器、压缩、Sora 派发与群组运行时 |
| `core/relay/` | Kotlin Multiplatform | 中继 WebSocket/HTTP 客户端、记忆同步、远程派发、群组协作、设备文件、远程终端、Sora 主机交接 |
| `apps/android/` | Kotlin · Compose · Gradle | Android 客户端（`:app`）、Shell（`:shell`）、设计系统（`:design`）、插件 SDK（`:plugin-api`） |
| `apps/host/` | Kotlin JVM · Ktor · Clikt | 本地 HTTP/SSE 守护进程与 `sora` CLI；桥接桌面浏览器并提供工作区 API |
| `apps/web/` | React 19 · TypeScript · Vite | 桌面端与浏览器使用的工作台 UI |
| `apps/desktop/` | Electron · TypeScript · esbuild | 原生窗口外壳、托盘、`sora://` 深链、sidecar 生命周期、内嵌浏览器宿主 |
| `apps/relay/` | Node 24 · TypeScript | 自部署 HTTPS/WSS 服务：配对、在线状态、路由、Memory v3 同步 |
| `packages/protocol/` | TypeScript | 规范帧、校验器、Memory v3 Schema、JSON 向量（`@sora/protocol`） |
| `plugins/` | Kotlin · `.ddp` | 官方插件模块、第三方模板、E2E 样例 |
| `docs/` · `docs-site/` | Markdown · VitePress | 仓库文档与中英双语公开文档站 |

## 模块边界

Gradle 依赖图由构建期的 `:verifyModuleBoundaries` 与 `:verifyPackageBoundaries` 强制约束：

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

- `core/runtime-api` 只依赖 Kotlin 与序列化库，是各类宿主与插件共用的契约层。
- `core/runtime` 持有状态并负责执行，不得依赖 Android 或 Ktor；平台相关实现分别放在 `androidMain` 与 `jvmMain`。
- `core/relay` 提供中继客户端和远程网关。Android 应用和 JVM Host 为各自设备建立中继连接。
- `apps/host` 是一个 JVM 进程：Ktor 服务、CLI、后台任务和桌面浏览器桥。Web UI 不直接访问文件系统或进程，只通过 HTTP/SSE 与 Host 通信。
- TypeScript 工作区同样有边界：`@sora/protocol` 没有运行时依赖，被 `@sora/relay` 引用；`@sora/web` 与 `@sora/desktop` 只和 JVM Host 通信，不直接连中继。

## 共享 Kotlin 核心

`core/runtime-api` 定义所有宿主共用的词汇：`RuntimeTypes`（会话、运行、工作区、派发结果、消息）、`SuperTypes`（`BotBlueprint`、`BotDispatchRecord`、`SuperRuntimeSettings`）、`GroupModels`（`ProjectGroup`、`GroupMessage`、`GroupReply`）、`QuestionContracts`、`MemoryContracts`、`JobContracts`、`GoalContracts`、`BaseToolCatalog`、`ToolPayloads`、`ModelConfig` 以及模型默认值。

`core/runtime` 实现引擎：

- **Agent 循环**——基于 Sora Kotlin SDK（`pi-ai`、`pi-agent`、`pi-coding-agent`、`pi-mcp`）。`SessionEngine` 与 `PiSessionEngine` 把模型输出和工具调用转换为会话事件。
- **JSONL 会话**——`SessionJsonlHistoryOps`、`SessionCatalog`、`SessionIndex`、`SessionMetaStore`。`~/.sora` 下的会话 JSONL 是唯一事实来源；列表、置顶、归档和未读数都是派生投影。
- **Memory v3**——`MemoryDatabase`（SQLite WAL + FTS5）、`MemoryBlockStorage`、`MemoryGraphStorage`、`MemoryRetriever`、`MemoryContextRenderer`、`MemoryAgentService`、`MemorySyncStorage`。四类预算、提案、审计历史、整合租约与增量同步游标都在这里。
- **多端协同**——`SuperOrchestrator`、`BotDispatchTracker`、`SuperThreadEngine` 与 `RemoteBotDispatchClient` 将任务直接派发至本机或远端的单会话 Bot。
- **执行设施**——`JobRegistry`、`TimerService`/`TimerCron`、`RuntimeMcp`/`McpServices`、`SkillCatalog` 与上下文压缩都在核心内，保证各终端语义一致。
- **宿主环境**——`HostEnvironmentProvider` 与 `DynamicHostAccess` 在每次工具调用时解析执行档位（`LOCAL`、`ADB`、`ROOT`）及对应的文件系统与 Shell 执行器，而不是在会话创建时固定快照。

`core/relay` 在其上增加 `RelayClient`、`RelaySocket`（WSS、CA 固定、设备级令牌）、`RelayController`、`RelayMemorySync`、`GroupCoordinator`、`RemoteBotDispatchClient`、`RemoteTerminalHandler`/`RemoteTerminalClient`、`RelayFederatedTimerGateway` 与设备文件网关。`RelayFrames.kt` 镜像 TypeScript 侧的协议结构。

## Android 应用模块

`:apps:android:app` 是 Compose 客户端，application id 为 `io.github.sadami3066.sora`，`minSdk` 29，`compileSdk`/`targetSdk` 36。其包结构按界面划分而非分层：

| 包 | 界面 |
|---|---|
| `conversation/`、`ui/chat/` | 会话、流式轮次、工具卡片、队列与插话 |
| `floating/` | 星云极光悬浮层与悬浮球 |
| `ui/superagent/` | Sora 协调者与任务分派监控 |
| `screen/`、`vscreen/` | 屏幕采集/控制与后台虚拟显示 |
| `adb/` | 无线调试 Shell 守护进程客户端，使用 HMAC-SHA256 挑战应答 |
| `plugin/` | 插件加载、API 级别校验、`.ddp` 安装与生命周期 |
| `market/` | 签名 registry 解析、市场目录、安装与更新 |
| `arrange/`、`voice/`、`theme/`、`service/` | 小程序、语音、设计令牌、前台服务 |

同级模块与已发布 SDK 共用：

- `:shell`——通过 `proot` 在用户态运行 Alpine Linux，包含 `LinuxEnvironment`、`PRootExecutor` 与 Root chroot 支持。`LOCAL` 档位走这里；`ADB` 走 Shell 守护进程；`ROOT` 使用原生 root shell。档位切换带有显式回退（`ADB_UNAVAILABLE`、`ROOT_UNAVAILABLE`），工具不会声称自己拥有并不具备的权限。
- `:design`——字体、明暗令牌、图标与组件，发布为 `design 1.1.0`。
- `:plugin-api`——二进制稳定的宿主到插件 ABI（API level 7、宿主 UI API level 3），发布为 `plugin-api 2.0.2`。

## 桌面端

桌面端由三个进程组成：

1. **Electron 外壳（`apps/desktop`）**——窗口状态、托盘、`sora://` 深链、开机自启、崩溃日志、自动更新检查，以及 `EmbeddedBrowserManager`（`WebContentsView` 标签页、持久/临时分区、元素拾取、CDP 门禁）。渲染进程隔离运行（`contextIsolation: true`、`nodeIntegration: false`、`sandbox: true`），并附带严格 CSP。
2. **React 工作台（`apps/web`）**——React 19 + Vite，渲染对话、预览、按 Bot 隔离的工作台面板（文件、终端、浏览器）、管理页面与内嵌浏览器控制。
3. **JVM Host sidecar（`apps/host`）**——回环地址上的 Ktor CIO 服务与 `sora` CLI。Electron 主进程负责启动它（`host-manager.ts`），等待 `/api/v1/health`，并使用 `~/.sora/cache/serve.lock` 中的 Bearer 令牌通信。

通信走 `127.0.0.1` 上的 HTTP + SSE：`/api/v1/*` 负责状态与操作，`/api/v1/events` 负责流式输出轮次、工具调用与运行状态。SSE 使用 `/api/v1/auth/sse-ticket` 签发的一次性票据鉴权。桌面浏览器工具通过 Electron 实现的本地端点转发，Agent 不会拿到裸 CDP 控制权。

## 自部署中继

`apps/relay` 是一个不执行模型与工具的 Node.js 24 小服务：

- **HTTP**——`/v1/health`、`/v1/ca`、配对（`/v1/pair/enroll`、`/v1/pair/code`）、设备、资料，以及 `super` 主机/快照记录。Memory v3 使用 `/v3/memory/push`、`/v3/memory/pull`、`/v3/memory/consolidation-lease`。
- **WebSocket**——`hello`/`hello_ok`、`presence`、路由帧、同步事件、心跳与能力协商。载荷有明确上限（帧 8 MiB、路由结果 4 MiB）。
- **存储**——`node:sqlite` 的 `relay.db`：账号、设备令牌哈希、配对码、记忆图、序列号与租约。
- **安全**——仅 HTTPS/WSS；对外公布 CA 指纹供客户端固定；设备级 Bearer 令牌可吊销；注册失败限流；请求体有大小上限。

配置全部通过 `SORA_*` 环境变量（`SORA_PORT`、`SORA_DATA_DIR`、`SORA_CERT`、`SORA_KEY`、`SORA_CA`、`SORA_PUBLIC_ORIGIN`、`SORA_LAN_ORIGIN`）。详见[自部署中继](/zh/guide/self-hosting-relay)。

## 协议包

`@sora/protocol` `0.1.4` 是线协议的规范定义：客户端/服务端帧类型与校验器（`frames.ts`）、Memory v3 同步 Schema（`memory.ts`）、HTTP DTO（`http.ts`），以及 `vectors/` 下的共享 JSON 向量。中继与两端 Kotlin 客户端按同一份结构校验，向量文件同时供 TypeScript 与 Kotlin 测试使用。细节见[线协议](/zh/architecture/protocol)。

## 插件平台

插件是一个 Android Kotlin 模块，从不编译进应用本体：它针对 `plugin-api` + `design` 编译，打包成签名的 `.ddp` 归档，校验通过后在宿主进程内加载：

- `assets/plugin.json` 声明 `id`、`version`、`apiLevel`、`minHostVersion`、能力、权限、组件与入口类。
- `META-INF/plugin-signature.json` 携带 Ed25519 签名，签名覆盖规范化条目摘要；发布者身份即签名密钥的 `keyId`。
- 宿主在安装前校验签名并重算 `keyId`，首次安装时固定发布者，每次加载前复核包哈希，更新必须使用同一密钥。
- 插件可贡献工具、技能、Prompt 段、Hooks 与 Compose UI。它们与宿主同 UID、同应用权限运行——签名证明的是完整性与发布者连续性，不是沙箱。

官方插件位于 `plugins/official/`，第三方模板在 `plugins/template/`，E2E 样例在 `plugins/sample/`。分发走 ECDSA 签名的 Sora-Market registry。建议从[插件总览](/zh/plugins/overview)开始。

## 请求生命周期

一次输入会经过以下边界：

```mermaid
sequenceDiagram
    participant UI as "Android UI / Web UI"
    participant Host as "运行时宿主（Android 应用或 apps/host）"
    participant Engine as "SessionEngine + Agent 循环"
    participant Model as "模型端点"
    participant Tools as "工具执行层"
    participant Store as "JSONL + Memory v3"

    UI->>Host: 输入 / 插话 / 停止
    Host->>Engine: 运行或恢复会话
    Engine->>Model: 消息 + 系统提示 + 工具列表
    Model-->>Engine: 流式文本、推理、工具调用
    Engine->>Tools: 带 Hooks 与守卫执行
    Tools-->>Engine: 工具结果、产物、卡片
    Engine->>Store: 追加 JSONL 条目、写入记忆
    Engine-->>Host: 会话事件（文本、工具、提问）
    Host-->>UI: SSE / Compose 状态
```

- **会话**先追加 JSONL，再由 UI 投影读取。
- **工具调用**直接按 Bot 自己的工具策略执行；这里的约束是该 Bot 被允许使用什么，加上工作区路径规则，而不是交互确认弹窗。
- **记忆**异步写入：每轮上下文从存储渲染，整合由独立 Agent 执行并持有跨设备租约。
- **多端**流量是同一套事件流外层包上中继帧；远端 Bot 直接运行在所属设备上，Sora 主机交接通过快照和单调轮次（epoch）转移协调权。

## 需要保持的不变量

- **JSONL 权威**：不要把会话索引、UI 缓存或记忆副本当成事实来源。
- **动态环境**：每次工具调用都重新解析 Shell 档位与文件系统；回退状态必须对用户和模型可见。
- **过程不是答案**：工具调用以执行记录流式呈现，交付物以卡片或产物呈现。
- **浏览器安全**：桌面浏览器操作遵守站点策略（`allow` / `ask` / `deny`）、暂停/接管状态，且不信任模型传入的 `approved` 标记。
- **Sora 隔离**：协调者状态（`super/router`）直接向各单会话 Bot 派发（`BotDispatchTracker`）；交接导出的是有界快照（编码器 gzip 上限 6 MiB、中继请求体上限 8 MiB），若切换中止可通过 `super.cancel_handover` 恢复原主宿主。
- **更新契约**：统一的 `vX.Y.Z` 发布将 Android、桌面端、Host 与中继一起发布为 "Latest"，应用内更新会对 Android APK 校验 SHA-256 摘要。

接下来可阅读[工具执行层](/zh/architecture/tool-harness)、[线协议](/zh/architecture/protocol)或[参与贡献](/zh/architecture/contributing)。
