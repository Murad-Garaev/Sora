import { create } from "zustand";
import type { HostClient } from "../api/hostClient";
import { useStreamStore } from "./streamStore";
import type {
  HostInboxItemDto,
  HostProviderDto,
  HostSuperHostResponseDto,
  HostSuperSettingsDto,
  HostSuperStateResponse,
  HostSuperTeamBotDto,
  HostSwitchSuperHostResponse,
  HostUsageDto,
  QuestionAnswerInput,
} from "../api/types";

export const SUPER_SESSION_ID = "__super__";

let refreshTimer: ReturnType<typeof setTimeout> | null = null;
let inFlightStateRefresh: Promise<void> | null = null;
let inFlightTeamRefresh: Promise<void> | null = null;
let superSendInFlight = false;

export interface SuperStoreState {
  state: HostSuperStateResponse | null;
  hostInfo: HostSuperHostResponseDto | null;
  superModels: HostProviderDto[];
  team: HostSuperTeamBotDto[];
  superSettings: HostSuperSettingsDto | null;
  inbox: HostInboxItemDto[];
  unreadInboxCount: number;
  composerText: string;
  goalVersion: number;
  jobsVersion: number;
  loading: boolean;
  error: string | null;

  refreshState: (client: HostClient) => Promise<void>;
  scheduleRefreshState: (client: HostClient) => void;
  refreshHost: (client: HostClient) => Promise<void>;
  refreshSuperModels: (client: HostClient) => Promise<void>;
  switchSuperHost: (
    client: HostClient,
    targetDeviceId: string,
    abortIfBusy?: boolean,
  ) => Promise<HostSwitchSuperHostResponse>;
  retryHost: (client: HostClient) => Promise<void>;
  forceTakeoverHost: (client: HostClient) => Promise<void>;
  dismissHostNotice: (client: HostClient) => Promise<void>;
  refreshTeam: (client: HostClient) => Promise<void>;
  setTeamBot: (client: HostClient, botRef: string, enabled: boolean) => Promise<void>;
  refreshSuperSettings: (client: HostClient) => Promise<void>;
  updateSuperSettings: (
    client: HostClient,
    patch: Partial<HostSuperSettingsDto>,
  ) => Promise<HostSuperSettingsDto>;
  sendPrompt: (
    client: HostClient,
    text: string,
    steer: boolean,
    images?: Array<{ data: string; mimeType: string; name?: string }>,
  ) => Promise<boolean>;
  abort: (client: HostClient) => Promise<void>;
  compact: (client: HostClient) => Promise<void>;
  resetThread: (client: HostClient) => Promise<void>;
  setModel: (
    client: HostClient,
    providerId: string,
    modelId: string,
    thinkingLevel: string,
  ) => Promise<void>;
  answerQuestion: (
    client: HostClient,
    requestId: string,
    answers: QuestionAnswerInput[],
  ) => Promise<void>;
  dismissQuestion: (client: HostClient, requestId: string) => Promise<void>;
  stopDispatchedBot: (client: HostClient, botRef: string) => Promise<void>;
  answerBotQuestion: (
    client: HostClient,
    botRef: string,
    requestId: string,
    answers: QuestionAnswerInput[],
  ) => Promise<void>;
  dismissBotQuestion: (client: HostClient, botRef: string, requestId: string) => Promise<void>;
  setComposerText: (text: string) => void;
  refreshInbox: (client: HostClient) => Promise<void>;
  setInboxItems: (items: HostInboxItemDto[]) => void;
  bumpGoalVersion: () => void;
  bumpJobsVersion: () => void;
  patchUsage: (usage: HostUsageDto) => void;
  reset: () => void;
}

export const useSuperStore = create<SuperStoreState>((set, get) => ({
  state: null,
  hostInfo: null,
  superModels: [],
  team: [],
  superSettings: null,
  inbox: [],
  unreadInboxCount: 0,
  composerText: "",
  goalVersion: 0,
  jobsVersion: 0,
  loading: false,
  error: null,

  refreshState: async (client) => {
    if (inFlightStateRefresh) return inFlightStateRefresh;
    if (!get().state) {
      set({ loading: true });
    }
    const task = (async () => {
      try {
        const next = await client.getSuperState();
        const streamState = useStreamStore.getState();
        const existingRun = streamState.activeBySession[SUPER_SESSION_ID];
        if (next.busy && !existingRun && (next.streamingText || next.streamingReasoning || next.streamingSteps?.length)) {
          const tools = (next.streamingSteps ?? [])
            .filter((st) => st.kind === "tool" && st.tool)
            .map((st) => st.tool!);
          streamState.hydrateFromSnapshot(SUPER_SESSION_ID, {
            runId: "remote-super",
            startedAt: Date.now(),
            text: next.streamingText ?? "",
            reasoning: next.streamingReasoning ?? "",
            activity: next.activeToolText ?? null,
            tools,
          });
        } else if (!next.busy && existingRun?.runId === "remote-super") {
          streamState.clearRun(SUPER_SESSION_ID, "remote-super");
        }
        set({
          state: next,
          loading: false,
          error: null,
        });
      } catch (err) {
        set({
          loading: false,
          error: err instanceof Error ? err.message : "Failed to load Super state",
        });
      } finally {
        inFlightStateRefresh = null;
      }
    })();
    inFlightStateRefresh = task;
    return task;
  },

  scheduleRefreshState: (client) => {
    if (refreshTimer !== null) {
      clearTimeout(refreshTimer);
    }
    refreshTimer = setTimeout(() => {
      refreshTimer = null;
      void get().refreshState(client);
    }, 180);
  },

  refreshHost: async (client) => {
    try {
      const hostInfo = await client.getSuperHost();
      set({ hostInfo });
    } catch {
      void 0;
    }
  },

  refreshSuperModels: async (client) => {
    try {
      const superModels = await client.getSuperModels();
      set({ superModels });
    } catch {
      void 0;
    }
  },

  switchSuperHost: async (client, targetDeviceId, abortIfBusy = false) => {
    const res = await client.switchSuperHost(targetDeviceId, abortIfBusy);
    await Promise.all([
      get().refreshHost(client),
      get().refreshState(client),
      get().refreshTeam(client),
      get().refreshSuperModels(client),
      get().refreshSuperSettings(client).catch(() => void 0),
    ]);
    return res;
  },

  retryHost: async (client) => {
    const hostInfo = await client.retrySuperHost();
    set({ hostInfo });
    await Promise.all([
      get().refreshState(client),
      get().refreshTeam(client),
      get().refreshSuperModels(client),
    ]);
  },

  forceTakeoverHost: async (client) => {
    const hostInfo = await client.forceTakeoverSuperHost();
    set({ hostInfo });
    await Promise.all([
      get().refreshState(client),
      get().refreshTeam(client),
      get().refreshSuperModels(client),
      get().refreshSuperSettings(client).catch(() => void 0),
    ]);
  },

  dismissHostNotice: async (client) => {
    await client.dismissSuperHostNotice();
    await Promise.all([get().refreshHost(client), get().refreshState(client)]);
  },

  refreshTeam: async (client) => {
    if (inFlightTeamRefresh) return inFlightTeamRefresh;
    const task = (async () => {
      try {
        const team = await client.getSuperTeam();
        set({ team });
      } catch {
        void 0;
      } finally {
        inFlightTeamRefresh = null;
      }
    })();
    inFlightTeamRefresh = task;
    return task;
  },

  setTeamBot: async (client, botRef, enabled) => {
    const team = await client.setSuperTeamBot(botRef, enabled);
    set({ team });
  },

  refreshSuperSettings: async (client) => {
    const superSettings = await client.getSuperSettings();
    set({ superSettings });
  },

  updateSuperSettings: async (client, patch) => {
    const superSettings = await client.updateSuperSettings(patch);
    set({ superSettings });
    return superSettings;
  },

  sendPrompt: async (client, text, steer, images = []) => {
    if (superSendInFlight) return false;
    superSendInFlight = true;
    set({ error: null });
    try {
      await client.sendSuperPrompt({ text, steer, images });
      set({ composerText: "" });
      await get().refreshState(client);
      return true;
    } catch (err) {
      set({
        error: err instanceof Error ? err.message : "Failed to send message",
      });
      return false;
    } finally {
      superSendInFlight = false;
    }
  },

  abort: async (client) => {
    await client.abortSuper();
    await get().refreshState(client);
  },

  compact: async (client) => {
    await client.compactSuper();
    await get().refreshState(client);
  },

  resetThread: async (client) => {
    await client.resetSuper();
    await get().refreshState(client);
  },

  setModel: async (client, providerId, modelId, thinkingLevel) => {
    await client.setSuperModel(providerId, modelId, thinkingLevel);
    await get().refreshState(client);
  },

  answerQuestion: async (client, requestId, answers) => {
    await client.answerSuperQuestion(requestId, answers);
    await get().refreshState(client);
  },

  dismissQuestion: async (client, requestId) => {
    await client.dismissSuperQuestion(requestId);
    await get().refreshState(client);
  },

  stopDispatchedBot: async (client, botRef) => {
    await client.stopSuperBot(botRef);
    await get().refreshState(client);
  },

  answerBotQuestion: async (client, botRef, requestId, answers) => {
    await client.answerSuperBotQuestion(botRef, requestId, answers);
    await get().refreshState(client);
  },

  dismissBotQuestion: async (client, botRef, requestId) => {
    await client.dismissSuperBotQuestion(botRef, requestId);
    await get().refreshState(client);
  },

  setComposerText: (composerText) => set({ composerText }),

  refreshInbox: async (client) => {
    try {
      const inbox = await client.listInbox();
      set({
        inbox,
        unreadInboxCount: inbox.filter((item) => item.status === "unread").length,
      });
    } catch {
      void 0;
    }
  },

  setInboxItems: (inbox) =>
    set({
      inbox,
      unreadInboxCount: inbox.filter((item) => item.status === "unread").length,
    }),

  bumpGoalVersion: () => set((s) => ({ goalVersion: s.goalVersion + 1 })),

  bumpJobsVersion: () => set((s) => ({ jobsVersion: s.jobsVersion + 1 })),

  patchUsage: (usage) =>
    set((s) => {
      if (!s.state) return s;
      return { state: { ...s.state, usage } };
    }),

  reset: () => {
    if (refreshTimer !== null) {
      clearTimeout(refreshTimer);
      refreshTimer = null;
    }
    set({
      state: null,
      hostInfo: null,
      superModels: [],
      team: [],
      superSettings: null,
      inbox: [],
      unreadInboxCount: 0,
      composerText: "",
      goalVersion: 0,
      jobsVersion: 0,
      loading: false,
      error: null,
    });
  },
}));
