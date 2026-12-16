import { type ReactNode, useEffect, useMemo } from "react";
import { IconKeyboard, IconTopologyStar3, IconUserCircle } from "@tabler/icons-react";
import { useI18n } from "../../i18n";
import { useConnectionStore } from "../../stores/connectionStore";
import { useSettingsStore } from "../../stores/settingsStore";
import { useUpdateStore } from "../../stores/updateStore";
import { Button, NoticeBar } from "../../ui";
import { AppearanceSettings } from "../settings/AppearanceSettings";
import { ArchivedSettings } from "../settings/ArchivedSettings";
import { AutomationsSettings } from "../settings/AutomationsSettings";
import { BrowserSettings } from "../settings/BrowserSettings";
import { DiagnosticsSettings } from "../settings/DiagnosticsSettings";
import { GeneralSettings } from "../settings/GeneralSettings";
import { McpSettings } from "../settings/McpSettings";
import { MemorySettings } from "../settings/MemorySettings";
import { PersonalizationSettings } from "../settings/PersonalizationSettings";
import { ProvidersSettings } from "../settings/ProvidersSettings";
import { RelaySettings } from "../settings/RelaySettings";
import { ShortcutsSettings } from "../settings/ShortcutsSettings";
import { SkillsSettings } from "../settings/SkillsSettings";
import { BrandIcon } from "../shared/BrandAssets";
import { SuperManagementPanel } from "./SuperManagementPanel";

export type ManagementSectionId =
  | "devices"
  | "super"
  | "automations"
  | "memory"
  | "skills"
  | "mcp"
  | "providers"
  | "general"
  | "appearance"
  | "personalization"
  | "browser"
  | "shortcuts"
  | "archived"
  | "diagnostics";

const VALID_SECTIONS = new Set<ManagementSectionId>([
  "devices",
  "super",
  "automations",
  "memory",
  "skills",
  "mcp",
  "providers",
  "general",
  "appearance",
  "personalization",
  "browser",
  "shortcuts",
  "archived",
  "diagnostics",
]);

export function normalizeManagementSection(raw?: string | null): ManagementSectionId {
  if (!raw) return "general";
  if (raw === "relay") return "devices";
  if (raw === "timers" || raw === "inbox") return "automations";
  if (VALID_SECTIONS.has(raw as ManagementSectionId)) {
    return raw as ManagementSectionId;
  }
  return "general";
}

interface ManagementNavItem {
  id: ManagementSectionId;
  group: "connect" | "capabilities" | "preferences";
  label: string;
  desc: string;
  icon: ReactNode;
}

export function ManagementWorkspace({
  section,
  presentation = "canvas",
  autoCheckUpdateTick = 0,
  onSelectSection,
  onBack,
  onOpenBot,
  onOpenGroup,
  onOpenSuperMain,
}: {
  section: ManagementSectionId;
  presentation?: "canvas" | "modal";
  autoCheckUpdateTick?: number;
  onSelectSection: (section: ManagementSectionId) => void;
  onBack: () => void;
  onOpenBot: (botId: string) => void;
  onOpenGroup?: (groupId: string) => void;
  onOpenSuperMain: () => void;
}) {
  const { t } = useI18n();
  const isElectron = useConnectionStore((s) => Boolean(s.desktopEnv?.isElectron));
  const hasDesktopUpdate = useUpdateStore((s) => s.result?.status === "update_available");
  const settingsError = useSettingsStore((s) => s.settingsError);
  const clearSettingsError = useSettingsStore((s) => s.clearSettingsError);

  useEffect(() => {
    clearSettingsError();
  }, [clearSettingsError, section]);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== "Escape" || e.defaultPrevented) return;
      if (
        document.querySelector(
          '[role="dialog"]:not([data-management-modal="true"]), [role="alertdialog"]',
        )
      ) {
        return;
      }
      const target = e.target as HTMLElement | null;
      if (
        target &&
        (target.tagName === "INPUT" ||
          target.tagName === "TEXTAREA" ||
          target.tagName === "SELECT" ||
          target.isContentEditable)
      ) {
        return;
      }
      e.preventDefault();
      onBack();
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [onBack]);

  const navItems = useMemo<ManagementNavItem[]>(() => {
    const items: ManagementNavItem[] = [
      {
        id: "devices",
        group: "connect",
        label: t("management.navDevices"),
        desc: t("management.navDevicesDesc"),
        icon: <BrandIcon name="system/device_connected" size={15} />,
      },
      {
        id: "super",
        group: "connect",
        label: t("management.navSuper"),
        desc: t("management.navSuperDesc"),
        icon: <IconTopologyStar3 size={15.5} stroke={1.65} />,
      },
      {
        id: "automations",
        group: "capabilities",
        label: t("settings.navAutomations"),
        desc: t("management.automationsDesc"),
        icon: <BrandIcon name="system/timer" size={15} />,
      },
      {
        id: "memory",
        group: "capabilities",
        label: t("settings.navMemory"),
        desc: t("management.memoryDesc"),
        icon: <BrandIcon name="ai/memory" size={15} />,
      },
      {
        id: "skills",
        group: "capabilities",
        label: t("settings.navSkills"),
        desc: t("management.skillsDesc"),
        icon: <BrandIcon name="ai/skills" size={15} />,
      },
      {
        id: "mcp",
        group: "capabilities",
        label: t("settings.navMcp"),
        desc: t("management.mcpDesc"),
        icon: <BrandIcon name="ai/connectors" size={15} />,
      },
      {
        id: "providers",
        group: "preferences",
        label: t("settings.navProviders"),
        desc: t("settings.providersDesc"),
        icon: <BrandIcon name="ai/model_provider" size={15} />,
      },
      {
        id: "general",
        group: "preferences",
        label: t("settings.navGeneralOnly"),
        desc: t("settings.generalDesc"),
        icon: <BrandIcon name="system/settings" size={15} />,
      },
      {
        id: "appearance",
        group: "preferences",
        label: t("settings.navAppearance"),
        desc: t("settings.appearanceDesc"),
        icon: <BrandIcon name="system/appearance" size={15} />,
      },
      {
        id: "personalization",
        group: "preferences",
        label: t("settings.navPersonalization"),
        desc: t("settings.personalizationDesc"),
        icon: <IconUserCircle size={15.5} stroke={1.65} />,
      },
    ];

    if (isElectron) {
      items.push({
        id: "browser",
        group: "preferences",
        label: t("settings.navBrowser"),
        desc: t("settings.browserDesc"),
        icon: <BrandIcon name="system/language" size={15.5} />,
      });
    }

    items.push(
      {
        id: "shortcuts",
        group: "preferences",
        label: t("settings.navShortcuts"),
        desc: t("settings.shortcutsDesc"),
        icon: <IconKeyboard size={15.5} stroke={1.65} />,
      },
      {
        id: "archived",
        group: "preferences",
        label: t("settings.navArchived"),
        desc: t("settings.archivedDesc"),
        icon: <BrandIcon name="action/archive" size={15} />,
      },
      {
        id: "diagnostics",
        group: "preferences",
        label: t("settings.navAboutSystem"),
        desc: t("settings.aboutSystemDesc"),
        icon: <BrandIcon name="status/info" size={15} />,
      },
    );

    return items;
  }, [isElectron, t]);

  const activeItem = navItems.find((item) => item.id === section) ?? navItems[0];

  const groups: Array<{ key: ManagementNavItem["group"]; label: string }> = [
    { key: "connect", label: t("management.groupConnect") },
    { key: "capabilities", label: t("management.groupCapabilities") },
    { key: "preferences", label: t("management.groupPreferences") },
  ];

  const isModal = presentation === "modal";

  const content = (
    <div
      data-ui-id={isModal ? "ManagementModal" : "ManagementWorkspace"}
      className={`pi-mgmt-shell flex min-h-0 flex-1 flex-col overflow-hidden ${
        isModal ? "pi-mgmt-modal-surface" : ""
      }`}
      style={{ background: "var(--pi-chrome)" }}
    >
      <header
        data-ui-id="ManagementWorkspace > Header"
        className="pi-workspace-header flex h-[44px] shrink-0 items-center justify-between gap-2 px-4"
        style={{
          background: "var(--pi-chrome)",
        }}
      >
        <div className="flex min-w-0 items-center gap-2.5">
          {!isModal && (
            <Button variant="ghost" size="sm" onClick={onBack}>
              <BrandIcon name="navigation/back" size={14} />
              <span>{t("common.back")}</span>
            </Button>
          )}
          <span
            className="truncate text-[12.5px] font-medium"
            style={{ color: isModal ? "var(--pi-ink-secondary)" : "var(--pi-ink)" }}
          >
            {isModal ? t("nav.settings") : activeItem.label}
          </span>
        </div>
        {isModal && (
          <button
            type="button"
            onClick={onBack}
            aria-label={t("common.close")}
            className="flex h-7 w-7 items-center justify-center rounded-md transition-colors hover:bg-[var(--pi-hover)]"
            style={{ color: "var(--pi-ink-tertiary)" }}
          >
            <BrandIcon name="navigation/close" size={14} />
          </button>
        )}
      </header>

      <div className="flex min-h-0 flex-1 overflow-hidden">
        <aside
          data-ui-id="ManagementWorkspace > SidebarNav"
          className="pi-mgmt-nav hidden w-[200px] shrink-0 flex-col gap-4 overflow-y-auto px-2.5 pt-1 pb-4 sm:flex"
          style={{
            background: "var(--pi-chrome)",
          }}
        >
          {groups.map((grp) => {
            const entries = navItems.filter((item) => item.group === grp.key);
            if (entries.length === 0) return null;
            return (
              <div key={grp.key} className="space-y-0.5">
                <div
                  className="px-2.5 pb-1 text-[11px] font-medium"
                  style={{ color: "var(--pi-ink-tertiary)" }}
                >
                  {grp.label}
                </div>
                {entries.map((item) => {
                  const active = item.id === activeItem.id;
                  return (
                    <button
                      key={item.id}
                      type="button"
                      data-active={active ? "true" : "false"}
                      onClick={() => onSelectSection(item.id)}
                      className="pi-mgmt-nav-item flex min-h-[30px] w-full items-center gap-2 px-2.5 py-1 text-[12.5px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
                      style={{
                        color: active ? "var(--pi-ink)" : "var(--pi-ink-secondary)",
                      }}
                    >
                      <span className="flex shrink-0 items-center justify-center opacity-80">
                        {item.icon}
                      </span>
                      <span className="min-w-0 flex-1 truncate text-left">{item.label}</span>
                      {item.id === "diagnostics" && hasDesktopUpdate && (
                        <span
                          aria-hidden="true"
                          className="h-1.5 w-1.5 shrink-0 rounded-full"
                          style={{ background: "var(--pi-accent)" }}
                        />
                      )}
                    </button>
                  );
                })}
              </div>
            );
          })}
        </aside>

        <div
          className="flex min-w-0 flex-1 flex-col overflow-hidden sm:mr-2 sm:mb-2 sm:rounded-[12px]"
          style={{
            background: "var(--pi-canvas)",
            boxShadow: "var(--pi-canvas-shadow)",
          }}
        >
          <div
            className="flex shrink-0 items-center gap-1 overflow-x-auto px-4 py-2 sm:hidden"
            style={{
              background: "var(--pi-chrome)",
            }}
          >
            {navItems.map((item) => {
              const active = item.id === activeItem.id;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => onSelectSection(item.id)}
                  className="shrink-0 rounded-md px-2.5 py-1 text-[12px] font-medium"
                  style={{
                    background: active ? "var(--pi-wash)" : "transparent",
                    color: active ? "var(--pi-ink)" : "var(--pi-ink-secondary)",
                  }}
                >
                  {item.label}
                </button>
              );
            })}
          </div>

          <div
            data-ui-id="ManagementWorkspace > Body"
            className="pi-scroll-shadow min-h-0 flex-1"
          >
            <div className={`pi-mgmt-content mx-auto w-full space-y-5 px-6 py-5 pb-10 ${isModal ? "max-w-[680px]" : "max-w-[740px]"}`}>
              <div className="flex items-center justify-between gap-2 pb-1">
                <h1
                  className="pi-mgmt-title text-[18px] leading-tight font-semibold tracking-[-0.02em]"
                  style={{ color: "var(--pi-ink)" }}
                >
                  {activeItem.label}
                </h1>
              </div>

              {settingsError && (
                <NoticeBar
                  tone="danger"
                  message={t("settings.saveFailed", { error: settingsError })}
                  action={
                    <Button variant="ghost" size="sm" onClick={clearSettingsError}>
                      {t("common.close")}
                    </Button>
                  }
                />
              )}

              {activeItem.id === "devices" && <RelaySettings />}
              {activeItem.id === "super" && (
                <SuperManagementPanel onOpenSection={onSelectSection} />
              )}
              {activeItem.id === "automations" && (
                <AutomationsSettings
                  onOpenBot={(botId) => onOpenBot(botId)}
                  onOpenGroup={onOpenGroup}
                  onOpenSuperMain={onOpenSuperMain}
                />
              )}
              {activeItem.id === "memory" && <MemorySettings />}
              {activeItem.id === "skills" && <SkillsSettings />}
              {activeItem.id === "mcp" && <McpSettings />}
              {activeItem.id === "providers" && <ProvidersSettings />}
              {activeItem.id === "general" && <GeneralSettings />}
              {activeItem.id === "appearance" && <AppearanceSettings />}
              {activeItem.id === "personalization" && <PersonalizationSettings />}
              {activeItem.id === "browser" && <BrowserSettings />}
              {activeItem.id === "shortcuts" && <ShortcutsSettings />}
              {activeItem.id === "archived" && (
                <ArchivedSettings onOpenBot={(botId) => onOpenBot(botId)} />
              )}
              {activeItem.id === "diagnostics" && (
                <DiagnosticsSettings autoCheckUpdateTick={autoCheckUpdateTick} />
              )}
            </div>
          </div>
        </div>
      </div>
    </div>
  );

  if (!isModal) {
    return content;
  }

  return (
    <div
      className="pi-dialog-overlay fixed inset-0 z-50 grid place-items-center p-4"
      style={{ background: "var(--pi-scrim)" }}
      onMouseDown={(e) => {
        if (e.target === e.currentTarget) onBack();
      }}
    >
      <div
        role="dialog"
        aria-modal="true"
        data-management-modal="true"
        aria-label={activeItem.label}
        className="pi-dialog-content flex h-[min(650px,84dvh)] w-[min(880px,92vw)] overflow-hidden rounded-[14px]"
        style={{
          border: "1px solid var(--pi-canvas-border)",
          background: "var(--pi-canvas)",
          boxShadow: "var(--pi-popover-shadow)",
        }}
      >
        {content}
      </div>
    </div>
  );
}
