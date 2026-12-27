import { HostClient } from "../api/hostClient";
import type {
  DiscoverCustomModelsPayload,
  HostAgentDocDto,
  HostArchivedSessionDetailDto,
  HostArchivedSessionSummaryDto,
  HostBotDto,
  HostBotInspectDto,
  HostBotModelsResponse,
  HostBotPolicyDto,
  HostCompactResponse,
  HostCustomModelDto,
  HostCustomProviderDto,
  HostDeviceFsRootsResponse,
  HostDispatchedCardDto,
  HostDoctorReportDto,
  HostFsListResponse,
  HostFsReadResponse,
  HostGitDiffResponse,
  HostGitStatusResponse,
  HostGoalDto,
  HostHealthDto,
  HostInboxItemDto,
  HostInstalledSkillDto,
  HostJobSnapshotDto,
  HostMarketCatalogResponse,
  HostMcpServerDto,
  HostMemoryFullSnapshotResponse,
  HostMemoryPreferencesDto,
  HostPendingQuestionDto,
  HostProviderDto,
  HostRelayDeviceDto,
  HostRelayStatusDto,
  HostResetBotSessionResponse,
  HostSaveTimerRequest,
  HostSessionDetailDto,
  HostSettingsDto,
  HostSkillContentResponse,
  HostSlashCommandDto,
  HostSseEvent,
  HostStagedAttachmentDto,
  HostStatusDto,
  HostSuperHostResponseDto,
  HostSuperSettingsDto,
  HostSuperStateResponse,
  HostSuperTeamBotDto,
  HostSwitchSuperHostResponse,
  HostTimerDto,
  HostUpsertMcpRequest,
  HostWebSearchProviderDto,
  HostWorkspaceFileListResponse,
  HostWorkspaceFileReadResponse,
  QuestionAnswerInput,
  SaveCustomProviderPayload,
} from "../api/types";
import { createMockDataBundle, MOCK_PHONE_DEVICE_ID, MOCK_SELF_DEVICE_ID, type MockDataBundle } from "./mockFixtures";

type EventListener = (ev: HostSseEvent) => void;

const okHealth = (): HostHealthDto => ({ ok: true, version: "2.0.3-preview" });

function clone<T>(v: T): T {
  return JSON.parse(JSON.stringify(v)) as T;
}

export class MockHostClient extends HostClient {
  private data: MockDataBundle;
  private listeners = new Set<EventListener>();
  private streamTimers = new Map<string, ReturnType<typeof setTimeout>[]>();
  private nextId = 1000;

  constructor() {
    super({ baseUrl: "http://mock.local", token: "mock-preview-token" });
    this.data = createMockDataBundle();
  }

  private emit(ev: HostSseEvent): void {
    for (const listener of this.listeners) {
      listener(ev);
    }
  }

  private clearStreamTimers(key: string): void {
    const timers = this.streamTimers.get(key);
    if (timers) {
      for (const t of timers) clearTimeout(t);
      this.streamTimers.delete(key);
    }
  }

  setSimulatedHostOffline(offline: boolean): void {
    if (offline) {
      const phone = this.data.relayDevices.find((d) => d.deviceId === MOCK_PHONE_DEVICE_ID);
      if (phone) phone.online = false;
      this.data.superHost.status = {
        mode: "remote_offline",
        hostDeviceId: MOCK_PHONE_DEVICE_ID,
        hostDeviceName: "phone",
        hostPlatform: "android",
        epoch: this.data.superHost.status.epoch + 1,
        hostOnline: false,
        lastSyncedAt: Date.now() - 180_000,
      };
      this.data.relayStatus.superHostDeviceId = MOCK_PHONE_DEVICE_ID;
      for (const c of this.data.superHost.candidates) {
        c.isCurrentHost = c.deviceId === MOCK_PHONE_DEVICE_ID;
        if (c.deviceId === MOCK_PHONE_DEVICE_ID) c.online = false;
      }
      for (const d of this.data.relayDevices) {
        d.isSuperHost = d.deviceId === MOCK_PHONE_DEVICE_ID;
      }
    } else {
      const phone = this.data.relayDevices.find((d) => d.deviceId === MOCK_PHONE_DEVICE_ID);
      if (phone) phone.online = true;
      this.data.superHost.status = {
        mode: "local_host",
        hostDeviceId: MOCK_SELF_DEVICE_ID,
        hostDeviceName: "Studio",
        hostPlatform: "linux",
        epoch: this.data.superHost.status.epoch + 1,
        hostOnline: true,
        lastSyncedAt: Date.now(),
      };
      this.data.relayStatus.superHostDeviceId = MOCK_SELF_DEVICE_ID;
      for (const c of this.data.superHost.candidates) {
        c.isCurrentHost = c.deviceId === MOCK_SELF_DEVICE_ID;
        if (c.deviceId === MOCK_PHONE_DEVICE_ID) c.online = true;
      }
      for (const d of this.data.relayDevices) {
        d.isSuperHost = d.deviceId === MOCK_SELF_DEVICE_ID;
      }
    }
    this.data.superState.hostStatus = clone(this.data.superHost.status);
    this.emit({ type: "super_host_changed" });
    this.emit({ type: "devices_changed" });
  }

  private findSessionDetail(sessionOrBotId: string): HostSessionDetailDto | undefined {
    return (
      this.data.botSessions[sessionOrBotId] ??
      Object.values(this.data.botSessions).find((d) => d.sessionId === sessionOrBotId)
    );
  }

  triggerSampleStream(sessionOrBotId: string): void {
    const detail = this.findSessionDetail(sessionOrBotId);
    if (!detail) return;
    this.simulateAssistantReply(
      detail.sessionId,
      "这是一段实时流式排版预览。\n\n你可以观察三套风格在**流式输出中**的输入框反馈、行距节奏和代码块渲染：\n\n```ts\nexport const designCheck = {\n  pills: \"minimal\",\n  hierarchy: \"whitespace + weight\",\n  contrast: \">= 4.5:1\",\n};\n```\n\n切换右上角或 `Alt+D` 风格条，样式会立即热更新。",
    );
  }

  private simulateAssistantReply(sessionId: string, fullText: string): void {
    const detail = this.findSessionDetail(sessionId);
    if (!detail) return;
    this.clearStreamTimers(sessionId);

    const runId = `mock-run-${++this.nextId}`;
    const startedAt = Date.now();
    detail.busy = true;

    this.emit({ type: "run_started", sessionId, botId: detail.botId ?? undefined, runId });
    this.emit({ type: "activity_changed", sessionId, botId: detail.botId ?? undefined, runId, activity: "正在整理回复…" });

    const timers: ReturnType<typeof setTimeout>[] = [];
    const chunks = fullText.match(/.{1,18}/gs) ?? [fullText];

    timers.push(
      setTimeout(() => {
        this.emit({
          type: "reasoning_delta",
          sessionId,
          botId: detail.botId ?? undefined,
          runId,
          text: "检查上下文与当前页面布局层次，组织简明回答。",
        });
      }, 120),
    );

    chunks.forEach((chunk, idx) => {
      timers.push(
        setTimeout(() => {
          this.emit({ type: "text_delta", sessionId, botId: detail.botId ?? undefined, runId, text: chunk });
        }, 280 + idx * 55),
      );
    });

    const finishDelay = 340 + chunks.length * 55;
    timers.push(
      setTimeout(() => {
        detail.busy = false;
        detail.messages.push({
          id: ++this.nextId,
          role: "assistant",
          text: fullText,
          streaming: false,
          status: "done",
          startedAt,
          finishedAt: Date.now(),
          runId,
          retrying: false,
          steps: [
            {
              kind: "thinking",
              id: ++this.nextId,
              text: "检查上下文与当前页面布局层次，组织简明回答。",
            },
          ],
        });
        this.emit({ type: "run_finished", sessionId, botId: detail.botId ?? undefined, runId, status: "done" });
        this.streamTimers.delete(sessionId);
      }, finishDelay),
    );

    this.streamTimers.set(sessionId, timers);
  }

  override subscribeEvents(
    onEvent: (event: HostSseEvent) => void,
    onStateChange?: (connected: boolean) => void,
  ): () => void {
    this.listeners.add(onEvent);
    const readyTimer = setTimeout(() => {
      onStateChange?.(true);
      onEvent({ type: "ready" });
    }, 10);
    return () => {
      clearTimeout(readyTimer);
      this.listeners.delete(onEvent);
      for (const key of this.streamTimers.keys()) {
        this.clearStreamTimers(key);
      }
    };
  }

  override async getHealth(): Promise<HostHealthDto> {
    return okHealth();
  }

  override async getStatus(): Promise<HostStatusDto> {
    return {
      version: "2.0.3-preview",
      homeDir: this.data.settings.homeDir,
      pid: 4200,
      port: 1420,
      relayState: this.data.relayStatus.state,
      relayOrigin: this.data.relayStatus.origin,
      relayDeviceId: this.data.relayStatus.deviceId,
      relayDeviceName: this.data.relayStatus.deviceName,
      botsCount: this.data.bots.length,
      busySessionsCount: 0,
      mcpServersCount: this.data.mcpServers.length,
      memoryEntities: this.data.memory.overview.entityCount,
      memoryEvents: this.data.memory.overview.activeEvents,
      activeTimersCount: this.data.timers.filter((t) => t.enabled).length,
    };
  }

  override async listBots(): Promise<HostBotDto[]> {
    return clone(this.data.bots);
  }

  override async createBot(body: {
    name?: string;
    intro?: string;
    avatar?: string;
    targetDeviceId?: string;
    customCwd?: string;
  }): Promise<HostBotDto> {
    const id = `mock-bot-${++this.nextId}`;
    const customCwd = body.customCwd?.trim() || null;
    const created: HostBotDto = {
      id,
      name: body.name?.trim() || "新 Bot",
      cwd: customCwd ?? `/home/sora/.sora/bots/${id}/workspace`,
      customCwd,
      isHome: false,
      avatar: body.avatar || null,
      intro: body.intro?.trim() || "",
      defaultModel: "anthropic/claude-sonnet-4-5",
      defaultThinkingLevel: "MEDIUM",
      isRemote: false,
      online: true,
      deviceId: MOCK_SELF_DEVICE_ID,
      deviceName: this.data.settings.deviceName,
    };
    this.data.bots.push(created);
    this.data.botSessions[id] = {
      sessionId: `mock-sess-${id}`,
      botId: id,
      title: created.name,
      cwd: created.cwd,
      busy: false,
      model: {
        providerId: this.data.settings.defaultProvider,
        modelId: this.data.settings.defaultModel,
        thinkingLevel: this.data.settings.defaultThinkingLevel,
      },
      usage: null,
      messages: [],
      queuedInputs: [],
    };
    this.data.botArchives[id] = [];
    return clone(created);
  }

  override async updateBot(
    botId: string,
    body: {
      name?: string;
      intro?: string;
      clearIntro?: boolean;
      avatar?: string;
      clearAvatar?: boolean;
      defaultModel?: string;
      defaultThinkingLevel?: string;
      customCwd?: string | null;
      clearCustomCwd?: boolean;
    },
  ): Promise<HostBotDto> {
    const bot = this.data.bots.find((b) => b.id === botId);
    if (!bot) throw new Error("Bot not found");
    if (body.name) bot.name = body.name;
    if (body.clearIntro) bot.intro = "";
    else if (body.intro !== undefined) bot.intro = body.intro;
    if (body.clearAvatar) bot.avatar = null;
    else if (body.avatar !== undefined) bot.avatar = body.avatar;
    if (body.defaultModel !== undefined) bot.defaultModel = body.defaultModel;
    if (body.defaultThinkingLevel !== undefined) bot.defaultThinkingLevel = body.defaultThinkingLevel;
    if (body.clearCustomCwd) {
      bot.customCwd = null;
      bot.cwd = `/home/sora/.sora/bots/${bot.id}/workspace`;
    } else if (body.customCwd !== undefined && body.customCwd) {
      bot.customCwd = body.customCwd;
      bot.cwd = body.customCwd;
    }
    return clone(bot);
  }

  override async deleteBot(botId: string): Promise<HostHealthDto> {
    this.data.bots = this.data.bots.filter((b) => b.id !== botId);
    delete this.data.botSessions[botId];
    delete this.data.botArchives[botId];
    return okHealth();
  }

  override async getBotAgentsDoc(): Promise<HostAgentDocDto> {
    return { exists: true, fileName: "AGENTS.md", content: "# Bot 规则\n\n保持回答简洁准确。", isOverride: false };
  }

  override async saveBotAgentsDoc(_botId: string, content: string): Promise<HostAgentDocDto> {
    return { exists: true, fileName: "AGENTS.md", content, isOverride: true };
  }

  override async deleteBotAgentsDoc(): Promise<HostHealthDto> {
    return okHealth();
  }

  override async getBotPolicy(botId: string): Promise<HostBotPolicyDto> {
    const bot = this.data.bots.find((b) => b.id === botId);
    const isPhone = Boolean(bot?.isRemote && bot?.deviceName?.toLowerCase().includes("phone"));
    const isDesktop = !isPhone;
    return {
      allCapabilities: true,
      skills: [],
      plugins: [],
      mcpServers: [],
      availableSkills: this.data.skills.map((s) => s.name),
      availableSkillItems: this.data.skills.map((s) => ({ name: s.name, description: s.description })),
      availablePlugins: isPhone
        ? [
            { id: "notes", name: "Notes" },
            { id: "weather", name: "Weather" },
          ]
        : [],
      availableMcpServers: this.data.mcpServers.map((m) => m.name),
      screenTools: isPhone,
      screenToolsSupported: isPhone,
      screenToolsReady: isPhone,
      miniappTools: isPhone,
      miniappToolsSupported: isPhone,
      browserTools: isDesktop,
      browserToolsSupported: isDesktop,
      browserToolsReady: isDesktop,
      memoryScope: "personal",
      memoryDispatch: true,
      superEnabled: true,
    };
  }

  override async updateBotPolicy(
    botId: string,
    body: {
      allCapabilities?: boolean;
      skills?: string[];
      plugins?: string[];
      mcpServers?: string[];
      screenTools?: boolean;
      miniappTools?: boolean;
      browserTools?: boolean;
      memoryScope?: string;
      memoryDispatch?: boolean;
      superEnabled?: boolean;
    },
  ): Promise<HostBotPolicyDto> {
    const base = await this.getBotPolicy(botId);
    return {
      ...base,
      ...(body.allCapabilities !== undefined ? { allCapabilities: body.allCapabilities } : {}),
      ...(body.skills !== undefined ? { skills: body.skills } : {}),
      ...(body.plugins !== undefined ? { plugins: body.plugins } : {}),
      ...(body.mcpServers !== undefined ? { mcpServers: body.mcpServers } : {}),
      ...(body.screenTools !== undefined ? { screenTools: body.screenTools } : {}),
      ...(body.miniappTools !== undefined ? { miniappTools: body.miniappTools } : {}),
      ...(body.browserTools !== undefined ? { browserTools: body.browserTools } : {}),
      ...(body.memoryScope !== undefined ? { memoryScope: body.memoryScope } : {}),
      ...(body.memoryDispatch !== undefined ? { memoryDispatch: body.memoryDispatch } : {}),
      ...(body.superEnabled !== undefined ? { superEnabled: body.superEnabled } : {}),
    };
  }

  override async getBotCommands(botId: string): Promise<HostSlashCommandDto[]> {
    return clone(this.data.commandsByBot[botId] ?? []);
  }

  override async getBotModels(): Promise<HostBotModelsResponse> {
    return {
      providers: clone(this.data.providers),
      currentProviderId: this.data.settings.defaultProvider,
      currentModelId: this.data.settings.defaultModel,
      currentThinkingLevel: this.data.settings.defaultThinkingLevel,
    };
  }

  override async getBotSession(botId: string): Promise<HostSessionDetailDto> {
    const existing = this.data.botSessions[botId];
    if (existing) return clone(existing);
    const bot = this.data.bots.find((b) => b.id === botId);
    const created: HostSessionDetailDto = {
      sessionId: `mock-sess-${botId}`,
      botId,
      title: bot?.name ?? "",
      cwd: bot?.cwd ?? `/home/sora/.sora/bots/${botId}/workspace`,
      busy: false,
      usage: null,
      messages: [],
      queuedInputs: [],
    };
    this.data.botSessions[botId] = created;
    return clone(created);
  }

  override async resetBotSession(botId: string): Promise<HostResetBotSessionResponse> {
    const current = this.data.botSessions[botId];
    let archivedId: string | null = null;
    if (current && current.messages.length > 0) {
      archivedId = `arch-${++this.nextId}`;
      const list = this.data.botArchives[botId] ?? [];
      list.unshift({
        archiveId: archivedId,
        botId,
        archivedAt: Date.now(),
        messageCount: current.messages.length,
        preview: current.messages[0]?.text.slice(0, 60) ?? "",
      });
      this.data.botArchives[botId] = list;
      this.data.archiveDetails[archivedId] = {
        archiveId: archivedId,
        botId,
        messages: clone(current.messages),
      };
    }
    const newSessionId = `mock-sess-${++this.nextId}`;
    this.data.botSessions[botId] = {
      sessionId: newSessionId,
      botId,
      title: current?.title ?? "",
      cwd: current?.cwd ?? `/home/sora/.sora/bots/${botId}/workspace`,
      busy: false,
      model: current?.model,
      usage: null,
      messages: [],
      queuedInputs: [],
    };
    const bot = this.data.bots.find((b) => b.id === botId);
    if (bot) {
      bot.lastMessagePreview = null;
      bot.lastMessageAt = null;
    }
    this.emit({ type: "bot_session_reset", botId, sessionId: newSessionId });
    return { botId, newSessionId, archivedId };
  }

  override async listBotArchives(botId: string): Promise<HostArchivedSessionSummaryDto[]> {
    return clone(this.data.botArchives[botId] ?? []);
  }

  override async getBotArchive(
    botId: string,
    archiveId: string,
  ): Promise<HostArchivedSessionDetailDto> {
    return clone(
      this.data.archiveDetails[archiveId] ?? {
        archiveId,
        botId,
        messages: [],
      },
    );
  }

  override async rewindBot(botId: string, beforeUserTurnIndex: number): Promise<HostHealthDto> {
    const detail = this.data.botSessions[botId];
    if (detail) {
      let seenUserTurns = 0;
      const keep: typeof detail.messages = [];
      for (const msg of detail.messages) {
        if (msg.role === "user") {
          if (seenUserTurns >= beforeUserTurnIndex) break;
          seenUserTurns += 1;
        }
        keep.push(msg);
      }
      detail.messages = keep;
    }
    return okHealth();
  }

  override async getSession(sessionId: string): Promise<HostSessionDetailDto> {
    const detail = this.findSessionDetail(sessionId);
    if (!detail) {
      return {
        sessionId,
        title: "",
        cwd: "/home/sora",
        busy: false,
        usage: null,
        messages: [],
        queuedInputs: [],
      };
    }
    return clone(detail);
  }

  override async exportSessionJsonl(sessionId: string): Promise<string> {
    return JSON.stringify(this.findSessionDetail(sessionId) ?? {}, null, 2);
  }

  override async sendPrompt(
    sessionId: string,
    body: { text: string },
  ): Promise<HostHealthDto> {
    const detail = this.findSessionDetail(sessionId);
    if (detail) {
      const trimmed = body.text.trim();
      detail.messages.push({
        id: ++this.nextId,
        role: "user",
        text: trimmed,
        streaming: false,
        status: "done",
        startedAt: Date.now(),
        finishedAt: Date.now(),
        runId: `u-${++this.nextId}`,
        retrying: false,
        steps: [],
      });
      this.simulateAssistantReply(
        detail.sessionId,
        `已收到「${trimmed.slice(0, 32)}」。当前处于零后端实时预览模式，你可以一边测试对话流排版，一边用 \`Alt+D\` 在 **A 原生极简**、**B 阅读手账**、**C 硬核工具** 之间即时切换对比。`,
      );
    }
    return okHealth();
  }

  override async abortSession(sessionId: string): Promise<HostHealthDto> {
    this.clearStreamTimers(sessionId);
    const detail = this.findSessionDetail(sessionId);
    if (detail) detail.busy = false;
    this.emit({ type: "run_finished", sessionId, botId: detail?.botId ?? undefined, runId: "stopped", status: "stopped" });
    return okHealth();
  }

  override async compactSession(): Promise<HostCompactResponse> {
    return { ok: true, status: "compacted", tokensBefore: 28_400, tokensAfter: 8_100 };
  }

  override async setSessionModel(
    sessionId: string,
    providerId: string,
    modelId: string,
    thinkingLevel: string,
  ): Promise<HostHealthDto> {
    const detail = this.findSessionDetail(sessionId);
    if (detail) {
      detail.model = { providerId, modelId, thinkingLevel };
    }
    return okHealth();
  }

  override async listQuestions(): Promise<HostPendingQuestionDto[]> {
    return [];
  }

  override async getSettings(): Promise<HostSettingsDto> {
    return clone(this.data.settings);
  }

  override async patchSettings(patch: Record<string, unknown>): Promise<HostSettingsDto> {
    if (patch.clearUserAvatar) {
      this.data.settings.userAvatar = "";
    }
    const { clearUserAvatar: _ignored, ...rest } = patch;
    Object.assign(this.data.settings, rest);
    return clone(this.data.settings);
  }

  override async listProviders(): Promise<HostProviderDto[]> {
    return clone(this.data.providers);
  }

  override async saveProviderKey(providerId: string, apiKey: string): Promise<HostHealthDto> {
    const p = this.data.providers.find((x) => x.id === providerId);
    if (p) {
      p.configured = true;
      p.keyHint = `${apiKey.slice(0, 4)}•••${apiKey.slice(-4)}`;
    }
    return okHealth();
  }

  override async clearProviderKey(providerId: string): Promise<HostHealthDto> {
    const p = this.data.providers.find((x) => x.id === providerId);
    if (p) {
      p.configured = false;
      p.keyHint = null;
    }
    return okHealth();
  }

  private customProviders: HostCustomProviderDto[] = [];

  override async listCustomProviders(): Promise<HostCustomProviderDto[]> {
    return clone(this.customProviders);
  }

  override async saveCustomProvider(body: SaveCustomProviderPayload): Promise<HostCustomProviderDto> {
    const existing = body.id ? this.customProviders.find((p) => p.id === body.id) : undefined;
    const nextKeyPresent = body.clearApiKey
      ? false
      : Boolean(body.apiKey.trim()) || Boolean(existing?.hasApiKey);
    const saved: HostCustomProviderDto = {
      id: body.id || `custom-${++this.nextId}`,
      name: body.name,
      api: body.api,
      baseUrl: body.baseUrl,
      keyHint: body.clearApiKey
        ? null
        : body.apiKey.trim()
          ? `${body.apiKey.trim().slice(0, 3)}•••`
          : (existing?.keyHint ?? null),
      hasApiKey: nextKeyPresent,
      headers: body.headers ?? {},
      authHeader: body.authHeader ?? false,
      compat: body.compat ?? null,
      models: clone(body.models),
    };
    const idx = this.customProviders.findIndex((p) => p.id === saved.id);
    if (idx >= 0) {
      this.customProviders[idx] = saved;
    } else {
      this.customProviders.push(saved);
    }
    return clone(saved);
  }

  override async deleteCustomProvider(id: string): Promise<HostHealthDto> {
    this.customProviders = this.customProviders.filter((p) => p.id !== id);
    return okHealth();
  }

  override async discoverCustomModels(
    _body: DiscoverCustomModelsPayload,
  ): Promise<{ models: string[]; detailedModels: HostCustomModelDto[] }> {
    const detailedModels: HostCustomModelDto[] = [
      {
        id: "mock-vision-1",
        name: "Mock Vision 1",
        contextWindow: 128000,
        maxTokens: 16384,
        supportsImages: true,
        reasoning: false,
        thinkingLevels: [],
      },
      {
        id: "mock-reasoner-r1",
        name: "Mock Reasoner R1",
        contextWindow: 64000,
        maxTokens: 8192,
        supportsImages: false,
        reasoning: true,
        thinkingLevels: ["OFF", "LOW", "MEDIUM", "HIGH"],
      },
    ];
    return { models: detailedModels.map((m) => m.id), detailedModels };
  }

  override async listWebSearchProviders(): Promise<HostWebSearchProviderDto[]> {
    return clone(this.data.webSearchProviders);
  }

  override async saveWebSearchKey(providerId: string, apiKey: string): Promise<HostHealthDto> {
    const sp = this.data.webSearchProviders.find((x) => x.id === providerId);
    if (sp) {
      sp.configured = true;
      sp.keyHint = `${apiKey.slice(0, 4)}•••`;
    }
    return okHealth();
  }

  override async deleteWebSearchKey(providerId: string): Promise<HostHealthDto> {
    const sp = this.data.webSearchProviders.find((x) => x.id === providerId);
    if (sp) {
      sp.configured = false;
      sp.keyHint = null;
    }
    return okHealth();
  }

  override async getRelayStatus(): Promise<HostRelayStatusDto> {
    return clone(this.data.relayStatus);
  }

  override async generatePairCode(): Promise<{ link: string; expiresAt?: number | null }> {
    return {
      link: "sora://pair?origin=https%3A%2F%2Frelay.sora.space&code=DEMO-8492",
      expiresAt: Date.now() + 300_000,
    };
  }

  override async listRelayDevices(): Promise<HostRelayDeviceDto[]> {
    return clone(this.data.relayDevices);
  }

  override async renameRelayDevice(deviceId: string, name: string): Promise<HostHealthDto> {
    const dev = this.data.relayDevices.find((d) => d.deviceId === deviceId);
    if (dev) dev.name = name;
    if (this.data.relayStatus.deviceId === deviceId) {
      this.data.relayStatus.deviceName = name;
      this.data.settings.deviceName = name;
    }
    for (const c of this.data.superHost.candidates) {
      if (c.deviceId === deviceId) c.name = name;
    }
    if (this.data.superHost.status.hostDeviceId === deviceId) {
      this.data.superHost.status.hostDeviceName = name;
      if (this.data.superState.hostStatus) {
        this.data.superState.hostStatus.hostDeviceName = name;
      }
    }
    this.emit({ type: "devices_changed" });
    return okHealth();
  }

  override async revokeRelayDevice(deviceId: string): Promise<HostHealthDto> {
    this.data.relayDevices = this.data.relayDevices.filter((d) => d.deviceId !== deviceId);
    this.data.superHost.candidates = this.data.superHost.candidates.filter((c) => c.deviceId !== deviceId);
    this.emit({ type: "devices_changed" });
    return okHealth();
  }

  override async setRelayAllowRemote(allowRemote: boolean): Promise<HostRelayStatusDto> {
    this.data.relayStatus.allowRemote = allowRemote;
    return clone(this.data.relayStatus);
  }

  override async getSuperState(): Promise<HostSuperStateResponse> {
    return clone(this.data.superState);
  }

  override async getSuperHost(): Promise<HostSuperHostResponseDto> {
    return clone(this.data.superHost);
  }

  override async switchSuperHost(targetDeviceId: string): Promise<HostSwitchSuperHostResponse> {
    const target = this.data.superHost.candidates.find((c) => c.deviceId === targetDeviceId);
    if (!target) return { ok: false, error: "Device not found" };
    const nextEpoch = this.data.superHost.status.epoch + 1;
    this.data.superHost.status = {
      mode: target.isSelf ? "local_host" : "remote_client",
      hostDeviceId: target.deviceId,
      hostDeviceName: target.name,
      hostPlatform: target.platform,
      epoch: nextEpoch,
      hostOnline: target.online,
      lastSyncedAt: Date.now(),
    };
    this.data.relayStatus.superHostDeviceId = target.deviceId;
    for (const c of this.data.superHost.candidates) {
      c.isCurrentHost = c.deviceId === target.deviceId;
    }
    for (const d of this.data.relayDevices) {
      d.isSuperHost = d.deviceId === target.deviceId;
    }
    this.data.superState.hostStatus = clone(this.data.superHost.status);
    this.emit({ type: "super_host_changed" });
    return { ok: true, hostDeviceId: target.deviceId, epoch: nextEpoch };
  }

  override async retrySuperHost(): Promise<HostSuperHostResponseDto> {
    return clone(this.data.superHost);
  }

  override async forceTakeoverSuperHost(): Promise<HostSuperHostResponseDto> {
    this.data.superHost.status.mode = "local_host";
    this.data.superHost.status.notice = null;
    this.data.superHost.status.noticeKind = null;
    this.data.superHost.status.noticeArg = null;
    this.data.superHost.status.error = null;
    this.data.superState.hostStatus = clone(this.data.superHost.status);
    this.emit({ type: "super_host_changed" });
    return clone(this.data.superHost);
  }

  override async getSuperCard(cardId: string): Promise<HostDispatchedCardDto> {
    const payload = this.data.superState.presentedCards?.[cardId] ?? null;
    return {
      cardId,
      botRef: "bot:local:home",
      toolName: "card",
      title: cardId,
      payload,
      outputText: "",
      createdAt: Date.now(),
    };
  }

  override async dismissSuperHostNotice(): Promise<HostHealthDto> {
    this.data.superHost.status.notice = null;
    this.data.superHost.status.noticeKind = null;
    this.data.superHost.status.noticeArg = null;
    if (this.data.superState.hostStatus) {
      this.data.superState.hostStatus.notice = null;
      this.data.superState.hostStatus.noticeKind = null;
      this.data.superState.hostStatus.noticeArg = null;
    }
    return okHealth();
  }

  override async getSuperModels(): Promise<HostProviderDto[]> {
    return clone(this.data.providers);
  }

  override async setSuperModel(
    providerId: string,
    modelId: string,
    thinkingLevel: string,
  ): Promise<HostHealthDto> {
    this.data.superState.providerId = providerId;
    this.data.superState.modelId = modelId;
    this.data.superState.thinkingLevel = thinkingLevel;
    return okHealth();
  }

  override async compactSuper(): Promise<HostCompactResponse> {
    return { ok: true, status: "compacted", tokensBefore: 16_800, tokensAfter: 5_200 };
  }

  override async resetSuper(): Promise<HostHealthDto> {
    this.data.superState.messages = [];
    this.emit({ type: "super_state_changed" });
    return okHealth();
  }

  override async sendSuperPrompt(body: { text: string }): Promise<HostHealthDto> {
    const trimmed = body.text.trim();
    this.data.superState.messages.push({
      id: ++this.nextId,
      role: "user",
      text: trimmed,
      streaming: false,
      status: "done",
      startedAt: Date.now(),
      finishedAt: Date.now(),
      runId: `su-${++this.nextId}`,
      retrying: false,
      steps: [],
    });
    const runId = `sr-${++this.nextId}`;
    this.emit({ type: "super_run_started", runId });
    const reply = `已收到调度指令「${trimmed.slice(0, 28)}」，已按当前团队配置协调 Studio 与 phone 节点执行。`;
    setTimeout(() => {
      this.emit({ type: "super_text_delta", runId, text: reply });
    }, 180);
    setTimeout(() => {
      this.data.superState.messages.push({
        id: ++this.nextId,
        role: "assistant",
        text: reply,
        streaming: false,
        status: "done",
        startedAt: Date.now(),
        finishedAt: Date.now(),
        runId,
        retrying: false,
        steps: [],
      });
      this.emit({ type: "super_run_finished", runId, status: "done" });
    }, 480);
    return okHealth();
  }

  override async stageSuperAttachment(body: {
    name: string;
    mimeType: string;
  }): Promise<HostStagedAttachmentDto> {
    return {
      id: `att-${++this.nextId}`,
      name: body.name,
      mime: body.mimeType,
      size: 1024,
      path: `/tmp/${body.name}`,
      relativePath: body.name,
      kind: "other",
    };
  }

  override async abortSuper(): Promise<HostHealthDto> {
    this.emit({ type: "super_run_finished", runId: "aborted", status: "stopped" });
    return okHealth();
  }

  override async answerSuperQuestion(
    _requestId: string,
    _answers: QuestionAnswerInput[],
  ): Promise<HostHealthDto> {
    return okHealth();
  }

  override async dismissSuperQuestion(): Promise<HostHealthDto> {
    return okHealth();
  }

  override async getSuperTeam(): Promise<HostSuperTeamBotDto[]> {
    return clone(this.data.superTeam);
  }

  override async setSuperTeamBot(botRef: string, enabled: boolean): Promise<HostSuperTeamBotDto[]> {
    const member = this.data.superTeam.find((m) => m.ref === botRef);
    if (member) member.enabledInSuper = enabled;
    return clone(this.data.superTeam);
  }

  override async getSuperSettings(): Promise<HostSuperSettingsDto> {
    return clone(this.data.superSettings);
  }

  override async updateSuperSettings(
    patch: Partial<HostSuperSettingsDto>,
  ): Promise<HostSuperSettingsDto> {
    Object.assign(this.data.superSettings, patch);
    return clone(this.data.superSettings);
  }

  override async getSuperAgentsDoc(): Promise<HostAgentDocDto> {
    return {
      exists: Boolean(this.data.superAgentsDoc),
      fileName: "SUPER_AGENTS.md",
      content: this.data.superAgentsDoc,
      isOverride: true,
    };
  }

  override async saveSuperAgentsDoc(content: string): Promise<HostAgentDocDto> {
    this.data.superAgentsDoc = content;
    return this.getSuperAgentsDoc();
  }

  override async deleteSuperAgentsDoc(): Promise<HostHealthDto> {
    this.data.superAgentsDoc = "";
    return okHealth();
  }

  override async stopSuperBot(botRef: string): Promise<HostHealthDto> {
    this.data.superState.activeDispatches = this.data.superState.activeDispatches.filter(
      (d) => d.botRef !== botRef && d.botId !== botRef,
    );
    this.emit({ type: "super_state_changed" });
    return okHealth();
  }

  override async answerSuperBotQuestion(
    _botRef: string,
    requestId: string,
  ): Promise<HostHealthDto> {
    this.data.superState.pendingBotQuestions = this.data.superState.pendingBotQuestions.filter(
      (q) => q.requestId !== requestId,
    );
    this.emit({ type: "super_state_changed" });
    return okHealth();
  }

  override async dismissSuperBotQuestion(
    _botRef: string,
    requestId: string,
  ): Promise<HostHealthDto> {
    this.data.superState.pendingBotQuestions = this.data.superState.pendingBotQuestions.filter(
      (q) => q.requestId !== requestId,
    );
    this.emit({ type: "super_state_changed" });
    return okHealth();
  }

  override async inspectSuperBot(botRef: string): Promise<HostBotInspectDto> {
    const bot = this.data.superTeam.find((m) => m.ref === botRef || m.botId === botRef);
    const dispatch = this.data.superState.activeDispatches.find(
      (d) => d.botRef === botRef || d.botId === botRef,
    );
    const detail = this.data.botSessions[bot?.botId ?? botRef];
    return {
      botRef,
      botId: bot?.botId ?? botRef,
      botName: bot?.name ?? botRef,
      deviceId: bot?.deviceId ?? MOCK_SELF_DEVICE_ID,
      busy: Boolean(bot?.busy || dispatch),
      activeStepText: dispatch?.activeStepText ?? null,
      messages: clone(detail?.messages ?? []),
      pendingQuestion: dispatch?.pendingQuestion ?? null,
      usage: detail?.usage ?? null,
      activeDispatch: dispatch ? clone(dispatch) : null,
    };
  }

  override async getMemorySnapshot(): Promise<HostMemoryFullSnapshotResponse> {
    return clone(this.data.memory);
  }

  override async updateMemoryPreferences(
    patch: Partial<HostMemoryPreferencesDto>,
  ): Promise<HostMemoryPreferencesDto> {
    Object.assign(this.data.memory.preferences, patch);
    return clone(this.data.memory.preferences);
  }

  override async consolidateMemory(): Promise<HostHealthDto> {
    return okHealth();
  }

  override async syncMemoryNow(): Promise<HostHealthDto> {
    return okHealth();
  }

  override async exportMemoryMarkdown(): Promise<string> {
    return "# Sora Memory Export\n\n- 界面与产品偏好\n";
  }

  override async listSkills(): Promise<HostInstalledSkillDto[]> {
    return clone(this.data.skills);
  }

  override async getSkillContent(id: string): Promise<HostSkillContentResponse> {
    const sk = this.data.skills.find((s) => s.id === id);
    return {
      id,
      content: `# ${sk?.name ?? id}\n\n${sk?.description ?? ""}\n`,
    };
  }

  override async toggleSkill(name: string, enabled: boolean): Promise<HostHealthDto> {
    const sk = this.data.skills.find((s) => s.name === name);
    if (sk) sk.enabled = enabled;
    return okHealth();
  }

  override async deleteSkill(id: string): Promise<HostHealthDto> {
    this.data.skills = this.data.skills.filter((s) => s.id !== id);
    return okHealth();
  }

  override async listMcpServers(): Promise<HostMcpServerDto[]> {
    return clone(this.data.mcpServers);
  }

  override async upsertMcpServer(name: string, body: HostUpsertMcpRequest): Promise<HostHealthDto> {
    const existing = this.data.mcpServers.find((m) => m.name === name);
    const target = body.transport === "http" ? body.url || "" : `${body.command || ""} ${(body.args ?? []).join(" ")}`.trim();
    if (existing) {
      Object.assign(existing, body, { target });
    } else {
      this.data.mcpServers.push({
        name,
        transport: body.transport,
        target,
        enabled: body.enabled ?? true,
        url: body.url,
        command: body.command,
        args: body.args,
        probeState: "READY",
        toolCount: 4,
      });
    }
    return okHealth();
  }

  override async toggleMcpServer(name: string, enabled: boolean): Promise<HostHealthDto> {
    const srv = this.data.mcpServers.find((m) => m.name === name);
    if (srv) srv.enabled = enabled;
    return okHealth();
  }

  override async deleteMcpServer(name: string): Promise<HostHealthDto> {
    this.data.mcpServers = this.data.mcpServers.filter((m) => m.name !== name);
    return okHealth();
  }

  override async probeAllMcpServers(): Promise<HostMcpServerDto[]> {
    return clone(this.data.mcpServers);
  }

  override async probeMcpServer(name: string): Promise<HostMcpServerDto> {
    const srv = this.data.mcpServers.find((m) => m.name === name);
    if (!srv) throw new Error("Server not found");
    return clone(srv);
  }

  override async listTimers(): Promise<HostTimerDto[]> {
    return clone(this.data.timers);
  }

  override async createTimer(body: HostSaveTimerRequest): Promise<HostTimerDto> {
    const created: HostTimerDto = {
      id: `timer-${++this.nextId}`,
      name: body.name,
      prompt: body.prompt,
      triggerType: body.triggerType,
      date: body.date ?? null,
      time: body.time ?? null,
      days: body.days ?? [],
      cronExpression: body.cronExpression ?? null,
      enabled: body.enabled ?? true,
      targetBotId: body.targetBotId ?? "home",
      targetMemberBotRefs: body.targetMemberBotRefs ?? [],
      nextRunAt: Date.now() + 3_600_000,
      deviceId: body.deviceId ?? null,
      targetBotRef: body.targetBotId ?? "home",
    };
    this.data.timers.push(created);
    return clone(created);
  }

  override async updateTimer(
    id: string,
    body: HostSaveTimerRequest,
    _sourceDeviceId?: string | null,
  ): Promise<HostTimerDto> {
    const target = this.data.timers.find((t) => t.id === id);
    if (!target) throw new Error("Timer not found");
    Object.assign(target, body);
    return clone(target);
  }

  override async toggleTimer(
    id: string,
    enabled: boolean,
    _deviceId?: string | null,
  ): Promise<HostTimerDto> {
    const target = this.data.timers.find((t) => t.id === id);
    if (!target) throw new Error("Timer not found");
    target.enabled = enabled;
    return clone(target);
  }

  override async runTimerNow(_id?: string, _deviceId?: string | null): Promise<HostHealthDto> {
    return okHealth();
  }

  override async deleteTimer(id: string, _deviceId?: string | null): Promise<HostHealthDto> {
    this.data.timers = this.data.timers.filter((t) => t.id !== id);
    return okHealth();
  }

  override async listInbox(): Promise<HostInboxItemDto[]> {
    return [];
  }

  override async getSessionGoal(): Promise<{ goal?: HostGoalDto | null }> {
    return { goal: null };
  }

  override async listSessionJobs(): Promise<HostJobSnapshotDto[]> {
    return [];
  }

  override async listBotFiles(botId: string, relPath = ""): Promise<HostWorkspaceFileListResponse> {
    return {
      botId,
      root: "/workspace/sora",
      path: relPath,
      entries: [
        { name: "apps", path: "apps", isDirectory: true, sizeBytes: 0, modifiedAt: Date.now() - 300_000 },
        { name: "packages", path: "packages", isDirectory: true, sizeBytes: 0, modifiedAt: Date.now() - 900_000 },
        { name: "README.md", path: "README.md", isDirectory: false, sizeBytes: 2480, modifiedAt: Date.now() - 120_000 },
      ],
    };
  }

  override async readBotFile(botId: string, relPath: string): Promise<HostWorkspaceFileReadResponse> {
    return {
      botId,
      path: relPath,
      content: `# ${relPath}\n\n零后端预览模式示例文件内容。\n`,
      sizeBytes: 64,
      truncated: false,
      isBinary: false,
      mtimeMs: Date.now(),
    };
  }

  override async getFsRoots(deviceId?: string | null): Promise<HostDeviceFsRootsResponse> {
    return {
      deviceId: deviceId || "local",
      roots: [
        { id: "home", label: "Home", path: "/Users/sora", kind: "home" },
        { id: "sora", label: "Sora", path: "/Users/sora/Sora", kind: "sora" },
      ],
    };
  }

  override async listFs(root: string, relPath = "", _deviceId?: string | null): Promise<HostFsListResponse> {
    return {
      root,
      path: relPath,
      entries: [
        { name: "apps", path: "apps", isDirectory: true, sizeBytes: 0, modifiedAt: Date.now() - 300_000 },
        { name: "packages", path: "packages", isDirectory: true, sizeBytes: 0, modifiedAt: Date.now() - 900_000 },
        { name: "README.md", path: "README.md", isDirectory: false, sizeBytes: 2480, modifiedAt: Date.now() - 120_000 },
      ],
    };
  }

  override async readFs(root: string, relPath: string, _deviceId?: string | null): Promise<HostFsReadResponse> {
    return {
      root,
      path: relPath,
      content: `# ${relPath}\n\n零后端预览模式示例文件内容。\n`,
      sizeBytes: 64,
      truncated: false,
      isBinary: false,
      mtimeMs: Date.now(),
    };
  }

  override async getFsGitStatus(): Promise<HostGitStatusResponse> {
    return {
      isGitRepo: true,
      branch: "refactor/single-session-direct-bot",
      files: [
        {
          path: "apps/web/src/styles/app.css",
          indexStatus: " ",
          workTreeStatus: "M",
        },
        {
          path: "apps/web/src/features/settings/RelaySettings.tsx",
          indexStatus: " ",
          workTreeStatus: "M",
        },
      ],
    };
  }

  override async getFsGitDiff(): Promise<HostGitDiffResponse> {
    return {
      path: "apps/web/src/styles/app.css",
      diff: "@@ -1,3 +1,4 @@\n+/* 3 visual style previews: native / editorial / workbench */\n :root {\n",
      truncated: false,
    };
  }

  override async runDoctor(): Promise<HostDoctorReportDto> {
    return clone(this.data.doctor);
  }

  override async listMarketEntries(): Promise<HostMarketCatalogResponse> {
    return { entries: [], source: "mock", fetchedAt: Date.now(), stale: false };
  }

  private mockGroups: import("../api/types").ProjectGroupDto[] = [];
  private mockGroupMessages: Record<string, import("../api/types").GroupMessageDto[]> = {};

  override async listGroups(): Promise<import("../api/types").ProjectGroupDto[]> {
    return clone(this.mockGroups);
  }

  override async createGroup(
    req: import("../api/types").CreateGroupRequest,
  ): Promise<import("../api/types").ProjectGroupDto> {
    const now = Date.now();
    const created: import("../api/types").ProjectGroupDto = {
      id: `grp_mock_${now}`,
      name: req.name.trim(),
      projectBrief: req.projectBrief ?? "",
      workingDir: req.workingDir ?? null,
      memberBotRefs: req.memberBotRefs ?? [],
      enabledInSuper: req.enabledInSuper ?? true,
      version: 1,
      createdAt: now,
      updatedAt: now,
    };
    this.mockGroups = [...this.mockGroups, created];
    return clone(created);
  }

  override async updateGroup(
    groupId: string,
    req: import("../api/types").UpdateGroupRequest,
  ): Promise<import("../api/types").ProjectGroupDto> {
    const idx = this.mockGroups.findIndex((g) => g.id === groupId);
    if (idx < 0) throw new Error(`Group not found: ${groupId}`);
    const prev = this.mockGroups[idx];
    const next: import("../api/types").ProjectGroupDto = {
      ...prev,
      name: req.name ?? prev.name,
      projectBrief: req.projectBrief ?? prev.projectBrief,
      workingDir: req.clearWorkingDir ? null : (req.workingDir ?? prev.workingDir ?? null),
      enabledInSuper: req.enabledInSuper ?? prev.enabledInSuper ?? true,
      version: prev.version + 1,
      updatedAt: Date.now(),
    };
    this.mockGroups = this.mockGroups.map((g) => (g.id === groupId ? next : g));
    return clone(next);
  }

  override async deleteGroup(groupId: string): Promise<HostHealthDto> {
    this.mockGroups = this.mockGroups.filter((g) => g.id !== groupId);
    delete this.mockGroupMessages[groupId];
    return { ok: true, version: "mock" };
  }

  override async inviteGroupMembers(
    groupId: string,
    botRefs: string[],
  ): Promise<import("../api/types").ProjectGroupDto> {
    const cur = this.mockGroups.find((g) => g.id === groupId);
    if (!cur) throw new Error(`Group not found: ${groupId}`);
    const next: import("../api/types").ProjectGroupDto = {
      ...cur,
      memberBotRefs: Array.from(new Set([...cur.memberBotRefs, ...botRefs])),
      version: cur.version + 1,
      updatedAt: Date.now(),
    };
    this.mockGroups = this.mockGroups.map((g) => (g.id === groupId ? next : g));
    return clone(next);
  }

  override async kickGroupMember(
    groupId: string,
    botRef: string,
  ): Promise<import("../api/types").ProjectGroupDto> {
    const cur = this.mockGroups.find((g) => g.id === groupId);
    if (!cur) throw new Error(`Group not found: ${groupId}`);
    const next: import("../api/types").ProjectGroupDto = {
      ...cur,
      memberBotRefs: cur.memberBotRefs.filter((r) => r !== botRef),
      version: cur.version + 1,
      updatedAt: Date.now(),
    };
    this.mockGroups = this.mockGroups.map((g) => (g.id === groupId ? next : g));
    return clone(next);
  }

  override async listGroupMessages(
    groupId: string,
  ): Promise<import("../api/types").GroupFeedPageDto> {
    return {
      messages: clone(this.mockGroupMessages[groupId] ?? []),
      hasMore: false,
      nextBefore: null,
    };
  }

  override async sendGroupMessage(
    groupId: string,
    req: import("../api/types").SendGroupMessageRequest,
  ): Promise<import("../api/types").GroupMessageDto> {
    const group = this.mockGroups.find((g) => g.id === groupId);
    const refs = req.targetBotRefs?.length ? req.targetBotRefs : (group?.memberBotRefs ?? []);
    const now = Date.now();
    const list = this.mockGroupMessages[groupId] ?? [];
    const created: import("../api/types").GroupMessageDto = {
      id: `gmsg_mock_${now}`,
      groupId,
      seq: list.length + 1,
      senderDeviceId: "local",
      text: req.text,
      images: req.images ?? [],
      attachments: req.attachments ?? [],
      targetBotRefs: refs,
      isBroadcast: !(req.targetBotRefs && req.targetBotRefs.length > 0),
      createdAt: now,
      replies: refs.map((botRef) => ({
        messageId: `gmsg_mock_${now}`,
        groupId,
        botRef,
        botName: botRef.split(":").pop() ?? botRef,
        deviceId: "local",
        status: "done",
        text: `Mock reply to: ${req.text}`,
        cards: [],
        updatedAt: now,
      })),
    };
    this.mockGroupMessages[groupId] = [...list, created];
    return clone(created);
  }

  override async stageGroupAttachment(
    groupId: string,
    file: File,
  ): Promise<import("../api/types").GroupAttachmentMetaDto> {
    const id = `gatt_mock_${Date.now()}`;
    return {
      id,
      name: file.name,
      mimeType: file.type || "application/octet-stream",
      size: file.size,
      sha256: "0".repeat(64),
      sourceDeviceId: "local",
      sourcePath: `/tmp/mock-groups/${groupId}/${id}_${file.name}`,
      kind: "file",
      stagedDevices: { local: `/tmp/mock-groups/${groupId}/${id}_${file.name}` },
    };
  }

  override groupAttachmentUrl(groupId: string, attachmentId: string, download = false): string {
    return `/api/v1/groups/${encodeURIComponent(groupId)}/attachments/${encodeURIComponent(attachmentId)}${download ? "?download=1" : ""}`;
  }

  override async fetchGroupAttachment(): Promise<Blob> {
    return new Blob([""], { type: "text/plain" });
  }

  override async fetchGroupArtifact(): Promise<Blob> {
    return new Blob([""], { type: "text/plain" });
  }

  override async stopGroup(): Promise<HostHealthDto> {
    return { ok: true, version: "mock" };
  }

  override async cancelGroupQueuedReply(
    groupId: string,
    messageId: string,
    botRef: string,
  ): Promise<import("../api/types").GroupReplyDto> {
    const list = this.mockGroupMessages[groupId] ?? [];
    const msg = list.find((m) => m.id === messageId);
    const existing = msg?.replies.find((r) => r.botRef === botRef);
    const next: import("../api/types").GroupReplyDto = {
      ...(existing ?? {
        messageId,
        groupId,
        botRef,
        botName: botRef,
        deviceId: "local",
        text: "",
        cards: [],
      }),
      status: "aborted",
      stage: null,
      updatedAt: Date.now(),
    };
    if (msg) {
      msg.replies = msg.replies.map((r) => (r.botRef === botRef ? next : r));
    }
    return clone(next);
  }

  override async promoteGroupQueuedReply(
    groupId: string,
    messageId: string,
    botRef: string,
  ): Promise<import("../api/types").GroupReplyDto> {
    const list = this.mockGroupMessages[groupId] ?? [];
    const msg = list.find((m) => m.id === messageId);
    const existing = msg?.replies.find((r) => r.botRef === botRef);
    const next: import("../api/types").GroupReplyDto = {
      ...(existing ?? {
        messageId,
        groupId,
        botRef,
        botName: botRef,
        deviceId: "local",
        text: "",
        cards: [],
      }),
      status: "running",
      stage: "thinking",
      updatedAt: Date.now(),
    };
    if (msg) {
      msg.replies = msg.replies.map((r) => (r.botRef === botRef ? next : r));
    }
    return clone(next);
  }

  override async retryGroupReply(
    groupId: string,
    messageId: string,
    botRef: string,
  ): Promise<import("../api/types").GroupReplyDto> {
    const msg = (this.mockGroupMessages[groupId] ?? []).find((m) => m.id === messageId);
    const existing = msg?.replies.find((r) => r.botRef === botRef);
    return (
      existing ?? {
        messageId,
        groupId,
        botRef,
        botName: botRef,
        deviceId: "local",
        status: "done",
        text: "",
        cards: [],
        updatedAt: Date.now(),
      }
    );
  }

  override async answerGroupQuestion(): Promise<HostHealthDto> {
    return { ok: true, version: "mock" };
  }

  override async cancelGroupQuestion(): Promise<HostHealthDto> {
    return { ok: true, version: "mock" };
  }
}
