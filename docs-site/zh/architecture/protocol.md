---
title: 线协议
description: Sora 客户端与自部署中继之间的 @sora/protocol 帧、路由方法、Bot 事件、Memory v3 HTTP 端点、限制与版本规则。
outline: deep
---

# 线协议

`@sora/protocol`（`packages/protocol`，版本 `0.1.4`）是 Sora 设备、桌面端与自部署中继之间通信的唯一规范。包内包含帧类型、运行时校验器、路由方法校验、Memory v3 同步 Schema、HTTP DTO 以及共享 JSON 向量。Kotlin 客户端在 `core/relay/src/jvmCommonMain/.../RelayFrames.kt` 中镜像同一套结构。

## 传输与握手

- **基于 TLS 的 WebSocket**，路径 `/v1/ws`（默认 `wss://<relay-host>:8443/v1/ws`）。每条消息就是一个文本帧里的 JSON 对象，中继不会把多条帧塞进一条消息。
- **基于 TLS 的 HTTP** 用于配对、设备管理与 Memory v3 同步。明文 HTTP 只用于本地开发。
- 客户端在 WebSocket 升级请求中携带 `Authorization: Bearer <device-token>`。
- 客户端的第一帧是 `hello`（`protocolVersion: 2`），中继回复 `hello_ok`；版本不匹配或令牌无效都会关闭连接。客户端为握手设置超时，并以退避策略重连。
- TLS 身份可固定：中继在 `GET /v1/ca` 公布 CA，配对链接携带 CA 的 SHA-256 指纹（`#fp=...`）。客户端固定该 CA，而不是只信任系统证书库。

Schema 固定的常量：

| 常量 | 值 |
|---|---|
| `PROTOCOL_VERSION` | `2` |
| `RELAY_CAPABILITIES` 数量 | 17（`remote-bot`、`groups-v1`、`device-fs`、`remote-terminal`、`mesh-v2`、`memory-v3` 等） |
| 记忆访问作用域 | `PERSONAL`、`WORK_ONLY`、`OFF` |
| 路由方法数 | 89 |
| 错误码数 | 14 |

::: tip 命名历史 —— 遗留的线协议名字
线协议里仍保留了工具确认弹窗时代的名字：`bot.approval` 路由、`bot-approval` 能力、`approval_request` 事件、`approval_changed` 同步类型与 `pendingApprovals` 同步字段。弹窗已从产品中移除；这些名字现在只承载 Bot 的待回答提问（`questions[]`）及其回复。按行为理解，不要按名字理解。
:::

## 帧类型

### 客户端 → 中继

| 类型 | 用途 | 关键字段 |
|---|---|---|
| `hello` | 注册设备 | `protocolVersion`、`deviceId`、`platform`（`android`/`desktop`/`cli`/`unknown`）、`appVersion`、`bots[]`、`capabilities[]` |
| `route` | 向其他设备发起方法调用 | `id`、`to`、`method`、`params` |
| `route_ok` | 成功响应入站路由 | `id`、`result` |
| `route_error` | 入站路由失败响应 | `id`、`code`、`message` |
| `route_event` | 入站路由的流式事件 | `id`、`seq`、`event` |
| `sync_event` | 粗粒度变更通知 | `kind`、`botId`、`sessionId?`、`busy?`、待回答提问计数（见上方命名沿革）、`ts` |
| `ping` | 保活 | — |

### 中继 → 客户端

| 类型 | 用途 | 关键字段 |
|---|---|---|
| `hello_ok` | 接受设备并返回账号快照 | `accountId`、`devices[]`、`memoryVersion`、`capabilities[]?`、`superHost?`、`profile?` |
| `presence` | 设备上线/下线或 Bot 变化 | `deviceId`、`online`、`lastSeen`、`bots?`、`capabilities?` |
| `device_removed` | 设备被吊销或替换 | `deviceId`、`reason`（`revoked` / `replaced`）、`replacedByDeviceId?` |
| `route` | 来自其他设备的入站路由 | 在客户端路由结构上增加 `from` |
| `route_ok` / `route_error` / `route_event` | 响应与流式事件 | 同上 |
| `sync_event` | 其他设备的变更通知 | 必须带 `deviceId` |
| `memory_changed` | 记忆图版本变化 | `version` |
| `groups_changed` | 群组列表或成员变化 | `groups[]` |
| `group_message_changed` | 群消息新增或更新 | `groupId`、`message` |
| `group_reply_changed` | 群成员回复更新 | `groupId`、`reply` |
| `super_host_changed` | Sora 主机所有者变化 | `superHost`、`reason`（`init` / `switch` / `failover_revoke`） |
| `profile_changed` | 账号资料更新 | `profile` |
| `pong` | 保活回复 | — |

`encodeFrame` / `decodeFrameLine` 提供共享向量与测试使用的换行分隔 JSON 形式；实际 WebSocket 流量每条消息就是一个已解析的 JSON 对象。

## 路由方法

路由会指定目标设备（`to`），按固定方法表校验，并且只在目标设备在线时转发。响应与流式事件按路由 `id` 匹配。待处理路由在 30 分钟无活动后被清除，最长不超过两小时（已受理的持续订阅在两端都在线时不在此列）；结果超过 4 MiB 会以 `payload_too_large` 拒绝且不断开连接。

| 家族 | 数量 | 示例 |
|---|---|---|
| `bot.*` | 32 | `bot.prompt`、`bot.dispatch`、`bot.steer`、`bot.follow_up`、`bot.abort`、`bot.state`、`bot.resume`、`bot.history`、`bot.archive_reset`、`bot.archives`、`bot.rewind`、`bot.set_model`、`bot.capabilities.set`、`bot.timers.*` |
| `group.*` | 4 | `group.prompt`（广播或定向，`queue` / `steer`）、`group.stop`、`group.queue.cancel`、`group.queue.promote` |
| `file.*` | 8 | `file.list`、`file.stat`、`file.read_chunk`、`file.write_chunk`、`file.write_cancel`、`file.mkdir`、`file.rename`、`file.delete` |
| `fs.*` | 9 | `fs.roots`、`fs.list`、`fs.stat`、`fs.read_chunk`、`fs.write_chunk`、`fs.write_cancel`、`fs.mkdir`、`fs.rename`、`fs.delete` |
| `artifact.*` | 1 | `artifact.read_chunk` |
| `super.*` | 28 | `super.prompt`、`super.state`、`super.subscribe`、`super.settings.set`、`super.question`、`super.prepare_handover`、`super.cancel_handover`、`super.bot.inspect`、`super.timers.*`、`super.settings.*` |
| `terminal.*` | 7 | `terminal.list`、`terminal.open`、`terminal.subscribe`、`terminal.unsubscribe`、`terminal.input`、`terminal.resize`、`terminal.close` |

校验是方法感知的，不是通用校验。例如：

- `bot.prompt` 要求 `provider` 与 `modelId` 同时出现；图片按魔数校验（JPEG/PNG/WebP/GIF），单次最多 4 张且总载荷有上限。
- `bot.instructions.set` 与 `super.instructions.set` 内容上限 64 KiB。
- 文件与产物分片每次上限 256 KiB，单次传输上限 50 MiB；`file.*` 禁止路径逃逸，`fs.*` 支持 `scopeRoot` 目录隔离与系统/主目录保护。
- `super.*` 的写操作可携带可选的 `expectedEpoch` 拒绝过期 Sora 主机写入；切主中止可通过 `super.cancel_handover` 恢复原主宿主。
- `group.prompt` 携带 `groupId`、`groupMessageId`、可选的 `attempt` 与 `mode`；文本上限 64 000 字符，图片沿用与 `bot.prompt` 相同的魔数校验。
- `bot.dispatch` 必须带 `dispatchId`，文本上限 32 KiB；断线重连后 `bot.state` 用同一个 `dispatchId` 对账，它是幂等键。
- `terminal.open`/`terminal.resize` 的 `cols` 与 `rows` 限定 1–500，`terminal.input` 单次最多 64 KiB，`terminal.open` 的 `cwd` 必须是绝对设备路径。

## Bot 事件

路由内的流式工作放在 `route_event.event` 的 `BotEvent` 中：

| 分类 | 事件类型 |
|---|---|
| 生命周期 | `agent_start`、`agent_end`、`agent_settled`、`error` |
| 文本/推理 | `message_update`（`text_delta` / `reasoning_delta`） |
| 工具 | `tool_call`、`tool_result` |
| 交互 | 待回答提问（携带 `questions[]`，历史事件名见上方命名沿革）、`user_message`、`queue_update` |
| 插件 | `plugin_custom_message` |
| 维护 | `compaction_start` / `compaction_end`、`retry_start` / `retry_end` |
| Sora | `super_event`（`kind` 不超过 64 字符） |
| 派发 | `dispatch_event`（`dispatchId`，`kind` 为 status / completed / failed / aborted） |
| 终端 | `terminal_event`（`terminalId`，`kind` 为 `chunk` / `exit`，`data`、`exitCode`） |

## 同步事件

`sync_event.kind` 取值为 `sessions_changed`、`bot_activity`、`model_changed`、`capabilities_changed`、`super_changed`，外加一个待回答提问计数类型（历史名见上方命名沿革）。同步事件按连接窗口限流；它的作用是提示对端刷新状态，而不是复制数据。

## 错误码

`route_error.code` 与 HTTP `ApiErrorBody.code` 共用同一枚举：

```text
unauthorized · protocol_mismatch · device_offline · bot_not_found · session_not_found
memory_conflict · rate_limited · bad_request · not_found · permission_denied
already_exists · payload_too_large · conflict · internal
```

## Memory v3 HTTP 端点

记忆同步使用同一 TLS 源上的 HTTP，并以设备 Bearer 令牌鉴权。传输的是可合并的记录，而不是整份文档。

| 方法 | 路径 | 请求 | 响应 | 说明 |
|---|---|---|---|---|
| `POST` | `/v3/memory/push` | `MemoryV3PushRequest`：`ops[]`（`block` / `entity` / `event` / `relation` / `proposal`）+ 可选 `consolidationCompletedAt` | `serverSeq`、`appliedCount`、`skippedCount`、`lastConsolidationAt`、`rejected[]` | 单批最多 200 条，请求体 4 MiB；按 `opId` 幂等；失败条目会被报告而不是静默丢弃 |
| `GET` | `/v3/memory/pull?since=<seq>&limit=<n>` | — | `serverSeq`、`hasMore`、`nextSince`、`entries[]` | 默认 limit 200，最大 500；条目携带 `kind`、`deviceId` 与类型化记录 |
| `POST` | `/v3/memory/consolidation-lease` | 可选 `ttlMs`、`minIntervalMs` | `acquired`、`leaseId?`、`holderDeviceId?`、`expiresAt`、`lastConsolidationAt`、`serverSeq` | TTL 30 秒–30 分钟（默认 10 分钟），避免两台设备同时整合同一份记忆 |
| `DELETE` | `/v3/memory/consolidation-lease?leaseId=<id>` | — | `released` | 只有持有者可以释放 |

记录类型为 `block`、`entity`、`event`、`relation`、`proposal`。每条复制记录都带 `id`、`revision`、`updatedAt`、`deletedAt` 与 `updatedByDeviceId`；中继按记录做最后写入者优先（LWW）合并，并拒绝格式非法的操作。各字段有独立上限（例如 block 内容 32 KiB、event 内容 8 KiB、摘要 2 KiB、ID 128 字符）。

## 中继 HTTP 端点

| 方法 | 路径 | 鉴权 | 用途 |
|---|---|---|---|
| `GET` | `/v1/health` | 无 | 版本、协议版本、CA 指纹、能力 |
| `GET` | `/v1/ca` | 无 | 用于固定的 CA PEM |
| `POST` | `/v1/pair/enroll` | 登录密钥或配对码 | 设备注册（持久 `installId` 自动替换同安装旧设备） |
| `POST` | `/v1/pair/code` | 设备令牌 | 为另一台设备生成短期配对码（TTL 10 分钟） |
| `GET` | `/v1/devices` | 设备令牌 | 设备列表，含在线状态与 Bot |
| `PATCH`/`DELETE` | `/v1/devices/:id` | 设备令牌 | 重命名或吊销设备（广播 `device_removed`） |
| `GET`/`PUT` | `/v1/profile` | 设备令牌 | 账号资料 |
| `GET`/`POST`/`PUT`/`DELETE` | `/v1/groups*` | 设备令牌 | 跨端群组增删改、邀请/移出成员与消息同步 |
| `GET`/`PUT` | `/v1/super/host` | 设备令牌 | 当前 Sora 主机所有者（单调轮次） |
| `POST`/`GET` | `/v1/super/snapshot` | 设备令牌 | 推送/读取 Sora 交接快照（上限 8 MiB） |

请求体限制：普通 JSON 64 KiB，记忆推送 4 MiB，Sora 快照 8 MiB；注册请求体 15 秒超时，注册失败默认在 15 分钟窗口内限流 10 次。

## 限制与约束

| 约束 | 值 |
|---|---|
| WebSocket 载荷 | 8 MiB |
| 路由结果 | 4 MiB（超限返回 `payload_too_large`） |
| 路由有效期 | 最长 2 小时，无活动 30 分钟即清除 |
| 待处理套接字/路由 | 全局 256 / 2048，单设备 8 个待处理、64 个活动路由 |
| 单设备可恢复路由 | 12 |
| 同步事件 | 每个连接窗口 30 条 |
| 文件分片/传输 | 256 KiB / 50 MiB |
| 图片附件 | 单次 4 张，单张与总量 base64 均有上限 |
| 终端输入 | 单次 64 KiB |
| 标识长度 | identifier 128 字符、Bot 名 128、头像 base64 64 KiB |

## 版本与兼容

- `PROTOCOL_VERSION` 是整数，只在帧结构破坏性变更时递增。`hello` 版本不符会以 `protocol_mismatch` 拒绝。
- 同一协议版本内只做增量变更：新增可选字段、路由方法、事件类型与错误码。未知路由方法会被显式拒绝（`UnknownRouteMethodError`），绝不静默忽略。
- 能力协商（`RELAY_CAPABILITIES`、`hello.capabilities`、`hello_ok.capabilities`）让对端发现功能，而不是按版本号分支。
- `hello_ok` 与 `memory_changed` 中的 `memoryVersion` 是廉价的"记忆是否变化"信号，便于决定是否拉取。
- 插件兼容性是另一条轴线：`.ddp` 插件使用 `apiLevel`（当前为 7）与 `minHostVersion`，与线协议版本无关。

## 测试向量

`packages/protocol/vectors/` 存放规范帧，供 TypeScript 测试解析，并在 Kotlin 测试中镜像：

| 向量 | 覆盖内容 |
|---|---|
| `client-hello.json` | 带 Bot 与能力的设备注册 |
| `client-route.json` | 发往其他设备的 `bot.prompt` 路由 |
| `server-hello-ok.json` | 含两台设备与记忆版本的账号快照 |
| `server-presence.json` | 设备在线状态更新 |
| `server-route-event.json` | 流式 `message_update` 事件 |

在仓库根运行 `pnpm test` 可同时验证向量与校验器。
