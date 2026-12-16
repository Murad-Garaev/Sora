import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { IconLayoutSidebarRight, IconLoader2 } from "@tabler/icons-react";
import { formatDispatchStatus } from "../../api/formatters";
import {
  computeContextPercent,
  mapHostMessageToTurn,
  normalizeThinkingLevel,
} from "../../api/mappers";
import type {
  ComposerAttachment,
  HostBotDispatchDto,
  HostPendingQuestionDto,
  QuestionAnswerInput,
} from "../../api/types";
import { useI18n } from "../../i18n";
import { useBotStore } from "../../stores/botStore";
import { useConnectionStore } from "../../stores/connectionStore";
import { useSettingsStore } from "../../stores/settingsStore";
import { useStreamStore } from "../../stores/streamStore";
import { SUPER_SESSION_ID, useSuperStore } from "../../stores/superStore";
import { useWorkbenchStore } from "../../stores/workbenchStore";
import { Button, ConfirmDialog, IconButton, NoticeBar, Popover, Skeleton, StatusDot } from "../../ui";
import { AskQuestionCard } from "../chat/AskQuestionCard";
import { Composer } from "../chat/Composer";
import { ContextMeter } from "../chat/ContextMeter";
import { MessageList } from "../chat/MessageList";
import { UsageSheet } from "../chat/UsageSheet";
import type { ManagementSectionId } from "../management/ManagementWorkspace";
import { BotAvatar, BrandIcon, PiActivityIcon, PiBrandMark } from "../shared/BrandAssets";

const SUPER_PLAIN_GREETINGS = [
  "super.greeting1",
  "super.greeting2",
  "super.greeting3",
  "super.greeting4",
] as const;

const SUPER_NAMED_GREETINGS = [
  "super.greetingNamed1",
  "super.greetingNamed2",
  "super.greetingNamed3",
  "super.greetingNamed4",
] as const;

export function SuperWorkspace({
  onOpenBot,
  onOpenManagement,
  onOpenProvidersSettings,
}: {
  onOpenBot: (botId: string) => void;
  onOpenManagement: (section: ManagementSectionId) => void;
  onOpenProvidersSettings: () => void;
}) {
  const { t } = useI18n();
  const client = useConnectionStore((s) => s.client);
  const desktopEnv = useConnectionStore((s) => s.desktopEnv);
  const isElectron = Boolean(desktopEnv?.isElectron);

  const dark = useSettingsStore((s) => s.dark);
  const locale = useSettingsStore((s) => s.locale);
  const hostSettings = useSettingsStore((s) => s.hostSettings);
  const providers = useSettingsStore((s) => s.providers);
  const bots = useBotStore((s) => s.bots);

  const state = useSuperStore((s) => s.state);
  const hostInfo = useSuperStore((s) => s.hostInfo);
  const superModels = useSuperStore((s) => s.superModels);
  const loading = useSuperStore((s) => s.loading);
  const error = useSuperStore((s) => s.error);
  const composerText = useSuperStore((s) => s.composerText);
  const setComposerText = useSuperStore((s) => s.setComposerText);
  const refreshState = useSuperStore((s) => s.refreshState);
  const refreshHost = useSuperStore((s) => s.refreshHost);
  const refreshSuperModels = useSuperStore((s) => s.refreshSuperModels);
  const switchSuperHost = useSuperStore((s) => s.switchSuperHost);
  const retryHost = useSuperStore((s) => s.retryHost);
  const forceTakeoverHost = useSuperStore((s) => s.forceTakeoverHost);
  const dismissHostNotice = useSuperStore((s) => s.dismissHostNotice);
  const refreshTeam = useSuperStore((s) => s.refreshTeam);
  const sendPrompt = useSuperStore((s) => s.sendPrompt);
  const abort = useSuperStore((s) => s.abort);
  const compact = useSuperStore((s) => s.compact);
  const resetThread = useSuperStore((s) => s.resetThread);
  const setModel = useSuperStore((s) => s.setModel);
  const answerQuestion = useSuperStore((s) => s.answerQuestion);
  const dismissQuestion = useSuperStore((s) => s.dismissQuestion);
  const stopDispatchedBot = useSuperStore((s) => s.stopDispatchedBot);
  const answerBotQuestion = useSuperStore((s) => s.answerBotQuestion);
  const dismissBotQuestion = useSuperStore((s) => s.dismissBotQuestion);

  const hasLiveRun = useStreamStore((s) => Boolean(s.activeBySession[SUPER_SESSION_ID]));
  const isStreaming = useStreamStore((s) => Boolean(s.activeBySession[SUPER_SESSION_ID]?.streaming));

  const workbenchOpen = useWorkbenchStore((s) => s.open);
  const toggleWorkbench = useWorkbenchStore((s) => s.toggleWorkbench);

  const [confirmReset, setConfirmReset] = useState(false);
  const [confirmTakeover, setConfirmTakeover] = useState(false);
  const [confirmForceTakeover, setConfirmForceTakeover] = useState(false);
  const [takingOver, setTakingOver] = useState(false);
  const [compacting, setCompacting] = useState(false);
  const [resetting, setResetting] = useState(false);
  const [draggingFiles, setDraggingFiles] = useState(false);
  const [greetingIndex] = useState(() => Math.floor(Math.random() * SUPER_PLAIN_GREETINGS.length));

  const dragDepthRef = useRef(0);
  const snapToBottomRef = useRef<(() => void) | null>(null);
  const attachFilesRef = useRef<((files: FileList | File[]) => void) | null>(null);

  useEffect(() => {
    if (!client) return;
    void refreshState(client);
    void refreshHost(client);
    void refreshSuperModels(client);
    void refreshTeam(client);
  }, [client, refreshHost, refreshState, refreshSuperModels, refreshTeam]);

  const turns = useMemo(() => {
    if (!state) return [];
    return state.messages
      .filter((m) => !m.streaming)
      .map((m) => mapHostMessageToTurn(m, locale));
  }, [locale, state]);

  const activeDispatches = useMemo(() => {
    const list = state?.activeDispatches ?? [];
    return list.toSorted((a, b) => b.updatedAt - a.updatedAt);
  }, [state?.activeDispatches]);

  const pendingBotQuestions = useMemo(() => {
    const seen = new Set<string>();
    const list: Array<{ botRef: string; dispatch?: HostBotDispatchDto; question: HostPendingQuestionDto }> = [];
    for (const d of activeDispatches) {
      if (d.pendingQuestion) {
        seen.add(d.pendingQuestion.requestId);
        list.push({ botRef: d.botRef, dispatch: d, question: d.pendingQuestion });
      }
    }
    for (const q of state?.pendingBotQuestions ?? []) {
      if (seen.has(q.requestId)) continue;
      const matched = activeDispatches.find(
        (d) => d.botId === q.sessionId || d.dispatchId === q.sessionId,
      );
      list.push({
        botRef: matched?.botRef || q.sessionId,
        dispatch: matched,
        question: q,
      });
    }
    return list;
  }, [activeDispatches, state?.pendingBotQuestions]);

  const resolveBotId = useCallback(
    (d: HostBotDispatchDto): string | null => {
      const matched = bots.find(
        (b) =>
          b.id === d.botId ||
          (b.isRemote && b.deviceId === d.deviceId && b.remoteBotId === d.botId),
      );
      return matched?.id ?? null;
    },
    [bots],
  );

  const hostStatus = state?.hostStatus ?? hostInfo?.status ?? null;
  const isRemoteSuperHost = hostStatus?.mode === "remote_client";
  const effectiveProviders = isRemoteSuperHost
    ? superModels
    : superModels.length > 0
      ? superModels
      : providers;
  const hasConfiguredSuperProvider = useMemo(
    () => effectiveProviders.some((p) => p.configured),
    [effectiveProviders],
  );
  const currentModel = useMemo(() => {
    if (!hasConfiguredSuperProvider) return "";
    if (state?.providerId && state?.modelId) {
      const configured = effectiveProviders.some((p) => p.id === state.providerId && p.configured);
      if (configured) return `${state.providerId}/${state.modelId}`;
    }
    if (hostSettings && !isRemoteSuperHost) {
      const configured = effectiveProviders.some(
        (p) => p.id === hostSettings.defaultProvider && p.configured,
      );
      if (configured) return `${hostSettings.defaultProvider}/${hostSettings.defaultModel}`;
    }
    return "";
  }, [effectiveProviders, hasConfiguredSuperProvider, hostSettings, isRemoteSuperHost, state?.modelId, state?.providerId]);
  const currentThinking = normalizeThinkingLevel(
    state?.thinkingLevel || hostSettings?.defaultThinkingLevel,
  );
  const usage = state?.usage ?? null;
  const ctxPct = computeContextPercent(usage);
  const busy = Boolean(state?.busy || isStreaming);
  const compactProcess = hostSettings?.processDetail === "compact";
  const userNickname = hostSettings?.userNickname?.trim() || "";

  const handleQuote = useCallback(
    (quoted: string) => {
      const cur = useSuperStore.getState().composerText;
      setComposerText(cur ? `${cur}\n\n> ${quoted}` : `> ${quoted}`);
    },
    [setComposerText],
  );

  const handleRetry = useCallback(() => {
    if (client) void refreshState(client);
  }, [client, refreshState]);

  const handleAnswerQuestion = useCallback(
    async (reqId: string, answers: QuestionAnswerInput[]) => {
      if (!client) return;
      try {
        await answerQuestion(client, reqId, answers);
      } catch (err) {
        useSuperStore.setState({
          error: err instanceof Error ? err.message : "Failed to submit answer",
        });
      }
    },
    [answerQuestion, client],
  );

  const handleDismissQuestion = useCallback(
    async (reqId: string) => {
      if (!client) return;
      try {
        await dismissQuestion(client, reqId);
      } catch (err) {
        useSuperStore.setState({
          error: err instanceof Error ? err.message : "Failed to dismiss question",
        });
      }
    },
    [client, dismissQuestion],
  );

  const handleSend = useCallback(
    async (overrideText?: string, atts?: ComposerAttachment[]) => {
      if (!client) return false;
      const text = (overrideText ?? useSuperStore.getState().composerText).trim();
      const attachments = atts ?? [];
      if (!text && attachments.length === 0) return false;
      if (attachments.length === 0 && text === "/compact") {
        setComposerText("");
        setCompacting(true);
        void compact(client)
          .catch((err) => {
            useSuperStore.setState({
              error: err instanceof Error ? err.message : "Failed to compact",
            });
          })
          .finally(() => setCompacting(false));
        return true;
      }
      const images = attachments
        .filter((a): a is ComposerAttachment & { dataBase64: string } =>
          Boolean(a.isInlineImage && a.dataBase64),
        )
        .map((a) => ({
          data: a.dataBase64,
          mimeType: a.mimeType,
          name: a.name,
        }));
      const nonImages = attachments.filter((a) => !(a.isInlineImage && a.dataBase64));
      let prompt = text;
      if (nonImages.length > 0) {
        try {
          const maxBytes = 20 * 1024 * 1024;
          const stagedLines: string[] = [];
          for (const att of nonImages) {
            const byteSize = att.file?.size ?? att.size;
            if (byteSize > maxBytes) {
              throw new Error(`Attachment "${att.name}" exceeds 20 MB limit`);
            }
            let dataBase64 = att.dataBase64;
            if (!dataBase64 && att.file) {
              const fileRef = att.file;
              dataBase64 = await new Promise<string>((resolve, reject) => {
                const reader = new FileReader();
                reader.onload = () => {
                  const res = typeof reader.result === "string" ? reader.result : "";
                  const comma = res.indexOf(",");
                  resolve(comma >= 0 ? res.slice(comma + 1) : res);
                };
                reader.onerror = () =>
                  reject(new Error(`Failed to read attachment "${att.name}"`));
                reader.readAsDataURL(fileRef);
              });
            }
            if (dataBase64 === undefined) {
              throw new Error(`Attachment "${att.name}" cannot be uploaded`);
            }
            const staged = await client.stageSuperAttachment({
              name: att.name,
              mimeType: att.mimeType,
              dataBase64,
            });
            stagedLines.push(`<file path="${staged.path}" name="${staged.name}" />`);
          }
          const block = `<attachments>\n${stagedLines.join("\n")}\n</attachments>`;
          prompt = prompt ? `${block}\n\n${prompt}` : block;
        } catch (err) {
          const msg = err instanceof Error ? err.message : "Failed to upload attachment";
          useSuperStore.setState({ error: msg });
          return false;
        }
      }
      if (!prompt && images.length === 0) {
        return false;
      }
      const ok = await sendPrompt(
        client,
        prompt,
        busy,
        images,
      );
      if (ok) snapToBottomRef.current?.();
      return ok;
    },
    [busy, client, compact, hostSettings?.sendWhileRunning, sendPrompt, setComposerText, t],
  );

  const selfCandidate = useMemo(
    () => hostInfo?.candidates.find((c) => c.isSelf && c.supportsSuperHost) ?? null,
    [hostInfo?.candidates],
  );
  const hostOffline = hostStatus?.mode === "remote_offline";
  const hostSwitching = hostStatus?.mode === "handover_switching";
  const readOnlyHost = hostOffline || hostSwitching;

  const isEmpty =
    turns.length === 0 &&
    !hasLiveRun &&
    !state?.pendingQuestion &&
    activeDispatches.length === 0 &&
    pendingBotQuestions.length === 0;

  const composerElement = (variant: "hero" | "docked") => (
    <Composer
      dark={dark}
      variant={variant}
      sessionId={SUPER_SESSION_ID}
      controlledValue={composerText}
      onControlledValueChange={setComposerText}
      providers={effectiveProviders}
      currentModel={currentModel}
      currentThinking={currentThinking}
      allowFolderAttach={false}
      isRemote={isRemoteSuperHost}
      onRetryLoadModels={
        isRemoteSuperHost && client ? () => void refreshSuperModels(client) : undefined
      }
      isStreamingOverride={busy}
      remoteOffline={readOnlyHost}
      placeholderOverride={
        hostOffline
          ? t("super.hostOfflinePlaceholder")
          : hostSwitching
            ? t("super.hostSwitching")
            : t("super.composerPlaceholder")
      }
      sendKey={hostSettings?.sendKey === "mod_enter" ? "mod_enter" : "enter"}
      sendWhileRunning="steer"
      onModelChange={(modelSpec, thinking) => {
        if (!client) return;
        const slash = modelSpec.indexOf("/");
        if (slash < 1) return;
        return setModel(
          client,
          modelSpec.slice(0, slash),
          modelSpec.slice(slash + 1),
          thinking.toUpperCase(),
        );
      }}
      onOpenProvidersSettings={onOpenProvidersSettings}
      onSend={handleSend}
      onStop={() => {
        if (client) {
          void abort(client).catch((err) => {
            useSuperStore.setState({
              error: err instanceof Error ? err.message : "Failed to stop",
            });
          });
        }
      }}
      onSnapToBottom={() => snapToBottomRef.current?.()}
      attachFilesRef={attachFilesRef}
    />
  );

  return (
    <div
      className="relative flex min-h-0 min-w-0 flex-1 flex-col"
      onDragEnter={(e) => {
        if (!Array.from(e.dataTransfer.types).includes("Files")) return;
        e.preventDefault();
        dragDepthRef.current += 1;
        setDraggingFiles(true);
      }}
      onDragOver={(e) => {
        if (!Array.from(e.dataTransfer.types).includes("Files")) return;
        e.preventDefault();
        e.dataTransfer.dropEffect = "copy";
      }}
      onDragLeave={(e) => {
        if (!draggingFiles) return;
        e.preventDefault();
        dragDepthRef.current = Math.max(0, dragDepthRef.current - 1);
        if (dragDepthRef.current === 0) setDraggingFiles(false);
      }}
      onDrop={(e) => {
        dragDepthRef.current = 0;
        setDraggingFiles(false);
        const files = e.dataTransfer.files;
        if (files && files.length > 0) {
          e.preventDefault();
          attachFilesRef.current?.(files);
        }
      }}
    >
      <header
        data-ui-id="SuperWorkspace > Header"
        className="pi-workspace-header flex h-[46px] shrink-0 items-center justify-between gap-2 px-5"
      >
        <div className="flex min-w-0 flex-1 items-center gap-2 overflow-hidden whitespace-nowrap">
          <div className="flex min-h-[26px] min-w-0 items-center gap-1.5 px-1 py-0.5">
            <PiBrandMark size={18} dark={dark} />
            <span className="text-[13.5px] font-semibold tracking-[-0.01em]" style={{ color: "var(--pi-ink)" }}>
              {t("super.title")}
            </span>
          </div>
          {(hostOffline || hostSwitching) && hostStatus?.hostDeviceName && (
            <button
              type="button"
              onClick={() => onOpenManagement("devices")}
              className="inline-flex items-center gap-1.5 rounded-[6px] px-1.5 py-0.5 text-[12px] transition-colors hover:bg-[var(--pi-hover)]"
              style={{ color: "var(--pi-warning)" }}
            >
              <StatusDot tone="warning" />
              <span className="max-w-[140px] truncate">{hostStatus.hostDeviceName}</span>
            </button>
          )}
        </div>

        <div className="flex shrink-0 items-center gap-1 whitespace-nowrap">
          <Popover
            align="end"
            className="w-[272px] p-3.5"
            trigger={<ContextMeter percent={ctxPct} usage={usage} />}
          >
            <UsageSheet
              percent={ctxPct}
              usage={usage}
              compacting={compacting}
              busy={busy || readOnlyHost}
              onCompact={() => {
                if (!client || readOnlyHost) return;
                setCompacting(true);
                void compact(client)
                  .catch((err) => {
                    useSuperStore.setState({
                      error: err instanceof Error ? err.message : "Failed to compact",
                    });
                  })
                  .finally(() => setCompacting(false));
              }}
              extraAction={
                <Button
                  variant="ghost"
                  size="sm"
                  disabled={resetting || busy || readOnlyHost}
                  onClick={() => setConfirmReset(true)}
                >
                  {t("super.reset")}
                </Button>
              }
            />
          </Popover>

          {!isElectron && (
            <IconButton
              size="sm"
              label={t("chat.workbenchToggle")}
              active={workbenchOpen}
              onClick={toggleWorkbench}
            >
              <IconLayoutSidebarRight size={15.5} stroke={1.65} />
            </IconButton>
          )}
        </div>
      </header>

      {hostOffline && (
        <div className="shrink-0 px-5 pb-1">
          <div
            className="flex flex-wrap items-center justify-between gap-2 rounded-[10px] px-3.5 py-2 text-[12.5px]"
            style={{
              background: "var(--pi-paper)",
              color: "var(--pi-ink)",
            }}
          >
            <span>
              {t("super.hostOfflineBanner", { name: hostStatus?.hostDeviceName || "" })}
            </span>
            <div className="flex items-center gap-1.5">
              <Button
                variant="secondary"
                size="sm"
                disabled={takingOver}
                onClick={() => {
                  if (client) void retryHost(client);
                }}
              >
                {t("super.hostRetry")}
              </Button>
              {selfCandidate ? (
                <Button
                  variant="primary"
                  size="sm"
                  disabled={takingOver}
                  onClick={() => setConfirmTakeover(true)}
                >
                  {takingOver && <IconLoader2 size={13} className="animate-spin" />}
                  <span>{takingOver ? t("super.hostTakingOver") : t("super.hostTakeoverLocal")}</span>
                </Button>
              ) : (
                <Button variant="primary" size="sm" onClick={() => onOpenManagement("devices")}>
                  {t("super.hostSwitchAction")}
                </Button>
              )}
            </div>
          </div>
        </div>
      )}

      {hostSwitching && (
        <div className="shrink-0 px-5 pb-1">
          {hostStatus?.noticeKind === "sync_failed" ? (
            <div
              className="flex flex-wrap items-center justify-between gap-2 rounded-[10px] px-3.5 py-2 text-[12.5px]"
              style={{
                background: "var(--pi-paper)",
                color: "var(--pi-ink)",
              }}
            >
              <span>{t("super.hostSyncFailed")}</span>
              <div className="flex items-center gap-1.5">
                <Button
                  variant="secondary"
                  size="sm"
                  disabled={takingOver}
                  onClick={() => {
                    if (client) void retryHost(client);
                  }}
                >
                  {t("super.hostRetry")}
                </Button>
                <Button
                  variant="primary"
                  size="sm"
                  disabled={takingOver}
                  onClick={() => setConfirmForceTakeover(true)}
                >
                  {takingOver && <IconLoader2 size={13} className="animate-spin" />}
                  <span>{t("super.hostForceTakeover")}</span>
                </Button>
              </div>
            </div>
          ) : (
            <div
              className="flex items-center justify-between gap-2 rounded-[10px] px-3.5 py-2 text-[12.5px]"
              style={{
                background: "var(--pi-paper)",
                color: "var(--pi-ink-secondary)",
              }}
            >
              <span>
                {hostStatus?.noticeKind === "syncing_snapshot"
                  ? t("super.hostSyncingSnapshot")
                  : t("super.hostSwitching")}
              </span>
            </div>
          )}
        </div>
      )}

      {hostStatus?.notice && !readOnlyHost && (
        <div className="shrink-0 px-5 pt-1">
          <NoticeBar
            tone="info"
            message={
              hostStatus.noticeKind === "mesh_upgrade"
                ? t("super.hostMeshUpgradeNotice", { devices: hostStatus.noticeArg || "" })
                : t("super.hostModelFallback", { model: hostStatus.noticeArg || hostStatus.notice })
            }
            action={
              <Button
                variant="ghost"
                size="sm"
                onClick={() => {
                  if (client) void dismissHostNotice(client);
                }}
              >
                {t("common.close")}
              </Button>
            }
          />
        </div>
      )}

      {error && (
        <div className="px-4 pt-2">
          <div
            className="flex items-center justify-between gap-2 rounded-[10px] px-3 py-2 text-[12.5px]"
            style={{
              background: "var(--pi-paper)",
              border: "0.5px solid var(--pi-hairline)",
              color: "var(--pi-danger)",
            }}
          >
            <span className="truncate">{error}</span>
            <Button
              variant="ghost"
              size="sm"
              onClick={() => {
                if (client) void refreshState(client);
              }}
            >
              <BrandIcon name="action/retry" size={13} />
              <span>{t("conn.retry")}</span>
            </Button>
          </div>
        </div>
      )}

      {loading && !state ? (
        <div className="mx-auto flex w-full max-w-[760px] flex-1 flex-col justify-center space-y-4 px-6 py-8">
          <Skeleton className="mx-auto h-10 w-56 rounded-[12px]" />
          <Skeleton className="mx-auto h-5 w-72 rounded-[8px]" />
          <Skeleton className="mx-auto h-24 w-full max-w-[680px] rounded-[18px]" />
        </div>
      ) : isEmpty ? (
        <div
          data-ui-id="SuperWorkspace > Hero"
          className="pi-hero-shell flex min-h-0 flex-1 flex-col items-center justify-center px-6 pb-10"
        >
          <div className="flex w-full max-w-[680px] flex-col items-center">
            <div className="mb-3">
              <PiBrandMark size={48} dark={dark} />
            </div>
            <h1 className="pi-hero-title mb-5 text-center" style={{ color: "var(--pi-ink)" }}>
              {userNickname
                ? t(SUPER_NAMED_GREETINGS[greetingIndex], { name: userNickname })
                : t(SUPER_PLAIN_GREETINGS[greetingIndex])}
            </h1>
            {composerElement("hero")}
          </div>
        </div>
      ) : (
        <>
          <MessageList
            sessionId={SUPER_SESSION_ID}
            turns={turns}
            pendingQuestion={state?.pendingQuestion ?? null}
            compactProcess={compactProcess}
            dark={dark}
            canRetry={false}
            onQuote={handleQuote}
            onRetry={handleRetry}
            onAnswerQuestion={handleAnswerQuestion}
            onDismissQuestion={handleDismissQuestion}
            scrollRefOut={snapToBottomRef}
          />
          <div className="shrink-0 px-4">
            {state?.activeToolText && !hasLiveRun && (
              <div
                className="mx-auto mb-2 flex w-full max-w-[760px] items-center gap-2 px-1 text-[12.5px]"
                style={{ color: "var(--pi-ink-secondary)" }}
              >
                <PiActivityIcon size={16} dark={dark} />
                <span>{state.activeToolText}</span>
              </div>
            )}

            {activeDispatches.length > 0 && (
              <div className="mx-auto mb-2 w-full max-w-[760px] space-y-1.5">
                {activeDispatches.map((d) => {
                  const targetBotId = resolveBotId(d);
                  return (
                    <div
                      key={d.dispatchId}
                      className="flex items-center justify-between gap-2.5 rounded-[12px] px-3 py-2 text-[12.5px]"
                      style={{
                        background: "var(--pi-surface)",
                        border: "0.5px solid var(--pi-hairline)",
                      }}
                    >
                      <div className="flex min-w-0 flex-1 items-center gap-2">
                        <BotAvatar
                          avatar={d.botAvatar}
                          name={d.botName}
                          isHome={d.botId === "home"}
                          isRemote={d.isRemote}
                          dark={dark}
                          size={20}
                        />
                        <div className="min-w-0 flex-1">
                          <div className="flex items-center gap-1.5">
                            <span className="truncate font-medium" style={{ color: "var(--pi-ink)" }}>
                              {d.botName}
                            </span>
                            {d.isRemote && d.deviceName && (
                              <span
                                className="rounded px-1 py-0.2 text-[10.5px]"
                                style={{
                                  background: "var(--pi-wash)",
                                  color: "var(--pi-ink-tertiary)",
                                }}
                              >
                                {d.deviceName}
                              </span>
                            )}
                            <span
                              className="shrink-0 text-[11px]"
                              style={{ color: "var(--pi-accent)" }}
                            >
                              {formatDispatchStatus(d.status, t)}
                            </span>
                          </div>
                          {(d.activeStepText || d.promptPreview) && (
                            <div
                              className="truncate text-[11.5px]"
                              style={{ color: "var(--pi-ink-tertiary)" }}
                            >
                              {d.activeStepText || d.promptPreview}
                            </div>
                          )}
                        </div>
                      </div>
                      <div className="flex shrink-0 items-center gap-1">
                        {targetBotId && (
                          <Button
                            variant="ghost"
                            size="sm"
                            onClick={() => onOpenBot(targetBotId)}
                          >
                            <BrandIcon name="navigation/external_link" size={13} />
                            <span>{t("super.openBot")}</span>
                          </Button>
                        )}
                        {client && (
                          <Button
                            variant="ghost"
                            size="sm"
                            onClick={() => void stopDispatchedBot(client, d.botRef)}
                          >
                            <BrandIcon name="action/stop" size={13} />
                            <span>{t("chat.stop")}</span>
                          </Button>
                        )}
                      </div>
                    </div>
                  );
                })}
              </div>
            )}

            {pendingBotQuestions.length > 0 && client && (
              <div className="mx-auto mb-2 w-full max-w-[760px] space-y-2">
                {pendingBotQuestions.map(({ botRef, dispatch, question }) => (
                  <div key={question.requestId} className="space-y-1">
                    {dispatch && (
                      <div
                        className="px-1 text-[11.5px] font-medium"
                        style={{ color: "var(--pi-ink-secondary)" }}
                      >
                        {dispatch.botName}
                      </div>
                    )}
                    <AskQuestionCard
                      question={question}
                      onSubmit={(reqId, answers) =>
                        answerBotQuestion(client, botRef, reqId, answers)
                      }
                      onDismiss={(reqId) => dismissBotQuestion(client, botRef, reqId)}
                    />
                  </div>
                ))}
              </div>
            )}
          </div>
          {composerElement("docked")}
        </>
      )}

      {draggingFiles && (
        <div
          className="pointer-events-none absolute inset-3 z-40 flex items-center justify-center rounded-[18px] border-2 border-dashed"
          style={{
            borderColor: "var(--pi-accent)",
            background: "var(--pi-accent-soft)",
            color: "var(--pi-accent)",
          }}
        >
          <span className="text-[14px] font-medium">{t("chat.dropFiles")}</span>
        </div>
      )}

      <ConfirmDialog
        open={confirmTakeover}
        onOpenChange={setConfirmTakeover}
        title={t("super.hostOfflineTakeoverTitle")}
        description={t("super.hostOfflineTakeoverDesc", {
          name: selfCandidate?.name || hostSettings?.deviceName || "",
        })}
        confirmLabel={t("super.hostTakeoverLocal")}
        cancelLabel={t("common.cancel")}
        danger={false}
        onConfirm={() => {
          if (!client || !selfCandidate) return;
          setTakingOver(true);
          setConfirmTakeover(false);
          void switchSuperHost(client, selfCandidate.deviceId)
            .then((res) => {
              if (res && !res.ok && res.error) {
                useSuperStore.setState({ error: res.error });
              }
            })
            .catch((err) => {
              useSuperStore.setState({
                error: err instanceof Error ? err.message : "Failed to switch host",
              });
            })
            .finally(() => setTakingOver(false));
        }}
      />

      <ConfirmDialog
        open={confirmForceTakeover}
        onOpenChange={setConfirmForceTakeover}
        title={t("super.hostForceTakeoverTitle")}
        description={t("super.hostForceTakeoverDesc")}
        confirmLabel={t("super.hostForceTakeover")}
        cancelLabel={t("common.cancel")}
        danger={false}
        onConfirm={() => {
          if (!client) return;
          setTakingOver(true);
          setConfirmForceTakeover(false);
          void forceTakeoverHost(client)
            .catch((err) => {
              useSuperStore.setState({
                error: err instanceof Error ? err.message : "Failed to force takeover",
              });
            })
            .finally(() => setTakingOver(false));
        }}
      />

      <ConfirmDialog
        open={confirmReset}
        onOpenChange={setConfirmReset}
        title={t("super.resetTitle")}
        description={t("super.resetDesc")}
        confirmLabel={t("super.reset")}
        cancelLabel={t("common.cancel")}
        danger={false}
        onConfirm={() => {
          if (!client) return;
          setResetting(true);
          setConfirmReset(false);
          void resetThread(client)
            .catch((err) => {
              useSuperStore.setState({
                error: err instanceof Error ? err.message : "Failed to reset thread",
              });
            })
            .finally(() => setResetting(false));
        }}
      />
    </div>
  );
}
