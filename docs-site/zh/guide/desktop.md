---
title: 桌面端指南
description: 使用 Sora 桌面工作台 —— 对话、Bot 与群组、文件、本机与远程终端，以及智能体可操控的内置浏览器。
outline: deep
---

# 桌面端指南

桌面端由 Electron 外壳、本地 JVM 宿主服务与 React 工作台组成。桌面工作台把对话、文件、改动、终端与浏览器放在一起。配对是双向的：电脑可以执行手机派发的任务，终端面板也可以在已配对设备上打开 Shell。

## 各层的分工

| 层 | 职责 |
| --- | --- |
| **Electron 外壳**（`apps/desktop`） | 窗口生命周期、原生菜单与托盘、`sora://` 深链、IPC 桥接与内置浏览器宿主。 |
| **工作台**（`apps/web`） | React 界面：对话、Bot、群组、文件、预览、按 Bot 隔离的工作台面板（文件、终端、浏览器）以及管理中心。 |
| **宿主服务**（`apps/host`） | 由应用自动管理的 Kotlin/JVM 常驻服务：会话引擎、工具、Memory v3、定时任务、中继客户端，以及本机回环的 HTTP/SSE 接口。 |

外壳会自动启动和停止宿主服务。如果你单独运行界面，请先启动宿主服务：

```bash
sora serve --port 18789
sora web
```

`sora serve` 会打印本机回环地址，并把访问令牌保存在 `~/.sora` 下；`sora web` 会直接打开已认证的工作台。

## 安装

从 [GitHub Releases](https://github.com/Sadami3066/Sora/releases/latest) 下载对应平台的安装包。

| 平台 | 安装包 |
| --- | --- |
| Linux | `AppImage`、`deb`、`rpm`、`tar.gz`（x86-64） |
| macOS | `dmg`、`zip`。选择 Apple 芯片（`arm64`）或 Intel（`x64`）对应的文件。 |
| Windows | `*-setup.exe` 安装程序、`*-portable.exe` 便携版（x64） |

用户数据位于 `~/.sora`，所有 Bot 与会话共享同一数据目录。维护者密钥从 `~/.config/sora/secrets` 读取。

### 从源码运行

```bash
pnpm install
./gradlew :apps:host:installDist --no-daemon
pnpm --filter @sora/web build
pnpm dev:desktop
```

## 工作台

左侧边栏包含：

- **Sora** —— 协调会话，固定在顶部。
- **群组** —— 共享项目，含成员 Bot、共享工作目录与项目说明。
- **Bot** —— 本地助手身份，各自拥有头像、指令、工作区目录、工具策略与记忆范围；已配对设备上的 Bot 会带设备标签出现在同一列表里。
- **对话** —— 按 Bot 分组的会话，支持置顶、归档、重命名、导出与删除。
- **功能** —— 定时任务、技能与 MCP 连接器。
- **设置** —— 外观、服务商与模型、配对、已归档对话、记忆、定时任务、技能、MCP 与诊断。

右侧工作台由若干面板组成，每个 Bot、群组与 Sora 各有一套：

| 面板 | 作用 |
| --- | --- |
| **文件** | 浏览、搜索、上传、重命名、删除当前作用域工作目录内的文件；目录是 git 仓库时，标题处还会显示分支与改动文件数。 |
| **预览** | 查看或编辑文本、代码、图片与 PDF，支持源码/预览模式，并可把文件引用到对话。 |
| **终端** | 当前作用域的真实 Shell，支持重启与清屏。若 Bot 在已配对设备上，面板会改为在那边打开 PTY，而不是本机 Shell。 |
| **浏览器** | 下文介绍的内置桌面浏览器；它只存在于本机，因此远程作用域下不显示。 |

工作台状态按作用域隔离：标签页、文件浏览器目录、草稿、浏览器标签与终端会话不会在两个 Bot 之间串台。设置与 Bot 配置自动保存，保存徽标会提示尚未落盘的改动。

智能体的工具调用会以实时过程卡片的形式出现在对话里，命令、编辑与浏览器操作都能随时跟进。

## 内置浏览器

打开**浏览器**面板，可以在对话旁边浏览本地开发服务器、文档或任意网页。

- 地址栏支持输入 URL 或搜索词，提供标签页、历史、下载、书签、页内查找与缩放。
- **智能体操控** —— 当 Sora 正在操作页面（`navigate`、`click`、`type`、`scroll`、`screenshot`）时，顶部会显示「Sora 正在控制此页面」。
- **接管 / 恢复** —— 点击**接管**可立即暂停自动化，自己操作页面；准备好后再点击**恢复 Sora** 交还控制权。
- **元素截取** —— 开启元素选择器，点击页面任意元素，可附加评论与截图，直接发送到 Bot 对话或 Sora 调度。
- **站点规则** —— 站点级规则支持 `allow`、`ask`、`deny`；`deny` 的站点会完全禁止自动化。
- **引用页面到对话** —— 把当前页面上下文发送进对话。

因此它适合重复填表、检查刚部署完的服务、收集视觉参考等场景 —— 而且人和智能体可以随时切换控制权。

## 会话与上下文

- 磁盘上的会话日志是唯一事实来源；会话列表、置顶、归档与未读数都由它派生。
- `/compact` 压缩过长的会话；上下文环显示每轮的 token 与费用明细。
- **回退**可以把会话退回到你某一轮输入之前，方便补上上下文重新提问；Bot 本身始终只有一条连续会话，可归档并重置。
- 单条消息最多可附加 20 个文件。

## 命令行

同一套宿主二进制提供了**面向智能体与程序调用的 CLI**（`sora`）。命令默认会通过 `~/.sora/cache/serve.lock` 自动附着到运行中的 `sora serve` / 桌面端宿主服务（保证中继、远程 Bot、群组与 Super 在线且避免双进程冲突），无常驻服务时自动拉起临时进程内回环服务（`--daemon auto|attach|standalone`）。

| 命令 | 用途 |
| --- | --- |
| `sora init` | 初始化 `~/.sora`，选择默认服务商与模型、保存密钥，可选立即配对中继。 |
| `sora serve` / `sora web` | 运行后台宿主服务，或打开由本地宿主支撑的 Web 工作台。 |
| `sora daemon status / reload / stop` | 查看、重载或停止运行中的宿主服务。 |
| `sora status` / `sora doctor [--json] [--export]` | 查看服务状态或运行诊断（支持 JSON 与脱敏 Markdown 导出）。 |
| `sora bot list / show / add / update / rm / config` | 管理本机与远程 Bot。 |
| `sora bot policy / instructions / models / set-model` | 查看或更新 Bot 权限策略、`AGENTS.md` 与模型。 |
| `sora bot send / steer / followup / abort / retry / compact / reset / rewind` | 驱动本机或远程 Bot 对话、纠偏、追加跟进、回退或重置。 |
| `sora bot history / archives / archive-read / export / goal / jobs` | 读取历史与归档、导出 JSONL、控制目标与后台任务。 |
| `sora group list / show / create / update / delete / invite / kick / messages / send / stop / retry` | 创建并驱动跨端群组（支持 `@mention` 与附件）。 |
| `sora super status / host / models / set-model / team / send / abort / compact / reset / inspect / stop-bot / settings / instructions / card` | 控制 Super 协调器、主设备切换、团队与被派发 Bot。 |
| `sora term list / open / send / read / close` 与 `sora exec` | 管理本机/远程 PTY 终端，或非交互执行命令并透传退出码。 |
| `sora fs roots / ls / read / download / upload / mkdir / mv / rm / search / git-status / git-diff` | 操作本机/远程 Bot 工作区或设备文件系统根目录。 |
| `sora artifact fetch` | 下载 Bot 会话或群组中交付的产物文件。 |
| `sora question list / answer / dismiss` | 查看并响应 Bot、Super 与群组的待确认提问。 |
| `sora provider list / set-key / rm-key / default` | 管理内置服务商、密钥与全局默认模型。 |
| `sora provider custom list / add / update / rm / discover` 与 `web-search` | 管理自定义第三方服务商（请求头、compat、模型发现）与搜索密钥。 |
| `sora config list / get / set` | 读取或更新宿主配置（包括 `servePort`、默认模型与行为项）。 |
| `sora relay pair / login / status / allow-remote / logout` 与 `devices list / rename / revoke` | 配对并管理中继账号与已配对设备。 |
| `sora mcp list / add / toggle / import / rm / test` | 管理 stdio 与 HTTP MCP 连接器。 |
| `sora skill list / show / install / toggle / rm` 与 `sora market list / install` | 管理技能与安装市场条目。 |
| `sora timer list / add / toggle / run-now / rm` 与 `sora inbox list / mark / clear / rm` | 管理跨端定时任务与复核收件箱。 |
| `sora memory status / snapshot / blocks / entities / events / event-add / event-rm / consolidate / sync / export` | 查看、写入、整理、导出并同步记忆。 |
| `sora service install / start / stop / status / logs` | 把宿主服务安装为系统后台服务。 |

程序化选项包括：`--json`（stdout 输出纯净 JSON/JSONL，杂散日志自动重定向至 stderr）、`--mode text|json|rpc`（`--mode rpc` 基于宿主与 SSE 提供 stdio JSON-RPC 2.0）、`--daemon auto|attach|standalone`、`--relay-wait <秒>`、`--bot`、`--group`、`--mention`、`--super`、`--attach <文件>`、`--image <图片>`、`@file` 简写、`--steer`、`--followup`、`--async`、`--timeout <秒>`、`--on-question fail|dismiss|wait`、`-p/--print`、`-c/--continue`、`-r/--resume`、`--model provider/model` 以及 `--thinking off|low|medium|high|xhigh|max`。

退出码约定：`0` 成功，`1` 运行或远程错误，`2` 参数/校验错误，`3` 服务不可用/忙碌/冲突，`4` 超时，`5` 出现待人工确认的提问（`--on-question fail`）。

## 通过中继配对

接入自建中继后，桌面端就成为网状网络中的一台设备：

1. 部署中继 —— 见[自部署中继](/zh/guide/self-hosting-relay)。
2. 在应用内打开配对页面，粘贴配对链接；链接中的 CA 指纹会被强制校验。
3. 已配对设备上的 Bot 会带设备标签出现在同一个侧边栏里：可以直接打开、加入群组，或交给 Sora 派发。

在线状态由真实的 WebSocket 连接推导；宿主服务停止时，其它设备只会看到这台设备离线。

## 定时任务、技能与连接器

- **定时任务**按节奏对某个会话运行提示：一次、每天、工作日、周末或每周。
- **技能**是打包好的能力说明 —— 内置、导入或由插件提供 —— Bot 可以用 `/skill:<名称>` 调用。
- **MCP** 服务器通过 Model Context Protocol 提供外部工具；诊断页面可以逐个测试连接。

## 常见问题

- **工作台连不上本地服务** —— 先用 `sora status` 确认宿主服务正在运行；若访问令牌已更换，用 `sora serve --rotate-token` 重启后重新打开工作台。
- **远程 Bot 没有终端** —— 终端面板要求对端设备声明 `remote-terminal` 且开启远程访问；关闭远程访问的设备只提供只读能力。
- **浏览器操作被暂停** —— 检查接管提示与站点权限规则；`deny` 规则会完全阻止自动化。
- **端口被占用** —— 给 `sora serve` 传 `--port 0` 让它自动选择空闲端口。
