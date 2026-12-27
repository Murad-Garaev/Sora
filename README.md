<div align="center">

<img src="docs/media/mascot.webp" width="92" alt="Sora" />

# Sora

### 把个人 Agent 装进你的手机、电脑和服务器

一套本地记忆，一个统一入口，多个各管一摊的 Bot。<br />
把你手头的设备连起来，不同场景的任务直接交给最顺手的那台去跑。

简体中文 · [English](README.en.md)

<p>
  <a href="https://github.com/Sadami3066/Sora/releases/latest"><img src="https://img.shields.io/github/v/release/Sadami3066/Sora?style=for-the-badge&logo=github&label=%E4%B8%8B%E8%BD%BD&color=2563EB" alt="下载最新版本" /></a>
  <a href="https://sadami3066.github.io/Sora/zh/"><img src="https://img.shields.io/badge/%E6%96%87%E6%A1%A3%E4%B8%8E%E6%8F%92%E4%BB%B6%20API-%E5%9C%A8%E7%BA%BF%E9%98%85%E8%AF%BB-141A24?style=for-the-badge&logo=vitepress&logoColor=white" alt="文档与插件 API" /></a>
  <a href="https://github.com/Sadami3066/Sora/stargazers"><img src="https://img.shields.io/github/stars/Sadami3066/Sora?style=for-the-badge&logo=github&label=Star&color=F59E0B" alt="Star 数" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-2563EB?style=for-the-badge" alt="Apache-2.0" /></a>
</p>

<p>
  <img src="https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+" />
  <img src="https://img.shields.io/badge/%E6%A1%8C%E9%9D%A2-Windows%20%7C%20macOS%20%7C%20Linux-444F63?style=flat-square" alt="Windows、macOS、Linux" />
  <img src="https://img.shields.io/badge/%E4%B8%AD%E7%BB%A7-%E5%8F%AF%E8%87%AA%E6%89%98%E7%AE%A1-6366F1?style=flat-square" alt="中继可自托管" />
  <img src="https://img.shields.io/badge/%E6%95%B0%E6%8D%AE-%E6%9C%AC%E5%9C%B0%E4%BC%98%E5%85%88-0F766E?style=flat-square" alt="本地优先" />
</p>

[这是什么](#这是什么) · [能做什么](#能做什么) · [支持哪些设备](#支持哪些设备) · [群组协作](#群组协作) · [记忆与隐私](#记忆与隐私) · [下载安装](#下载安装) · [插件与扩展](#插件与扩展) · [常见问题](#常见问题)

<br />

<img src="docs/media/hero-cover.webp" width="100%" alt="Sora 工作台：左边是各个 Bot，中间是对话，右边是这个 Bot 自己的文件与终端" />
<br />
<sub>桌面端工作台：左侧切换不同设备上的 Bot 和群组，中间对话，右侧直接查看对应 Bot 的文件、浏览器和终端。</sub>

</div>

---

## 这是什么

Sora 是一个本地优先的多端个人 Agent，可以直接装在你的手机、电脑和服务器上运行：

- 装在手机上，能帮你操作 App、记日程、整理本机文件；
- 装在电脑上，能读写代码、跑命令、操作浏览器；
- 装在服务器上，适合 7×24 小时挂着跑耗时任务或定时脚本。

设备配对后，它们会共享同一份记忆。平时你只需要在 **Sora** 主对话里交代要做什么，它会自己判断该交给哪台设备上的哪个 **Bot**；如果事情很明确，也可以直接点开某个 Bot 单聊。

| 概念 | 实际作用 |
| --- | --- |
| **Sora** | 你的主入口，保存你的个人记忆，负责理解需求并把任务分派给对应的 Bot 或群组 |
| **Bot** | 跑在某台设备上的长期助手，有自己独立的模型配置、工具权限、工作目录和提示词 |
| **群组** | 把几个不同职责（甚至不同设备）的 Bot 拉到一起，共用一个工作目录协作完成项目 |

几点基本原则：

- **真正动手干活**：不只是陪聊，而是能直接操作文件、终端、浏览器和手机 App。
- **本地优先**：没有账号体系，也没有云端数据库，直接填你自己的模型 API Key 或 OAuth 就能用。
- **关键节点由你决定**：碰到需要确认、输入验证码或做取舍的地方，会把问题交回给你，不会自作主张。
- **每个 Bot 维护一条连续会话**：它会记得之前聊过什么、做过什么；想开新上下文时随时可以归档，旧记录会保留为只读历史。

---

## 平时怎么用

几个比较典型的使用场景：

- **日常信息整理**：早上打开手机，Sora 已经按定时任务把今天的日程、待回复邮件和昨晚收藏的文章要点汇总成了一张卡片。你顺手说一句把下午的会改到四点，它直接修改日程并提醒你通知相关同事。
- **远程改代码**：电脑开着，你让它把某个仓库的登录 bug 修掉并跑一遍测试。Sora 会把任务交给电脑上的开发 Bot 去读代码、改文件和跑单测；就算你临时离开工位，在手机上也能实时看到进度，随时插话补充要求。
- **跨设备接力**：在手机上拍了几张图，想修一下再配文发布。手机把原图传给电脑上的 Bot 处理排版，成品自动回到手机对话里，看一眼没问题就能直接发。

事情可以横跨几台设备，但对你来说只需要盯住一个对话窗口。

---

## 能做什么

### 手机端

- **后台操作 App**：通过后台虚拟屏打开应用、点击、输入、填表，不打断你前台正常用手机。
- **日程与提醒**：一句话记下日程、待办和提醒；通知整理可以通过插件扩展。
- **本机文件处理**：整理、重命名和归档截图、录音和下载的文件。
- **随手生成小工具**：比如想要一个临时记账页或计算器，直接让它写一个 Miniapp 放到桌面上用。
- **多种唤起方式**：支持语音输入、系统分享面板接入，以及长按电源键呼出悬浮助手。

### 桌面端

- **写代码与跑测试**：读仓库、改代码、在终端里执行命令；耗时较长的任务会放到后台跑，跑完后回报结果。
- **浏览器自动化**：查资料、填表、抓数据、登录网页后台。遇到验证码或支付环节，你可以随时接管那个标签页，手动操作完再交回去。
- **文档与资料整理**：把零散的素材整理成文档、表格或汇报提纲。
- **调用本地命令行**：你本机装的脚本、CLI 和构建工具都能直接用。

### 服务器端

- **长任务托管**：数据抓取、批处理、训练脚本、定时备份，网络断开重连后也能继续。
- **定时与长期目标**：支持周期性汇报（比如每天早上八点发一份简报），也支持按阶段推进一个跨天或跨月的长期目标。

### 跨设备协作

- 手机拍照传给电脑修图，成品直接回传到手机；
- 手机录音交给电脑转写整理，结果回到手机查看；
- 电脑上生成的文件或安装包，手机上直接预览、转发。

### 群组分工

- 可以按项目建群，比如把前端、后端、测试三个 Bot 拉进同一个代码项目，或者把文案、美工、排期拉进内容群。
- `@` 谁就由谁接手，其他人不会乱插话；每条回复和生成的产物都会标明出处。
- 可以给群里的特定成员单独设定时任务，到点自动在群里汇报。

### 可控的长期记忆

- 会逐步记住你的习惯、常联系的人、手头正在推进的事，以及之前踩过的坑。
- 所有记忆都可以直接查看、编辑或回退，不是黑箱。
- 每个 Bot 可以单独设置记忆权限：共享记忆、独立记忆，或者完全关闭。

### 插件、Skills 与 MCP

- **官方插件**：目前已内置高德地图、飞书、铁路 12306、滴滴、酒店预订、邮件、企业微信、小米云等常用服务。
- **Skills**：把常用的提示词、工具和步骤打包成技能，以后一句话就能复用。
- **MCP**：支持接入你自己的工具服务（支持 Streamable HTTP 和 OAuth）。
- **模型自由选择**：内置 43 家模型服务商，也支持接入 Ollama、LM Studio、vLLM 等任意 OpenAI 兼容的本地模型端点。

---

## 支持哪些设备

| 形态 | 安装包 | 适合做的事 | 常见场景 |
| --- | --- | --- | --- |
| **手机** | Sora Android（Android 10+） | 操作 App、收发通知、拍照录音、获取定位 | 出门在外、随手记录、临时查进度 |
| **桌面** | Sora 桌面端（Windows / macOS / Linux） | 大屏看代码、跑终端、操作浏览器 | 写代码、写文档、管理多端任务 |
| **命令行** | `sora` CLI | 写脚本、SSH 远程调用、接入 CI | 服务器运维、自动化流水线 |
| **服务器** | `sora` Host（无界面） | 长时间挂机、吃算力的后台任务 | 定时任务、数据处理、持续运行 |

只装一台设备就能完整使用。如果需要多端互通，可以在任意机器上起一个自托管的 **Relay** 中继服务，一条命令启动，手机扫码即可配对。

桌面端为每个 Bot 准备了独立的工作台：切到哪个 Bot，右侧边栏就会自动切换到它对应的文件目录、浏览器和终端，互相隔离。

---

## Sora、Bot 和群组的关系

```mermaid
flowchart LR
    U["你"] --> S["Sora 主对话"]
    S --> B1["手机上的 Bot"]
    S --> B2["电脑上的 Bot"]
    S --> G["群组"]
    G --> B2
    G --> B3["服务器上的 Bot"]
    B1 --> R["结果回到同一个对话"]
    B2 --> R
    B3 --> R
```

- **Sora 负责统一调度**：你提出需求后，它判断该由哪台设备上的哪个 Bot 处理，直接把任务派发过去。
- **Bot 是具体的执行者**：每个 Bot 维护一条连续会话，拥有自己的模型、工具、技能、记忆范围和工作目录。
- **群组用于多人并行**：把多个 Bot 放进同一个项目目录里分工协作，结果统一汇总在群聊里。
- 无论任务在后台分给了哪台设备，进度和产物最终都会回到你发起对话的界面。

---

## 五分钟上手

**1. 安装客户端**
手机装 APK，电脑装桌面端。先在一台设备上用起来就行。

**2. 配置模型**
在设置里填好 API Key，或者走 OAuth 登录；如果本地跑了模型，直接填 OpenAI 兼容地址也可以。配好就能直接对话。

**3. 建第一个 Bot**
不知道怎么配的话，可以先试试这三个常见方向：

- **资料整理**：读文档、提炼要点、出笔记或复习题。
- **代码助手**：读仓库、改代码、跑测试。
- **内容运营**：写文案、改图、做排版。

**4. 连接第二台设备（可选）**
在任意一台机器上用 Docker 或源码起一个 Relay，另一台设备扫码配对。连上之后，在手机上就能直接给电脑派任务。

**5. 设置定时或长期目标（可选）**
需要周期性跑的任务，可以直接建个定时器或长期目标，让它按计划自动推进并汇报。

完整步骤见[快速开始文档](https://sadami3066.github.io/Sora/zh/guide/getting-started)。

---

## 界面预览

### 桌面端界面

<table>
<tr>
<td width="33%" valign="top">
<img src="docs/media/screenshots/desktop-bot.webp" width="100%" alt="单个 Bot 的对话与产物展示" />
<br />
<sub><b>独立的 Bot 对话</b><br />调用了哪些工具、生成了什么文件，过程清晰可见</sub>
</td>
<td width="33%" valign="top">
<img src="docs/media/screenshots/desktop-group.webp" width="100%" alt="群组里多个 Bot 并行回复" />
<br />
<sub><b>群组协作</b><br />多个 Bot 共用一个项目，@ 指定分工，回复按序展示</sub>
</td>
<td width="34%" valign="top">
<img src="docs/media/screenshots/desktop-terminal.webp" width="100%" alt="右侧栏里的远程终端" />
<br />
<sub><b>远程终端</b><br />在桌面端直接连上另一台设备的 shell</sub>
</td>
</tr>
</table>

### Android

<table>
<tr>
<td align="center" width="25%">
<img src="docs/media/screenshots/android-group.jpg" width="100%" alt="移动端群组" />
<br />
<sub><b>手机端群组</b><br />随时 @ 不同设备上的 Bot 干活</sub>
</td>
<td align="center" width="25%">
<img src="docs/media/screenshots/android-virtual-screen.jpg" width="100%" alt="后台虚拟屏操作 App" />
<br />
<sub><b>后台操作 App</b><br />在虚拟屏里完成点击、输入和滑动</sub>
</td>
<td align="center" width="25%">
<img src="docs/media/screenshots/android-plugins.jpg" width="100%" alt="签名插件市场" />
<br />
<sub><b>签名插件</b><br />高德、飞书、12306、滴滴、酒店、邮件等</sub>
</td>
<td align="center" width="25%">
<img src="docs/media/screenshots/android-home.jpg" width="100%" alt="Android 主界面" />
<br />
<sub><b>多入口唤起</b><br />主界面、悬浮助手、长按电源键</sub>
</td>
</tr>
</table>

---

## 群组协作

在 Sora 里，一个群组对应一个具体项目：里面有一个共享工作目录，以及来自不同设备的几个 Bot。

- **共享目录**：群里的 Bot 读写同一个文件夹，交接中间产物不需要来回传文件。
- **`@` 定向触发**：`@前端` 就只有前端 Bot 响应，不会互相抢话；不指定对象时，全员收到并各自回复。
- **并行执行**：多个 Bot 可以同时跑任务，各自流式返回进度。
- **产物直出**：图片、文档、代码或报告直接在群里预览和下载。
- **按成员定时**：可以单独给某个成员设周期任务，比如每天早上九点检查构建状态并汇报。
- **交给 Sora 统筹**：如果懒得自己拆任务，可以直接丢给 Sora，由它来分工、跟进度并汇总结果。

---

## 记忆与隐私

### 记忆机制

Sora 会记录你的使用偏好、常联系的人物关系、正在跟进的事项，以及之前任务总结出的经验。

这些数据存在本地的 SQLite 数据库里，后台会定期做整理（合并重复记录、归档过期内容、补全遗漏）。你可以随时打开记忆面板查看、修改或回退历史版本。

### 数据存储位置

| 内容 | 本地路径 |
| --- | --- |
| 各 Bot 的工作区 | `~/.sora/bots/<id>/workspace` |
| 对话记录 | 每个 Bot 对应一个本地 JSONL 文件 |
| 长期记忆 | `~/.sora/memory/memory.db` |
| 群组、定时、技能与 MCP 配置 | `~/.sora/groups`、`timers`、`skills`、`mcp.json` |

### 哪些数据会离开本机

- 发往**你自己配置的模型服务商**的对话上下文和工具返回结果；
- 你主动启用的**插件和 MCP 服务**自身发起的外部请求；
- 使用自托管 Relay 时，中继只负责加密转发流量，不落盘保存对话内容。

项目没有账号系统，也不做日活统计和遥测上报。

### 安全边界说明

有些技术前提需要提前说清楚：

- 模型推理本身需要联网；如果想完全离线，请自行接入本地模型。
- 手机内置的 Alpine 环境是用户态容器，**不是安全沙箱**；开启 Root 权限档位后会调用系统 root。
- 插件安装时会做签名校验，但插件运行在 App 进程内，请只从官方市场或你信任的来源安装。
- 远程终端相当于把 shell 权限交给已配对的设备，配对时请确认对象可信。
- 文件读写带有路径保护，会默认拦截 `.ssh`、`.git` 等敏感目录。

---

## 下载安装

前往 [GitHub Releases](https://github.com/Sadami3066/Sora/releases/latest) 获取各平台的正式安装包，同页附有 `SHA256SUMS.txt` 校验文件。

| 平台 | 发布包 | 系统要求 |
| --- | --- | --- |
| Android | 官方签名通用 `.apk` | Android 10+（内置 Alpine 环境需 `arm64-v8a`） |
| Windows | `*-setup.exe` / `*-portable.exe` | Windows 10/11（`x64`） |
| macOS | `.dmg` / `.zip`（`arm64` / `x64`） | macOS 12+ |
| Linux | `AppImage` / `.deb` / `.rpm` / `.tar.gz` | Linux `x86-64` |
| 命令行 Host | `sora-host-<version>-<platform>.tar.gz` / `.zip` | 内置精简 JVM |
| 自托管中继 | `ghcr.io/sadami3066/sora-relay:latest` 或源码包 | 容器需 `x86-64`；源码需 Node.js 24+ |

<details>
<summary>展开：自建中继（Relay）与旧版本升级</summary>

1. 用 Docker 启动中继（公网部署请参考[自部署指南](https://sadami3066.github.io/Sora/zh/guide/self-hosting-relay)配置 TLS）：

```bash
docker run -d --name sora-relay \
  -p 8443:8443 -v sora-relay-data:/data \
  ghcr.io/sadami3066/sora-relay:latest
```

2. 或者直接从源码启动（会自动签发局域网证书并打印配对二维码）：

```bash
pnpm install
./apps/relay/scripts/dev-relay.sh
```

- 如果是从早期 Android 版本升级，请先看[安装与升级说明](https://sadami3066.github.io/Sora/zh/guide/getting-started#在-android-上安装)。

</details>

---

## 插件与扩展

- **`.ddp` 插件**：类似轻量扩展包，可以给 Sora 新增工具、技能和交互卡片。插件包使用 Ed25519 签名校验，市场目录使用 ECDSA 签名。
- **官方插件**：内置高德、飞书、12306、滴滴、酒店、邮件、企业微信、小米云等，连同示例包共 9 个。
- **Skills**：把常用的提示词、工具和工作流打包成技能，跨 Bot 复用。
- **MCP**：接入你自己的服务，支持按 Bot 单独授权。
- **模型生态**：内置 43 家服务商，随时切换，也支持本地模型。

想自己写插件，可以看[插件开发文档](https://sadami3066.github.io/Sora/zh/plugins/overview)。

相关仓库：[Sora-KotlinSDK](https://github.com/Sadami3066/Sora-KotlinSDK)（智能体核心 SDK）· [Sora-Market](https://github.com/Sadami3066/Sora-Market)（签名市场目录）· [Sora-Maven](https://github.com/Sadami3066/Sora-Maven)（Maven 制品库）。

---

## 后续计划

下面这些功能还在规划中，**目前还没有实现**，先列出来避免误解：

- **IM 接入**：直接在微信、飞书、Telegram 里给 Sora 发消息，不用切回 App。
- **状态感知**：结合手机通知、手表运动睡眠数据和当前前台应用，判断什么时候该提醒、什么时候保持安静。
- **主动提醒**：当承诺的事项临近截止或服务器出现异常时，由 Sora 主动来找你。

---

## 常见问题

**需要注册账号吗？**
不需要。装好后填上自己的模型 API Key 就能用。

**必须部署服务器或中继吗？**
不需要。单台设备就能使用完整功能；只有需要跨设备联动时才要起一个 Relay，一条命令就能跑起来。

**对话记录会上传到云端吗？**
不会，所有记录都存在本机。只有发给模型服务商的请求上下文会离开设备，用哪家完全由你决定。

**支持哪些模型？**
内置 43 家模型服务商，也支持接入本地模型。每个 Bot 都可以单独指定默认模型和思考深度。

**手机端不 Root 能用吗？**
可以。操作 App、管日程、处理文件、生成小工具和语音对话都不需要 Root；有更深度需求时可以再开无线 ADB 或 Root 档位。

**有 iOS 版吗？**
目前支持 Android、Windows、macOS、Linux 和命令行，暂时还没有 iOS 版。

**插件安全吗？**
安装时会校验签名，不过插件运行在 App 进程内，建议只从官方市场或你信任的渠道安装。

**会不会误操作我的文件或应用？**
权限按档位控制，敏感目录默认拦截；无论是浏览器、终端还是手机界面，你都可以随时手动接管。

**多台设备怎么连起来？**
在其中一台机器上起 Relay，另一台扫码配对即可。连上后就能互相派发任务、看文件和开远程终端。

**数据怎么备份？**
所有数据都在 `~/.sora` 目录下，直接拷贝这个文件夹就是完整备份。

---

## 社区

<table>
<tr>
<td width="200" align="center">
<img src="docs/media/wechat-group-qr.jpg" width="168" alt="Sora 微信交流群二维码" />
<br />
<sub><b>微信交流群</b></sub>
</td>
<td valign="middle">

- **微信交流群**：扫码进群交流用法、反馈 bug 或提需求。
- **LINUX DO**：项目最初的想法和不少改进都来自 [LINUX DO](https://linux.do) 社区，也欢迎去那边讨论。
- **在线文档**：[中文文档站](https://sadami3066.github.io/Sora/zh/) · [插件 API](https://sadami3066.github.io/Sora/zh/plugins/overview) · [架构总览](https://sadami3066.github.io/Sora/zh/architecture/overview)

</td>
</tr>
</table>

<p align="center">
  <img src="docs/media/star-history.svg" alt="Sora Star 增长曲线" width="720" />
</p>

---

## 参与贡献与开源协议

- 贡献指南见 [CONTRIBUTING.md](CONTRIBUTING.md)；安全漏洞请按 [SECURITY.md](SECURITY.md) 私下反馈。
- 更新日志见 [CHANGELOG.md](CHANGELOG.md) 和 [plugins/CHANGELOG.md](plugins/CHANGELOG.md)。
- 基于 [Apache License 2.0](LICENSE) 开源，第三方依赖声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

---

<details>
<summary>技术细节：架构、模块与从源码构建</summary>

### 运行时拓扑

```mermaid
flowchart LR
    subgraph Client["客户端"]
        AND["Android (Compose)"]
        DESK["桌面端 (Electron + React)"]
        CLI["sora CLI"]
    end

    subgraph Host["JVM 宿主 (apps/host · Ktor)"]
        API["HTTP / SSE · Bot / 群组 / 终端"]
    end

    subgraph Core["共享 KMP 运行时"]
        RT["core/runtime · 会话 / 记忆 / 定时 / 群组"]
        RELAYC["core/relay · 跨端派发 / fs / 终端"]
    end

    subgraph Relay["可选自托管中继"]
        RLY["@sora/relay (Node 24 · SQLite)"]
        PROTO["@sora/protocol · 89 个方法"]
    end

    AND --> RT
    DESK <--> API
    CLI --> API
    API --> RT
    RT --> RELAYC
    AND <-->|"WSS · CA 指纹固定"| RLY
    RELAYC <-->|"WSS · bot.dispatch / group.* / fs.* / terminal.*"| RLY
    RLY --- PROTO
```

### 仓库模块

| 路径 | 技术栈 | 职责 |
| --- | --- | --- |
| `core/runtime-api/` | Kotlin JVM | 纯契约层：工具、记忆、运行态接口 |
| `core/runtime/` | Kotlin Multiplatform | JSONL 会话引擎、Sora/群组编排、Memory v3、`goal`/`job`、定时器、Skills、MCP |
| `core/relay/` | Kotlin Multiplatform | Relay 客户端、跨端 Bot/群组路由、远程终端流、产物传输与切主 |
| `apps/android/` | Kotlin · Compose | Android 客户端、悬浮助手、Alpine/proot、无线 ADB、虚拟屏、`:design`、`:plugin-api` |
| `apps/host/` | Kotlin · Ktor · Clikt | JVM 宿主、`sora` CLI、REST/SSE API、PTY 与浏览器桥接 |
| `apps/web/` | React 19 · TypeScript · Vite | 桌面与 Web 工作台、per-Bot 侧边面板、群组视图 |
| `apps/desktop/` | Electron · TypeScript | 原生窗口壳、托盘、`sora://` 深链、多作用域浏览器宿主 |
| `apps/relay/` | Node.js 24 · TypeScript · SQLite | 自托管中继：配对、路由、切主、记忆同步 |
| `packages/protocol/` | TypeScript | Relay 线协议与跨语言测试向量（89 方法，`PROTOCOL_VERSION=2`） |
| `plugins/` | Kotlin · `.ddp` | 官方插件、`mcpui-demo` 示例与模板 |
| `docs-site/` | VitePress | 中英双语文档与插件 API |

### 从源码运行

构建需要 **JDK 21**（编译 Android 或插件还需 **Android SDK 36**）、**Node.js 24+** 以及根目录 `package.json` 指定的 **pnpm** 版本。

```bash
# 桌面端工作台（Host + Web + Electron）
pnpm install
pnpm build:web
./scripts/gradlew-locked -Psora.hostOnly=true :apps:host:installDist --no-daemon
pnpm dev:desktop

# TypeScript 类型检查与测试
pnpm check:ts

# 共享核心与 Host 测试（无需 Android SDK）
./scripts/gradlew-locked -Psora.hostOnly=true \
  :verifyModuleBoundaries :core:runtime:jvmTest :core:relay:jvmTest :apps:host:check

# 本地预览文档站
pnpm dev:docs
```

如果需要联调同级目录下的 `../Sora-KotlinSDK`，加上 `-Psora.localSdk=true` 或设置环境变量 `SORA_LOCAL_SDK=1`。

</details>
