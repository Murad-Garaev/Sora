import { memo, useEffect, useMemo, useRef, useState } from "react";
import { IconAlertCircle } from "@tabler/icons-react";
import {
  formatAttachmentSize,
  formatExactTimestamp,
  parseStructuredUserContent,
} from "../../api/mappers";
import type { ChatTurn, CustomCardItem, TurnBlock } from "../../api/types";
import { useI18n } from "../../i18n";
import { Button, ContextMenu, ContextMenuItem, Tooltip } from "../../ui";
import { BrandIcon } from "../shared/BrandAssets";
import { ActivityDisclosure, CollapsibleContent } from "./ActivityDisclosure";
import { AnsweredAskCard } from "./AskQuestionCard";
import { MarkdownView } from "./MarkdownView";
import { PresentCard } from "./PresentCard";
import { InlineTodoCard } from "./TodoPanel";
import { useScopedSelection } from "./useScopedSelection";

function SummaryCard({ summary }: { summary: NonNullable<ChatTurn["summary"]> }) {
  const { t } = useI18n();
  const [expanded, setExpanded] = useState(false);
  const isBranch = summary.kind === "branch";
  const label = isBranch ? t("chat.summaryBranch") : t("chat.summaryCompaction");

  return (
    <div className="my-2">
      <div
        className="overflow-hidden rounded-[12px]"
        style={{ background: "var(--pi-surface)", border: "0.5px solid var(--pi-hairline)" }}
      >
        <button
          type="button"
          aria-expanded={expanded}
          onClick={() => setExpanded((v) => !v)}
          className="flex w-full items-center justify-between gap-2 px-3.5 py-2 text-left transition-colors hover:bg-[var(--pi-hover)]"
        >
          <div
            className="flex min-w-0 items-center gap-2 text-[12.5px] font-medium"
            style={{ color: "var(--pi-ink-secondary)" }}
          >
            {isBranch ? (
              <BrandIcon name="system/git_branch" size={14} className="shrink-0" />
            ) : (
              <BrandIcon name="ai/agent" size={14} className="shrink-0" />
            )}
            <span className="truncate">{label}</span>
            {summary.tokensBefore && summary.tokensBefore > 0 && (
              <span className="shrink-0 text-[11.5px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                · {t("chat.summaryTokens", { tokens: summary.tokensBefore.toLocaleString() })}
              </span>
            )}
          </div>
          <BrandIcon
            name="navigation/chevron_down"
            size={14}
            className="shrink-0 transition-transform duration-150"
            style={{
              color: "var(--pi-ink-tertiary)",
              transform: expanded ? "rotate(180deg)" : "rotate(0deg)",
            }}
          />
        </button>
        {summary.text && (
          <CollapsibleContent open={expanded} nested>
            <div
              data-scrollable
              className="max-h-[240px] overflow-y-auto px-3.5 py-2.5 text-[12.5px]"
              style={{ borderTop: "0.5px solid var(--pi-hairline)" }}
            >
              <MarkdownView content={summary.text} />
            </div>
          </CollapsibleContent>
        )}
      </div>
    </div>
  );
}

function CustomCardFallback({ card }: { card: CustomCardItem }) {
  return (
    <div
      className="my-2 rounded-[14px] p-3.5"
      style={{ background: "var(--pi-surface)", border: "0.5px solid var(--pi-hairline)" }}
    >
      {card.text ? (
        <MarkdownView content={card.text} />
      ) : (
        <pre
          data-scrollable
          className="max-h-48 overflow-auto text-[12px]"
          style={{ fontFamily: "var(--pi-font-mono)", color: "var(--pi-ink-secondary)" }}
        >
          {card.payload}
        </pre>
      )}
    </div>
  );
}

export function renderTurnBlock(
  block: TurnBlock,
  sessionId: string,
  compactProcess: boolean,
  streaming?: boolean,
  turnMeta?: {
    status?: "done" | "stopped" | "failed";
    durationMs?: number;
    dark?: boolean;
    persistPrefix?: string;
  },
) {
  if (block.kind === "activity") {
    const resolvedDuration = block.durationMs !== undefined ? block.durationMs : turnMeta?.durationMs;
    return (
      <ActivityDisclosure
        key={block.key}
        steps={block.steps}
        streaming={streaming}
        status={turnMeta?.status}
        durationMs={resolvedDuration}
        compact={compactProcess}
        dark={turnMeta?.dark}
        persistKey={turnMeta?.persistPrefix ? `${turnMeta.persistPrefix}:${block.key}` : undefined}
      />
    );
  }
  if (block.kind === "text") {
    return <MarkdownView key={block.key} content={block.text} streaming={streaming} />;
  }
  if (block.kind === "present") {
    return <PresentCard key={block.key} sessionId={sessionId} items={block.items} />;
  }
  if (block.kind === "answered_ask") {
    return <AnsweredAskCard key={block.key} entries={block.entries} />;
  }
  if (block.card.customType === "todo_write") {
    return <InlineTodoCard key={block.key} payload={block.card.payload} streaming={streaming} />;
  }
  return <CustomCardFallback key={block.key} card={block.card} />;
}

export const TurnItem = memo(function TurnItem({
  turn,
  sessionId,
  userTurnIndex,
  isLastAssistant,
  compactProcess,
  dark,
  canRetry = true,
  canRewind = false,
  onQuote,
  onRetry,
  onRewindTurn,
}: {
  turn: ChatTurn;
  sessionId: string;
  userTurnIndex?: number;
  isLastAssistant: boolean;
  compactProcess: boolean;
  dark: boolean;
  canRetry?: boolean;
  canRewind?: boolean;
  onQuote: (text: string) => void;
  onRetry: () => void;
  onRewindTurn?: (turnIndex: number, rawText: string) => void;
}) {
  const { t } = useI18n();
  const [copied, setCopied] = useState(false);
  const [showErrorDetails, setShowErrorDetails] = useState(false);
  const copyTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const {
    containerRef,
    selectedText,
    captureSelection,
    handleMenuOpenChange,
    resolveCopyText,
    resolveQuoteText,
  } = useScopedSelection();

  useEffect(() => {
    return () => {
      if (copyTimerRef.current !== null) clearTimeout(copyTimerRef.current);
    };
  }, []);

  const copyText = useMemo(() => {
    const parts = turn.blocks
      .filter((b): b is Extract<TurnBlock, { kind: "text" }> => b.kind === "text")
      .map((b) => b.text.trim())
      .filter(Boolean);
    return parts.length > 0 ? parts.join("\n\n") : turn.rawText;
  }, [turn.blocks, turn.rawText]);

  const lastActivityIdx = useMemo(() => {
    for (let i = turn.blocks.length - 1; i >= 0; i--) {
      if (turn.blocks[i].kind === "activity") return i;
    }
    return -1;
  }, [turn.blocks]);

  const exactTimestamp = useMemo(() => formatExactTimestamp(turn.timestampMs), [turn.timestampMs]);
  const isoTimestamp = useMemo(
    () => (turn.timestampMs && turn.timestampMs > 0 ? new Date(turn.timestampMs).toISOString() : undefined),
    [turn.timestampMs],
  );

  const structuredUser = useMemo(
    () => (turn.role === "user" ? parseStructuredUserContent(turn.rawText) : null),
    [turn.rawText, turn.role],
  );

  if (turn.summary) {
    return <SummaryCard summary={turn.summary} />;
  }

  if (turn.role === "user") {
    const goalRound = structuredUser?.goalRound;
    const timerReminder = structuredUser?.timerReminder;
    const jobFinished = structuredUser?.jobFinished;
    const browserComments = structuredUser?.browserComments;
    const displayText = structuredUser?.userText ?? turn.rawText;

    // System-triggered user turns (Goal rounds, Timer reminders, Background job wakeups)
    if (goalRound) {
      return (
        <div
          data-ui-id="ChatTurn > GoalRound"
          className="my-2 flex items-center gap-2.5 rounded-[10px] px-3.5 py-2 text-[12.5px]"
          style={{ background: "var(--pi-paper)", color: "var(--pi-ink-secondary)" }}
        >
          <BrandIcon name="ai/goal" size={14.5} style={{ color: "var(--pi-accent)" }} />
          <span className="shrink-0 font-medium" style={{ color: "var(--pi-ink)" }}>
            {t("chat.goalRoundTitle")}
            {goalRound.round ? ` · ${goalRound.round}` : ""}
          </span>
          {goalRound.objective && (
            <span className="min-w-0 flex-1 truncate" style={{ color: "var(--pi-ink-tertiary)" }}>
              {goalRound.objective}
            </span>
          )}
        </div>
      );
    }

    if (timerReminder) {
      return (
        <div
          data-ui-id="ChatTurn > TimerReminder"
          className="my-2 space-y-1.5 rounded-[10px] px-3.5 py-2.5 text-[12.5px]"
          style={{ background: "var(--pi-paper)", color: "var(--pi-ink-secondary)" }}
        >
          <div className="flex items-center gap-2">
            <BrandIcon name="system/timer" size={14} style={{ color: "var(--pi-accent)" }} />
            <span className="font-medium" style={{ color: "var(--pi-ink)" }}>
              {t("chat.timerTriggeredTitle")}
            </span>
            <span className="truncate" style={{ color: "var(--pi-ink-tertiary)" }}>
              · {timerReminder.title}
            </span>
          </div>
          {timerReminder.items.length > 0 && (
            <div className="space-y-1 pl-[22px] text-[12.5px] leading-[1.5]">
              {timerReminder.items.map((item, idx) => (
                <div key={idx}>
                  {item.name && (
                    <span className="mr-1.5 font-medium" style={{ color: "var(--pi-ink)" }}>
                      {item.name}:
                    </span>
                  )}
                  <span style={{ color: "var(--pi-ink-secondary)" }}>{item.prompt}</span>
                </div>
              ))}
            </div>
          )}
        </div>
      );
    }

    if (jobFinished) {
      const isFailed = jobFinished.status.startsWith("failed");
      return (
        <div
          data-ui-id="ChatTurn > JobFinished"
          className="my-2 flex items-center gap-2.5 rounded-[10px] px-3.5 py-2 text-[12.5px]"
          style={{ background: "var(--pi-paper)", color: "var(--pi-ink-secondary)" }}
        >
          <BrandIcon
            name="system/terminal"
            size={14}
            className="shrink-0"
            style={{ color: isFailed ? "var(--pi-danger)" : "var(--pi-ink-tertiary)" }}
          />
          <span className="shrink-0 font-medium" style={{ color: "var(--pi-ink)" }}>
            {t("chat.jobFinishedTitle")}
          </span>
          <span className="min-w-0 flex-1 truncate" style={{ color: "var(--pi-ink-secondary)" }}>
            {jobFinished.label}
          </span>
          <span
            className="shrink-0 text-[11.5px]"
            style={{ color: isFailed ? "var(--pi-danger)" : "var(--pi-ink-tertiary)" }}
          >
            {jobFinished.status}
          </span>
        </div>
      );
    }

    const visibleAttachments = browserComments
      ? turn.attachments.filter((chip) => !/^element-\d+\.png$/i.test(chip.name))
      : turn.attachments;
    const elementImageChips = browserComments
      ? turn.attachments.filter((chip) => /^element-\d+\.png$/i.test(chip.name))
      : [];
    const userCopyText = displayText || turn.rawText;
    const userContextCopy = resolveCopyText(userCopyText);
    const userContextQuote = resolveQuoteText(userCopyText, 140);

    return (
      <ContextMenu
        onOpenChange={handleMenuOpenChange}
        trigger={
          <div
            ref={containerRef}
            onContextMenuCapture={captureSelection}
            data-ui-id="ChatTurn > User"
            className="pi-user-turn group flex flex-col items-end gap-1.5 py-2"
          >
            {visibleAttachments.length > 0 && (
              <div className="mb-1 flex max-w-[78%] flex-wrap justify-end gap-1.5">
                {visibleAttachments.map((chip) => (
                  <div
                    key={chip.id}
                    className="inline-flex items-center gap-1.5 rounded-[10px] px-2.5 py-1.5 text-[12px]"
                    style={{
                      background: "var(--pi-surface)",
                      border: "1px solid var(--pi-border-subtle)",
                      boxShadow: "var(--pi-card-shadow)",
                      color: "var(--pi-ink)",
                    }}
                  >
                    {chip.previewUrl ? (
                      <img
                        src={chip.previewUrl}
                        alt={chip.name}
                        className="h-5 w-5 shrink-0 rounded-[5px] object-cover"
                      />
                    ) : chip.kind === "folder" ? (
                      <BrandIcon name="file/folder_closed" size={14} style={{ color: "var(--pi-accent)" }} />
                    ) : chip.kind === "image" ? (
                      <BrandIcon name="file/image" size={14} style={{ color: "var(--pi-ink-tertiary)" }} />
                    ) : chip.kind === "text" ? (
                      <BrandIcon name="file/plain" size={14} style={{ color: "var(--pi-ink-tertiary)" }} />
                    ) : (
                      <BrandIcon name="file/attachment" size={14} style={{ color: "var(--pi-ink-tertiary)" }} />
                    )}
                    <span className="max-w-[180px] truncate font-medium">{chip.name}</span>
                    {chip.size > 0 && (
                      <span className="shrink-0 text-[11px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                        {formatAttachmentSize(chip.size)}
                      </span>
                    )}
                  </div>
                ))}
              </div>
            )}

            {browserComments && (
              <div
                data-ui-id="ChatTurn > ElementComments"
                className="w-full max-w-[78%] space-y-2 rounded-[14px] px-3.5 py-3"
                style={{
                  background: "var(--pi-user-bubble)",
                  boxShadow: "var(--pi-card-shadow)",
                }}
              >
                <div className="flex items-center justify-between gap-2 text-[12px]">
                  <div className="flex min-w-0 items-center gap-1.5" style={{ color: "var(--pi-ink-secondary)" }}>
                    <BrandIcon name="system/language" size={13.5} className="opacity-75" />
                    <span className="truncate font-medium" title={browserComments.url}>
                      {browserComments.title || browserComments.url}
                    </span>
                  </div>
                  <span className="shrink-0 text-[11px] tabular-nums" style={{ color: "var(--pi-ink-tertiary)" }}>
                    {t("browser.elementCommentsCount", { count: browserComments.items.length })}
                  </span>
                </div>

                <div className="space-y-2">
                  {browserComments.items.map((item, idx) => {
                    const matchedChip =
                      item.imageIndex !== undefined ? elementImageChips[item.imageIndex] : elementImageChips[idx];
                    return (
                      <div
                        key={idx}
                        className="space-y-1.5 rounded-[10px] px-3 py-2"
                        style={{ background: "var(--pi-canvas)" }}
                      >
                        <div className="flex items-start gap-2.5">
                          <div
                            className="min-w-0 flex-1 border-l-2 pl-2"
                            style={{ borderColor: "var(--pi-canvas-border)" }}
                          >
                            {item.text ? (
                              <div
                                className="line-clamp-2 text-[12px] leading-[1.45]"
                                style={{ color: "var(--pi-ink-secondary)" }}
                              >
                                {item.text}
                              </div>
                            ) : null}
                            {item.selector && (
                              <div
                                className="truncate font-mono text-[10.5px]"
                                style={{ color: "var(--pi-ink-tertiary)" }}
                                title={item.selector}
                              >
                                {item.selector}
                              </div>
                            )}
                          </div>
                          {matchedChip?.previewUrl && (
                            <img
                              src={matchedChip.previewUrl}
                              alt={item.selector || matchedChip.name}
                              className="max-h-[44px] max-w-[110px] shrink-0 rounded-[6px] object-contain"
                              style={{
                                background: "var(--pi-paper)",
                                boxShadow: "0 0 0 1px var(--pi-canvas-border)",
                              }}
                            />
                          )}
                        </div>
                        {item.comment && (
                          <div
                            className="text-[13.5px] leading-[1.55]"
                            style={{ color: "var(--pi-ink)" }}
                          >
                            {item.comment}
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>
              </div>
            )}

            {displayText && (
              <div
                className="pi-user-bubble max-w-[78%] whitespace-pre-wrap"
                style={{
                  fontSize: "calc(14.5px * var(--pi-chat-scale))",
                  lineHeight: 1.6,
                }}
              >
                {displayText}
              </div>
            )}

            {(userCopyText ||
              turn.timestamp ||
              (canRewind && onRewindTurn && userTurnIndex !== undefined)) && (
              <div
                className="pi-hover-reveal flex items-center gap-1"
                style={{ color: "var(--pi-ink-tertiary)" }}
              >
                {turn.timestamp && (
                  <Tooltip
                    content={copied ? "" : exactTimestamp}
                    side="bottom"
                    delayDuration={150}
                    className="tabular-nums"
                  >
                    <time
                      dateTime={isoTimestamp}
                      tabIndex={exactTimestamp ? 0 : undefined}
                      className="mr-1 cursor-default rounded px-0.5 text-[11.5px] tabular-nums focus-visible:outline-none"
                    >
                      {copied ? t("chat.copied") : turn.timestamp}
                    </time>
                  </Tooltip>
                )}
                {userCopyText && (
                  <>
                    <button
                      type="button"
                      onClick={() => {
                        void navigator.clipboard?.writeText(userCopyText);
                        setCopied(true);
                        if (copyTimerRef.current !== null) clearTimeout(copyTimerRef.current);
                        copyTimerRef.current = setTimeout(() => setCopied(false), 1200);
                      }}
                      aria-label={t("chat.copy")}
                      title={t("chat.copy")}
                      className="flex h-6 w-6 items-center justify-center rounded-md transition-colors hover:bg-[var(--pi-hover)]"
                    >
                      {copied ? <BrandIcon name="status/confirm" size={13} /> : <BrandIcon name="action/copy" size={13} />}
                    </button>
                    <button
                      type="button"
                      onClick={() => onQuote(userCopyText.slice(0, 140))}
                      aria-label={t("chat.quote")}
                      title={t("chat.quote")}
                      className="flex h-6 w-6 items-center justify-center rounded-md transition-colors hover:bg-[var(--pi-hover)]"
                    >
                      <BrandIcon name="action/quote" size={13} />
                    </button>
                  </>
                )}
                {canRewind && onRewindTurn && userTurnIndex !== undefined && (
                  <button
                    type="button"
                    onClick={() => onRewindTurn(userTurnIndex, turn.rawText)}
                    aria-label={t("chat.rewindFromHere")}
                    title={t("chat.rewindFromHere")}
                    className="flex h-6 w-6 items-center justify-center rounded-md transition-colors hover:bg-[var(--pi-hover)]"
                  >
                    <BrandIcon name="action/rewind" size={13.5} />
                  </button>
                )}
              </div>
            )}
          </div>
        }
      >
        <ContextMenuItem
          icon={<BrandIcon name="action/copy" size={14} />}
          label={t("chat.copy")}
          disabled={!userContextCopy && !selectedText}
          onSelect={() => {
            const text = resolveCopyText(userCopyText);
            if (text) void navigator.clipboard?.writeText(text);
          }}
        />
        <ContextMenuItem
          icon={<BrandIcon name="action/quote" size={14} />}
          label={t("chat.quote")}
          disabled={!userContextQuote && !selectedText}
          onSelect={() => {
            const text = resolveQuoteText(userCopyText, 140);
            if (text) onQuote(text);
          }}
        />
        {canRewind && onRewindTurn && userTurnIndex !== undefined && (
          <ContextMenuItem
            icon={<BrandIcon name="action/rewind" size={14} />}
            label={t("chat.rewindFromHere")}
            onSelect={() => onRewindTurn(userTurnIndex, turn.rawText)}
          />
        )}
      </ContextMenu>
    );
  }

  const assistantContextCopy = resolveCopyText(copyText);
  const assistantContextQuote = resolveQuoteText(copyText, 140);

  return (
    <ContextMenu
      onOpenChange={handleMenuOpenChange}
      trigger={
        <div
          ref={containerRef}
          onContextMenuCapture={captureSelection}
          data-ui-id="ChatTurn > Assistant"
          className="group py-2"
        >
      {(turn.notices.length > 0 || turn.reminder) && (
        <div className="mb-2 flex flex-wrap gap-1.5">
          {turn.notices.map((n, i) => (
            <span
              key={`${n}-${i}`}
              className="rounded-[6px] px-2.5 py-1 text-[12px]"
              style={{ background: "var(--pi-wash)", color: "var(--pi-ink-secondary)" }}
            >
              {n}
            </span>
          ))}
          {turn.reminder && (
            <span
              className="rounded-[6px] px-2.5 py-1 text-[12px]"
              style={{ background: "var(--pi-wash)", color: "var(--pi-ink-tertiary)" }}
            >
              {turn.reminder}
            </span>
          )}
        </div>
      )}

      {turn.blocks.map((block, idx) => {
        const blockStatus =
          block.kind === "activity"
            ? idx === lastActivityIdx
              ? turn.status
              : block.steps.some((s) => s.kind === "tool" && s.tool.status === "failed")
                ? "failed"
                : "done"
            : undefined;
        return renderTurnBlock(block, sessionId, compactProcess, false, {
          status: blockStatus,
          dark,
          persistPrefix: turn.runId ? `${sessionId}:${turn.runId}:b${idx}` : undefined,
        });
      })}

      {turn.failed && (
        <div
          className="mt-2.5 rounded-[14px] px-3.5 py-2.5"
          style={{
            background: dark ? "rgba(248, 113, 113, 0.12)" : "rgba(196, 37, 29, 0.06)",
            border: dark
              ? "0.5px solid rgba(248, 113, 113, 0.25)"
              : "0.5px solid rgba(196, 37, 29, 0.16)",
          }}
        >
          <div className="flex items-start gap-2">
            <IconAlertCircle
              size={16}
              stroke={1.75}
              className="mt-0.5 shrink-0"
              style={{ color: "var(--pi-danger)" }}
            />
            <div className="min-w-0 flex-1">
              <div className="text-[13px] leading-[1.5]" style={{ color: "var(--pi-ink)" }}>
                {turn.error && turn.error.length <= 220
                  ? turn.error
                  : turn.error
                    ? `${turn.error.slice(0, 220)}…`
                    : t("chat.failedGeneric")}
              </div>
              {showErrorDetails && turn.error && turn.error.length > 220 && (
                <pre
                  data-scrollable
                  className="mt-2 max-h-[160px] overflow-auto rounded-[10px] p-2.5 text-[11.5px] leading-[1.45] whitespace-pre-wrap break-words"
                  style={{
                    background: "var(--pi-surface)",
                    color: "var(--pi-ink-secondary)",
                    fontFamily: "var(--pi-font-mono)",
                  }}
                >
                  {turn.error}
                </pre>
              )}
              <div className="mt-2 flex items-center gap-2">
                {canRetry && isLastAssistant && (
                  <Button variant="primary" size="sm" onClick={onRetry}>
                    <BrandIcon name="action/retry" size={13} />
                    <span>{t("chat.retry")}</span>
                  </Button>
                )}
                {turn.error && turn.error.length > 220 && (
                  <Button
                    variant="ghost"
                    size="sm"
                    onClick={() => setShowErrorDetails((v) => !v)}
                  >
                    {showErrorDetails ? t("chat.hideDetails") : t("chat.errorDetails")}
                  </Button>
                )}
              </div>
            </div>
          </div>
        </div>
      )}

      {(copyText || turn.timestamp) && (
        <div
          className={`mt-2 flex items-center gap-1 ${
            isLastAssistant ? "opacity-90" : "pi-hover-reveal"
          }`}
          style={{ color: "var(--pi-ink-tertiary)" }}
        >
          {copyText && (
            <>
              <button
                type="button"
                onClick={() => {
                  void navigator.clipboard?.writeText(copyText);
                  setCopied(true);
                  if (copyTimerRef.current !== null) clearTimeout(copyTimerRef.current);
                  copyTimerRef.current = setTimeout(() => setCopied(false), 1200);
                }}
                aria-label={t("chat.copy")}
                title={t("chat.copy")}
                className="flex h-7 w-7 items-center justify-center rounded-lg transition-colors hover:bg-[var(--pi-hover)]"
              >
                {copied ? <BrandIcon name="status/confirm" size={14} /> : <BrandIcon name="action/copy" size={14} />}
              </button>
              <button
                type="button"
                onClick={() => onQuote(copyText.slice(0, 140))}
                aria-label={t("chat.quote")}
                title={t("chat.quote")}
                className="flex h-7 w-7 items-center justify-center rounded-lg transition-colors hover:bg-[var(--pi-hover)]"
              >
                <BrandIcon name="action/quote" size={14} />
              </button>
            </>
          )}
          {turn.timestamp && (
            <Tooltip
              content={copied ? "" : exactTimestamp}
              side="bottom"
              delayDuration={150}
              className="tabular-nums"
            >
              <time
                dateTime={isoTimestamp}
                tabIndex={exactTimestamp ? 0 : undefined}
                className="ml-1.5 cursor-default rounded px-0.5 text-[11.5px] tabular-nums focus-visible:outline-none"
              >
                {copied ? t("chat.copied") : turn.timestamp}
              </time>
            </Tooltip>
          )}
        </div>
      )}
        </div>
      }
    >
      <ContextMenuItem
        icon={<BrandIcon name="action/copy" size={14} />}
        label={t("chat.copy")}
        disabled={!assistantContextCopy && !selectedText}
        onSelect={() => {
          const text = resolveCopyText(copyText);
          if (text) void navigator.clipboard?.writeText(text);
        }}
      />
      <ContextMenuItem
        icon={<BrandIcon name="action/quote" size={14} />}
        label={t("chat.quote")}
        disabled={!assistantContextQuote && !selectedText}
        onSelect={() => {
          const text = resolveQuoteText(copyText, 140);
          if (text) onQuote(text);
        }}
      />
    </ContextMenu>
  );
});
