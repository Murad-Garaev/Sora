import { useCallback, useEffect, useMemo, useState } from "react";
import type { HostBotDto, ProjectGroupDto } from "../../api/types";
import { useI18n } from "../../i18n";
import {
  consumePendingDesktopNavigateCommand,
  onDesktopNavigateCommand,
  subscribeDesktopSystemResumed,
  type DesktopNavigateCommand,
  updateDesktopTrayState,
} from "../../platform/bridge";
import { isShortcutBlockedByTarget } from "../../platform/shortcuts";
import { useDesignPreviewStore } from "../../mock/designPreviewStore";
import { useBotStore } from "../../stores/botStore";
import { useConnectionStore } from "../../stores/connectionStore";
import { useGroupStore } from "../../stores/groupStore";
import { useSessionStore } from "../../stores/sessionStore";
import { useSettingsStore } from "../../stores/settingsStore";
import { useStreamStore } from "../../stores/streamStore";
import { useSuperStore } from "../../stores/superStore";
import { DESKTOP_UPDATE_INTERVAL_MS, useUpdateStore } from "../../stores/updateStore";
import { useWorkbenchStore } from "../../stores/workbenchStore";
import { isWorkbenchScopeRemote } from "../../workbench/scopeRemote";
import { Button, NoticeBar } from "../../ui";
import { WorkbenchDock } from "../../workbench/WorkbenchDock";
import { BotCreateView } from "../bots/BotCreateView";
import { BotSettingsView } from "../bots/BotSettingsView";
import { ChatWorkspace } from "../chat/ChatWorkspace";
import { GroupCreateView } from "../groups/GroupCreateView";
import { GroupSettingsView } from "../groups/GroupSettingsView";
import { GroupWorkspace } from "../groups/GroupWorkspace";
import {
  ManagementWorkspace,
  normalizeManagementSection,
  type ManagementSectionId,
} from "../management/ManagementWorkspace";
import { SuperWorkspace } from "../super/SuperWorkspace";
import { CommandPalette } from "./CommandPalette";
import { DesktopTitlebar } from "./DesktopTitlebar";
import { Sidebar } from "./Sidebar";
import { ThemeAtmosphereBackdrop } from "./ThemeAtmosphereBackdrop";

export type MainViewId =
  | "chat"
  | "super"
  | "group"
  | "group-create"
  | "group-settings"
  | "bot-create"
  | "bot-settings"
  | "management";

export function AppShell() {
  const { t } = useI18n();
  const client = useConnectionStore((s) => s.client);
  const sseLost = useConnectionStore((s) => s.sseLost);
  const error = useConnectionStore((s) => s.error);
  const reconnect = useConnectionStore((s) => s.reconnect);

  const bots = useBotStore((s) => s.bots);
  const activeBotId = useSessionStore((s) => s.activeBotId);
  const selectBot = useSessionStore((s) => s.selectBot);
  const busyByBot = useSessionStore((s) => s.busyByBot);
  const transcriptByBot = useSessionStore((s) => s.transcriptByBot);
  const actionError = useSessionStore((s) => s.actionError);
  const clearActionError = useSessionStore((s) => s.clearActionError);

  const refreshSuperState = useSuperStore((s) => s.refreshState);
  const refreshSuperHost = useSuperStore((s) => s.refreshHost);
  const refreshSuperTeam = useSuperStore((s) => s.refreshTeam);
  const refreshSuperSettings = useSuperStore((s) => s.refreshSuperSettings);

  const locale = useSettingsStore((s) => s.locale);
  const relayDevices = useSettingsStore((s) => s.relayDevices);
  const refreshSettingsData = useSettingsStore((s) => s.refreshSettingsData);
  const workbenchOpen = useWorkbenchStore((s) => s.open);
  const togglePanel = useWorkbenchStore((s) => s.togglePanel);
  const toggleWorkbench = useWorkbenchStore((s) => s.toggleWorkbench);
  const desktopVersion = useConnectionStore((s) => s.desktopEnv?.version);
  const isElectron = useConnectionStore((s) => Boolean(s.desktopEnv?.isElectron));
  const pendingJump = useDesignPreviewStore((s) => s.pendingJump);
  const clearPendingJump = useDesignPreviewStore((s) => s.clearPendingJump);

  useEffect(() => {
    document.documentElement.classList.toggle("pi-electron", isElectron);
    return () => {
      document.documentElement.classList.remove("pi-electron");
    };
  }, [isElectron]);

  const [activeView, setActiveView] = useState<MainViewId>("chat");
  const [returnView, setReturnView] = useState<"chat" | "super" | "group">("chat");
  const [sidebarOpen, setSidebarOpen] = useState(true);
  const [managementSection, setManagementSection] = useState<ManagementSectionId>("general");
  const [autoCheckUpdateTick, setAutoCheckUpdateTick] = useState(0);
  const [paletteOpen, setPaletteOpen] = useState(false);
  const [createBotTargetDevice, setCreateBotTargetDevice] = useState<{
    deviceId: string;
    deviceName: string;
  } | null>(null);
  const [settingsBotId, setSettingsBotId] = useState<string | null>(null);
  const [returnToGroupId, setReturnToGroupId] = useState<string | null>(null);
  const [settingsGroupId, setSettingsGroupId] = useState<string | null>(null);

  const groups = useGroupStore((s) => s.groups);
  const selectedGroupId = useGroupStore((s) => s.selectedGroupId);
  const setSelectedGroupId = useGroupStore((s) => s.setSelectedGroupId);
  const setViewingGroupId = useGroupStore((s) => s.setViewingGroupId);

  const activeRunsBySession = useStreamStore((s) => s.activeBySession);

  const activeBot = useMemo(
    () => bots.find((b) => b.id === activeBotId) ?? bots[0] ?? null,
    [activeBotId, bots],
  );

  const settingsBot = useMemo(
    () => (settingsBotId ? bots.find((b) => b.id === settingsBotId) ?? null : null),
    [bots, settingsBotId],
  );

  const selectedGroup = useMemo(
    () => (selectedGroupId ? groups.find((g) => g.id === selectedGroupId) ?? null : null),
    [groups, selectedGroupId],
  );

  const settingsGroup = useMemo(
    () => (settingsGroupId ? groups.find((g) => g.id === settingsGroupId) ?? null : null),
    [groups, settingsGroupId],
  );

  const returnToGroup = useMemo(
    () => (returnToGroupId ? groups.find((g) => g.id === returnToGroupId) ?? null : null),
    [groups, returnToGroupId],
  );

  const openSuper = useCallback(() => {
    setReturnToGroupId(null);
    setReturnView("super");
    setActiveView("super");
    if (client) {
      void refreshSuperState(client);
      void refreshSuperTeam(client);
    }
  }, [client, refreshSuperState, refreshSuperTeam]);

  const openBotChat = useCallback(
    (botId?: string, fromGroupId: string | null = null) => {
      setReturnToGroupId(fromGroupId);
      setReturnView("chat");
      setActiveView("chat");
      if (client && botId) {
        void selectBot(client, botId, locale);
      }
    },
    [client, locale, selectBot],
  );

  const openGroup = useCallback(
    (groupId: string) => {
      setReturnToGroupId(null);
      setSelectedGroupId(groupId);
      setReturnView("chat");
      setActiveView("group");
    },
    [setSelectedGroupId],
  );

  const openCreateGroup = useCallback(() => {
    setActiveView("group-create");
  }, []);

  const openGroupSettings = useCallback(
    (group: ProjectGroupDto) => {
      setSelectedGroupId(group.id);
      setSettingsGroupId(group.id);
      setReturnView("group");
      setActiveView("group-settings");
    },
    [setSelectedGroupId],
  );

  const openCreateBot = useCallback(
    (target?: { deviceId: string; deviceName: string }) => {
      setReturnView(activeView === "super" ? "super" : activeView === "group" ? "group" : "chat");
      setCreateBotTargetDevice(target ?? null);
      setActiveView("bot-create");
    },
    [activeView],
  );

  const openBotSettings = useCallback(
    (bot: HostBotDto) => {
      setReturnView(activeView === "super" ? "super" : activeView === "group" ? "group" : "chat");
      setSettingsBotId(bot.id);
      setActiveView("bot-settings");
    },
    [activeView],
  );

  useEffect(() => {
    setViewingGroupId(activeView === "group" && selectedGroup ? selectedGroup.id : null);
  }, [activeView, selectedGroup, setViewingGroupId]);

  useEffect(() => {
    if (activeView === "bot-settings" && !settingsBot) {
      setActiveView(returnView);
    }
    if ((activeView === "group" || activeView === "group-settings") && !selectedGroup && !settingsGroup) {
      setActiveView("chat");
    }
    if (activeView !== "group-settings" && settingsGroupId !== null) {
      setSettingsGroupId(null);
    }
    if (
      createBotTargetDevice &&
      !relayDevices.some((d) => d.deviceId === createBotTargetDevice.deviceId)
    ) {
      setCreateBotTargetDevice(null);
    }
  }, [
    activeView,
    createBotTargetDevice,
    relayDevices,
    returnView,
    selectedGroup,
    settingsBot,
    settingsGroup,
    settingsGroupId,
  ]);

  useEffect(() => {
    if (activeView === "super") {
      document.title = `${t("super.title")} — ${t("app.name")}`;
      return;
    }
    if (activeView === "group" && selectedGroup) {
      document.title = `${selectedGroup.name} — ${t("app.name")}`;
      return;
    }
    if (activeView === "group-create") {
      document.title = `${t("group.create")} — ${t("app.name")}`;
      return;
    }
    if (activeView === "group-settings" && settingsGroup) {
      document.title = `${settingsGroup.name} — ${t("app.name")}`;
      return;
    }
    if (activeView === "bot-create") {
      document.title = `${t("bot.createTitle")} — ${t("app.name")}`;
      return;
    }
    if (activeView === "bot-settings" && settingsBot) {
      document.title = `${settingsBot.name} — ${t("app.name")}`;
      return;
    }
    if (activeView === "management") {
      const titleKey: Record<ManagementSectionId, Parameters<typeof t>[0]> = {
        devices: "management.navDevices",
        super: "management.navSuper",
        automations: "settings.navAutomations",
        memory: "settings.navMemory",
        skills: "settings.navSkills",
        mcp: "settings.navMcp",
        providers: "settings.navProviders",
        general: "settings.navGeneralOnly",
        appearance: "settings.navAppearance",
        personalization: "settings.navPersonalization",
        browser: "settings.navBrowser",
        shortcuts: "settings.navShortcuts",
        archived: "settings.navArchived",
        diagnostics: "settings.navAboutSystem",
      };
      document.title = `${t(titleKey[managementSection])} — ${t("app.name")}`;
      return;
    }
    document.title = activeBot?.name ? `${activeBot.name} — ${t("app.name")}` : t("app.name");
  }, [activeBot?.name, activeView, managementSection, selectedGroup, settingsBot, settingsGroup, t]);

  const openManagement = useCallback(
    (section: ManagementSectionId = "general") => {
      if (activeView === "chat" || activeView === "super" || activeView === "group") {
        setReturnView(activeView);
      }
      setManagementSection(section);
      setActiveView("management");
      if (client) {
        void refreshSettingsData(client);
        if (section === "devices" || section === "super") {
          void refreshSuperHost(client);
          void refreshSuperTeam(client);
          void refreshSuperSettings(client).catch(() => void 0);
        }
      }
    },
    [
      activeView,
      client,
      refreshSettingsData,
      refreshSuperHost,
      refreshSuperSettings,
      refreshSuperTeam,
    ],
  );

  const handleNavigateCommand = useCallback(
    (cmd: DesktopNavigateCommand) => {
      if (cmd.kind === "bot") {
        openBotChat(cmd.botId);
        return;
      }
      if (cmd.kind === "chat") {
        const state = useSessionStore.getState();
        const mappedBot =
          state.botIdBySessionId[cmd.sessionId] ??
          (bots.some((b) => b.id === cmd.sessionId) ? cmd.sessionId : undefined);
        openBotChat(mappedBot);
        return;
      }
      if (cmd.kind === "group") {
        openGroup(cmd.groupId);
        return;
      }
      if (cmd.kind === "super") {
        openSuper();
        return;
      }
      if (cmd.kind === "new_chat") {
        openCreateBot();
        return;
      }
      if (cmd.kind === "feature") {
        openManagement(normalizeManagementSection(cmd.view));
        return;
      }
      if (cmd.kind === "settings") {
        openManagement(normalizeManagementSection(cmd.tab));
        if (cmd.autoCheckUpdate) {
          setAutoCheckUpdateTick((n) => n + 1);
        }
      }
    },
    [bots, openBotChat, openCreateBot, openManagement, openSuper],
  );

  useEffect(() => {
    const onOpenMgmt = (e: Event) => {
      const detail = (e as CustomEvent<string>).detail;
      openManagement(normalizeManagementSection(detail));
    };
    window.addEventListener("sora:open-management", onOpenMgmt);
    return () => window.removeEventListener("sora:open-management", onOpenMgmt);
  }, [openManagement]);

  useEffect(() => {
    if (!isElectron) return undefined;
    let cancelled = false;
    void consumePendingDesktopNavigateCommand().then((cmd) => {
      if (!cancelled && cmd) {
        handleNavigateCommand(cmd);
      }
    });
    const unsubscribe = onDesktopNavigateCommand(handleNavigateCommand);
    return () => {
      cancelled = true;
      unsubscribe();
    };
  }, [handleNavigateCommand, isElectron]);

  useEffect(() => {
    if (!isElectron) return undefined;
    useUpdateStore.getState().syncAppVersion(desktopVersion);

    let resumeTimer: ReturnType<typeof setTimeout> | null = null;
    const startupTimer = setTimeout(() => {
      void useUpdateStore.getState().checkIfDue("startup", { currentVersion: desktopVersion });
    }, 3_000);
    const intervalTimer = setInterval(() => {
      void useUpdateStore.getState().checkIfDue("interval", { currentVersion: desktopVersion });
    }, DESKTOP_UPDATE_INTERVAL_MS);

    const onFocusOrVisible = () => {
      if (document.visibilityState === "hidden") return;
      void useUpdateStore.getState().checkIfDue("focus", { currentVersion: desktopVersion });
    };
    const onOnline = () => {
      void useUpdateStore.getState().checkIfDue("online", { currentVersion: desktopVersion });
    };
    window.addEventListener("focus", onFocusOrVisible);
    document.addEventListener("visibilitychange", onFocusOrVisible);
    window.addEventListener("online", onOnline);

    const unsubResume = subscribeDesktopSystemResumed(() => {
      if (resumeTimer !== null) clearTimeout(resumeTimer);
      resumeTimer = setTimeout(() => {
        void useUpdateStore.getState().checkIfDue("resume", { currentVersion: desktopVersion });
      }, 5_000);
    });

    return () => {
      clearTimeout(startupTimer);
      clearInterval(intervalTimer);
      if (resumeTimer !== null) clearTimeout(resumeTimer);
      window.removeEventListener("focus", onFocusOrVisible);
      document.removeEventListener("visibilitychange", onFocusOrVisible);
      window.removeEventListener("online", onOnline);
      unsubResume();
    };
  }, [desktopVersion, isElectron]);

  useEffect(() => {
    if (!isElectron) return undefined;
    const timer = setTimeout(() => {
      const runningIds = new Set<string>();
      for (const [bid, busy] of Object.entries(busyByBot)) {
        if (busy) runningIds.add(`bot:${bid}`);
      }
      for (const [sid, run] of Object.entries(activeRunsBySession)) {
        if (run.streaming) runningIds.add(`run:${sid}`);
      }
      const recentSessions = bots
        .filter((b) => !b.isRemote || b.online)
        .slice(0, 5)
        .map((b) => ({ id: b.id, title: b.name }));
      void updateDesktopTrayState({
        activeRunsCount: runningIds.size,
        recentSessions,
      });
    }, 300);
    return () => clearTimeout(timer);
  }, [activeRunsBySession, bots, busyByBot, isElectron]);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.ctrlKey && !e.metaKey && !e.altKey && e.key === "Tab") {
        if (bots.length > 1 && client) {
          e.preventDefault();
          const curIdx = bots.findIndex((b) => b.id === activeBotId);
          const step = e.shiftKey ? -1 : 1;
          const next = bots[(Math.max(0, curIdx) + step + bots.length) % bots.length];
          if (next) {
            openBotChat(next.id);
          }
        }
        return;
      }

      if (e.altKey && !e.metaKey && !e.ctrlKey && e.key.toLowerCase() === "s") {
        if (isShortcutBlockedByTarget(e.target, { hasMod: false })) return;
        e.preventDefault();
        if (activeView === "super") openBotChat();
        else openSuper();
        return;
      }

      const mod = e.metaKey || e.ctrlKey;
      if (!mod) return;
      if (isShortcutBlockedByTarget(e.target, { allowWhenModPressed: true, hasMod: true })) return;
      const key = e.key.toLowerCase();
      if (key === "b" && !e.shiftKey) {
        e.preventDefault();
        setSidebarOpen((v) => !v);
      } else if (key === "k") {
        e.preventDefault();
        setPaletteOpen((v) => !v);
      } else if (key === "n") {
        e.preventDefault();
        openCreateBot();
      } else if (key === ",") {
        e.preventDefault();
        if (activeView === "management") {
          setActiveView(returnView);
        } else {
          openManagement("general");
        }
      } else if (key === "j" && !e.shiftKey) {
        e.preventDefault();
        togglePanel("terminal");
      } else if (e.shiftKey && key === "e") {
        e.preventDefault();
        togglePanel("files");
      } else if (e.shiftKey && key === "g") {
        e.preventDefault();
        togglePanel("files");
      } else if (e.shiftKey && key === "b" && isElectron) {
        e.preventDefault();
        const wbScope = useWorkbenchStore.getState().activeScopeKey;
        const relayDevId = useSettingsStore.getState().relayStatus?.deviceId;
        if (!isWorkbenchScopeRemote(wbScope, bots, groups, relayDevId)) {
          togglePanel("browser");
        }
      } else if (e.shiftKey && key === "s") {
        e.preventDefault();
        if (activeView === "super") openBotChat();
        else openSuper();
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [
    activeBotId,
    activeView,
    bots,
    client,
    groups,
    isElectron,
    openBotChat,
    openCreateBot,
    openManagement,
    openSuper,
    returnView,
    togglePanel,
  ]);

  useEffect(() => {
    if (!pendingJump) return;
    if (pendingJump.kind === "rich_chat" || pendingJump.kind === "empty_hero") {
      const targetBotId =
        pendingJump.kind === "rich_chat"
          ? Object.keys(transcriptByBot)[0] ?? bots[0]?.id
          : bots.find((b) => !b.isRemote)?.id ?? bots[0]?.id;
      openBotChat(targetBotId);
    } else if (pendingJump.kind === "super_main") {
      openSuper();
    } else if (pendingJump.kind === "management") {
      openManagement(pendingJump.section);
    }
    clearPendingJump();
  }, [
    bots,
    clearPendingJump,
    openBotChat,
    openManagement,
    openSuper,
    pendingJump,
    transcriptByBot,
  ]);

  const isModalManagement = activeView === "management";

  return (
    <div
      data-ui-id="AppShell"
      className="flex h-dvh w-full flex-col overflow-hidden"
      style={{ background: "var(--pi-chrome)", color: "var(--pi-ink)" }}
    >
      <DesktopTitlebar
        sidebarOpen={sidebarOpen}
        onToggleSidebar={() => setSidebarOpen((v) => !v)}
        workbenchOpen={workbenchOpen}
        onToggleWorkbench={toggleWorkbench}
      />

      <div className="flex min-h-0 flex-1 overflow-hidden">
        <Sidebar
          open={sidebarOpen}
          hideHeader={isElectron}
          activeView={activeView}
          activeManagementSection={managementSection}
          onSelectBot={(botId) => openBotChat(botId)}
          onSelectSuper={openSuper}
          onOpenManagement={openManagement}
          onToggleCollapse={() => setSidebarOpen((v) => !v)}
          onOpenSearch={() => setPaletteOpen(true)}
          onOpenCreateBot={openCreateBot}
          onOpenBotSettings={openBotSettings}
          onSelectGroup={openGroup}
          onOpenCreateGroup={openCreateGroup}
          onOpenGroupSettings={openGroupSettings}
        />

        <div
          className={`pi-shell-frame flex min-h-0 min-w-0 flex-1 ${
            isElectron ? "sm:pt-0" : ""
          }`}
        >
          <main
            data-ui-id="AppShell > MainCanvas"
            className="pi-chat-container pi-inset-canvas relative flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden"
          >
            <ThemeAtmosphereBackdrop />
            {(sseLost || error) && (
              <div className="px-4 pt-2.5">
                <NoticeBar
                  tone="warning"
                  message={error || t("conn.bannerOffline")}
                  action={
                    <Button variant="primary" size="sm" onClick={() => void reconnect()}>
                      {t("conn.retry")}
                    </Button>
                  }
                />
              </div>
            )}

            {actionError && (
              <div className="px-4 pt-2.5">
                <NoticeBar
                  tone="danger"
                  message={actionError}
                  action={
                    <Button variant="ghost" size="sm" onClick={clearActionError}>
                      {t("common.close")}
                    </Button>
                  }
                />
              </div>
            )}

            <div
              key={
                activeView === "management" && !isModalManagement
                  ? `management:${managementSection}`
                  : activeView === "bot-settings" && settingsBot
                    ? `bot-settings:${settingsBot.id}`
                    : activeView
              }
              className="pi-view-enter flex min-h-0 min-w-0 flex-1 flex-col"
            >
              {activeView === "management" && !isModalManagement ? (
                <ManagementWorkspace
                  section={managementSection}
                  presentation="canvas"
                  autoCheckUpdateTick={autoCheckUpdateTick}
                  onSelectSection={openManagement}
                  onBack={() => setActiveView(returnView)}
                  onOpenBot={(botId) => openBotChat(botId)}
                  onOpenGroup={openGroup}
                  onOpenSuperMain={openSuper}
                />
              ) : activeView === "group-create" ? (
                <GroupCreateView
                  onCancel={() => setActiveView(selectedGroup ? "group" : "chat")}
                  onCreated={(gid) => openGroup(gid)}
                />
              ) : activeView === "group-settings" && settingsGroup ? (
                <GroupSettingsView
                  group={settingsGroup}
                  onBack={() => {
                    setSettingsGroupId(null);
                    setActiveView("group");
                  }}
                  onDisbanded={() => {
                    setSettingsGroupId(null);
                    setActiveView("chat");
                  }}
                />
              ) : activeView === "group" && selectedGroup ? (
                <GroupWorkspace
                  group={selectedGroup}
                  onOpenBot={(botId) => openBotChat(botId, selectedGroup.id)}
                  onOpenSettings={() => openGroupSettings(selectedGroup)}
                />
              ) : activeView === "bot-create" ? (
                <BotCreateView
                  targetDeviceId={createBotTargetDevice?.deviceId}
                  targetDeviceName={createBotTargetDevice?.deviceName}
                  onBack={() => setActiveView(returnView)}
                  onCreated={(botId) => {
                    useSessionStore.getState().seedEmptyBotTranscript(botId);
                    openBotChat(botId);
                  }}
                />
              ) : activeView === "bot-settings" && settingsBot ? (
                <BotSettingsView
                  bot={settingsBot}
                  onBack={() => setActiveView(returnView)}
                />
              ) : activeView === "super" ? (
                <SuperWorkspace
                  onOpenBot={(botId) => openBotChat(botId)}
                  onOpenManagement={openManagement}
                  onOpenProvidersSettings={() => openManagement("providers")}
                />
              ) : (
                <ChatWorkspace
                  onOpenBotSettings={openBotSettings}
                  onOpenProvidersSettings={() => openManagement("providers")}
                  returnToGroup={returnToGroup ? { id: returnToGroup.id, name: returnToGroup.name } : null}
                  onReturnToGroup={returnToGroup ? () => openGroup(returnToGroup.id) : undefined}
                />
              )}
            </div>
          </main>

          <WorkbenchDock
            activeView={activeView}
            sidebarOpen={sidebarOpen}
          />
        </div>
      </div>

      {isModalManagement && (
        <ManagementWorkspace
          section={managementSection}
          presentation="modal"
          autoCheckUpdateTick={autoCheckUpdateTick}
          onSelectSection={openManagement}
          onBack={() => setActiveView(returnView)}
          onOpenBot={(botId) => openBotChat(botId)}
          onOpenGroup={openGroup}
          onOpenSuperMain={openSuper}
        />
      )}

      <CommandPalette
        open={paletteOpen}
        onOpenChange={setPaletteOpen}
        onOpenManagement={openManagement}
        onOpenCreateBot={() => openCreateBot()}
        onSelectBot={(botId) => openBotChat(botId)}
        onSelectSuperView={openSuper}
      />
    </div>
  );
}
