---
title: 工具执行层
description: Sora 如何注册、分发与观测 Agent 工具调用——覆盖 Android、桌面端、插件、MCP、群组与 Shell 档位。
outline: deep
---

# 工具执行层

Agent 能使用的每一种能力——文件编辑、Shell 执行、插件、MCP 服务、浏览器控制、记忆、群组目录——都经过同一套工具执行层。它决定会话里有哪些工具、这个 Bot 被允许使用什么，以及调用过程如何呈现。

## 执行链路

```mermaid
flowchart LR
    A["会话输入"] --> B["SessionEngine + Agent 循环"]
    B --> C["工具列表组装"]
    C --> D["模型选择工具"]
    D --> E["beforeToolCall Hooks"]
    E --> F["按 Bot 的工具策略 + 路径约束"]
    F --> G["Tool execute(参数, signal, onUpdate)"]
    G --> H["afterToolCall / 结果后处理"]
    H --> I["会话事件 + JSONL"]
```

运行时按会话构建工具列表，流式处理模型轮次，并按 SDK 的工具执行模式串行或并行执行调用，同时发出 `ToolExecutionStart`、`ToolExecutionUpdate`、`ToolExecutionEnd` 事件。每次调用都携带 `RunSignal`；取消会沿 Shell 执行器与工具本身传播，被取消的运行不会自动重试。

## 工具目录

`core/runtime-api` 在 `BaseToolCatalog` 中定义目录。每个工具都有 id、分组、层级、类型、风险、平台与可用性标记。

| 层级 | 含义 |
|---|---|
| `CORE_LOCKED` | 始终启用，不能按 Bot 关闭：`read`、`write`、`edit`、`ls`、`grep`、`find`、`bash`、`ask_user_question` |
| `CONFIGURABLE` | 可按 Bot 开关：`web_search`、`web_fetch`、`todo_write`、`goal`、`job`、`timer`、`present`、`calendar`（Android）、`system_shell`（Android，需要系统 Shell） |

分组为 `web`、`planning`、`delivery`、`platform`；类型为 `read`、`write`、`execute`、`network`、`planning`、`interaction`、`platform`；风险为 `safe`、`mutating`、`privileged`，Bot 能力面板会把 `privileged` 工具标为高风险，供你在启用前看清代价。

除内置工具外，会话中还可能包含：

- **插件工具**——由 `.ddp` 插件的 `contributionsFor(host, session)` 返回。`DIRECT` 工具常驻列表；`DEFERRED` 工具可被搜索但不能直接调用。
- **MCP 工具**——来自已配置的 MCP 服务，命名为 `mcp__<server>__<tool>`。
- **延迟工具**——不进入常驻列表的 MCP/插件工具。模型先调用 `tool_search` 查看参数，再用 `tool_execute` 按名执行。
- **平台工具**——屏幕控制、小程序工具、浏览器工具与记忆派发，由各自的 Bot 设置启用。
- **群组工具**——`group_dir_list`、`group_dir_search`、`group_dir_read`、`group_dir_pull`、`group_dir_push`，只在群组共享目录位于另一台设备时注入给该成员。

工具组装位于 `AppTools.kt`（`AppToolContext`、`appTools`）以及宿主/会话装配处，由它们追加内置工具、插件工具、延迟工具与平台工具工厂。

## 工具契约

工具是 SDK 的 `CodingTool`（对 Agent 暴露为 `AgentTool`），包含：

| 字段 | 用途 |
|---|---|
| `name` | 稳定的 snake_case 标识 |
| `description` | 做什么、何时使用、边界在哪 |
| `parameters` | 作为 JSON Schema 原样传给模型 |
| `label`、`promptSnippet`、`promptGuidelines` | UI 标题与系统提示中的使用提示 |
| `execute` | `suspend` 函数，接收 call id、已解析参数、`RunSignal` 与可选的局部更新回调 |

运行时依赖以下约定：

- 参数在执行前按 Schema 校验；校验失败会变成错误结果，而不是崩溃。
- `onUpdate` 把局部进度流式送到 UI（`ToolExecutionUpdate`），不能替代最终结果。
- 取消必须抛出，不能被吞掉。Shell 工具会终止进程；文件工具在安全边界停止。
- 输出有上限。`bash` 保留最后 2000 行或 50 KB，末尾附 `[exit: N]` 标记，超大输出可落完整日志。
- 长时间命令通过 `job` 工具后台运行，返回 job id 与日志路径；`job(list/status/output/kill)` 查看或停止。

## 按 Bot 的工具策略

Sora 没有交互式确认弹窗：一个工具能做什么，在会话开始前就由该 Bot 的配置定下来，之后直接执行。

| 层面 | 落在哪里 | 效果 |
|---|---|---|
| 基础工具层级 | `BaseToolCatalog` | `CORE_LOCKED` 工具不能关闭；`CONFIGURABLE` 工具可按 Bot 关闭，并反映在 `disabledBaseTools` 里 |
| 能力白名单 | Bot 策略 | 技能、插件与 MCP 服务按 Bot 启用；没被允许的项根本不出现在列表里 |
| 平台开关 | Bot 策略 | 屏幕工具、小程序、浏览器工具与记忆派发各有独立开关与可用性探测 |
| 模型与思考 | Bot 策略 | 派发的任务沿用目标 Bot 的模型与思考等级，除非你主动改动 |
| Sora 可见性 | `~/.sora/super/whitelist.json` | 每个 Bot 有一个开关，可以把它从 Sora 派发里隐藏；默认可见，选择按 Bot 存储 |

- 面板就是契约：Bot 能力面板会把风险为 `privileged` 的基础工具（`bash`、`system_shell`）标成高风险，启用它是一个明确的选择。
- 在已配对设备上，同一份策略通过 `bot.capabilities.get` / `bot.capabilities.set` 读写，远端 Bot 与本机 Bot 的配置方式完全一致。
- 派发不会给 Bot 扩权：任务用的是那个 Bot 的指令、模型与工具列表，跑在它自己的会话里。
- 因为运行中不会弹窗，真正的约束是结构性的 —— 见下一节。不想让 Agent 具备某项能力，就把它关掉，而不要指望中途被拦下。

## 路径与读取约束

工具调用与你文件之间剩下的东西比一套权限系统窄，但值得知道它到底是什么：

- **先读后改**（`ReadBeforeEditDecorator`）：`edit` 要求本会话内先读过该文件；覆盖式 `write` 也要求先读过已存在的文件；读完又被外部改动过的文件必须重新读。新建文件不需要先读。
- **按 Bot 的工作目录**：文件工具接收绝对路径，Bot 自己的工作目录既是默认根，也是它的工作区 API 的服务范围。
- **设备文件作用域**：已配对设备上的 `fs.*` 接受绝对设备路径，支持可选的 `scopeRoot` 隔离，并保护系统与主目录根；群组目录工具（`group_dir_*`）只接受相对路径，拒绝 `..`、盘符与反斜杠。
- **Host 工作区根**：Host 自己的文件路由按当前查看的 Bot（或群组）工作区根解析，面板不会读到另一个 Bot 的文件。
- **插件与 MCP** 与宿主同进程、同 UID 运行；签名与白名单决定加载什么，不决定它能碰什么。

## Hooks

两层 Hooks 可以观察或改写调用：

- **SDK Hooks**（Agent 的 `ToolCallHooks`）：`beforeToolCall` 与 `afterToolCall` 接收调用上下文与结果；运行时把自己的 `RuntimeHooks` 桥接进去。
- **插件 Hooks**（`PluginHooks.beforeToolCall`、`afterToolExecution`）：插件可继续、按理由阻断、改写参数或替换结果。内置逻辑先执行，插件按注册顺序执行。
  - `beforeToolCall` 是**失败关闭**：超时或异常会阻断本次调用。
  - `afterToolExecution` 在超时或失败时保留上一个结果。
- **Prompt/输入/上下文转换**（`promptTransform`、`inputTransform`、`context`）走同一条分发链路。`context` 会把检索或记忆文本注入系统提示；转换串行执行且有短超时，不得进行网络请求或等待人工输入。

运行开始时会冻结当次生效的 Hook 集合：运行中启用或禁用插件只影响下一次运行；被冻结的插件仍可能收到本次运行剩余事件。

## 被派发的 Bot 与群组

这里没有子 Agent 层级：一次派发就是一条通往已有 Bot 会话的路由。Sora 的协调线程通过 `BotDispatchTracker` 与 `RemoteBotDispatchClient`，本机 Bot 走运行时宿主，远端 Bot 走 `bot.dispatch`，于是任意已配对设备都能替 Sora 执行任务。目标 Bot 保留自己的工具列表；派发既不增加也不减少工具。

协作给 Bot 带来的工具是明确的：

- 群组共享目录在另一台设备上的成员，会额外得到五个 `group_dir_*` 工具，作用域限定在该目录。
- 只有 Sora 的会话拥有 `bot` 工具（`list` / `send` / `steer` / `stop` / `inspect` / `compact` / `answer` / `dismiss`）与 `group` 工具（`list` / `send` / `inspect` / `stop`）。
- 主宿主交接（`mesh-v2`）搬的是 Sora 的线程，不是 Bot：它们的会话留在原来运行的设备上。

## Shell 档位与隔离边界

Shell 执行由 `core/runtime` 的 `HostEnvironmentProvider` / `DynamicHostAccess` 在每次调用时按所选访问档位解析：

| 档位 | 执行方式 | 说明 |
|---|---|---|
| `LOCAL` | 通过 `proot` 在应用用户态运行 Alpine Linux | 默认；无 root，无真正内核隔离 |
| `ADB` | 经无线调试连接 Shell 守护进程 | HMAC-SHA256 挑战应答、每次重启轮换密钥；双向 Shell、UI 自动化、虚拟显示 |
| `ROOT` | 原生 `chroot` / root shell | 完整设备权限；仅限已授予 root 的用户 |

回退是显式的：`ADB` 不可用时降到 `LOCAL`；`ROOT` 不可用时降到 `ADB`（或 `LOCAL`），并带上 `ROOT_UNAVAILABLE` 标记。UI 与模型都会被告知当前实际档位；依赖系统 Shell 的工具在缺少该能力时不可用。

重要边界：

- `proot` 只是便利设施，**不是安全沙箱**。它与应用同 UID，无法隔离恶意代码。
- `ROOT` 档位等同于完全信任的本地执行。
- 插件与宿主同进程、同 UID；`.ddp` 签名证明的是完整性与发布者连续性，不是隔离。参见[架构总览](/zh/architecture/overview#需要保持的不变量)与仓库根目录的 `SECURITY.md`。
- JVM Host 上，Linux Shell 后端按平台实现（`LinuxShellBackend`、PTY 会话），Shell 会话限定在所属 Bot 的工作区根内。浏览器工具受站点策略与用户接管状态约束，绝不接受模型自己给出的标记。

## Provider 与模型层

模型通过 `core/runtime` 的 `ProviderCatalog` / `ProviderDirectory` 解析：

- **43 个内置 Provider** 来自 Kotlin SDK 的模型目录（API Key 或 OAuth），外加用户配置的任意 OpenAI 兼容端点。
- `ModelConfig` 携带 `providerId`、`modelId` 与 `thinkingLevel`（`off`、`low`、`medium`、`high`、`xhigh`、`max`）。目录会把请求的配置解析为可用的 Provider/模型，模型下线时安全回退。
- 凭据通过 `CredentialStore` 读取，底层是平台密钥存储（Android 使用 Android Keystore 密钥的 AES/GCM；Host 使用加密保险库）。OAuth 流程与 API Key 分开保存。
- 同一层也服务于记忆整合与标题生成，各有自己的模型路由，辅助调用不会阻塞主轮次。
- Provider 失败会以可重试错误加退避呈现；被放弃的调用会干净中止，不会把运行标记为已完成。

## 编写工具

- 声明精确的 JSON Schema、简短的 `description` 与 `promptSnippet`；常驻工具列表就是 Prompt 预算。
- 返回文本加可选的结构化详情用于卡片；绝不要把密钥、令牌或原始凭据写进结果。
- 用 `onUpdate` 表达进度，最终结果保持简洁且有界。
- 尊重 `signal`：在昂贵操作前检查，并让 `CancellationException` 继续向上传播。
- 低频工具优先走延迟路径：声明 `PluginToolExposure.DEFERRED`，让模型用 `tool_search` 找到它，再用 `tool_execute` 执行。
- 不要在工具内部尝试给自己扩权；Bot 策略与路径约束包裹的是工具本身，而不是反过来。

插件侧工具、Hooks 与宿主服务见[运行时 API](/zh/plugins/runtime-api)。
