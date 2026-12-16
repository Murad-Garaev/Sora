import { useEffect, useMemo, useRef, useState } from "react";
import {
  IconLayoutSidebarLeftCollapse,
  IconLayoutSidebarLeftExpand,
  IconLoader2,
} from "@tabler/icons-react";
import type { HostBotDto, ProjectGroupDto } from "../../api/types";
import { useI18n } from "../../i18n";
import { windowToggleMaximize } from "../../platform/bridge";
import { formatRelativeTimestamp } from "../../lib/formatRelativeTime";
import { formatShortcut } from "../../platform/shortcuts";
import { useBotStore } from "../../stores/botStore";
import { useConnectionStore } from "../../stores/connectionStore";
import { useGroupStore } from "../../stores/groupStore";
import { useSessionStore } from "../../stores/sessionStore";
import { useSettingsStore } from "../../stores/settingsStore";
import { useSuperStore } from "../../stores/superStore";
import { useUpdateStore } from "../../stores/updateStore";
import {
  ConfirmDialog,
  ContextMenu,
  ContextMenuItem,
  ContextMenuSeparator,
  IconButton,
  SplitHandle,
} from "../../ui";
import type { ManagementSectionId } from "../management/ManagementWorkspace";
import { GroupAvatar } from "../groups/GroupAvatar";
import { BotAvatar, BrandIcon, DevicePlatformIcon, PiBrandMark } from "../shared/BrandAssets";
import type { MainViewId } from "./AppShell";

const SIDEBAR_WIDTH_KEY = "sora:sidebarWidth";
const SIDEBAR_TOOLS_OPEN_KEY = "sora:sidebarToolsOpen";
const DEFAULT_SIDEBAR_WIDTH = 256;
const MIN_SIDEBAR_WIDTH = 210;
const MAX_SIDEBAR_WIDTH = 380;
const COLLAPSED_SIDEBAR_WIDTH = 52;

function readStoredToolsOpen(): boolean {
  if (typeof window === "undefined") return false;
  try {
    return window.localStorage.getItem(SIDEBAR_TOOLS_OPEN_KEY) === "1";
  } catch {
    return false;
  }
}

function saveStoredToolsOpen(open: boolean): void {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(SIDEBAR_TOOLS_OPEN_KEY, open ? "1" : "0");
  } catch {
    return;
  }
}

function readStoredSidebarWidth(): number {
  if (typeof window === "undefined") return DEFAULT_SIDEBAR_WIDTH;
  try {
    const raw = Number(window.localStorage.getItem(SIDEBAR_WIDTH_KEY));
    if (Number.isFinite(raw) && raw >= MIN_SIDEBAR_WIDTH && raw <= MAX_SIDEBAR_WIDTH) {
      return Math.round(raw);
    }
  } catch {
    return DEFAULT_SIDEBAR_WIDTH;
  }
  return DEFAULT_SIDEBAR_WIDTH;
}

function saveStoredSidebarWidth(width: number): void {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(SIDEBAR_WIDTH_KEY, String(width));
  } catch {
    return;
  }
}

function SidebarUpdateBadge({ onOpenUpdates }: { onOpenUpdates: () => void }) {
  const { t } = useI18n();
  const status = useUpdateStore((s) => s.result?.status);
  const latestVersion = useUpdateStore((s) => s.result?.latestVersion);
  if (status !== "update_available") return null;
  const versionLabel = latestVersion ? `v${latestVersion}` : "";
  const titleText = t("about.updateAvailable", { version: latestVersion || "" });
  return (
    <button
      type="button"
      onClick={onOpenUpdates}
      title={titleText}
      aria-label={titleText}
      className="flex h-7 shrink-0 items-center gap-1 rounded-[7px] px-2 text-[11px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
      style={{
        background: "var(--pi-accent-soft)",
        color: "var(--pi-accent)",
      }}
    >
      <span
        aria-hidden="true"
        className="h-1.5 w-1.5 rounded-full"
        style={{ background: "var(--pi-accent)" }}
      />
      {versionLabel && <span>{versionLabel}</span>}
    </button>
  );
}

export function Sidebar({
  open,
  hideHeader = false,
  activeView,
  activeManagementSection,
  onSelectBot,
  onSelectSuper,
  onOpenManagement,
  onToggleCollapse,
  onOpenSearch,
  onOpenCreateBot,
  onOpenBotSettings,
  onSelectGroup,
  onOpenCreateGroup,
  onOpenGroupSettings,
}: {
  open: boolean;
  hideHeader?: boolean;
  activeView: MainViewId;
  activeManagementSection?: ManagementSectionId;
  onSelectBot: (botId: string) => void;
  onSelectSuper: () => void;
  onOpenManagement: (section: ManagementSectionId) => void;
  onToggleCollapse: () => void;
  onOpenSearch: () => void;
  onOpenCreateBot: (target?: { deviceId: string; deviceName: string }) => void;
  onOpenBotSettings: (bot: HostBotDto) => void;
  onSelectGroup: (groupId: string) => void;
  onOpenCreateGroup: () => void;
  onOpenGroupSettings: (group: ProjectGroupDto) => void;
}) {
  const { t } = useI18n();
  const client = useConnectionStore((s) => s.client);
  const desktopEnv = useConnectionStore((s) => s.desktopEnv);
  const dark = useSettingsStore((s) => s.dark);
  const locale = useSettingsStore((s) => s.locale);
  const bots = useBotStore((s) => s.bots);
  const deleteBot = useBotStore((s) => s.deleteBot);
  const activeBotId = useSessionStore((s) => s.activeBotId);
  const busyByBot = useSessionStore((s) => s.busyByBot);
  const unreadByBot = useSessionStore((s) => s.unreadByBot);
  const sessionIdByBot = useSessionStore((s) => s.sessionIdByBot);
  const pendingQuestions = useSessionStore((s) => s.pendingQuestions);
  const resetBotSession = useSessionStore((s) => s.resetBotSession);

  const superState = useSuperStore((s) => s.state);
  const superHost = useSuperStore((s) => s.hostInfo);
  const inbox = useSuperStore((s) => s.inbox);
  const unreadInboxCount = useSuperStore((s) => s.unreadInboxCount);
  const relayDevices = useSettingsStore((s) => s.relayDevices);
  const hostSettings = useSettingsStore((s) => s.hostSettings);
  const groups = useGroupStore((s) => s.groups);
  const selectedGroupId = useGroupStore((s) => s.selectedGroupId);
  const busyByGroup = useGroupStore((s) => s.busyByGroup);
  const questionByGroup = useGroupStore((s) => s.questionByGroup);
  const unreadByGroup = useGroupStore((s) => s.unreadByGroup);

  const isElectron = Boolean(desktopEnv?.isElectron);
  const isMac = desktopEnv?.platform === "darwin";
  const isFrameless = Boolean(isElectron && !isMac);
  const isMacOverlay = Boolean(isElectron && isMac);

  const [sidebarWidth, setSidebarWidth] = useState<number>(() => readStoredSidebarWidth());
  const [resizing, setResizing] = useState(false);
  const [toolsOpen, setToolsOpen] = useState<boolean>(() => readStoredToolsOpen());
  const [resetTarget, setResetTarget] = useState<HostBotDto | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<HostBotDto | null>(null);
  const dragStartRef = useRef<{ x: number; w: number } | null>(null);

  const deviceById = useMemo(
    () => new Map(relayDevices.map((d) => [d.deviceId, d])),
    [relayDevices],
  );
  const orderedBots = useMemo(() => {
    const visible = bots.filter((b) => !b.groupId);
    return visible.toSorted((a, b) => {
      const aPinned = a.isHome ? 1 : 0;
      const bPinned = b.isHome ? 1 : 0;
      if (aPinned !== bPinned) return bPinned - aPinned;
      const aOnline = a.isRemote ? Boolean(a.online) : true;
      const bOnline = b.isRemote ? Boolean(b.online) : true;
      if (aOnline !== bOnline) return Number(bOnline) - Number(aOnline);
      const aTs = a.lastMessageAt ?? 0;
      const bTs = b.lastMessageAt ?? 0;
      if (aTs !== bTs) return bTs - aTs;
      return a.name.localeCompare(b.name);
    });
  }, [bots]);
  const orderedGroups = useMemo(
    () =>
      groups.toSorted(
        (a, b) => (b.lastMessageAt ?? b.updatedAt ?? 0) - (a.lastMessageAt ?? a.updatedAt ?? 0),
      ),
    [groups],
  );
  const enabledTeamCount = useMemo(
    () =>
      bots.filter((b) => !b.groupId && b.enabledInSuper !== false).length +
      groups.filter((g) => g.enabledInSuper !== false).length,
    [bots, groups],
  );

  const questionSessionIds = useMemo(() => {
    const set = new Set<string>();
    for (const q of pendingQuestions) set.add(q.sessionId);
    return set;
  }, [pendingQuestions]);

  const dispatchedBotIds = useMemo(() => {
    const map = new Map<string, string>();
    for (const d of superState?.activeDispatches ?? []) {
      const matched = bots.find(
        (b) =>
          b.id === d.botId ||
          (b.isRemote && b.deviceId === d.deviceId && b.remoteBotId === d.botId),
      );
      if (matched) map.set(matched.id, d.status);
    }
    return map;
  }, [bots, superState?.activeDispatches]);

  useEffect(() => {
    if (!resizing) return;
    const onMove = (e: MouseEvent) => {
      if (!dragStartRef.current) return;
      const next = Math.min(
        MAX_SIDEBAR_WIDTH,
        Math.max(MIN_SIDEBAR_WIDTH, dragStartRef.current.w + (e.clientX - dragStartRef.current.x)),
      );
      setSidebarWidth(next);
    };
    const onUp = (e: MouseEvent) => {
      if (dragStartRef.current) {
        const finalWidth = Math.min(
          MAX_SIDEBAR_WIDTH,
          Math.max(
            MIN_SIDEBAR_WIDTH,
            dragStartRef.current.w + (e.clientX - dragStartRef.current.x),
          ),
        );
        saveStoredSidebarWidth(finalWidth);
      }
      dragStartRef.current = null;
      setResizing(false);
    };
    window.addEventListener("mousemove", onMove);
    window.addEventListener("mouseup", onUp);
    return () => {
      window.removeEventListener("mousemove", onMove);
      window.removeEventListener("mouseup", onUp);
    };
  }, [resizing]);

  const startResize = (e: React.MouseEvent) => {
    if (!open) return;
    e.preventDefault();
    dragStartRef.current = { x: e.clientX, w: sidebarWidth };
    setResizing(true);
  };

  const toggleToolsOpen = () => {
    setToolsOpen((prev) => {
      const next = !prev;
      saveStoredToolsOpen(next);
      return next;
    });
  };

  const activeDispatchCount = (superState?.activeDispatches ?? []).length;
  const superQuestionCount =
    (superState?.pendingQuestion ? 1 : 0) + (superState?.pendingBotQuestions?.length ?? 0);
  const superBusy = Boolean(superState?.busy) || activeDispatchCount > 0;
  const inboxTotal = unreadInboxCount || inbox.filter((i) => i.status === "unread").length;

  const renderBotRow = (bot: HostBotDto) => {
    const selected = activeView === "chat" && bot.id === activeBotId;
    const isRemote = Boolean(bot.isRemote);
    const offline = Boolean(isRemote && !bot.online);
    const online = !offline;
    const sid = sessionIdByBot[bot.id];
    const hasQuestion = Boolean(sid && questionSessionIds.has(sid));
    const dispatchStatus = dispatchedBotIds.get(bot.id);
    const busy = Boolean(busyByBot[bot.id] || bot.busy || dispatchStatus);
    const unread = Boolean(unreadByBot[bot.id]) && !selected;
    const peerDevice = bot.deviceId ? deviceById.get(bot.deviceId) : undefined;
    const devicePlatform = isRemote ? peerDevice?.platform : desktopEnv?.platform;
    const deviceCaps = bot.capabilities ?? peerDevice?.capabilities;
    const deviceLabel = (
      isRemote
        ? bot.deviceName || peerDevice?.name || ""
        : bot.deviceName || hostSettings?.deviceName || t("files.deviceLocal")
    ).trim();
    const preview = bot.lastMessagePreview?.trim() || "";
    const timeText = formatRelativeTimestamp(bot.lastMessageAt, locale);

    return (
      <ContextMenu
        key={bot.id}
        trigger={
          <div
            className={`group flex items-center gap-1 rounded-[10px] px-2 py-1.5 transition-all ${
              offline ? "opacity-55" : selected ? "" : "hover:bg-[var(--pi-hover)]"
            }`}
            style={{
              background: selected ? "var(--pi-surface)" : "transparent",
              boxShadow: selected ? "var(--pi-pill-shadow)" : undefined,
              color: selected ? "var(--pi-ink)" : "var(--pi-ink-secondary)",
            }}
          >
            <button
              type="button"
              disabled={offline}
              onClick={() => onSelectBot(bot.id)}
              className="flex min-h-[46px] min-w-0 flex-1 items-center gap-3 text-left"
            >
              <div className="relative h-[34px] w-[34px] shrink-0 flex items-center justify-center">
                <BotAvatar
                  avatar={bot.avatar}
                  name={bot.name}
                  isHome={bot.isHome}
                  isRemote={bot.isRemote}
                  dark={dark}
                  size={33}
                />
                <span
                  className="absolute -right-[2px] -bottom-[2px] flex h-[13.5px] w-[13.5px] items-center justify-center rounded-full"
                  style={{
                    background: "var(--pi-surface)",
                    boxShadow: "0 0 0 1.4px var(--pi-chrome)",
                    color: "var(--pi-ink-secondary)",
                    opacity: online ? 1 : 0.72,
                  }}
                >
                  <DevicePlatformIcon
                    platform={devicePlatform}
                    capabilities={deviceCaps}
                    size={8}
                  />
                  <span
                    className="absolute -right-[1.5px] -bottom-[1.5px] h-[5.5px] w-[5.5px] rounded-full"
                    style={{
                      background: online ? "#22C55E" : "#9CA3AF",
                      boxShadow: "0 0 0 1.2px var(--pi-surface)",
                    }}
                  />
                </span>
              </div>

              <div className="min-w-0 flex-1">
                <div className="flex items-center justify-between gap-1.5">
                  <div className="flex min-w-0 flex-1 items-baseline gap-1.5">
                    <span
                      className="min-w-0 truncate text-[13.5px] leading-[1.3]"
                      style={{
                        color: selected ? "var(--pi-ink)" : "var(--pi-ink-secondary)",
                        fontWeight: selected ? 600 : 500,
                      }}
                    >
                      {bot.name}
                    </span>
                    {deviceLabel && (
                      <span
                        className="min-w-0 max-w-[60px] shrink truncate text-[10px] leading-[1.2] font-normal"
                        style={{ color: "var(--pi-ink-tertiary)", opacity: 0.65 }}
                        title={deviceLabel}
                      >
                        {deviceLabel}
                      </span>
                    )}
                  </div>

                  {(hasQuestion || busy || unread || timeText) && (
                    <div className="flex shrink-0 items-center gap-1.5">
                      {hasQuestion ? (
                        <span
                          className="h-2 w-2 rounded-full"
                          style={{ background: "var(--pi-warning)" }}
                          title={t("notify.questionBody")}
                        />
                      ) : busy ? (
                        <IconLoader2
                          size={12}
                          stroke={2}
                          className="animate-spin"
                          style={{ color: "var(--pi-accent)" }}
                        />
                      ) : unread ? (
                        <span
                          className="h-1.5 w-1.5 rounded-full"
                          style={{ background: "var(--pi-accent)" }}
                        />
                      ) : null}
                      {timeText && (
                        <span
                          className="pi-row-time-hide whitespace-nowrap text-[10px] leading-none tabular-nums"
                          style={{ color: "var(--pi-ink-tertiary)", opacity: 0.72 }}
                        >
                          {timeText}
                        </span>
                      )}
                    </div>
                  )}
                </div>

                {preview && (
                  <div
                    className="mt-0.5 truncate text-[11.5px] leading-[1.3]"
                    style={{ color: "var(--pi-ink-tertiary)", opacity: 0.85 }}
                  >
                    {preview}
                  </div>
                )}
              </div>
            </button>

            <button
              type="button"
              aria-label={t("nav.botSettings")}
              title={t("nav.botSettings")}
              onClick={(e) => {
                e.stopPropagation();
                onOpenBotSettings(bot);
              }}
              className="pi-row-action-slot h-6 w-6 shrink-0 items-center justify-center rounded-[6px] hover:bg-[var(--pi-hover)]"
              style={{ color: "var(--pi-ink-tertiary)" }}
            >
              <BrandIcon name="system/settings" size={13} />
            </button>
          </div>
        }
      >
        <ContextMenuItem
          icon={<BrandIcon name="system/settings" size={14} />}
          label={t("nav.botSettings")}
          onSelect={() => onOpenBotSettings(bot)}
        />
        <ContextMenuItem
          icon={<BrandIcon name="action/retry" size={14} />}
          label={t("bot.resetSession")}
          disabled={offline}
          onSelect={() => setResetTarget(bot)}
        />
        {!bot.isHome && !bot.isRemote && (
          <>
            <ContextMenuSeparator />
            <ContextMenuItem
              icon={<BrandIcon name="action/delete" size={14} />}
              label={t("bot.deleteBot")}
              danger
              onSelect={() => setDeleteTarget(bot)}
            />
          </>
        )}
      </ContextMenu>
    );
  };

  const renderCompactRail = () => (
    <div
      className="flex h-full flex-col items-center justify-between py-2.5"
      style={{ width: COLLAPSED_SIDEBAR_WIDTH }}
    >
      <div className="flex flex-col items-center gap-1.5">
        {!hideHeader && (
          <IconButton size="md" label={t("nav.expandSidebar")} onClick={onToggleCollapse}>
            <IconLayoutSidebarLeftExpand size={17} stroke={1.7} />
          </IconButton>
        )}

        <button
          type="button"
          title={t("super.title")}
          onClick={onSelectSuper}
          data-active={activeView === "super"}
          className="pi-sora-entry relative flex h-8 w-8 items-center justify-center rounded-[9px]"
        >
          <PiBrandMark size={19} dark={true} />
          {(superBusy || superQuestionCount > 0) && (
            <span
              className="absolute top-1 right-1 h-1.5 w-1.5 rounded-full"
              style={{
                background: superQuestionCount > 0 ? "var(--pi-warning)" : "#FAFAFC",
              }}
            />
          )}
        </button>

        <IconButton
          size="md"
          label={`${t("nav.search")} (${formatShortcut(["mod", "k"], desktopEnv?.platform)})`}
          onClick={onOpenSearch}
        >
          <BrandIcon name="action/search" size={16} />
        </IconButton>

        <IconButton
          size="md"
          label={t("nav.createBot")}
          onClick={() => onOpenCreateBot()}
        >
          <BrandIcon name="action/add" size={16} />
        </IconButton>

        <div className="my-0.5 h-[0.5px] w-6" style={{ background: "var(--pi-hairline)" }} />

        <div className="flex max-h-[300px] flex-col items-center gap-1.5 overflow-y-auto py-0.5">
          {groups.slice(0, 8).map((group) => {
            const selected = activeView === "group" && group.id === selectedGroupId;
            return (
              <button
                key={group.id}
                type="button"
                title={group.name}
                onClick={() => onSelectGroup(group.id)}
                className="relative flex h-8 w-8 items-center justify-center rounded-[9px] transition-colors hover:bg-[var(--pi-hover)]"
                style={{ background: selected ? "var(--pi-wash)" : "transparent" }}
              >
                <GroupAvatar group={group} bots={bots} dark={dark} size={20} />
              </button>
            );
          })}
          {orderedBots.slice(0, 12).map((bot) => {
            const selected = activeView === "chat" && bot.id === activeBotId;
            const offline = Boolean(bot.isRemote && !bot.online);
            const busy = Boolean(busyByBot[bot.id] || bot.busy || dispatchedBotIds.has(bot.id));
            return (
              <button
                key={bot.id}
                type="button"
                disabled={offline}
                title={bot.name}
                onClick={() => onSelectBot(bot.id)}
                className="relative flex h-8 w-8 items-center justify-center rounded-[9px] transition-colors hover:bg-[var(--pi-hover)]"
                style={{
                  background: selected ? "var(--pi-wash)" : "transparent",
                  opacity: offline ? 0.55 : 1,
                }}
              >
                <BotAvatar
                  avatar={bot.avatar}
                  name={bot.name}
                  isHome={bot.isHome}
                  isRemote={bot.isRemote}
                  dark={dark}
                  size={20}
                />
                {busy && (
                  <span
                    className="absolute top-0.5 right-0.5 h-1.5 w-1.5 rounded-full"
                    style={{ background: "var(--pi-accent)" }}
                  />
                )}
                {bot.isRemote && (
                  <span
                    className="absolute right-0.5 bottom-0.5 h-1.5 w-1.5 rounded-full"
                    style={{
                      background: bot.online ? "var(--pi-success)" : "var(--pi-ink-tertiary)",
                    }}
                  />
                )}
              </button>
            );
          })}
        </div>
      </div>

      <div className="flex flex-col items-center gap-1 pt-2">
        <IconButton
          size="md"
          label={t("nav.settings")}
          active={activeView === "management"}
          onClick={() => onOpenManagement("general")}
        >
          <BrandIcon name="system/settings" size={16} />
        </IconButton>
      </div>
    </div>
  );

  return (
    <>
      {resizing && <div className="fixed inset-0 z-40 cursor-col-resize" />}

      <aside
        className={`relative flex h-full shrink-0 flex-col overflow-hidden select-none ${
          resizing ? "" : "transition-[width] duration-200 ease-out"
        }`}
        style={{
          width: open ? sidebarWidth : COLLAPSED_SIDEBAR_WIDTH,
          background: "var(--pi-chrome)",
        }}
      >
        {!open ? (
          renderCompactRail()
        ) : (
          <div className="flex h-full flex-col" style={{ width: sidebarWidth }}>
            {!hideHeader && (
              <div
                className="pi-drag-region flex h-[44px] shrink-0 items-center justify-between px-3"
                style={{ paddingLeft: isMacOverlay ? 76 : 12 }}
                onDoubleClick={() => {
                  if (isFrameless) void windowToggleMaximize();
                }}
              >
                <div className="pi-no-drag flex items-center gap-2">
                  {!isMacOverlay && <PiBrandMark size={19} dark={dark} />}
                  <span
                    className="text-[13.5px] font-semibold tracking-tight"
                    style={{ color: "var(--pi-ink)" }}
                  >
                    {t("app.name")}
                  </span>
                </div>

                <div className="pi-no-drag flex items-center gap-0.5">
                  <IconButton size="sm" label={t("nav.collapseSidebar")} onClick={onToggleCollapse}>
                    <IconLayoutSidebarLeftCollapse size={16} stroke={1.7} />
                  </IconButton>
                </div>
              </div>
            )}

            <div className="shrink-0 space-y-1 px-2.5 pt-1 pb-2">
              <button
                type="button"
                onClick={onSelectSuper}
                data-active={activeView === "super"}
                className="pi-sora-entry flex min-h-[46px] w-full items-center gap-2.5 rounded-[10px] px-2.5 py-1.5 text-left"
              >
                <span className="flex h-6 w-6 shrink-0 items-center justify-center">
                  <PiBrandMark size={24} dark={true} />
                </span>
                <span className="min-w-0 flex-1">
                  <span
                    className="block truncate text-[13px] leading-[1.3]"
                    style={{
                      color: "#FAFAFC",
                      fontWeight: activeView === "super" ? 650 : 560,
                    }}
                  >
                    {t("super.title")}
                  </span>
                  <span
                    className="block truncate text-[11px] leading-[1.25]"
                    style={{ color: "rgba(250, 250, 252, 0.82)" }}
                  >
                    {t("super.teamSummary", { count: enabledTeamCount })}
                  </span>
                </span>
                {superQuestionCount > 0 ? (
                  <span
                    className="rounded-full px-1.5 py-0.5 text-[10px] font-semibold tabular-nums"
                    style={{
                      background: "rgba(255, 255, 255, 0.22)",
                      color: "#FAFAFC",
                    }}
                  >
                    {superQuestionCount}
                  </span>
                ) : activeDispatchCount > 0 ? (
                  <span
                    className="flex items-center gap-1 text-[11px] tabular-nums"
                    style={{ color: "#FAFAFC" }}
                  >
                    <IconLoader2 size={12} stroke={2} className="animate-spin" />
                    <span>{activeDispatchCount}</span>
                  </span>
                ) : superHost?.status?.mode === "remote_offline" ? (
                  <span
                    className="h-1.5 w-1.5 shrink-0 rounded-full"
                    style={{ background: "var(--pi-danger)" }}
                  />
                ) : superBusy ? (
                  <IconLoader2
                    size={12}
                    stroke={2}
                    className="animate-spin"
                    style={{ color: "#FAFAFC" }}
                  />
                ) : null}
              </button>

              <div className="flex items-center gap-1 pt-0.5">
                <button
                  type="button"
                  onClick={onOpenSearch}
                  className="flex h-[30px] min-w-0 flex-1 items-center gap-2 rounded-[8px] px-2.5 text-[12.5px] transition-colors hover:bg-[var(--pi-hover)]"
                  style={{ color: "var(--pi-ink-tertiary)" }}
                >
                  <BrandIcon name="action/search" size={14} />
                  <span className="truncate">{t("nav.search")}</span>
                  <span className="ml-auto text-[10.5px] opacity-65">
                    {formatShortcut(["mod", "k"], desktopEnv?.platform)}
                  </span>
                </button>
              </div>

              <div className="pt-0.5">
                <button
                  type="button"
                  onClick={toggleToolsOpen}
                  aria-expanded={toolsOpen}
                  className="flex h-[28px] w-full items-center gap-2 rounded-[8px] px-2.5 text-[12px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
                  style={{ color: "var(--pi-ink-tertiary)" }}
                >
                  <BrandIcon name="ai/mini_apps" size={13.5} />
                  <span className="min-w-0 flex-1 truncate text-left">
                    {t("nav.toolsGroup")}
                  </span>
                  {inboxTotal > 0 && (
                    <span
                      className="rounded-full px-1.5 py-0.5 text-[10px] font-medium tabular-nums"
                      style={{
                        background: "var(--pi-accent-soft)",
                        color: "var(--pi-accent)",
                      }}
                    >
                      {inboxTotal}
                    </span>
                  )}
                  <BrandIcon
                    name="navigation/chevron_down"
                    size={12}
                    className={`shrink-0 transition-transform duration-200 ${toolsOpen ? "rotate-0" : "-rotate-90"}`}
                  />
                </button>

                <div className="pi-collapse" data-open={toolsOpen} aria-hidden={!toolsOpen}>
                  <div className="pi-collapse-inner">
                    <div className="mt-1 space-y-0.5 pl-2">
                      <button
                        type="button"
                        tabIndex={toolsOpen ? 0 : -1}
                        onClick={() => onOpenManagement("automations")}
                        className="flex h-[29px] w-full items-center gap-2 rounded-[8px] px-2.5 text-[12.5px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
                        style={{
                          background:
                            activeView === "management" && activeManagementSection === "automations"
                              ? "var(--pi-surface)"
                              : "transparent",
                          boxShadow:
                            activeView === "management" && activeManagementSection === "automations"
                              ? "var(--pi-pill-shadow)"
                              : undefined,
                          color:
                            activeView === "management" && activeManagementSection === "automations"
                              ? "var(--pi-ink)"
                              : "var(--pi-ink-secondary)",
                        }}
                      >
                        <BrandIcon name="system/timer" size={14} />
                        <span className="min-w-0 flex-1 truncate text-left">{t("nav.timers")}</span>
                      </button>

                      <button
                        type="button"
                        tabIndex={toolsOpen ? 0 : -1}
                        onClick={() => onOpenManagement("memory")}
                        className="flex h-[29px] w-full items-center gap-2 rounded-[8px] px-2.5 text-[12.5px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
                        style={{
                          background:
                            activeView === "management" && activeManagementSection === "memory"
                              ? "var(--pi-surface)"
                              : "transparent",
                          boxShadow:
                            activeView === "management" && activeManagementSection === "memory"
                              ? "var(--pi-pill-shadow)"
                              : undefined,
                          color:
                            activeView === "management" && activeManagementSection === "memory"
                              ? "var(--pi-ink)"
                              : "var(--pi-ink-secondary)",
                        }}
                      >
                        <BrandIcon name="ai/memory" size={14} />
                        <span className="truncate">{t("settings.navMemory")}</span>
                      </button>

                      <button
                        type="button"
                        tabIndex={toolsOpen ? 0 : -1}
                        onClick={() => onOpenManagement("skills")}
                        className="flex h-[29px] w-full items-center gap-2 rounded-[8px] px-2.5 text-[12.5px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
                        style={{
                          background:
                            activeView === "management" && activeManagementSection === "skills"
                              ? "var(--pi-surface)"
                              : "transparent",
                          boxShadow:
                            activeView === "management" && activeManagementSection === "skills"
                              ? "var(--pi-pill-shadow)"
                              : undefined,
                          color:
                            activeView === "management" && activeManagementSection === "skills"
                              ? "var(--pi-ink)"
                              : "var(--pi-ink-secondary)",
                        }}
                      >
                        <BrandIcon name="ai/skills" size={14} />
                        <span className="truncate">{t("nav.skills")}</span>
                      </button>

                      <button
                        type="button"
                        tabIndex={toolsOpen ? 0 : -1}
                        onClick={() => onOpenManagement("mcp")}
                        className="flex h-[29px] w-full items-center gap-2 rounded-[8px] px-2.5 text-[12.5px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
                        style={{
                          background:
                            activeView === "management" && activeManagementSection === "mcp"
                              ? "var(--pi-surface)"
                              : "transparent",
                          boxShadow:
                            activeView === "management" && activeManagementSection === "mcp"
                              ? "var(--pi-pill-shadow)"
                              : undefined,
                          color:
                            activeView === "management" && activeManagementSection === "mcp"
                              ? "var(--pi-ink)"
                              : "var(--pi-ink-secondary)",
                        }}
                      >
                        <BrandIcon name="ai/connectors" size={14.5} />
                        <span className="truncate">{t("nav.mcp")}</span>
                      </button>
                    </div>
                  </div>
                </div>
              </div>
            </div>

            <div className="pi-scroll-shadow min-h-0 flex-1 overflow-y-auto">
              <div className="space-y-3 px-2.5 pt-2 pb-3">
                <div className="space-y-1">
                  <div className="flex items-center justify-between px-1.5">
                    <span
                      className="text-[11px] font-semibold tracking-wide"
                      style={{ color: "var(--pi-ink-tertiary)" }}
                    >
                      {t("group.sectionTitle")}
                    </span>
                    <IconButton
                      size="sm"
                      label={t("group.create")}
                      onClick={onOpenCreateGroup}
                    >
                      <BrandIcon name="action/add" size={13.5} />
                    </IconButton>
                  </div>

                  {orderedGroups.length === 0 ? (
                    <div
                      className="px-2.5 py-2 text-[12px]"
                      style={{ color: "var(--pi-ink-tertiary)" }}
                    >
                      {t("group.emptyList")}
                    </div>
                  ) : (
                    <div className="space-y-0.5">
                      {orderedGroups.map((group) => {
                        const selected =
                          (activeView === "group" || activeView === "group-settings") &&
                          selectedGroupId === group.id;
                        const gBusy = Boolean(busyByGroup[group.id]);
                        const gHasQuestion = Boolean(questionByGroup[group.id]);
                        const gUnread = !selected && Boolean(unreadByGroup[group.id]);
                        const gPreview = group.lastMessagePreview?.trim() || "";
                        const gTime = formatRelativeTimestamp(group.lastMessageAt, locale);
                        return (
                          <div
                            key={group.id}
                            className={`group flex items-center gap-1 rounded-[10px] px-2 py-1.5 transition-all ${
                              selected ? "" : "hover:bg-[var(--pi-hover)]"
                            }`}
                            style={{
                              background: selected ? "var(--pi-surface)" : "transparent",
                              boxShadow: selected ? "var(--pi-pill-shadow)" : undefined,
                            }}
                          >
                            <button
                              type="button"
                              onClick={() => onSelectGroup(group.id)}
                              className="flex min-h-[48px] min-w-0 flex-1 items-center gap-2.5 text-left"
                            >
                              <div className="flex w-[36px] shrink-0 items-center justify-center">
                                <GroupAvatar group={group} bots={bots} dark={dark} size={34} />
                              </div>
                              <div className="min-w-0 flex-1">
                                <div className="flex items-center justify-between gap-2">
                                  <span
                                    className="min-w-0 flex-1 truncate text-[13.5px] leading-[1.3]"
                                    style={{
                                      color: "var(--pi-ink)",
                                      fontWeight: selected ? 600 : 500,
                                    }}
                                  >
                                    {group.name}
                                  </span>
                                  {(gHasQuestion || gBusy || gUnread || gTime) && (
                                    <div className="flex shrink-0 items-center gap-1.5">
                                      {gHasQuestion ? (
                                        <span
                                          className="h-2 w-2 rounded-full"
                                          style={{ background: "var(--pi-warning)" }}
                                          title={t("notify.questionBody")}
                                        />
                                      ) : gBusy ? (
                                        <IconLoader2
                                          size={12.5}
                                          stroke={2}
                                          className="animate-spin"
                                          style={{ color: "var(--pi-accent)" }}
                                        />
                                      ) : gUnread ? (
                                        <span
                                          className="h-1.5 w-1.5 rounded-full"
                                          style={{ background: "var(--pi-accent)" }}
                                        />
                                      ) : null}
                                      {gTime && (
                                        <span
                                          className="pi-row-time-hide whitespace-nowrap text-[10px] leading-none tabular-nums"
                                          style={{ color: "var(--pi-ink-tertiary)", opacity: 0.72 }}
                                        >
                                          {gTime}
                                        </span>
                                      )}
                                    </div>
                                  )}
                                </div>
                                <div
                                  className="mt-0.5 truncate text-[11.5px] leading-[1.3]"
                                  style={{ color: "var(--pi-ink-tertiary)", opacity: 0.85 }}
                                >
                                  {gPreview ||
                                    (group.memberBotRefs.length === 1
                                      ? t("group.memberCountOne")
                                      : t("group.memberCount", { count: group.memberBotRefs.length }))}
                                </div>
                              </div>
                            </button>
                            <button
                              type="button"
                              aria-label={t("group.settings")}
                              title={t("group.settings")}
                              onClick={(e) => {
                                e.stopPropagation();
                                onOpenGroupSettings(group);
                              }}
                              className="pi-row-action-slot h-6 w-6 shrink-0 items-center justify-center rounded-[6px] hover:bg-[var(--pi-hover)]"
                              style={{ color: "var(--pi-ink-tertiary)" }}
                            >
                              <BrandIcon name="system/settings" size={13} />
                            </button>
                          </div>
                        );
                      })}
                    </div>
                  )}
                </div>

                <div className="space-y-1">
                  <div className="flex items-center justify-between px-1.5">
                    <span
                      className="text-[11px] font-semibold tracking-wide"
                      style={{ color: "var(--pi-ink-tertiary)" }}
                    >
                      {t("nav.localBots")}
                    </span>
                    <IconButton
                      size="sm"
                      label={t("nav.createBot")}
                      onClick={() => onOpenCreateBot()}
                    >
                      <BrandIcon name="action/add" size={13.5} />
                    </IconButton>
                  </div>

                  <div className="space-y-0.5">{orderedBots.map(renderBotRow)}</div>
                </div>
              </div>
            </div>

            <div className="flex shrink-0 items-center gap-1 px-2.5 py-2.5">
              <button
                type="button"
                onClick={() => onOpenManagement("general")}
                className="flex h-8 min-w-0 flex-1 items-center gap-2 rounded-[8px] px-2.5 text-[12.5px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
                style={{
                  background: activeView === "management" ? "var(--pi-surface)" : "transparent",
                  boxShadow: activeView === "management" ? "var(--pi-pill-shadow)" : undefined,
                  color: activeView === "management" ? "var(--pi-ink)" : "var(--pi-ink-secondary)",
                }}
              >
                <BrandIcon name="system/settings" size={15} />
                <span className="truncate">{t("nav.settings")}</span>
              </button>
              <SidebarUpdateBadge onOpenUpdates={() => onOpenManagement("diagnostics")} />
            </div>
          </div>
        )}
      </aside>

      {open && (
        <SplitHandle
          active={resizing}
          label="Resize sidebar"
          onMouseDown={startResize}
          onDoubleClick={() => {
            setSidebarWidth(DEFAULT_SIDEBAR_WIDTH);
            saveStoredSidebarWidth(DEFAULT_SIDEBAR_WIDTH);
          }}
        />
      )}

      <ConfirmDialog
        open={Boolean(resetTarget)}
        onOpenChange={(v) => {
          if (!v) setResetTarget(null);
        }}
        title={t("bot.resetSessionTitle")}
        description={t("bot.resetSessionDesc", { name: resetTarget?.name ?? "" })}
        confirmLabel={t("bot.resetSessionConfirm")}
        cancelLabel={t("common.cancel")}
        onConfirm={() => {
          if (!client || !resetTarget) return;
          const targetId = resetTarget.id;
          setResetTarget(null);
          void resetBotSession(client, targetId, locale);
        }}
      />

      <ConfirmDialog
        open={Boolean(deleteTarget)}
        onOpenChange={(v) => {
          if (!v) setDeleteTarget(null);
        }}
        title={t("bot.deleteBot")}
        description={t("bot.deleteBotDesc")}
        confirmLabel={t("common.delete")}
        cancelLabel={t("common.cancel")}
        danger
        onConfirm={() => {
          if (!client || !deleteTarget) return;
          const targetId = deleteTarget.id;
          setDeleteTarget(null);
          void deleteBot(client, targetId).then(() => {
            useSessionStore.getState().syncBots(useBotStore.getState().bots, locale, client);
          });
        }}
      />
    </>
  );
}
