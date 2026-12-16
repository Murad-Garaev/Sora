import { useCallback, useEffect, useMemo, useState } from "react";
import type { HostSuperSettingsDto, HostSuperTeamBotDto } from "../../api/types";
import { useAutoSave } from "../../hooks/useAutoSave";
import { useI18n } from "../../i18n";
import { useBotStore } from "../../stores/botStore";
import { useConnectionStore } from "../../stores/connectionStore";
import { useGroupStore } from "../../stores/groupStore";
import { useSettingsStore } from "../../stores/settingsStore";
import { useSuperStore } from "../../stores/superStore";
import {
  Button,
  Card,
  ConfirmDialog,
  InfoTip,
  Input,
  MetaLine,
  NoticeBar,
  StatusDot,
  Switch,
  Tabs,
  TabsContent,
  TabsList,
  TabsTrigger,
  Textarea,
} from "../../ui";
import { GroupAvatar } from "../groups/GroupAvatar";
import { AutoSaveBadge } from "../shared/AutoSaveBadge";
import { BotAvatar } from "../shared/BrandAssets";
import type { ManagementSectionId } from "./ManagementWorkspace";

const DEFAULT_SUPER_SETTINGS: HostSuperSettingsDto = {
  stallTimeoutMinutes: 10,
  questionTimeoutMinutes: 3,
  coalesceWindowMs: 1500,
  receiptMaxChars: 1500,
};

export function SuperManagementPanel({
  onOpenSection,
}: {
  onOpenSection?: (section: ManagementSectionId) => void;
}) {
  const { t } = useI18n();
  const client = useConnectionStore((s) => s.client);
  const dark = useSettingsStore((s) => s.dark);
  const relayStatus = useSettingsStore((s) => s.relayStatus);

  const bots = useBotStore((s) => s.bots);
  const groups = useGroupStore((s) => s.groups);
  const refreshGroups = useGroupStore((s) => s.refreshGroups);
  const updateGroup = useGroupStore((s) => s.updateGroup);

  const superState = useSuperStore((s) => s.state);
  const team = useSuperStore((s) => s.team);
  const hostInfo = useSuperStore((s) => s.hostInfo);
  const superSettings = useSuperStore((s) => s.superSettings);
  const refreshTeam = useSuperStore((s) => s.refreshTeam);
  const refreshHost = useSuperStore((s) => s.refreshHost);
  const setTeamBot = useSuperStore((s) => s.setTeamBot);
  const refreshSuperSettings = useSuperStore((s) => s.refreshSuperSettings);
  const updateSuperSettings = useSuperStore((s) => s.updateSuperSettings);

  const [tab, setTab] = useState("team");
  const [teamLoading, setTeamLoading] = useState(false);

  const [docStatus, setDocStatus] = useState<"loading" | "ready" | "error">("loading");
  const [docError, setDocError] = useState<string | null>(null);
  const [agentsDoc, setAgentsDoc] = useState("");
  const [agentsDocBaseline, setAgentsDocBaseline] = useState("");

  const [settingsDraft, setSettingsDraft] = useState<HostSuperSettingsDto | null>(null);
  const [confirmResetDefaults, setConfirmResetDefaults] = useState(false);

  const updateSettingsDraft = (next: HostSuperSettingsDto) => {
    setSettingsDraft(next);
  };

  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const hostStatus = superState?.hostStatus ?? hostInfo?.status ?? null;
  const hostReadOnly =
    hostStatus?.mode === "remote_offline" || hostStatus?.mode === "handover_switching";
  const selfDeviceId =
    hostInfo?.candidates.find((c) => c.isSelf)?.deviceId || relayStatus?.deviceId || "";
  const hostDeviceId = hostStatus?.hostDeviceId || relayStatus?.superHostDeviceId || "";

  const loadRulesDoc = useCallback(async () => {
    if (!client) return;
    setDocStatus("loading");
    setDocError(null);
    try {
      const doc = await client.getSuperAgentsDoc();
      const content = doc.content ?? "";
      setAgentsDoc(content);
      setAgentsDocBaseline(content);
      setDocStatus("ready");
    } catch (err) {
      setDocStatus("error");
      setDocError(err instanceof Error ? err.message : t("super.rulesLoadFailed"));
    }
  }, [client, t]);

  const hostIdentityKey = `${hostStatus?.mode ?? ""}:${hostStatus?.hostDeviceId ?? ""}:${hostStatus?.epoch ?? 0}`;

  useEffect(() => {
    if (!client) return;
    setError(null);
    setTeamLoading(true);
    setSettingsDraft(null);
    void refreshHost(client);
    void refreshGroups(client);
    void refreshTeam(client).finally(() => setTeamLoading(false));
    void refreshSuperSettings(client).catch((err) =>
      setError(err instanceof Error ? err.message : "Failed to load settings"),
    );
    void loadRulesDoc();
  }, [client, hostIdentityKey, loadRulesDoc, refreshGroups, refreshHost, refreshSuperSettings, refreshTeam]);

  useEffect(() => {
    if (superSettings && !settingsDraft) {
      setSettingsDraft(superSettings);
    }
  }, [settingsDraft, superSettings]);

  const rulesAutoSave = useAutoSave({
    value: agentsDoc,
    serializedKey: agentsDoc,
    baselineKey: agentsDocBaseline,
    enabled: Boolean(client && docStatus === "ready" && !hostReadOnly),
    debounceMs: 500,
    onSave: async (content) => {
      if (!client) return;
      await client.saveSuperAgentsDoc(content);
      setAgentsDocBaseline(content);
    },
  });

  const limitsKey = settingsDraft
    ? `${settingsDraft.stallTimeoutMinutes}:${settingsDraft.questionTimeoutMinutes}:${settingsDraft.coalesceWindowMs}:${settingsDraft.receiptMaxChars}`
    : "";
  const limitsBaselineKey = superSettings
    ? `${superSettings.stallTimeoutMinutes}:${superSettings.questionTimeoutMinutes}:${superSettings.coalesceWindowMs}:${superSettings.receiptMaxChars}`
    : "";

  const limitsAutoSave = useAutoSave({
    value: settingsDraft,
    serializedKey: limitsKey,
    baselineKey: limitsBaselineKey,
    enabled: Boolean(client && settingsDraft && superSettings && !hostReadOnly),
    debounceMs: 500,
    onSave: async (draft) => {
      if (!client || !draft) return;
      await updateSuperSettings(client, draft);
    },
  });

  const groupedBotRefSet = useMemo(() => {
    const set = new Set<string>();
    for (const grp of groups) {
      for (const ref of grp.memberBotRefs) {
        set.add(ref);
      }
    }
    return set;
  }, [groups]);

  const groupedTeam = useMemo(() => {
    const byDevice = new Map<
      string,
      {
        deviceId: string;
        label: string;
        isSelf: boolean;
        isHost: boolean;
        online: boolean;
        members: HostSuperTeamBotDto[];
      }
    >();

    for (const member of team) {
      const isGrouped =
        groupedBotRefSet.has(member.ref) ||
        Boolean(member.deviceId && groupedBotRefSet.has(`bot:${member.deviceId}:${member.botId}`)) ||
        (!member.isRemote &&
          (groupedBotRefSet.has(`bot:local:${member.botId}`) ||
            Boolean(selfDeviceId && groupedBotRefSet.has(`bot:${selfDeviceId}:${member.botId}`))));
      if (isGrouped) {
        continue;
      }
      const resolvedDeviceId =
        member.deviceId ||
        (!member.isRemote ? selfDeviceId || "__local__" : member.deviceName || "__remote__");
      const isSelf = Boolean(selfDeviceId)
        ? resolvedDeviceId === selfDeviceId
        : !member.isRemote;
      const isHost = Boolean(hostDeviceId) && resolvedDeviceId === hostDeviceId;
      const cur = byDevice.get(resolvedDeviceId);
      if (cur) {
        cur.online = cur.online || (isSelf || member.online);
        cur.members.push(member);
      } else {
        byDevice.set(resolvedDeviceId, {
          deviceId: resolvedDeviceId,
          label:
            member.deviceName ||
            (isSelf ? t("super.teamGroupLocal") : t("nav.remoteBots")),
          isSelf,
          isHost,
          online: isSelf || member.online,
          members: [member],
        });
      }
    }

    return Array.from(byDevice.values()).toSorted((a, b) => {
      if (a.isSelf !== b.isSelf) return a.isSelf ? -1 : 1;
      if (a.isHost !== b.isHost) return a.isHost ? -1 : 1;
      return a.label.localeCompare(b.label);
    });
  }, [groupedBotRefSet, hostDeviceId, selfDeviceId, t, team]);

  const currentHostCandidate = useMemo(() => {
    const cands = hostInfo?.candidates ?? [];
    return (
      cands.find((c) => c.isCurrentHost) ??
      cands.find((c) => c.deviceId === hostDeviceId) ??
      null
    );
  }, [hostDeviceId, hostInfo?.candidates]);

  const resolvedHostName =
    hostStatus?.hostDeviceName || currentHostCandidate?.name || t("super.teamGroupLocal");

  return (
    <div className="space-y-5">
      {hostReadOnly && (
        <NoticeBar
          tone="warning"
          message={
            hostStatus?.mode === "handover_switching"
              ? t("super.hostSwitching")
              : t("super.hostOfflineBanner", { name: resolvedHostName })
          }
          action={
            onOpenSection ? (
              <Button variant="secondary" size="sm" onClick={() => onOpenSection("devices")}>
                {t("super.hostSwitchAction")}
              </Button>
            ) : undefined
          }
        />
      )}

      {error && <NoticeBar tone="danger" message={error} />}

      <Tabs value={tab} onValueChange={setTab} className="space-y-5">
        <TabsList>
          <TabsTrigger value="team">{t("super.tabTeam")}</TabsTrigger>
          <TabsTrigger value="instructions">{t("super.tabInstructions")}</TabsTrigger>
          <TabsTrigger value="limits">{t("super.tabLimits")}</TabsTrigger>
        </TabsList>

        <TabsContent value="team" className="space-y-6">
          {groups.length > 0 && (
            <Card className="space-y-2 p-4">
              <div className="pb-1">
                <span className="text-[13px] font-semibold" style={{ color: "var(--pi-ink)" }}>
                  {t("super.teamGroupsTitle")}
                </span>
              </div>
              <div className="space-y-1">
                {groups.map((grp) => (
                  <div
                    key={grp.id}
                    className="flex items-center justify-between gap-3 py-3 first:pt-1 last:pb-1"
                  >
                    <div className="flex min-w-0 items-center gap-3">
                      <GroupAvatar group={grp} bots={bots} dark={dark} size={28} />
                      <div className="min-w-0">
                        <div className="truncate text-[13.5px] font-medium" style={{ color: "var(--pi-ink)" }}>
                          {grp.name}
                        </div>
                        {grp.projectBrief && (
                          <div className="truncate text-[12px]" style={{ color: "var(--pi-ink-secondary)" }}>
                            {grp.projectBrief}
                          </div>
                        )}
                        <MetaLine
                          className="mt-0.5"
                          items={[t("super.teamGroupMembersCount", { count: grp.memberBotRefs.length })]}
                        />
                      </div>
                    </div>
                    <Switch
                      checked={grp.enabledInSuper !== false}
                      ariaLabel={grp.name}
                      disabled={busy || hostReadOnly}
                      onCheckedChange={(checked) => {
                        if (!client) return;
                        setBusy(true);
                        setError(null);
                        void updateGroup(client, grp.id, { enabledInSuper: checked })
                          .catch((err) =>
                            setError(err instanceof Error ? err.message : "Failed to update group"),
                          )
                          .finally(() => setBusy(false));
                      }}
                    />
                  </div>
                ))}
              </div>
            </Card>
          )}
          {groups.length === 0 && groupedTeam.length === 0 ? (
            <div className="px-6 py-10 text-center text-[13px]" style={{ color: "var(--pi-ink-tertiary)" }}>
              {teamLoading ? t("common.loading") : t("super.teamEmpty")}
            </div>
          ) : (
            groupedTeam.map((group) => (
              <Card key={group.deviceId} className="space-y-2 p-4">
                <div className="flex flex-wrap items-center justify-between gap-2 pb-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="text-[13px] font-semibold" style={{ color: "var(--pi-ink)" }}>
                      {group.label}
                    </span>
                    <MetaLine
                      items={[
                        group.isSelf && t("relay.selfTag"),
                        group.isHost && t("relay.superHostTag"),
                      ]}
                    />
                  </div>
                  <span
                    className="inline-flex items-center gap-1.5 text-[11.5px]"
                    style={{ color: group.online ? "var(--pi-success)" : "var(--pi-ink-tertiary)" }}
                  >
                    <StatusDot tone={group.online ? "success" : "neutral"} />
                    <span>{group.online ? t("nav.online") : t("nav.offline")}</span>
                  </span>
                </div>

                <div className="space-y-1">
                  {group.members.map((member) => (
                    <div
                      key={member.ref}
                      className="flex items-center justify-between gap-3 py-3 first:pt-1 last:pb-1"
                    >
                      <div className="flex min-w-0 items-center gap-3">
                        <BotAvatar
                          avatar={member.avatar}
                          name={member.name}
                          isHome={member.botId === "home"}
                          isRemote={member.isRemote}
                          dark={dark}
                          size={28}
                        />
                        <div className="min-w-0">
                          <div className="flex flex-wrap items-center gap-2">
                            <span
                              className="truncate text-[13.5px] font-medium"
                              style={{ color: "var(--pi-ink)" }}
                            >
                              {member.name}
                            </span>
                            {member.busy && (
                              <span
                                className="text-[11.5px] font-medium"
                                style={{ color: "var(--pi-accent)" }}
                              >
                                {t("enum.worker.running")}
                              </span>
                            )}
                          </div>
                          {member.intro && (
                            <div
                              className="truncate text-[12px]"
                              style={{ color: "var(--pi-ink-secondary)" }}
                            >
                              {member.intro}
                            </div>
                          )}
                          <MetaLine
                            className="mt-0.5"
                            items={[
                              t("super.memberSkills", { count: member.skills.length }),
                              t("super.memberMcp", { count: member.mcpServers.length }),
                            ]}
                          />
                        </div>
                      </div>

                      <Switch
                        checked={member.enabledInSuper}
                        ariaLabel={member.name}
                        disabled={busy || hostReadOnly}
                        onCheckedChange={(checked) => {
                          if (!client) return;
                          setBusy(true);
                          setError(null);
                          void setTeamBot(client, member.ref, checked)
                            .catch((err) =>
                              setError(err instanceof Error ? err.message : "Failed to update member"),
                            )
                            .finally(() => setBusy(false));
                        }}
                      />
                    </div>
                  ))}
                </div>
              </Card>
            ))
          )}
        </TabsContent>

        <TabsContent value="instructions" className="space-y-4">
          {docStatus === "error" ? (
            <NoticeBar
              tone="danger"
              message={docError || t("super.rulesLoadFailed")}
              action={
                <Button variant="secondary" size="sm" onClick={() => void loadRulesDoc()}>
                  {t("conn.retry")}
                </Button>
              }
            />
          ) : docStatus === "loading" ? (
            <Card className="py-10 text-center text-[13px]">
              <span style={{ color: "var(--pi-ink-tertiary)" }}>{t("common.loading")}</span>
            </Card>
          ) : (
            <Card className="space-y-3 p-4">
              <Textarea
                rows={13}
                disabled={busy || hostReadOnly}
                value={agentsDoc}
                onChange={(e) => setAgentsDoc(e.target.value)}
                onBlur={() => void rulesAutoSave.flush()}
                placeholder={t("bot.instructionsPlaceholder")}
                style={{ fontFamily: "var(--pi-font-mono)" }}
              />
              <div className="flex items-center justify-between gap-2 pt-2">
                <Button
                  variant="ghost"
                  size="sm"
                  disabled={busy || hostReadOnly || docStatus !== "ready"}
                  onClick={() => {
                    if (!client) return;
                    setBusy(true);
                    setError(null);
                    void client
                      .deleteSuperAgentsDoc()
                      .then(() => {
                        setAgentsDoc("");
                        setAgentsDocBaseline("");
                      })
                      .catch((err) =>
                        setError(err instanceof Error ? err.message : "Failed to clear rules"),
                      )
                      .finally(() => setBusy(false));
                  }}
                >
                  {t("super.clearInstructions")}
                </Button>
                <AutoSaveBadge
                  status={rulesAutoSave.status}
                  error={rulesAutoSave.error}
                  onRetry={() => void rulesAutoSave.saveNow()}
                />
              </div>
            </Card>
          )}
        </TabsContent>

        <TabsContent value="limits" className="space-y-5">
          {hostDeviceId && (
            <Card className="flex flex-wrap items-center justify-between gap-3 p-4">
              <div className="flex min-w-0 flex-wrap items-center gap-2">
                <span className="text-[13.5px] font-semibold" style={{ color: "var(--pi-ink)" }}>
                  {t("super.hostTitle")}
                </span>
                <InfoTip text={t("super.hostSubtitle")} label={t("super.hostTitle")} />
                <StatusDot tone={hostStatus?.mode === "remote_offline" ? "warning" : "success"} />
                <span className="text-[13px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                  {resolvedHostName}
                </span>
                {currentHostCandidate?.isSelf && (
                  <MetaLine items={[t("relay.selfTag")]} />
                )}
              </div>
              {onOpenSection && (
                <Button variant="secondary" size="sm" onClick={() => onOpenSection("devices")}>
                  {t("super.manageHostInDevices")}
                </Button>
              )}
            </Card>
          )}

          {settingsDraft ? (
            <Card className="space-y-4 p-5">
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <div className="space-y-1">
                  <div className="flex items-center gap-1">
                    <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                      {t("super.limitStallMinutes")}
                    </label>
                    <InfoTip text={t("super.limitStallMinutesHint")} label={t("super.limitStallMinutes")} />
                  </div>
                  <Input
                    type="number"
                    disabled={busy || hostReadOnly}
                    min={0}
                    max={60}
                    value={settingsDraft.stallTimeoutMinutes}
                    onChange={(e) => {
                      updateSettingsDraft({
                        ...settingsDraft,
                        stallTimeoutMinutes: Number(e.target.value) || 0,
                      });
                    }}
                  />
                </div>
                <div className="space-y-1">
                  <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                    {t("super.questionTimeout")}
                  </label>
                  <Input
                    type="number"
                    disabled={busy || hostReadOnly}
                    min={1}
                    max={180}
                    value={settingsDraft.questionTimeoutMinutes}
                    onChange={(e) => {
                      updateSettingsDraft({
                        ...settingsDraft,
                        questionTimeoutMinutes: Number(e.target.value) || 30,
                      });
                    }}
                  />
                </div>
                <div className="space-y-1">
                  <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                    {t("super.coalesceWindow")}
                  </label>
                  <Input
                    type="number"
                    disabled={busy || hostReadOnly}
                    min={0}
                    max={30000}
                    value={settingsDraft.coalesceWindowMs}
                    onChange={(e) => {
                      updateSettingsDraft({
                        ...settingsDraft,
                        coalesceWindowMs: Number(e.target.value) || 0,
                      });
                    }}
                  />
                </div>
                <div className="space-y-1">
                  <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                    {t("super.receiptMaxChars")}
                  </label>
                  <Input
                    type="number"
                    disabled={busy || hostReadOnly}
                    min={500}
                    max={10000}
                    value={settingsDraft.receiptMaxChars}
                    onChange={(e) => {
                      updateSettingsDraft({
                        ...settingsDraft,
                        receiptMaxChars: Number(e.target.value) || 1500,
                      });
                    }}
                  />
                </div>
              </div>

              <div className="flex items-center justify-between pt-2">
                <Button
                  variant="ghost"
                  size="sm"
                  disabled={busy || hostReadOnly}
                  onClick={() => setConfirmResetDefaults(true)}
                >
                  {t("super.teamResetDefaults")}
                </Button>
                <AutoSaveBadge
                  status={limitsAutoSave.status}
                  error={limitsAutoSave.error}
                  onRetry={() => void limitsAutoSave.saveNow()}
                />
              </div>
            </Card>
          ) : (
            <Card className="py-10 text-center text-[13px]">
              <span style={{ color: "var(--pi-ink-tertiary)" }}>{t("common.loading")}</span>
            </Card>
          )}
        </TabsContent>
      </Tabs>

      <ConfirmDialog
        open={confirmResetDefaults}
        onOpenChange={setConfirmResetDefaults}
        title={t("super.teamResetDefaults")}
        description={t("super.resetDefaultsConfirm")}
        confirmLabel={t("super.teamResetDefaults")}
        cancelLabel={t("common.cancel")}
        danger={false}
        onConfirm={() => {
          setConfirmResetDefaults(false);
          setSettingsDraft({ ...DEFAULT_SUPER_SETTINGS });
          if (!client) return;
          setBusy(true);
          setError(null);
          void updateSuperSettings(client, DEFAULT_SUPER_SETTINGS)
            .catch((err) => setError(err instanceof Error ? err.message : "Failed to reset settings"))
            .finally(() => setBusy(false));
        }}
      />
    </div>
  );
}
