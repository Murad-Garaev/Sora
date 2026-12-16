import { type KeyboardEvent, useEffect, useMemo, useRef, useState } from "react";
import { IconAlertTriangle } from "@tabler/icons-react";
import type { HostBotDto, HostBotPolicyDto } from "../../api/types";
import { useI18n } from "../../i18n";
import { Button, Input, NoticeBar, Switch } from "../../ui";
import { BrandIcon } from "../shared/BrandAssets";
import {
  convertSelectionForMode,
  resolveEnabledCapabilities,
  toggleCapabilitySelection,
} from "./botPolicyHelpers";

type CapabilityTab = "skills" | "plugins" | "mcp";
type CapabilityStatusFilter = "all" | "enabled" | "disabled";

const BASE_TOOL_GROUP_ORDER = ["web", "planning", "delivery", "platform"] as const;

interface CapabilityItemView {
  id: string;
  label: string;
  description?: string;
  selected: boolean;
}

function batchSetCapabilities(
  allCapabilities: boolean,
  availableIds: string[],
  storedSelection: string[] | undefined,
  targetIds: string[],
  enable: boolean,
): string[] {
  const enabled = resolveEnabledCapabilities(allCapabilities, availableIds, storedSelection);
  for (const id of targetIds) {
    if (enable) enabled.add(id);
    else enabled.delete(id);
  }
  return allCapabilities
    ? availableIds.filter((id) => !enabled.has(id))
    : availableIds.filter((id) => enabled.has(id));
}

export function BotCapabilitiesPanel({
  bot,
  policy,
  detailsStatus,
  onChangePolicy,
  onRetryDetails,
}: {
  bot: HostBotDto;
  policy: HostBotPolicyDto | null;
  detailsStatus: "loading" | "ready" | "error";
  onChangePolicy: (next: HostBotPolicyDto) => void;
  onRetryDetails: () => void;
}) {
  const { t } = useI18n();
  const [activeTab, setActiveTab] = useState<CapabilityTab>("skills");
  const [searchQuery, setSearchQuery] = useState("");
  const [statusFilter, setStatusFilter] = useState<CapabilityStatusFilter>("all");
  const [baseToolsOpen, setBaseToolsOpen] = useState(false);
  const scopeRadioRefs = useRef<Array<HTMLButtonElement | null>>([]);

  useEffect(() => {
    setSearchQuery("");
    setStatusFilter("all");
    setBaseToolsOpen(false);
    setActiveTab("skills");
  }, [bot.id]);

  const availablePlugins = policy?.availablePlugins ?? [];
  const availableSkills = policy?.availableSkills ?? [];
  const availableMcps = policy?.availableMcpServers ?? [];

  const availableTabs = useMemo(() => {
    const tabs: CapabilityTab[] = [];
    if (availableSkills.length > 0) tabs.push("skills");
    if (availablePlugins.length > 0) tabs.push("plugins");
    if (availableMcps.length > 0) tabs.push("mcp");
    return tabs;
  }, [availableMcps.length, availablePlugins.length, availableSkills.length]);

  useEffect(() => {
    if (availableTabs.length > 0 && !availableTabs.includes(activeTab)) {
      setActiveTab(availableTabs[0]);
    }
  }, [activeTab, availableTabs]);

  const effectiveAll = policy ? (bot.isHome ? true : policy.allCapabilities) : true;
  const pluginIds = useMemo(() => availablePlugins.map((p) => p.id), [availablePlugins]);

  const enabledSkills = useMemo(
    () =>
      policy
        ? resolveEnabledCapabilities(effectiveAll, availableSkills, policy.skills)
        : new Set<string>(),
    [availableSkills, effectiveAll, policy],
  );
  const enabledPlugins = useMemo(
    () =>
      policy
        ? resolveEnabledCapabilities(effectiveAll, pluginIds, policy.plugins)
        : new Set<string>(),
    [effectiveAll, pluginIds, policy],
  );
  const enabledMcps = useMemo(
    () =>
      policy
        ? resolveEnabledCapabilities(effectiveAll, availableMcps, policy.mcpServers)
        : new Set<string>(),
    [availableMcps, effectiveAll, policy],
  );

  const skillDescMap = useMemo(() => {
    const map = new Map<string, string>();
    for (const item of policy?.availableSkillItems ?? []) {
      const desc = item.description?.trim();
      if (desc) map.set(item.name, desc);
    }
    return map;
  }, [policy?.availableSkillItems]);

  if (!policy) {
    if (detailsStatus === "error") {
      return (
        <NoticeBar
          tone="danger"
          message={t("bot.detailsLoadFailed")}
          action={
            <Button type="button" variant="secondary" size="sm" onClick={onRetryDetails}>
              {t("conn.retry")}
            </Button>
          }
        />
      );
    }
    return (
      <div className="py-10 text-center text-[13px]" style={{ color: "var(--pi-ink-tertiary)" }}>
        {t("common.loading")}
      </div>
    );
  }

  const scopeCards = [
    {
      value: "personal",
      title: t("bot.scopePersonal"),
    },
    {
      value: "work_only",
      title: t("bot.scopeWorkOnly"),
    },
    {
      value: "off",
      title: t("bot.scopeOff"),
    },
  ] as const;

  const handleScopeKeyDown = (index: number, event: KeyboardEvent<HTMLButtonElement>) => {
    let nextIndex = -1;
    if (event.key === "ArrowRight" || event.key === "ArrowDown") {
      nextIndex = (index + 1) % scopeCards.length;
    } else if (event.key === "ArrowLeft" || event.key === "ArrowUp") {
      nextIndex = (index - 1 + scopeCards.length) % scopeCards.length;
    }
    if (nextIndex >= 0) {
      event.preventDefault();
      onChangePolicy({ ...policy, memoryScope: scopeCards[nextIndex].value });
      scopeRadioRefs.current[nextIndex]?.focus();
    }
  };

  const totalCapabilities =
    availableSkills.length + availablePlugins.length + availableMcps.length;
  const enabledCapabilities =
    enabledSkills.size + enabledPlugins.size + enabledMcps.size;

  const currentItems: CapabilityItemView[] =
    activeTab === "skills"
      ? availableSkills.map((sk) => ({
          id: sk,
          label: sk,
          description: skillDescMap.get(sk),
          selected: enabledSkills.has(sk),
        }))
      : activeTab === "plugins"
        ? availablePlugins.map((plg) => ({
            id: plg.id,
            label: plg.name,
            selected: enabledPlugins.has(plg.id),
          }))
        : availableMcps.map((srv) => ({
            id: srv,
            label: srv,
            selected: enabledMcps.has(srv),
          }));

  const normalizedQuery = searchQuery.trim().toLowerCase();
  const filteredItems = currentItems.filter((item) => {
    if (statusFilter === "enabled" && !item.selected) return false;
    if (statusFilter === "disabled" && item.selected) return false;
    if (!normalizedQuery) return true;
    const inLabel = item.label.toLowerCase().includes(normalizedQuery);
    const inDesc = item.description?.toLowerCase().includes(normalizedQuery) ?? false;
    return inLabel || inDesc;
  });

  const handleToggleItem = (targetId: string) => {
    if (activeTab === "skills") {
      onChangePolicy({
        ...policy,
        skills: toggleCapabilitySelection(effectiveAll, availableSkills, policy.skills, targetId),
      });
    } else if (activeTab === "plugins") {
      onChangePolicy({
        ...policy,
        plugins: toggleCapabilitySelection(effectiveAll, pluginIds, policy.plugins, targetId),
      });
    } else {
      onChangePolicy({
        ...policy,
        mcpServers: toggleCapabilitySelection(
          effectiveAll,
          availableMcps,
          policy.mcpServers,
          targetId,
        ),
      });
    }
  };

  const handleBatchFiltered = (enable: boolean) => {
    const targetIds = filteredItems.map((item) => item.id);
    if (targetIds.length === 0) return;
    if (activeTab === "skills") {
      onChangePolicy({
        ...policy,
        skills: batchSetCapabilities(
          effectiveAll,
          availableSkills,
          policy.skills,
          targetIds,
          enable,
        ),
      });
    } else if (activeTab === "plugins") {
      onChangePolicy({
        ...policy,
        plugins: batchSetCapabilities(effectiveAll, pluginIds, policy.plugins, targetIds, enable),
      });
    } else {
      onChangePolicy({
        ...policy,
        mcpServers: batchSetCapabilities(
          effectiveAll,
          availableMcps,
          policy.mcpServers,
          targetIds,
          enable,
        ),
      });
    }
  };

  const hasToolsSection =
    (policy.availableBaseTools?.length ?? 0) > 0 ||
    policy.browserToolsSupported ||
    policy.screenToolsSupported ||
    policy.miniappToolsSupported;

  const baseToolsAll = policy.availableBaseTools ?? [];
  const baseToolsAvailable = baseToolsAll.filter((item) => item.available);
  const disabledBaseSet = new Set(policy.disabledBaseTools ?? []);
  const baseEnabledCount = baseToolsAvailable.filter((item) => !disabledBaseSet.has(item.id)).length;
  const baseHasDisabled = baseToolsAvailable.some((item) => disabledBaseSet.has(item.id));
  const baseSummary =
    baseToolsAvailable.length === 0 || baseEnabledCount >= baseToolsAvailable.length
      ? t("bot.baseToolsAllOn")
      : t("bot.baseToolsRatio", {
          enabled: baseEnabledCount,
          total: baseToolsAvailable.length,
        });
  const baseGroups = BASE_TOOL_GROUP_ORDER.map((group) => ({
    group,
    items: baseToolsAll.filter((item) => item.group === group),
  })).filter((entry) => entry.items.length > 0);

  return (
    <div className="space-y-4">
      {/* Card 1: Memory */}
      <section
        className="rounded-[14px] p-4 sm:p-5 space-y-4"
        style={{
          background: "var(--pi-surface)",
          border: "0.5px solid var(--pi-hairline)",
        }}
      >
        <div className="flex items-center gap-2">
          <BrandIcon
            name="ai/memory"
            size={16}
            style={{ color: "var(--pi-ink-secondary)" }}
          />
          <h3 className="text-[14px] font-semibold" style={{ color: "var(--pi-ink)" }}>
            {t("bot.memorySection")}
          </h3>
        </div>

        <div
          role="radiogroup"
          aria-label={t("bot.memoryScope")}
          className="grid grid-cols-1 gap-2 sm:grid-cols-3"
        >
          {scopeCards.map((card, index) => {
            const selected = policy.memoryScope === card.value;
            return (
              <button
                key={card.value}
                ref={(el) => {
                  scopeRadioRefs.current[index] = el;
                }}
                type="button"
                role="radio"
                aria-checked={selected}
                tabIndex={selected ? 0 : -1}
                onKeyDown={(e) => handleScopeKeyDown(index, e)}
                onClick={() => onChangePolicy({ ...policy, memoryScope: card.value })}
                className="flex w-full items-center justify-between gap-2 rounded-[11px] px-3 py-2.5 text-left transition-colors"
                style={{
                  background: selected ? "var(--pi-accent-soft)" : "var(--pi-paper)",
                  border: selected
                    ? "1px solid var(--pi-accent)"
                    : "1px solid var(--pi-hairline)",
                }}
              >
                <span
                  className="text-[13px] font-medium"
                  style={{ color: selected ? "var(--pi-accent)" : "var(--pi-ink)" }}
                >
                  {card.title}
                </span>
                <span
                  className="flex h-4 w-4 shrink-0 items-center justify-center rounded-full"
                  style={{
                    background: selected ? "var(--pi-accent)" : "transparent",
                    color: selected ? "var(--pi-on-accent)" : "transparent",
                    border: selected ? "none" : "1px solid var(--pi-hairline)",
                  }}
                  aria-hidden="true"
                >
                  <BrandIcon name="status/confirm" size={11} />
                </span>
              </button>
            );
          })}
        </div>

        <div
          className="flex items-center justify-between gap-3 rounded-[10px] px-3.5 py-2.5"
          style={{
            background: "var(--pi-paper)",
            border: "0.5px solid var(--pi-hairline)",
          }}
        >
          <span className="text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
            {t("bot.memoryDispatch")}
          </span>
          <Switch
            ariaLabel={t("bot.memoryDispatch")}
            checked={policy.memoryDispatch}
            disabled={policy.memoryScope === "off"}
            onCheckedChange={(checked) =>
              onChangePolicy({ ...policy, memoryDispatch: checked })
            }
          />
        </div>
      </section>

      {/* Card 2: Capabilities */}
      <section
        className="rounded-[14px] p-4 sm:p-5 space-y-3.5"
        style={{
          background: "var(--pi-surface)",
          border: "0.5px solid var(--pi-hairline)",
        }}
      >
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2">
            <BrandIcon
              name="ai/agent"
              size={16}
              style={{ color: "var(--pi-ink-secondary)" }}
            />
            <h3 className="text-[14px] font-semibold" style={{ color: "var(--pi-ink)" }}>
              {t("bot.capabilitiesSection")}
            </h3>
            {totalCapabilities > 0 && (
              <span
                className="text-[12px]"
                style={{ color: "var(--pi-ink-tertiary)" }}
              >
                {t("bot.capabilitiesRatio", {
                  enabled: enabledCapabilities,
                  total: totalCapabilities,
                })}
              </span>
            )}
          </div>

          <div className="flex items-center gap-2.5">
            <span className="text-[12.5px]" style={{ color: "var(--pi-ink-secondary)" }}>
              {t("bot.allCapabilities")}
            </span>
            <Switch
              ariaLabel={t("bot.allCapabilities")}
              checked={effectiveAll}
              disabled={bot.isHome}
              onCheckedChange={(checked) => {
                onChangePolicy({
                  ...policy,
                  allCapabilities: checked,
                  skills: convertSelectionForMode(
                    effectiveAll,
                    checked,
                    availableSkills,
                    policy.skills,
                  ),
                  plugins: convertSelectionForMode(
                    effectiveAll,
                    checked,
                    pluginIds,
                    policy.plugins,
                  ),
                  mcpServers: convertSelectionForMode(
                    effectiveAll,
                    checked,
                    availableMcps,
                    policy.mcpServers,
                  ),
                });
              }}
            />
          </div>
        </div>

        {availableTabs.length > 0 ? (
          <>
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div
                className="inline-flex rounded-[10px] p-0.5"
                style={{
                  background: "var(--pi-paper)",
                  border: "0.5px solid var(--pi-hairline)",
                }}
              >
                {availableTabs.map((tab) => {
                  const selected = activeTab === tab;
                  const count =
                    tab === "skills"
                      ? `${enabledSkills.size}/${availableSkills.length}`
                      : tab === "plugins"
                        ? `${enabledPlugins.size}/${availablePlugins.length}`
                        : `${enabledMcps.size}/${availableMcps.length}`;
                  const tabIconName =
                    tab === "skills"
                      ? "ai/skills"
                      : tab === "plugins"
                        ? "ai/plugins"
                        : "ai/connectors";
                  const label =
                    tab === "skills"
                      ? t("bot.allowedSkills")
                      : tab === "plugins"
                        ? t("bot.allowedPlugins")
                        : t("bot.allowedMcp");
                  return (
                    <button
                      key={tab}
                      type="button"
                      onClick={() => setActiveTab(tab)}
                      className="flex items-center gap-1.5 rounded-[8px] px-2.5 py-1 text-[12px] font-medium transition-colors"
                      style={{
                        background: selected ? "var(--pi-surface)" : "transparent",
                        color: selected ? "var(--pi-ink)" : "var(--pi-ink-secondary)",
                      }}
                    >
                      <BrandIcon name={tabIconName} size={13} />
                      <span>{label}</span>
                      <span
                        className="text-[11px]"
                        style={{ color: "var(--pi-ink-tertiary)" }}
                      >
                        {count}
                      </span>
                    </button>
                  );
                })}
              </div>

              {filteredItems.length > 0 && (
                <div className="flex items-center gap-1">
                  <Button
                    type="button"
                    variant="ghost"
                    size="sm"
                    onClick={() => handleBatchFiltered(true)}
                  >
                    {t("bot.selectAll")}
                  </Button>
                  <Button
                    type="button"
                    variant="ghost"
                    size="sm"
                    onClick={() => handleBatchFiltered(false)}
                  >
                    {t("bot.clearAll")}
                  </Button>
                </div>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <div className="relative min-w-[180px] flex-1">
                <BrandIcon
                  name="action/search"
                  size={14}
                  className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2"
                  style={{ color: "var(--pi-ink-tertiary)" }}
                />
                <Input
                  value={searchQuery}
                  onChange={(e) => setSearchQuery(e.target.value)}
                  placeholder={t("bot.searchCapabilities")}
                  aria-label={t("bot.searchCapabilities")}
                  className="pl-8 pr-8 h-8 text-[12.5px]"
                />
                {searchQuery && (
                  <button
                    type="button"
                    onClick={() => setSearchQuery("")}
                    aria-label={t("common.close")}
                    className="absolute right-2 top-1/2 -translate-y-1/2 rounded p-0.5 transition-colors hover:bg-[var(--pi-hover)]"
                    style={{ color: "var(--pi-ink-tertiary)" }}
                  >
                    <BrandIcon name="navigation/close" size={13} />
                  </button>
                )}
              </div>

              <div className="flex items-center gap-1">
                {(
                  [
                    { id: "all", label: t("auto.filterAll") },
                    { id: "enabled", label: t("bot.filterEnabled") },
                    { id: "disabled", label: t("bot.filterDisabled") },
                  ] as const
                ).map((pill) => {
                  const active = statusFilter === pill.id;
                  return (
                    <button
                      key={pill.id}
                      type="button"
                      onClick={() => setStatusFilter(pill.id)}
                      className="rounded-full px-2.5 py-1 text-[11.5px] font-medium transition-colors"
                      style={{
                        background: active ? "var(--pi-accent-soft)" : "var(--pi-paper)",
                        color: active ? "var(--pi-accent)" : "var(--pi-ink-secondary)",
                        border: "0.5px solid var(--pi-hairline)",
                      }}
                    >
                      {pill.label}
                    </button>
                  );
                })}
              </div>
            </div>

            {filteredItems.length > 0 ? (
              <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                {filteredItems.map((item) => (
                  <button
                    key={item.id}
                    type="button"
                    aria-pressed={item.selected}
                    title={item.description || undefined}
                    onClick={() => handleToggleItem(item.id)}
                    className="flex items-center justify-between gap-2.5 rounded-[11px] px-3 py-2.5 text-left transition-colors"
                    style={{
                      background: item.selected ? "var(--pi-accent-soft)" : "var(--pi-paper)",
                      border: item.selected
                        ? "1px solid var(--pi-accent)"
                        : "1px solid var(--pi-hairline)",
                    }}
                  >
                    <div className="min-w-0 flex-1">
                      <div
                        className="truncate text-[12.5px] font-medium"
                        style={{
                          color: item.selected ? "var(--pi-accent)" : "var(--pi-ink)",
                        }}
                      >
                        {item.label}
                      </div>
                    </div>
                    <span
                      className="mt-0.5 flex h-4 w-4 shrink-0 items-center justify-center rounded-[5px]"
                      style={{
                        background: item.selected ? "var(--pi-accent)" : "var(--pi-surface)",
                        color: item.selected ? "var(--pi-on-accent)" : "transparent",
                        border: item.selected ? "none" : "0.5px solid var(--pi-hairline)",
                      }}
                      aria-hidden="true"
                    >
                      <BrandIcon name="status/confirm" size={11} />
                    </span>
                  </button>
                ))}
              </div>
            ) : (
              <div
                className="rounded-[10px] py-6 text-center text-[12.5px]"
                style={{
                  background: "var(--pi-paper)",
                  color: "var(--pi-ink-tertiary)",
                }}
              >
                {t("bot.capabilitiesFilteredEmpty")}
              </div>
            )}
          </>
        ) : (
          <div
            className="rounded-[10px] py-6 text-center text-[12.5px]"
            style={{
              background: "var(--pi-paper)",
              color: "var(--pi-ink-tertiary)",
            }}
          >
            {t("bot.capabilitiesEmpty")}
          </div>
        )}
      </section>

      {/* Card 3: Tools */}
      {hasToolsSection && (
        <section
          className="rounded-[14px] p-4 sm:p-5 space-y-3"
          style={{
            background: "var(--pi-surface)",
            border: "0.5px solid var(--pi-hairline)",
          }}
        >
          <div className="flex items-center gap-2">
            <BrandIcon
              name="chat/preferences"
              size={16}
              style={{ color: "var(--pi-ink-secondary)" }}
            />
            <h3 className="text-[14px] font-semibold" style={{ color: "var(--pi-ink)" }}>
              {t("bot.toolsSection")}
            </h3>
          </div>

          {(policy.browserToolsSupported ||
            policy.screenToolsSupported ||
            policy.miniappToolsSupported) && (
            <div
              className="divide-y rounded-[11px]"
              style={{
                background: "var(--pi-paper)",
                border: "0.5px solid var(--pi-hairline)",
                borderColor: "var(--pi-hairline)",
              }}
            >
              {policy.browserToolsSupported && (
                <div className="space-y-1 px-3.5 py-2.5" style={{ borderColor: "var(--pi-hairline)" }}>
                  <div className="flex items-center justify-between gap-3">
                    <span className="text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
                      {t("bot.toolsBrowser")}
                    </span>
                    <Switch
                      ariaLabel={t("bot.toolsBrowser")}
                      checked={Boolean(policy.browserTools)}
                      onCheckedChange={(checked) =>
                        onChangePolicy({ ...policy, browserTools: checked })
                      }
                    />
                  </div>
                  {policy.browserTools && policy.browserToolsReady === false && (
                    <p className="text-[11.5px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                      {t("bot.toolsBrowserNotReady")}
                    </p>
                  )}
                </div>
              )}

              {policy.screenToolsSupported && (
                <div className="space-y-1 px-3.5 py-2.5" style={{ borderColor: "var(--pi-hairline)" }}>
                  <div className="flex items-center justify-between gap-3">
                    <span className="text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
                      {t("bot.toolsScreen")}
                    </span>
                    <Switch
                      ariaLabel={t("bot.toolsScreen")}
                      checked={Boolean(policy.screenTools)}
                      onCheckedChange={(checked) =>
                        onChangePolicy({ ...policy, screenTools: checked })
                      }
                    />
                  </div>
                  {policy.screenTools && policy.screenToolsReady === false && (
                    <p className="text-[11.5px]" style={{ color: "var(--pi-danger)" }}>
                      {t("bot.toolsScreenPermission")}
                    </p>
                  )}
                </div>
              )}

              {policy.miniappToolsSupported && (
                <div
                  className="flex items-center justify-between gap-3 px-3.5 py-2.5"
                  style={{ borderColor: "var(--pi-hairline)" }}
                >
                  <span className="text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
                    {t("bot.toolsMiniapp")}
                  </span>
                  <Switch
                    ariaLabel={t("bot.toolsMiniapp")}
                    checked={Boolean(policy.miniappTools)}
                    onCheckedChange={(checked) =>
                      onChangePolicy({ ...policy, miniappTools: checked })
                    }
                  />
                </div>
              )}
            </div>
          )}

          {baseToolsAll.length > 0 && (
            <div className="space-y-2">
              <button
                type="button"
                aria-expanded={baseToolsOpen}
                onClick={() => setBaseToolsOpen((v) => !v)}
                className="flex min-h-[44px] w-full items-center justify-between gap-3 rounded-[11px] px-3.5 py-2 text-left transition-colors hover:bg-[var(--pi-hover)]"
                style={{
                  background: "var(--pi-paper)",
                  border: "0.5px solid var(--pi-hairline)",
                }}
              >
                <span className="text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
                  {t("bot.toolsBase")}
                </span>
                <span
                  className="flex items-center gap-1.5 text-[12px]"
                  style={{ color: "var(--pi-ink-tertiary)" }}
                >
                  <span>{baseSummary}</span>
                  <BrandIcon
                    name="navigation/chevron_down"
                    size={14}
                    className={`transition-transform duration-200 ${baseToolsOpen ? "rotate-180" : ""}`}
                  />
                </span>
              </button>

              <div
                className="pi-collapse pi-collapse-nested"
                data-open={baseToolsOpen ? "true" : "false"}
                aria-hidden={!baseToolsOpen}
              >
                <div className="pi-collapse-inner space-y-3 pt-1">
                  {baseHasDisabled && (
                    <div className="flex justify-end">
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        tabIndex={baseToolsOpen ? 0 : -1}
                        onClick={() =>
                          onChangePolicy({ ...policy, disabledBaseTools: [] })
                        }
                      >
                        {t("bot.baseToolsEnableAll")}
                      </Button>
                    </div>
                  )}

                  {baseGroups.map(({ group, items }) => (
                    <div key={group} className="space-y-1.5">
                      <div
                        className="text-[11.5px] font-medium"
                        style={{ color: "var(--pi-ink-tertiary)" }}
                      >
                        {t(`bot.baseToolsGroup.${group}` as Parameters<typeof t>[0])}
                      </div>
                      <div
                        className="divide-y rounded-[11px]"
                        style={{
                          background: "var(--pi-paper)",
                          border: "0.5px solid var(--pi-hairline)",
                          borderColor: "var(--pi-hairline)",
                        }}
                      >
                        {items.map((item) => {
                          const checked = item.available && !disabledBaseSet.has(item.id);
                          const isElevated = item.risk === "privileged";
                          return (
                            <div
                              key={item.id}
                              className="flex min-h-[46px] items-center justify-between gap-3 px-3.5 py-2"
                              style={{ borderColor: "var(--pi-hairline)" }}
                            >
                              <div className="min-w-0 flex-1">
                                <div className="flex items-center gap-1.5">
                                  <span
                                    className="text-[13px] font-medium"
                                    style={{
                                      color: item.available
                                        ? "var(--pi-ink)"
                                        : "var(--pi-ink-tertiary)",
                                    }}
                                  >
                                    {t(`bot.baseTool.${item.id}.title` as Parameters<typeof t>[0])}
                                  </span>
                                  {isElevated && (
                                    <span
                                      className="inline-flex items-center gap-0.5 rounded px-1.5 py-0.5 text-[10px] font-medium"
                                      style={{
                                        background:
                                          "color-mix(in oklab, var(--pi-warning) 14%, transparent)",
                                        color: "var(--pi-warning)",
                                      }}
                                    >
                                      <IconAlertTriangle size={11} stroke={1.8} />
                                      <span>{t("bot.riskHigh")}</span>
                                    </span>
                                  )}
                                </div>
                              </div>
                              <Switch
                                ariaLabel={t(
                                  `bot.baseTool.${item.id}.title` as Parameters<typeof t>[0],
                                )}
                                checked={checked}
                                disabled={!item.available}
                                tabIndex={baseToolsOpen ? 0 : -1}
                                onCheckedChange={(nextChecked) => {
                                  const next = new Set(policy.disabledBaseTools ?? []);
                                  if (nextChecked) next.delete(item.id);
                                  else next.add(item.id);
                                  onChangePolicy({
                                    ...policy,
                                    disabledBaseTools: Array.from(next).sort(),
                                  });
                                }}
                              />
                            </div>
                          );
                        })}
                      </div>
                    </div>
                  ))}
                </div>
              </div>
            </div>
          )}
        </section>
      )}
    </div>
  );
}
