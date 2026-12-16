import { type ReactNode, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { IconArrowForwardUp, IconFolder } from "@tabler/icons-react";
import type {
  ComposerAttachment,
  GroupAttachmentMetaDto,
  GroupMessageDto,
  GroupMessageImageDto,
  GroupReplyDto,
  GroupReplyQuestionDto,
  HostBotDto,
  HostPendingQuestionDto,
  PresentedItem,
  ProjectGroupDto,
} from "../../api/types";
import { useI18n } from "../../i18n";
import { formatRelativeTimestamp } from "../../lib/formatRelativeTime";
import { useBotStore } from "../../stores/botStore";
import { useConnectionStore } from "../../stores/connectionStore";
import { replyStreamKey, useGroupStore } from "../../stores/groupStore";
import { useSessionStore } from "../../stores/sessionStore";
import { useSettingsStore } from "../../stores/settingsStore";
import { useWorkbenchStore } from "../../stores/workbenchStore";
import { ContextMenu, ContextMenuItem, IconButton } from "../../ui";
import { AskQuestionCard } from "../chat/AskQuestionCard";
import { Composer } from "../chat/Composer";
import { MarkdownView } from "../chat/MarkdownView";
import { PresentCard } from "../chat/PresentCard";
import { useChatScroll } from "../chat/scrollPolicy";
import { useScopedSelection } from "../chat/useScopedSelection";
import { BotAvatar, BrandIcon, PiActivityIcon } from "../shared/BrandAssets";
import { GroupAvatar } from "./GroupAvatar";
import {
  botRefForHostBot,
  buildGroupMentionOptions,
  detectMentionTrigger,
  extractMentionTargets,
  filterMentionOptions,
  insertMentionToken,
  splitMentionHighlightSegments,
  type GroupMentionOption,
  type MentionTrigger,
} from "./mentionUtils";

function GroupCardRenderer({
  card,
  sessionId,
  groupId,
  botRef,
}: {
  card: unknown;
  sessionId?: string;
  groupId: string;
  botRef: string;
}) {
  const client = useConnectionStore((s) => s.client);
  const obj = typeof card === "object" && card !== null ? (card as Record<string, unknown>) : null;
  const payload = obj?.payload ?? card;
  const payloadObj =
    typeof payload === "object" && payload !== null ? (payload as Record<string, unknown>) : null;
  const text = typeof obj?.text === "string" ? obj.text : "";

  if (payloadObj && Array.isArray(payloadObj.items)) {
    return (
      <PresentCard
        sessionId={sessionId ?? ""}
        items={payloadObj.items as PresentedItem[]}
        groupContext={{ groupId, botRef }}
        fetchArtifact={
          client
            ? (item, download) =>
                client.fetchGroupArtifact(
                  groupId,
                  botRef,
                  item.artifactId ?? "_path",
                  item.path,
                  item.name,
                  download,
                )
            : undefined
        }
      />
    );
  }
  if (payloadObj && (typeof payloadObj.title === "string" || typeof payloadObj.cardId === "string")) {
    const title = typeof payloadObj.title === "string" ? payloadObj.title : text;
    return (
      <div
        className="my-1.5 rounded-[12px] p-3"
        style={{ background: "var(--pi-surface)", border: "0.5px solid var(--pi-hairline)" }}
      >
        {title && (
          <div className="mb-1 text-[12.5px] font-semibold" style={{ color: "var(--pi-ink)" }}>
            {title}
          </div>
        )}
        {payloadObj.data !== undefined && (
          <pre
            data-scrollable
            className="max-h-48 overflow-auto text-[11.5px]"
            style={{ fontFamily: "var(--pi-font-mono)", color: "var(--pi-ink-secondary)" }}
          >
            {JSON.stringify(payloadObj.data, null, 2)}
          </pre>
        )}
      </div>
    );
  }
  return (
    <div
      className="my-1.5 rounded-[12px] p-3"
      style={{ background: "var(--pi-surface)", border: "0.5px solid var(--pi-hairline)" }}
    >
      {text ? (
        <MarkdownView content={text} />
      ) : (
        <pre
          data-scrollable
          className="max-h-48 overflow-auto text-[11.5px]"
          style={{ fontFamily: "var(--pi-font-mono)", color: "var(--pi-ink-secondary)" }}
        >
          {typeof payload === "string" ? payload : JSON.stringify(payload, null, 2)}
        </pre>
      )}
    </div>
  );
}

function toHostPendingQuestion(q: GroupReplyQuestionDto): HostPendingQuestionDto {
  return {
    requestId: q.requestId,
    sessionId: q.sessionId,
    toolCallId: q.toolCallId ?? "",
    questions: q.questions.map((item) => ({
      id: item.id,
      header: item.header ?? null,
      question: item.question,
      options: item.options.map((o) => ({ label: o.label, description: o.description ?? null })),
      multiSelect: Boolean(item.multiSelect),
    })),
  };
}

function GroupUserBubbleMenu({
  text,
  onQuote,
  children,
}: {
  text: string;
  onQuote: (snippet: string) => void;
  children: ReactNode;
}) {
  const { t } = useI18n();
  const {
    containerRef,
    selectedText,
    captureSelection,
    handleMenuOpenChange,
    resolveCopyText,
    resolveQuoteText,
  } = useScopedSelection();
  const trimmed = text.trim();
  const copyValue = resolveCopyText(trimmed);
  const quoteValue = resolveQuoteText(trimmed, 400);

  return (
    <ContextMenu
      onOpenChange={handleMenuOpenChange}
      trigger={
        <div
          ref={containerRef}
          onContextMenuCapture={captureSelection}
          className="max-w-[82%] rounded-[18px] rounded-br-[4px] px-3.5 py-2 text-[13.5px] leading-[1.55] whitespace-pre-wrap"
          style={{
            background: "var(--pi-user-bubble)",
            border: "1px solid var(--pi-user-bubble-border)",
            color: "var(--pi-ink)",
          }}
        >
          {children}
        </div>
      }
    >
      <ContextMenuItem
        icon={<BrandIcon name="action/copy" size={14} />}
        label={t("chat.copy")}
        disabled={!copyValue && !selectedText}
        onSelect={() => {
          const val = resolveCopyText(trimmed);
          if (val) void navigator.clipboard?.writeText(val);
        }}
      />
      <ContextMenuItem
        icon={<BrandIcon name="action/quote" size={14} />}
        label={t("group.quote")}
        disabled={!quoteValue && !selectedText}
        onSelect={() => {
          const val = resolveQuoteText(trimmed, 400);
          if (val) onQuote(val);
        }}
      />
    </ContextMenu>
  );
}

function GroupReplyBlock({
  groupId,
  reply,
  bot,
  dark,
  locale,
  otherMembers,
  onOpenBot,
  onRetry,
  onStopReply,
  onPromoteQueued,
  onCancelQueued,
  onQuote,
  onForward,
  onAnswerQuestion,
  onCancelQuestion,
}: {
  groupId: string;
  reply: GroupReplyDto;
  bot?: HostBotDto;
  dark: boolean;
  locale: "zh-CN" | "en";
  otherMembers: GroupMentionOption[];
  onOpenBot: () => void;
  onRetry: () => void;
  onStopReply: () => void;
  onPromoteQueued: () => void;
  onCancelQueued: () => void;
  onQuote: (text: string) => void;
  onForward: (target: GroupMentionOption | "all_others", text: string) => void;
  onAnswerQuestion: (
    requestId: string,
    answers: Array<{ questionId: string; selected: string[]; custom?: string | null; skipped?: boolean }>,
  ) => Promise<void>;
  onCancelQuestion: (requestId: string) => Promise<void>;
}) {
  const { t } = useI18n();
  const [copied, setCopied] = useState(false);
  const [forwardMenuOpen, setForwardMenuOpen] = useState(false);
  const copyTimerRef = useRef<number | null>(null);
  const forwardMenuRef = useRef<HTMLDivElement | null>(null);
  const {
    containerRef: replySelectionRef,
    selectedText: replySelectedText,
    captureSelection: captureReplySelection,
    handleMenuOpenChange: handleReplyMenuOpenChange,
    resolveCopyText: resolveReplyCopyText,
    resolveQuoteText: resolveReplyQuoteText,
  } = useScopedSelection();

  useEffect(() => {
    return () => {
      if (copyTimerRef.current !== null) {
        window.clearTimeout(copyTimerRef.current);
      }
    };
  }, []);

  useEffect(() => {
    if (!forwardMenuOpen) return;
    const onPointerDown = (event: MouseEvent) => {
      if (forwardMenuRef.current && !forwardMenuRef.current.contains(event.target as Node)) {
        setForwardMenuOpen(false);
      }
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setForwardMenuOpen(false);
      }
    };
    document.addEventListener("mousedown", onPointerDown);
    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("mousedown", onPointerDown);
      document.removeEventListener("keydown", onKeyDown);
    };
  }, [forwardMenuOpen]);

  const key = replyStreamKey(groupId, reply.messageId, reply.botRef, reply.attempt ?? 1);
  const streamingText = useGroupStore((s) => s.streamingTextByKey[key]);
  const displayText =
    streamingText !== undefined && streamingText.length > reply.text.length
      ? streamingText
      : reply.text;
  const handleCopy = () => {
    const trimmed = displayText.trim();
    if (!trimmed) return;
    void navigator.clipboard?.writeText(trimmed).then(
      () => {
        setCopied(true);
        if (copyTimerRef.current !== null) {
          window.clearTimeout(copyTimerRef.current);
        }
        copyTimerRef.current = window.setTimeout(() => setCopied(false), 1200);
      },
      () => undefined,
    );
  };
  const localizedError =
    reply.error === "Interrupted by restart" ? t("group.abortedOnRestart") : reply.error;
  const hasBubbleContent = Boolean(
    localizedError || displayText || reply.cards.length > 0 || reply.pendingQuestion,
  );
  const isWaitingInProgress =
    reply.status === "pending" || reply.status === "queued" || reply.status === "running";
  const stageLabel = (() => {
    switch (reply.stage) {
      case "contacting":
        return t("group.stage.contacting");
      case "queued":
        return t("group.stage.queued");
      case "thinking":
        return t("group.stage.thinking");
      case "reading":
        return t("group.stage.reading");
      case "editing":
        return t("group.stage.editing");
      case "running":
        return t("group.stage.running");
      case "searching":
        return t("group.stage.searching");
      case "responding":
        return t("group.stage.responding");
      default:
        if (reply.status === "queued") return t("group.stage.queued");
        if (reply.status === "pending") return t("group.stage.contacting");
        return t("group.stage.thinking");
    }
  })();

  const statusLabel = (() => {
    switch (reply.status) {
      case "queued":
        return hasBubbleContent ? t("group.statusQueued") : null;
      case "running":
      case "pending":
        return hasBubbleContent ? t("group.statusRunning") : null;
      case "offline":
        return t("group.statusOffline");
      case "error":
        return t("group.statusError");
      case "aborted":
        return t("group.statusAborted");
      default:
        return null;
    }
  })();

  const canRetry =
    reply.status === "offline" || reply.status === "error" || reply.status === "aborted";
  const displayName = bot?.name ?? reply.botName;
  const deviceLabel = bot?.deviceName || "";
  const replyTime = formatRelativeTimestamp(reply.updatedAt, locale);

  return (
    <div className="flex items-start gap-2.5">
      <button
        type="button"
        onClick={onOpenBot}
        disabled={!bot}
        title={displayName}
        className="mt-0.5 shrink-0 transition-opacity hover:opacity-80 disabled:opacity-70"
      >
        <BotAvatar
          avatar={bot?.avatar ?? reply.botAvatar}
          name={displayName}
          isHome={bot?.isHome}
          isRemote={bot?.isRemote}
          dark={dark}
          size={32}
        />
      </button>

      <div className="min-w-0 max-w-[82%] flex-1">
        <div className="mb-1 flex flex-wrap items-center gap-x-1.5 gap-y-0.5 text-[12px]">
          <button
            type="button"
            onClick={onOpenBot}
            disabled={!bot}
            className="truncate font-medium transition-opacity hover:opacity-80 disabled:opacity-70"
            style={{ color: "var(--pi-ink-secondary)" }}
          >
            {displayName}
          </button>

          {deviceLabel && (
            <span className="text-[11px]" style={{ color: "var(--pi-ink-tertiary)" }}>
              · {deviceLabel}
            </span>
          )}

          {statusLabel && (
            <span
              className="text-[11px] font-medium"
              style={{
                color:
                  reply.status === "error"
                    ? "var(--pi-danger)"
                    : reply.status === "running" || reply.status === "pending"
                      ? "var(--pi-accent)"
                      : "var(--pi-ink-tertiary)",
              }}
            >
              · {statusLabel}
            </span>
          )}

          {canRetry && (
            <button
              type="button"
              onClick={onRetry}
              className="ml-1 inline-flex items-center gap-1 rounded-[6px] px-1.5 py-0.5 text-[11px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
              style={{ color: "var(--pi-accent)" }}
            >
              <BrandIcon name="action/retry" size={11.5} />
              <span>{t("group.retry")}</span>
            </button>
          )}

          {hasBubbleContent && reply.status === "running" && (
            <button
              type="button"
              onClick={onStopReply}
              aria-label={t("group.stopOne")}
              title={t("group.stopOne")}
              className="ml-1 inline-flex h-5 w-5 items-center justify-center rounded-[5px] transition-colors hover:bg-[var(--pi-hover)]"
              style={{ color: "var(--pi-ink-tertiary)" }}
            >
              <span
                aria-hidden="true"
                className="h-2.5 w-2.5 rounded-[2px]"
                style={{ background: "currentColor" }}
              />
            </button>
          )}

          {replyTime && (
            <span
              className="text-[10.5px] tabular-nums"
              style={{ color: "var(--pi-ink-tertiary)" }}
            >
              · {replyTime}
            </span>
          )}

          {displayText.trim().length > 0 && (
            <>
              <button
                type="button"
                onClick={handleCopy}
                aria-label={copied ? t("chat.copied") : t("chat.copy")}
                title={copied ? t("chat.copied") : t("chat.copy")}
                className="ml-0.5 inline-flex h-5 items-center gap-0.5 rounded-[5px] px-1 text-[11px] transition-colors hover:bg-[var(--pi-hover)]"
                style={{ color: copied ? "var(--pi-accent)" : "var(--pi-ink-tertiary)" }}
              >
                <BrandIcon name={copied ? "status/confirm" : "action/copy"} size={11} />
              </button>
              <button
                type="button"
                onClick={() => onQuote(displayText.slice(0, 400))}
                aria-label={t("group.quote")}
                title={t("group.quote")}
                className="inline-flex h-5 items-center gap-0.5 rounded-[5px] px-1 text-[11px] transition-colors hover:bg-[var(--pi-hover)]"
                style={{ color: "var(--pi-ink-tertiary)" }}
              >
                <BrandIcon name="action/quote" size={11} />
              </button>
              {otherMembers.length > 0 && (
                <div className="relative inline-flex" ref={forwardMenuRef}>
                  <button
                    type="button"
                    onClick={() => setForwardMenuOpen((open) => !open)}
                    aria-label={t("group.forward")}
                    title={t("group.forward")}
                    aria-expanded={forwardMenuOpen}
                    className="inline-flex h-5 items-center gap-0.5 rounded-[5px] px-1 text-[11px] transition-colors hover:bg-[var(--pi-hover)]"
                    style={{ color: "var(--pi-ink-tertiary)" }}
                  >
                    <IconArrowForwardUp size={12.5} stroke={1.8} />
                  </button>
                  {forwardMenuOpen && (
                    <div className="pi-popover absolute top-full left-0 z-30 mt-1 w-48 p-1">
                      <div
                        className="px-2 py-1 text-[10.5px] font-medium"
                        style={{ color: "var(--pi-ink-tertiary)" }}
                      >
                        {t("group.forwardTo")}
                      </div>
                      <div className="max-h-48 space-y-0.5 overflow-y-auto">
                        {otherMembers.map((opt) => (
                          <button
                            key={opt.botRef}
                            type="button"
                            onClick={() => {
                              setForwardMenuOpen(false);
                              onForward(opt, displayText);
                            }}
                            className="flex w-full items-center gap-1.5 rounded-[7px] px-2 py-1 text-left text-[12px] transition-colors hover:bg-[var(--pi-hover)]"
                            style={{ color: "var(--pi-ink)" }}
                          >
                            <span className="min-w-0 flex-1 truncate">{opt.botName}</span>
                            {opt.deviceName && (
                              <span
                                className="max-w-[72px] shrink-0 truncate text-[10.5px]"
                                style={{ color: "var(--pi-ink-tertiary)" }}
                              >
                                {opt.deviceName}
                              </span>
                            )}
                          </button>
                        ))}
                        {otherMembers.length >= 2 && (
                          <button
                            type="button"
                            onClick={() => {
                              setForwardMenuOpen(false);
                              onForward("all_others", displayText);
                            }}
                            className="mt-0.5 flex w-full items-center rounded-[7px] px-2 py-1 text-left text-[12px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
                            style={{
                              color: "var(--pi-accent)",
                              borderTop: "0.5px solid var(--pi-hairline)",
                            }}
                          >
                            {t("group.forwardAllOthers")}
                          </button>
                        )}
                      </div>
                    </div>
                  )}
                </div>
              )}
            </>
          )}
        </div>

        {hasBubbleContent ? (
          <ContextMenu
            onOpenChange={handleReplyMenuOpenChange}
            trigger={
              <div
                ref={replySelectionRef}
                onContextMenuCapture={captureReplySelection}
                className="pi-bot-bubble inline-block max-w-full px-3.5 py-2.5"
              >
                {localizedError && (
                  <div
                    className="mb-1.5 text-[12px]"
                    style={{
                      color:
                        reply.status === "aborted" ? "var(--pi-ink-tertiary)" : "var(--pi-danger)",
                    }}
                  >
                    {localizedError}
                  </div>
                )}

                {displayText && (
                  <div className="text-[13.5px] leading-[1.6]">
                    <MarkdownView content={displayText} />
                  </div>
                )}

                {reply.cards.length > 0 && (
                  <div className="mt-1.5 space-y-1.5">
                    {reply.cards.map((card, i) => (
                      <GroupCardRenderer
                        key={i}
                        card={card}
                        sessionId={reply.sessionId ?? ""}
                        groupId={groupId}
                        botRef={reply.botRef}
                      />
                    ))}
                  </div>
                )}

                {reply.pendingQuestion && (
                  <div className="mt-2">
                    <AskQuestionCard
                      question={toHostPendingQuestion(reply.pendingQuestion)}
                      onSubmit={onAnswerQuestion}
                      onDismiss={onCancelQuestion}
                    />
                  </div>
                )}
              </div>
            }
          >
            <ContextMenuItem
              icon={<BrandIcon name="action/copy" size={14} />}
              label={t("chat.copy")}
              disabled={!resolveReplyCopyText(displayText.trim()) && !replySelectedText}
              onSelect={() => {
                const text = resolveReplyCopyText(displayText.trim());
                if (text) void navigator.clipboard?.writeText(text);
              }}
            />
            <ContextMenuItem
              icon={<BrandIcon name="action/quote" size={14} />}
              label={t("group.quote")}
              disabled={!resolveReplyQuoteText(displayText.trim(), 400) && !replySelectedText}
              onSelect={() => {
                const text = resolveReplyQuoteText(displayText.trim(), 400);
                if (text) onQuote(text);
              }}
            />
          </ContextMenu>
        ) : isWaitingInProgress ? (
          <div
            className="flex flex-wrap items-center gap-2 py-0.5 text-[12px]"
            style={{ color: "var(--pi-ink-secondary)" }}
          >
            {reply.status === "running" ? (
              <PiActivityIcon size={15} dark={dark} />
            ) : (
              <span
                className="inline-block h-1.5 w-1.5 rounded-full"
                style={{
                  background:
                    reply.status === "pending" ? "var(--pi-accent)" : "var(--pi-ink-tertiary)",
                }}
              />
            )}
            <span className={reply.status === "running" ? "pi-text-shimmer" : undefined}>
              {stageLabel}
            </span>
            {reply.status === "running" && (
              <button
                type="button"
                onClick={onStopReply}
                aria-label={t("group.stopOne")}
                title={t("group.stopOne")}
                className="inline-flex h-5 w-5 items-center justify-center rounded-[5px] transition-colors hover:bg-[var(--pi-hover)]"
                style={{ color: "var(--pi-ink-tertiary)" }}
              >
                <span
                  aria-hidden="true"
                  className="h-2.5 w-2.5 rounded-[2px]"
                  style={{ background: "currentColor" }}
                />
              </button>
            )}
            {reply.status === "queued" && (
              <>
                <button
                  type="button"
                  onClick={onPromoteQueued}
                  className="rounded-[5px] px-1.5 py-0.5 text-[11px] font-medium transition-colors hover:bg-[var(--pi-hover)]"
                  style={{ color: "var(--pi-accent)" }}
                >
                  {t("group.queuePromote")}
                </button>
                <button
                  type="button"
                  onClick={onCancelQueued}
                  className="rounded-[5px] px-1.5 py-0.5 text-[11px] transition-colors hover:bg-[var(--pi-hover)]"
                  style={{ color: "var(--pi-ink-tertiary)" }}
                >
                  {t("group.queueCancel")}
                </button>
              </>
            )}
          </div>
        ) : null}
      </div>
    </div>
  );
}

const EMPTY_GROUP_MESSAGES: GroupMessageDto[] = [];
const MAX_GROUP_ATTACHMENT_BYTES = 50 * 1024 * 1024;
const EMPTY_PROVIDERS: import("../../api/types").HostProviderDto[] = [];

function formatGroupFileSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 1024) return `${Math.max(0, bytes)} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function GroupWorkspace({
  group,
  onOpenBot,
  onOpenSettings,
}: {
  group: ProjectGroupDto;
  onOpenBot: (botId: string) => void;
  onOpenSettings: () => void;
}) {
  const { t } = useI18n();
  const client = useConnectionStore((s) => s.client);
  const dark = useSettingsStore((s) => s.dark);
  const locale = useSettingsStore((s) => s.locale);
  const hostSettings = useSettingsStore((s) => s.hostSettings);
  const relayStatus = useSettingsStore((s) => s.relayStatus);
  const relayDevices = useSettingsStore((s) => s.relayDevices);
  const bots = useBotStore((s) => s.bots);
  const workbenchOpen = useWorkbenchStore((s) => s.open);
  const toggleWorkbench = useWorkbenchStore((s) => s.toggleWorkbench);
  const openPanel = useWorkbenchStore((s) => s.openPanel);

  const composerKey = `group:${group.id}`;
  const text = useSessionStore((s) => s.composerTextBySession[composerKey] ?? "");
  const setComposerText = useSessionStore((s) => s.setComposerText);
  const quotedText = useSessionStore((s) => s.quotedTextBySession[composerKey] ?? null);
  const setQuotedText = useSessionStore((s) => s.setQuotedText);

  const rawMessages = useGroupStore((s) => s.messagesByGroup[group.id]);
  const messages = rawMessages ?? EMPTY_GROUP_MESSAGES;
  const hasMore = useGroupStore((s) => Boolean(s.hasMoreByGroup[group.id]));
  const loading = useGroupStore((s) => Boolean(s.loadingByGroup[group.id]));
  const streamingByGroup = useGroupStore((s) => s.streamingTextByKey);
  const attachmentProgress = useGroupStore((s) => s.attachmentProgress);
  const loadMessages = useGroupStore((s) => s.loadMessages);
  const loadMoreMessages = useGroupStore((s) => s.loadMoreMessages);
  const sendMessage = useGroupStore((s) => s.sendMessage);
  const stopGroup = useGroupStore((s) => s.stopGroup);
  const cancelQueuedReply = useGroupStore((s) => s.cancelQueuedReply);
  const promoteQueuedReply = useGroupStore((s) => s.promoteQueuedReply);
  const retryReply = useGroupStore((s) => s.retryReply);
  const answerQuestion = useGroupStore((s) => s.answerQuestion);
  const cancelQuestion = useGroupStore((s) => s.cancelQuestion);

  const [sendError, setSendError] = useState<string | null>(null);
  const [mentionTrigger, setMentionTrigger] = useState<MentionTrigger | null>(null);
  const [mentionIndex, setMentionIndex] = useState(0);
  const [boundMentionRefs, setBoundMentionRefs] = useState<string[]>([]);
  const [membersPopoverOpen, setMembersPopoverOpen] = useState(false);
  const [queueTrayOpen, setQueueTrayOpen] = useState(false);
  const [draggingFiles, setDraggingFiles] = useState(false);
  const [lightboxImage, setLightboxImage] = useState<{ src: string; alt: string } | null>(null);
  const [uploadingAttachment, setUploadingAttachment] = useState<{
    name: string;
    loaded: number;
    total: number;
  } | null>(null);

  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
  const attachFilesRef = useRef<((files: FileList | File[]) => void) | null>(null);
  const dragDepthRef = useRef(0);
  const membersPopoverRef = useRef<HTMLDivElement | null>(null);
  const prependAnchorRef = useRef<{ prevHeight: number; prevTop: number } | null>(null);

  const localDeviceId = useMemo(
    () =>
      bots.find((b) => !b.isRemote && b.deviceId)?.deviceId ||
      relayStatus?.deviceId ||
      undefined,
    [bots, relayStatus?.deviceId],
  );
  const localDeviceName = useMemo(
    () =>
      bots.find((b) => !b.isRemote && b.deviceName)?.deviceName ||
      hostSettings?.deviceName ||
      undefined,
    [bots, hostSettings?.deviceName],
  );
  const workingDirMeta = useMemo(() => {
    const wd = group.workingDir;
    if (!wd) return null;
    const isDirect =
      Boolean(localDeviceId && wd.deviceId === localDeviceId) || wd.deviceId === "local";
    const dev = relayDevices.find((d) => d.deviceId === wd.deviceId);
    const botOnDev = bots.find((b) => b.deviceId === wd.deviceId);
    const hostName = isDirect
      ? localDeviceName || hostSettings?.deviceName || t("group.linkDirect")
      : dev?.name || botOnDev?.deviceName || "";
    const online = isDirect ? true : Boolean(dev?.online ?? botOnDev?.online);
    const linkKind: "direct" | "relay" | "offline" = isDirect
      ? "direct"
      : online
        ? "relay"
        : "offline";
    const shortDir = wd.path.replace(/\/+$/, "").split("/").pop() || wd.path;
    return { wd, hostName, linkKind, shortDir, targetDeviceId: isDirect ? "" : wd.deviceId };
  }, [
    bots,
    group.workingDir,
    hostSettings?.deviceName,
    localDeviceId,
    localDeviceName,
    relayDevices,
    t,
  ]);

  const { activeReplyCount, queuedItems } = useMemo(() => {
    let active = 0;
    const queued: Array<{ msg: GroupMessageDto; reply: GroupReplyDto }> = [];
    for (const m of messages) {
      for (const r of m.replies) {
        if (r.status === "pending" || r.status === "queued" || r.status === "running") {
          active += 1;
        }
        if (r.status === "queued") {
          queued.push({ msg: m, reply: r });
        }
      }
    }
    return { activeReplyCount: active, queuedItems: queued };
  }, [messages]);

  const scrollSignal = useMemo(() => {
    const tail = messages[messages.length - 1];
    if (!tail) return "empty";
    let streamLen = 0;
    for (const r of tail.replies) {
      streamLen += (
        streamingByGroup[replyStreamKey(group.id, tail.id, r.botRef, r.attempt ?? 1)] ?? r.text
      ).length;
    }
    return `${tail.id}:${tail.replies.map((r) => `${r.status}:${r.stage ?? ""}`).join(",")}:${streamLen}`;
  }, [group.id, messages, streamingByGroup]);

  const { scrollRef, contentRef, showJumpToBottom, snapToBottom, disengageFollowing } =
    useChatScroll(`group:${group.id}`, scrollSignal, { isStreaming: activeReplyCount > 0 });

  useLayoutEffect(() => {
    const pending = prependAnchorRef.current;
    const el = scrollRef.current;
    if (!pending || !el || loading) return;
    prependAnchorRef.current = null;
    const delta = el.scrollHeight - pending.prevHeight;
    if (delta > 0) {
      el.scrollTop = pending.prevTop + delta;
    }
  }, [loading, messages.length, scrollRef]);

  useEffect(() => {
    setMembersPopoverOpen(false);
    setBoundMentionRefs([]);
    setMentionTrigger(null);
    setSendError(null);
    dragDepthRef.current = 0;
    setDraggingFiles(false);
    prependAnchorRef.current = null;
    if (client) {
      void loadMessages(client, group.id);
    }
  }, [client, group.id, loadMessages]);

  useEffect(() => {
    setLightboxImage(null);
  }, [group.id]);

  useEffect(() => {
    if (!lightboxImage) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setLightboxImage(null);
      }
    };
    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, [lightboxImage]);

  useEffect(() => {
    if (!membersPopoverOpen) return;
    const onPointerDown = (event: MouseEvent) => {
      if (membersPopoverRef.current && !membersPopoverRef.current.contains(event.target as Node)) {
        setMembersPopoverOpen(false);
      }
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setMembersPopoverOpen(false);
      }
    };
    document.addEventListener("mousedown", onPointerDown);
    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("mousedown", onPointerDown);
      document.removeEventListener("keydown", onKeyDown);
    };
  }, [membersPopoverOpen]);

  const botByRef = useMemo(() => {
    const map = new Map<string, HostBotDto>();
    for (const bot of bots) {
      map.set(botRefForHostBot(bot, localDeviceId), bot);
    }
    return map;
  }, [bots, localDeviceId]);

  const mentionOptions = useMemo(
    () => buildGroupMentionOptions(bots, group.memberBotRefs, localDeviceId, localDeviceName),
    [bots, group.memberBotRefs, localDeviceId, localDeviceName],
  );

  const mentionByRef = useMemo(() => {
    const map = new Map<string, GroupMentionOption>();
    for (const opt of mentionOptions) map.set(opt.botRef, opt);
    return map;
  }, [mentionOptions]);

  const filteredMentions = useMemo(() => {
    if (!mentionTrigger) return [];
    return filterMentionOptions(mentionOptions, mentionTrigger.query);
  }, [mentionOptions, mentionTrigger]);

  const parsedDraftTargets = useMemo(
    () => extractMentionTargets(text, mentionOptions, boundMentionRefs),
    [boundMentionRefs, mentionOptions, text],
  );

  const applyMentionOption = (opt: GroupMentionOption) => {
    if (!mentionTrigger) return;
    const { nextText, nextCaret } = insertMentionToken(text, mentionTrigger, opt);
    setComposerText(composerKey, nextText);
    setBoundMentionRefs((prev) => (prev.includes(opt.botRef) ? prev : [...prev, opt.botRef]));
    setMentionTrigger(null);
    setMentionIndex(0);
    requestAnimationFrame(() => {
      const el = textareaRef.current;
      if (el) {
        el.focus();
        el.setSelectionRange(nextCaret, nextCaret);
      }
    });
  };

  const removeTargetedMember = (botRef: string) => {
    const opt = mentionByRef.get(botRef);
    setBoundMentionRefs((prev) => prev.filter((r) => r !== botRef));
    if (!opt) return;
    const escaped = opt.mentionHandle.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    const nextText = text
      .replace(new RegExp(`@${escaped}\\s*`, "gi"), "")
      .replace(/^\s+/, "");
    setComposerText(composerKey, nextText);
  };

  const handleLoadEarlier = () => {
    if (!client || loading) return;
    const el = scrollRef.current;
    if (el) {
      prependAnchorRef.current = { prevHeight: el.scrollHeight, prevTop: el.scrollTop };
    }
    disengageFollowing();
    void loadMoreMessages(client, group.id);
  };

  const convertAttachmentsAndSend = async (
    mode: "queue" | "steer",
    overrideText?: string,
    atts: ComposerAttachment[] = [],
  ): Promise<boolean> => {
    if (!client) return false;
    const rawText = (overrideText ?? useSessionStore.getState().composerTextBySession[composerKey] ?? "").trim();
    const quotePrefix = !overrideText && quotedText ? `> ${quotedText.replace(/\n/g, "\n> ")}\n\n` : "";
    const parsed = extractMentionTargets(rawText, mentionOptions, boundMentionRefs);

    const imgs: GroupMessageImageDto[] = [];
    const stagedAttachments: GroupAttachmentMetaDto[] = [];
    for (const att of atts) {
      if (att.isInlineImage && att.dataBase64) {
        imgs.push({ data: att.dataBase64, mimeType: att.mimeType, name: att.name });
        continue;
      }
      if (att.size > MAX_GROUP_ATTACHMENT_BYTES) {
        setSendError(t("group.attachmentTooLarge", { name: att.name }));
        return false;
      }
      if (!att.file) {
        setSendError(t("group.unsupportedAttachment", { name: att.name }));
        return false;
      }
      try {
        setUploadingAttachment({ name: att.name, loaded: 0, total: att.size });
        const staged = await client.stageGroupAttachment(group.id, att.file, (loaded, total) => {
          setUploadingAttachment({ name: att.name, loaded, total });
        });
        stagedAttachments.push(staged);
      } catch (err) {
        setUploadingAttachment(null);
        setSendError(err instanceof Error ? err.message : String(err));
        return false;
      }
    }
    setUploadingAttachment(null);

    const combinedBody = (quotePrefix + parsed.cleanText).trim();
    if (!combinedBody && imgs.length === 0 && stagedAttachments.length === 0) return false;

    setSendError(null);
    try {
      await sendMessage(
        client,
        group.id,
        combinedBody,
        parsed.targetBotRefs,
        imgs.slice(0, 6),
        mode,
        stagedAttachments,
      );
      if (!overrideText) {
        setComposerText(composerKey, "");
        if (quotedText) setQuotedText(composerKey, null);
        setBoundMentionRefs([]);
        setMentionTrigger(null);
      }
      snapToBottom();
      return true;
    } catch (err) {
      setSendError(err instanceof Error ? err.message : String(err));
      return false;
    }
  };

  const handleDownloadAttachment = async (att: GroupAttachmentMetaDto) => {
    if (!client) return;
    try {
      const blob = await client.fetchGroupAttachment(group.id, att.id, true);
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement("a");
      anchor.href = url;
      anchor.download = att.name;
      document.body.appendChild(anchor);
      anchor.click();
      anchor.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1200);
    } catch (err) {
      setSendError(err instanceof Error ? err.message : t("group.attachmentFailed"));
    }
  };

  const renderUserText = (msg: GroupMessageDto) => {
    const segments = splitMentionHighlightSegments(msg.text, mentionOptions);
    return (
      <span>
        {segments.map((seg, i) =>
          seg.botRef ? (
            <span
              key={i}
              className="mx-0.5 inline-block rounded px-1 py-0.2 font-medium"
              style={{
                background: "var(--pi-accent-soft)",
                color: "var(--pi-accent)",
              }}
            >
              {seg.text}
            </span>
          ) : (
            <span key={i}>{seg.text}</span>
          ),
        )}
      </span>
    );
  };

  const sendKeyMode = hostSettings?.sendKey === "mod_enter" ? "mod_enter" : "enter";

  return (
    <div
      className="relative flex min-h-0 min-w-0 flex-1 flex-col"
      onDragEnter={(e) => {
        if (group.memberBotRefs.length === 0 || !Array.from(e.dataTransfer.types).includes("Files")) {
          return;
        }
        e.preventDefault();
        dragDepthRef.current += 1;
        setDraggingFiles(true);
      }}
      onDragOver={(e) => {
        if (group.memberBotRefs.length === 0 || !Array.from(e.dataTransfer.types).includes("Files")) {
          return;
        }
        e.preventDefault();
        e.dataTransfer.dropEffect = "copy";
      }}
      onDragLeave={(e) => {
        if (!draggingFiles) return;
        e.preventDefault();
        dragDepthRef.current = Math.max(0, dragDepthRef.current - 1);
        if (dragDepthRef.current === 0) {
          setDraggingFiles(false);
        }
      }}
      onDrop={(e) => {
        dragDepthRef.current = 0;
        setDraggingFiles(false);
        if (group.memberBotRefs.length === 0) return;
        const files = e.dataTransfer.files;
        if (files && files.length > 0) {
          e.preventDefault();
          attachFilesRef.current?.(files);
        }
      }}
    >
      <header
        data-ui-id="GroupWorkspace > Header"
        className="pi-workspace-header flex h-[46px] shrink-0 items-center justify-between gap-3 px-5"
      >
        <div className="flex min-w-0 flex-1 items-center gap-2.5">
          <GroupAvatar group={group} bots={bots} dark={dark} size={24} />
          <span className="truncate text-[13.5px] font-semibold" style={{ color: "var(--pi-ink)" }}>
            {group.name}
          </span>

          <div ref={membersPopoverRef} className="relative shrink-0">
            <button
              type="button"
              onClick={() => setMembersPopoverOpen((open) => !open)}
              className="flex h-7 items-center gap-2 rounded-full px-2 transition-colors hover:bg-[var(--pi-hover)]"
              aria-expanded={membersPopoverOpen}
            >
              {mentionOptions.length > 0 && (
                <span className="flex items-center -space-x-1.5">
                  {mentionOptions.slice(0, 4).map((m) => {
                    const hostBot = botByRef.get(m.botRef);
                    return (
                      <span
                        key={m.botRef}
                        className="inline-block rounded-full ring-2 ring-[var(--pi-canvas)]"
                      >
                        <BotAvatar
                          avatar={m.avatar}
                          name={m.botName}
                          isHome={hostBot?.isHome}
                          isRemote={hostBot?.isRemote}
                          dark={dark}
                          size={20}
                        />
                      </span>
                    );
                  })}
                </span>
              )}
              <span className="text-[11.5px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                {group.memberBotRefs.length === 1
                  ? t("group.memberCountOne")
                  : t("group.memberCount", { count: group.memberBotRefs.length })}
              </span>
            </button>

            {membersPopoverOpen && (
              <div
                className="absolute top-full left-0 z-30 mt-1.5 w-60 rounded-[12px] p-1.5 shadow-lg"
                style={{
                  background: "var(--pi-surface)",
                  border: "0.5px solid var(--pi-hairline)",
                }}
              >
                {mentionOptions.length === 0 ? (
                  <div
                    className="px-2.5 py-2 text-[12px]"
                    style={{ color: "var(--pi-ink-tertiary)" }}
                  >
                    {t("group.emptyMembers")}
                  </div>
                ) : (
                  <div className="max-h-64 space-y-0.5 overflow-y-auto">
                    {mentionOptions.map((m) => {
                      const hostBot = botByRef.get(m.botRef);
                      const devLabel = hostBot?.deviceName || m.deviceName;
                      return (
                        <button
                          key={m.botRef}
                          type="button"
                          disabled={!hostBot}
                          onClick={() => {
                            if (!hostBot) return;
                            setMembersPopoverOpen(false);
                            onOpenBot(hostBot.id);
                          }}
                          className="flex w-full items-center gap-2.5 rounded-[8px] px-2 py-1.5 text-left transition-colors hover:bg-[var(--pi-hover)] disabled:opacity-60"
                        >
                          <BotAvatar
                            avatar={m.avatar}
                            name={m.botName}
                            isHome={hostBot?.isHome}
                            isRemote={hostBot?.isRemote}
                            dark={dark}
                            size={24}
                          />
                          <div className="min-w-0 flex-1">
                            <div
                              className="truncate text-[12.5px] font-medium"
                              style={{ color: "var(--pi-ink)" }}
                            >
                              {m.botName}
                            </div>
                            {devLabel && (
                              <div
                                className="truncate text-[11px]"
                                style={{ color: "var(--pi-ink-tertiary)" }}
                              >
                                {devLabel}
                              </div>
                            )}
                          </div>
                        </button>
                      );
                    })}
                  </div>
                )}
              </div>
            )}
          </div>
        </div>

        <div className="flex shrink-0 items-center gap-1.5">
          {workingDirMeta && (
            <button
              type="button"
              title={`${workingDirMeta.hostName ? `${workingDirMeta.hostName} · ` : ""}${workingDirMeta.wd.path}`}
              onClick={() => {
                if (workbenchOpen) {
                  toggleWorkbench();
                  return;
                }
                openPanel("files");
              }}
              className="inline-flex max-w-[230px] items-center gap-1.5 rounded-[7px] px-2 py-1 text-[11.5px] transition-colors hover:bg-[var(--pi-hover)]"
              style={{ color: "var(--pi-ink-secondary)" }}
            >
              <IconFolder size={13.5} stroke={1.7} className="shrink-0" style={{ color: "var(--pi-ink-tertiary)" }} />
              <span className="truncate font-medium">
                {workingDirMeta.hostName
                  ? `${workingDirMeta.hostName} · ${workingDirMeta.shortDir}`
                  : workingDirMeta.shortDir}
              </span>
              <span
                className="inline-block h-1.5 w-1.5 shrink-0 rounded-full"
                style={{
                  background:
                    workingDirMeta.linkKind === "offline"
                      ? "var(--pi-ink-tertiary)"
                      : "var(--pi-accent)",
                }}
              />
              <span className="shrink-0 text-[10.5px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                {workingDirMeta.linkKind === "direct"
                  ? t("group.linkDirect")
                  : workingDirMeta.linkKind === "relay"
                    ? t("group.linkRelay")
                    : t("group.linkOffline")}
              </span>
            </button>
          )}
          <IconButton size="sm" label={t("group.settings")} onClick={onOpenSettings}>
            <BrandIcon name="system/settings" size={16} />
          </IconButton>
        </div>
      </header>

      <div className="relative min-h-0 flex-1">
        <div
          ref={scrollRef}
          className="h-full overflow-y-auto px-5 py-4"
        >
          <div ref={contentRef} className="mx-auto flex w-full max-w-[780px] flex-col gap-5">
            {hasMore && (
              <div className="flex justify-center">
                <button
                  type="button"
                  disabled={loading}
                  onClick={handleLoadEarlier}
                  className="rounded-full px-3 py-1 text-[12px] transition-colors hover:bg-[var(--pi-hover)]"
                  style={{
                    color: "var(--pi-ink-secondary)",
                    border: "0.5px solid var(--pi-hairline)",
                  }}
                >
                  {t("group.loadEarlier")}
                </button>
              </div>
            )}

            {messages.length === 0 ? (
              <div
                className="py-12 text-center text-[13px]"
                style={{ color: "var(--pi-ink-tertiary)" }}
              >
                {group.memberBotRefs.length === 0 ? t("group.emptyMembers") : t("group.emptyMessages")}
              </div>
            ) : (
              messages.map((msg) => (
                <div key={msg.id} className="space-y-2.5">
                  <div className="flex flex-col items-end gap-1">
                    <GroupUserBubbleMenu
                      text={msg.text}
                      onQuote={(snippet) => {
                        setQuotedText(composerKey, snippet);
                        textareaRef.current?.focus();
                      }}
                    >
                      {msg.text && renderUserText(msg)}
                      {msg.images.length > 0 && (
                        <div className="mt-2 flex flex-wrap gap-1.5">
                          {msg.images.map((img, i) => {
                            const src = `data:${img.mimeType};base64,${img.data}`;
                            const alt = img.name ?? t("group.imagePreview");
                            return (
                              <button
                                key={i}
                                type="button"
                                onClick={() => setLightboxImage({ src, alt })}
                                aria-label={t("group.imagePreview")}
                                className="cursor-zoom-in overflow-hidden rounded-[8px] transition-opacity hover:opacity-90"
                              >
                                <img
                                  src={src}
                                  alt={alt}
                                  className="max-h-36 rounded-[8px] object-cover"
                                />
                              </button>
                            );
                          })}
                        </div>
                      )}
                      {msg.attachments && msg.attachments.length > 0 && (
                        <div className="mt-2 space-y-1.5">
                          {msg.attachments.map((att) => {
                            const progressEntries = Object.values(attachmentProgress).filter(
                              (p) => p.messageId === msg.id && p.attachmentId === att.id,
                            );
                            const stagingEntry = progressEntries.find((p) => p.status === "staging");
                            const errorEntry = progressEntries.find((p) => p.status === "error");
                            const ratio =
                              stagingEntry && stagingEntry.total > 0
                                ? Math.min(
                                    100,
                                    Math.round((stagingEntry.transferred / stagingEntry.total) * 100),
                                  )
                                : 0;
                            return (
                              <div
                                key={att.id}
                                className="rounded-[9px] px-2.5 py-1.5"
                                style={{
                                  background: "var(--pi-surface)",
                                  border: "0.5px solid var(--pi-hairline)",
                                }}
                              >
                                <button
                                  type="button"
                                  onClick={() => void handleDownloadAttachment(att)}
                                  className="flex w-full items-center gap-2 text-left transition-opacity hover:opacity-80"
                                >
                                  <BrandIcon name="file/plain" size={14} className="shrink-0" />
                                  <span
                                    className="min-w-0 flex-1 truncate text-[12px] font-medium"
                                    style={{ color: "var(--pi-ink)" }}
                                  >
                                    {att.name}
                                  </span>
                                  <span
                                    className="shrink-0 text-[10.5px]"
                                    style={{ color: "var(--pi-ink-tertiary)" }}
                                  >
                                    {formatGroupFileSize(att.size)}
                                  </span>
                                  <BrandIcon name="action/download" size={13} className="shrink-0" />
                                </button>
                                {stagingEntry && (
                                  <div className="mt-1 space-y-0.5">
                                    <div
                                      className="h-[2px] w-full overflow-hidden rounded-full"
                                      style={{ background: "var(--pi-hairline)" }}
                                    >
                                      <div
                                        className="h-full transition-[width] duration-150"
                                        style={{
                                          width: `${Math.max(8, ratio)}%`,
                                          background: "var(--pi-accent)",
                                        }}
                                      />
                                    </div>
                                    <div
                                      className="text-[10px]"
                                      style={{ color: "var(--pi-ink-tertiary)" }}
                                    >
                                      {t("group.attachmentStaging")}
                                    </div>
                                  </div>
                                )}
                                {errorEntry && (
                                  <div
                                    className="mt-0.5 text-[10.5px]"
                                    style={{ color: "var(--pi-danger)" }}
                                  >
                                    {t("group.attachmentFailed")}
                                  </div>
                                )}
                              </div>
                            );
                          })}
                        </div>
                      )}
                    </GroupUserBubbleMenu>
                    {msg.createdAt > 0 && (
                      <span
                        className="px-1 text-[10.5px] tabular-nums"
                        style={{ color: "var(--pi-ink-tertiary)" }}
                      >
                        {formatRelativeTimestamp(msg.createdAt, locale)}
                      </span>
                    )}
                  </div>

                  {msg.replies.length > 0 && (
                    <div className="space-y-2">
                      {msg.replies.map((reply) => {
                        const hostBot = botByRef.get(reply.botRef);
                        const otherMembers = mentionOptions.filter(
                          (m) => m.botRef !== reply.botRef,
                        );
                        return (
                          <GroupReplyBlock
                            key={reply.botRef}
                            groupId={group.id}
                            reply={reply}
                            bot={hostBot}
                            dark={dark}
                            locale={locale}
                            otherMembers={otherMembers}
                            onOpenBot={() => hostBot && onOpenBot(hostBot.id)}
                            onRetry={() => {
                              if (!client) return;
                              setSendError(null);
                              void retryReply(client, group.id, msg.id, reply.botRef).catch((err) => {
                                setSendError(
                                  err instanceof Error ? err.message : t("chat.failedGeneric"),
                                );
                              });
                            }}
                            onStopReply={() => {
                              if (!client) return;
                              setSendError(null);
                              void stopGroup(client, group.id, {
                                botRef: reply.botRef,
                                messageId: msg.id,
                                cancelQueued: false,
                              }).catch((err) => {
                                setSendError(
                                  err instanceof Error ? err.message : t("chat.failedGeneric"),
                                );
                              });
                            }}
                            onPromoteQueued={() => {
                              if (!client) return;
                              setSendError(null);
                              void promoteQueuedReply(client, group.id, msg.id, reply.botRef).catch(
                                (err) => {
                                  setSendError(
                                    err instanceof Error ? err.message : t("chat.failedGeneric"),
                                  );
                                },
                              );
                            }}
                            onCancelQueued={() => {
                              if (!client) return;
                              setSendError(null);
                              void cancelQueuedReply(client, group.id, msg.id, reply.botRef).catch(
                                (err) => {
                                  setSendError(
                                    err instanceof Error ? err.message : t("chat.failedGeneric"),
                                  );
                                },
                              );
                            }}
                            onQuote={(quoteSnippet) => {
                              setQuotedText(composerKey, quoteSnippet);
                              textareaRef.current?.focus();
                            }}
                            onForward={(target, forwardedText) => {
                              const snippet = forwardedText.trim().slice(0, 600);
                              const senderLabel = hostBot?.name ?? reply.botName;
                              const prefixHeader = t("group.forwardPrefix", { name: senderLabel });
                              setQuotedText(composerKey, `[${prefixHeader}]\n${snippet}`);
                              const targets =
                                target === "all_others"
                                  ? mentionOptions.filter((m) => m.botRef !== reply.botRef)
                                  : [target];
                              const handles = targets.map((m) => `@${m.mentionHandle}`).join(" ");
                              setBoundMentionRefs(targets.map((m) => m.botRef));
                              setComposerText(composerKey, handles ? `${handles} ` : "");
                              requestAnimationFrame(() => {
                                const el = textareaRef.current;
                                if (el) {
                                  el.focus();
                                  const end = el.value.length;
                                  el.setSelectionRange(end, end);
                                }
                              });
                            }}
                            onAnswerQuestion={async (reqId, answers) => {
                              if (!client) return;
                              await answerQuestion(client, group.id, msg.id, reqId, reply.botRef, answers);
                            }}
                            onCancelQuestion={async (reqId) => {
                              if (!client) return;
                              await cancelQuestion(client, group.id, msg.id, reqId, reply.botRef);
                            }}
                          />
                        );
                      })}
                    </div>
                  )}
                </div>
              ))
            )}
          </div>
        </div>

        {showJumpToBottom && (
          <button
            type="button"
            onClick={snapToBottom}
            aria-label={t("chat.jumpBottom")}
            title={t("chat.jumpBottom")}
            className="absolute bottom-3 left-1/2 z-20 flex h-8 w-8 -translate-x-1/2 items-center justify-center rounded-full transition-transform duration-150 hover:scale-105 motion-safe:active:scale-[0.95]"
            style={{
              background: "var(--pi-canvas)",
              border: "1px solid var(--pi-canvas-border)",
              boxShadow: "var(--pi-composer-shadow)",
              color: "var(--pi-ink)",
            }}
          >
            <BrandIcon name="navigation/chevron_down" size={16} />
          </button>
        )}
      </div>

      {sendError && (
        <div
          className="mx-auto mb-1 flex w-full max-w-[760px] items-center justify-between gap-2 px-5 text-[12px]"
          style={{ color: "var(--pi-danger)" }}
        >
          <span className="truncate">{sendError}</span>
          <button
            type="button"
            onClick={() => setSendError(null)}
            className="shrink-0 opacity-75 hover:opacity-100"
          >
            <BrandIcon name="navigation/close" size={12} />
          </button>
        </div>
      )}

      <Composer
        dark={dark}
        sessionId={composerKey}
        providers={EMPTY_PROVIDERS}
        currentModel=""
        currentThinking="off"
        allowFolderAttach={false}
        allowAttachments
        allowSlashMenu={false}
        showModelPicker={false}
        disabled={group.memberBotRefs.length === 0}
        isStreamingOverride={activeReplyCount > 0}
        stopBadgeCount={activeReplyCount}
        placeholderOverride={
          group.memberBotRefs.length === 0
            ? t("group.emptyMembers")
            : t("group.composerPlaceholder")
        }
        sendKey={sendKeyMode}
        sendWhileRunning="queue"
        primaryActionWhileStreaming="queue"
        textareaRefExternal={textareaRef}
        attachFilesRef={attachFilesRef}
        onSnapToBottom={snapToBottom}
        onCaretChange={(nextVal, caret) => {
          setMentionTrigger(detectMentionTrigger(nextVal, caret, mentionOptions));
          setMentionIndex(0);
        }}
        onTextareaKeyDown={(e) => {
          if (mentionTrigger && filteredMentions.length > 0) {
            if (e.key === "ArrowDown") {
              e.preventDefault();
              setMentionIndex((i) => (i + 1) % filteredMentions.length);
              return true;
            }
            if (e.key === "ArrowUp") {
              e.preventDefault();
              setMentionIndex((i) => (i - 1 + filteredMentions.length) % filteredMentions.length);
              return true;
            }
            if (e.key === "Enter" || e.key === "Tab") {
              e.preventDefault();
              applyMentionOption(filteredMentions[mentionIndex] ?? filteredMentions[0]);
              return true;
            }
            if (e.key === "Escape") {
              e.preventDefault();
              setMentionTrigger(null);
              return true;
            }
          }
          return false;
        }}
        overlayMenu={
          mentionTrigger && filteredMentions.length > 0 ? (
            <div
              className="pi-popover absolute bottom-full left-0 z-30 mb-2 max-h-52 w-72 overflow-y-auto p-1.5"
            >
              {filteredMentions.map((opt, idx) => (
                <button
                  key={opt.botRef}
                  type="button"
                  onMouseDown={(e) => {
                    e.preventDefault();
                    applyMentionOption(opt);
                  }}
                  className="flex w-full items-center gap-2 rounded-[8px] px-2.5 py-1.5 text-left text-[12.5px]"
                  style={{
                    background: idx === mentionIndex ? "var(--pi-wash)" : "transparent",
                    color: "var(--pi-ink)",
                  }}
                >
                  <BotAvatar
                    avatar={opt.avatar}
                    name={opt.botName}
                    isHome={botByRef.get(opt.botRef)?.isHome}
                    dark={dark}
                    size={18}
                  />
                  <span className="min-w-0 flex-1 truncate">{opt.mentionHandle}</span>
                  {!opt.online && (
                    <span className="text-[10.5px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                      {t("group.statusOffline")}
                    </span>
                  )}
                </button>
              ))}
            </div>
          ) : null
        }
        topSlot={
          <div className="mb-1.5 space-y-1">
            {uploadingAttachment && (
              <div
                className="rounded-[10px] px-3 py-1.5"
                style={{
                  background: "var(--pi-wash)",
                  border: "0.5px solid var(--pi-hairline)",
                }}
              >
                <div className="flex items-center justify-between gap-2 text-[11.5px]">
                  <span className="truncate font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                    {t("group.attachmentUploading", { name: uploadingAttachment.name })}
                  </span>
                  <span className="shrink-0 text-[10.5px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                    {uploadingAttachment.total > 0
                      ? `${Math.min(100, Math.round((uploadingAttachment.loaded / uploadingAttachment.total) * 100))}%`
                      : ""}
                  </span>
                </div>
                <div
                  className="mt-1 h-[2px] w-full overflow-hidden rounded-full"
                  style={{ background: "var(--pi-hairline)" }}
                >
                  <div
                    className="h-full transition-[width] duration-150"
                    style={{
                      width: `${
                        uploadingAttachment.total > 0
                          ? Math.max(8, Math.round((uploadingAttachment.loaded / uploadingAttachment.total) * 100))
                          : 20
                      }%`,
                      background: "var(--pi-accent)",
                    }}
                  />
                </div>
              </div>
            )}
            {queuedItems.length > 0 && (
              <div
                className="rounded-[10px] px-3 py-1.5"
                style={{
                  background: "var(--pi-wash)",
                  border: "0.5px solid var(--pi-hairline)",
                }}
              >
                <button
                  type="button"
                  onClick={() => setQueueTrayOpen((o) => !o)}
                  className="flex w-full items-center justify-between text-[12px] font-medium"
                  style={{ color: "var(--pi-ink-secondary)" }}
                >
                  <span>{t("group.queueTrayTitle", { count: queuedItems.length })}</span>
                  <span style={{ color: "var(--pi-ink-tertiary)" }}>
                    {queueTrayOpen ? "▾" : "▸"}
                  </span>
                </button>
                {queueTrayOpen && (
                  <div className="mt-1.5 max-h-36 space-y-1 overflow-y-auto">
                    {queuedItems.map(({ msg, reply }) => (
                      <div
                        key={`${msg.id}:${reply.botRef}`}
                        className="flex items-center gap-2 rounded-[7px] px-2 py-1 text-[11.5px]"
                        style={{ background: "var(--pi-surface)", color: "var(--pi-ink)" }}
                      >
                        <span className="shrink-0 font-medium" style={{ color: "var(--pi-accent)" }}>
                          @{reply.botName}
                        </span>
                        <span
                          className="min-w-0 flex-1 truncate"
                          style={{ color: "var(--pi-ink-secondary)" }}
                        >
                          {msg.text ||
                            (msg.images.length > 0
                              ? t("group.imagePlaceholder")
                              : t("group.filePlaceholder"))}
                        </span>
                        <button
                          type="button"
                          onClick={() =>
                            client && void promoteQueuedReply(client, group.id, msg.id, reply.botRef)
                          }
                          className="shrink-0 rounded px-1.5 py-0.5 font-medium hover:bg-[var(--pi-hover)]"
                          style={{ color: "var(--pi-accent)" }}
                        >
                          {t("group.queuePromote")}
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            if (!client) return;
                            void cancelQueuedReply(client, group.id, msg.id, reply.botRef).then(() => {
                              if (msg.text) setComposerText(composerKey, msg.text);
                              textareaRef.current?.focus();
                            });
                          }}
                          className="shrink-0 rounded px-1.5 py-0.5 hover:bg-[var(--pi-hover)]"
                          style={{ color: "var(--pi-ink-secondary)" }}
                        >
                          {t("group.queueEditBack")}
                        </button>
                        <button
                          type="button"
                          onClick={() =>
                            client && void cancelQueuedReply(client, group.id, msg.id, reply.botRef)
                          }
                          className="shrink-0 rounded px-1.5 py-0.5 hover:bg-[var(--pi-hover)]"
                          style={{ color: "var(--pi-ink-tertiary)" }}
                        >
                          {t("group.queueCancel")}
                        </button>
                      </div>
                    ))}
                  </div>
                )}
              </div>
            )}

            {group.memberBotRefs.length > 0 && (
              <div className="flex flex-wrap items-center gap-x-2 gap-y-1 px-1 text-[11.5px]">
                {parsedDraftTargets.isBroadcast ? (
                  <span style={{ color: "var(--pi-ink-tertiary)" }}>
                    {group.memberBotRefs.length === 1
                      ? t("group.targetAllOne")
                      : t("group.targetAll", { count: group.memberBotRefs.length })}
                  </span>
                ) : (
                  parsedDraftTargets.targetBotRefs.map((ref) => {
                    const opt = mentionByRef.get(ref);
                    const fallbackLabel = ref.split(":").slice(2).join(":") || ref;
                    return (
                      <span
                        key={ref}
                        className="inline-flex items-center gap-1"
                        style={{ color: "var(--pi-accent)" }}
                      >
                        <span>@{opt?.mentionHandle ?? fallbackLabel}</span>
                        <button
                          type="button"
                          onClick={() => removeTargetedMember(ref)}
                          className="opacity-70 hover:opacity-100"
                          aria-label={t("common.close")}
                        >
                          ×
                        </button>
                      </span>
                    );
                  })
                )}
              </div>
            )}
          </div>
        }
        onModelChange={() => undefined}
        onOpenProvidersSettings={() => undefined}
        onSend={(overrideText, atts) => convertAttachmentsAndSend("queue", overrideText, atts)}
        onSendSteer={(overrideText, atts) => convertAttachmentsAndSend("steer", overrideText, atts)}
        onStop={() => {
          if (!client) return;
          void stopGroup(client, group.id, { cancelQueued: false }).catch((err) => {
            setSendError(err instanceof Error ? err.message : t("chat.failedGeneric"));
          });
        }}
      />

      {draggingFiles && group.memberBotRefs.length > 0 && (
        <div
          className="pointer-events-none absolute inset-3 z-40 flex items-center justify-center rounded-[18px] border-2 border-dashed"
          style={{
            borderColor: "var(--pi-accent)",
            background: "var(--pi-accent-soft)",
            color: "var(--pi-accent)",
          }}
        >
          <span className="text-[14px] font-medium">{t("chat.attach")}</span>
        </div>
      )}

      {lightboxImage &&
        typeof document !== "undefined" &&
        createPortal(
          <div
            role="dialog"
            aria-modal="true"
            aria-label={t("group.imagePreview")}
            onClick={() => setLightboxImage(null)}
            className="pi-dialog-overlay fixed inset-0 z-[1000] flex items-center justify-center p-6"
            style={{ background: "rgba(0, 0, 0, 0.84)" }}
          >
            <button
              type="button"
              onClick={() => setLightboxImage(null)}
              aria-label={t("activity.toolImageClose")}
              className="fixed top-4 right-4 flex h-11 w-11 items-center justify-center rounded-full text-white transition-opacity hover:opacity-85"
              style={{ background: "rgba(0, 0, 0, 0.52)" }}
            >
              <BrandIcon name="navigation/close" size={18} />
            </button>
            <img
              src={lightboxImage.src}
              alt={lightboxImage.alt}
              onClick={(e) => e.stopPropagation()}
              className="pi-dialog-content max-h-[88vh] max-w-[92vw] rounded-[10px] object-contain shadow-2xl"
            />
          </div>,
          document.body,
        )}
    </div>
  );
}
