import { type ReactNode, useCallback, useLayoutEffect, useMemo, useRef, useState } from "react";
import { useVirtualizer } from "@tanstack/react-virtual";
import { IconArrowDown, IconLoader2 } from "@tabler/icons-react";
import type {
  ChatTurn,
  HostInterruptedRunDto,
  HostPendingQuestionDto,
  HostQueuedInputDto,
  QuestionAnswerInput,
} from "../../api/types";
import { useI18n } from "../../i18n";
import { useStreamStore } from "../../stores/streamStore";
import { Button, NoticeBar, StatusDot } from "../../ui";
import { AskQuestionCard } from "./AskQuestionCard";
import { MessageAnchorRail } from "./MessageAnchorRail";
import { useChatScroll } from "./scrollPolicy";
import { StreamingTurnView } from "./StreamingTurnView";
import { TurnItem } from "./TurnItem";

export function MessageList({
  sessionId,
  turns,
  queuedInputs,
  pendingQuestion,
  interruptedRun,
  compactProcess,
  dark,
  canRetry = true,
  canRewind = false,
  hasMoreEarlier = false,
  earlierCount = 0,
  loadingEarlier = false,
  earlierError,
  userTurnOffset = 0,
  onLoadEarlier,
  onQuote,
  onRetry,
  onRewindTurn,
  onAnswerQuestion,
  onDismissQuestion,
  onResumeInterrupted,
  onDismissInterrupted,
  onWithdrawQueued,
  onPromoteQueued,
  footerSlot,
  scrollRefOut,
}: {
  sessionId: string;
  turns: ChatTurn[];
  queuedInputs?: HostQueuedInputDto[];
  pendingQuestion: HostPendingQuestionDto | null;
  interruptedRun?: HostInterruptedRunDto | null;
  compactProcess: boolean;
  dark: boolean;
  canRetry?: boolean;
  canRewind?: boolean;
  hasMoreEarlier?: boolean;
  earlierCount?: number;
  loadingEarlier?: boolean;
  earlierError?: string | null;
  userTurnOffset?: number;
  onLoadEarlier?: () => Promise<void> | void;
  onQuote: (text: string) => void;
  onRetry: () => void;
  onRewindTurn?: (turnIndex: number, rawText: string) => void;
  onAnswerQuestion: (requestId: string, answers: QuestionAnswerInput[]) => Promise<void>;
  onDismissQuestion: (requestId: string) => Promise<void>;
  onResumeInterrupted?: () => Promise<void> | void;
  onDismissInterrupted?: () => Promise<void> | void;
  onWithdrawQueued?: (kind: "steer" | "follow_up", text: string) => Promise<void> | void;
  onPromoteQueued?: (text: string) => Promise<void> | void;
  footerSlot?: ReactNode;
  scrollRefOut?: React.MutableRefObject<(() => void) | null>;
}) {
  const { t } = useI18n();
  const [interruptedAction, setInterruptedAction] = useState<"resume" | "dismiss" | null>(null);
  const [interruptedError, setInterruptedError] = useState<string | null>(null);
  const hasLiveRun = useStreamStore((s) => Boolean(s.activeBySession[sessionId]));
  const isStreaming = useStreamStore((s) => Boolean(s.activeBySession[sessionId]?.streaming));
  const queuedTrigger = (queuedInputs ?? []).map((q) => `${q.kind}:${q.text.slice(0, 16)}`).join("|");
  const tailTurnId = turns[turns.length - 1]?.id ?? "";
  const headTurnId = turns[0]?.id ?? "";

  const {
    scrollRef,
    contentRef,
    showJumpToBottom,
    snapToBottom,
    disengageFollowing,
    scheduleStickToBottom,
  } = useChatScroll(
    sessionId,
    `${tailTurnId}:${pendingQuestion?.requestId ?? ""}:${queuedTrigger}`,
    {
      isStreaming,
    },
  );

  if (scrollRefOut) {
    scrollRefOut.current = snapToBottom;
  }

  const prependAnchorRef = useRef<{
    scrollHeight: number;
    scrollTop: number;
    prevHeadId: string;
  } | null>(null);

  const handleLoadEarlierClick = useCallback(() => {
    if (!onLoadEarlier || loadingEarlier) return;
    const el = scrollRef.current;
    disengageFollowing();
    if (el) {
      prependAnchorRef.current = {
        scrollHeight: el.scrollHeight,
        scrollTop: el.scrollTop,
        prevHeadId: headTurnId,
      };
    }
    void onLoadEarlier();
  }, [disengageFollowing, headTurnId, loadingEarlier, onLoadEarlier, scrollRef]);

  useLayoutEffect(() => {
    const anchor = prependAnchorRef.current;
    if (!anchor || headTurnId === anchor.prevHeadId) return;
    prependAnchorRef.current = null;
    const el = scrollRef.current;
    if (!el) return;
    const delta = el.scrollHeight - anchor.scrollHeight;
    if (delta > 0) {
      el.scrollTop = anchor.scrollTop + delta;
    }
  }, [headTurnId, scrollRef, turns.length]);

  const shouldVirtualize = turns.length > 30;
  const virtualizer = useVirtualizer({
    count: shouldVirtualize ? turns.length : 0,
    getScrollElement: () => scrollRef.current,
    estimateSize: () => 136,
    overscan: 6,
    getItemKey: (index) => turns[index]?.id ?? index,
  });

  const [activeTurnId, setActiveTurnId] = useState<string | null>(null);
  const handleJumpToIndex = useCallback(
    (idx: number) => {
      const targetId = turns[idx]?.id ?? null;
      setActiveTurnId(targetId);
      if (shouldVirtualize) {
        virtualizer.scrollToIndex(idx, { align: "start" });
      } else if (targetId) {
        const el = contentRef.current?.querySelector(`[data-turn-id="${CSS.escape(targetId)}"]`);
        el?.scrollIntoView({ behavior: "smooth", block: "start" });
      }
    },
    [contentRef, shouldVirtualize, turns, virtualizer],
  );

  const lastAssistantId = useMemo(() => {
    for (let i = turns.length - 1; i >= 0; i--) {
      if (turns[i].role === "assistant") return turns[i].id;
    }
    return "";
  }, [turns]);

  const userTurnIndices = useMemo(() => {
    const out: Array<number | undefined> = new Array(turns.length);
    let userCount = userTurnOffset - 1;
    for (let i = 0; i < turns.length; i++) {
      const turn = turns[i];
      if (turn.summary) {
        out[i] = undefined;
      } else if (turn.role === "user") {
        userCount += 1;
        out[i] = userCount;
      } else {
        out[i] = userCount >= 0 ? userCount : undefined;
      }
    }
    return out;
  }, [turns, userTurnOffset]);

  return (
    <div className="relative flex min-h-0 flex-1 flex-col">
      <div ref={scrollRef} className="pi-chat-gutter pi-scroll-shadow pi-chat-scroll-fade min-h-0 flex-1">
        <div ref={contentRef} className="mx-auto w-full max-w-[760px] pt-4 pb-16">
          {(hasMoreEarlier || Boolean(earlierError)) && onLoadEarlier && (
            <div className="mb-3 flex flex-col items-center gap-1.5">
              {hasMoreEarlier && (
                <button
                  type="button"
                  disabled={loadingEarlier}
                  onClick={handleLoadEarlierClick}
                  className="inline-flex h-8 items-center gap-1.5 rounded-[7px] px-3 text-[12px] font-medium transition-colors hover:bg-[var(--pi-hover)] disabled:opacity-60"
                  style={{
                    background: "var(--pi-paper)",
                    color: "var(--pi-ink-secondary)",
                    border: "0.5px solid var(--pi-hairline)",
                  }}
                >
                  {loadingEarlier && (
                    <IconLoader2 size={13} className="animate-spin" style={{ color: "var(--pi-accent)" }} />
                  )}
                  <span>
                    {loadingEarlier
                      ? t("common.loading")
                      : t("chat.loadEarlier", { count: Math.max(1, earlierCount) })}
                  </span>
                </button>
              )}
              {earlierError && (
                <div className="flex items-center gap-2 text-[12px]" style={{ color: "var(--pi-danger)" }}>
                  <span>{earlierError}</span>
                  <button
                    type="button"
                    onClick={handleLoadEarlierClick}
                    className="underline hover:opacity-80"
                  >
                    {t("chat.retry")}
                  </button>
                </div>
              )}
            </div>
          )}
          {shouldVirtualize ? (
            <div
              className="relative w-full"
              style={{ height: `${virtualizer.getTotalSize()}px` }}
            >
              {virtualizer.getVirtualItems().map((vRow) => {
                const turn = turns[vRow.index];
                if (!turn) return null;
                return (
                  <div
                    key={vRow.key}
                    data-index={vRow.index}
                    data-turn-id={turn.id}
                    ref={virtualizer.measureElement}
                    className="absolute top-0 left-0 w-full"
                    style={{ transform: `translateY(${vRow.start}px)` }}
                  >
                    <TurnItem
                      turn={turn}
                      sessionId={sessionId}
                      userTurnIndex={userTurnIndices[vRow.index]}
                      isLastAssistant={turn.id === lastAssistantId && !hasLiveRun}
                      compactProcess={compactProcess}
                      dark={dark}
                      canRetry={canRetry}
                      canRewind={canRewind && !isStreaming}
                      onQuote={onQuote}
                      onRetry={onRetry}
                      onRewindTurn={onRewindTurn}
                    />
                  </div>
                );
              })}
            </div>
          ) : (
            <div className="w-full">
              {turns.map((turn, idx) => (
                <div key={turn.id} data-turn-id={turn.id} className="w-full">
                  <TurnItem
                    turn={turn}
                    sessionId={sessionId}
                    userTurnIndex={userTurnIndices[idx]}
                    isLastAssistant={turn.id === lastAssistantId && !hasLiveRun}
                    compactProcess={compactProcess}
                    dark={dark}
                    canRetry={canRetry}
                    canRewind={canRewind && !isStreaming}
                    onQuote={onQuote}
                    onRetry={onRetry}
                    onRewindTurn={onRewindTurn}
                  />
                </div>
              ))}
            </div>
          )}

          <StreamingTurnView
            sessionId={sessionId}
            compactProcess={compactProcess}
            dark={dark}
            canRetry={canRetry}
            onQuote={onQuote}
            onRetry={onRetry}
            onLayoutTick={scheduleStickToBottom}
          />

          {queuedInputs && queuedInputs.length > 0 && (
            <div className="w-full space-y-4 py-2">
              {queuedInputs.map((queued, idx) => {
                const isFollowUp = queued.kind === "follow_up";
                return (
                  <div
                    key={`${queued.kind}-${idx}-${queued.text.slice(0, 16)}`}
                    data-ui-id="MessageList > QueuedUserBubble"
                    className="flex flex-col items-end gap-1.5"
                  >
                    <div
                      className="pi-user-bubble max-w-[78%] whitespace-pre-wrap opacity-[0.88]"
                      style={{
                        fontSize: "calc(14.5px * var(--pi-chat-scale))",
                        lineHeight: 1.6,
                      }}
                    >
                      {queued.text}
                    </div>
                    <div
                      className="flex items-center gap-2.5 pr-1 text-[11.5px]"
                      style={{ color: "var(--pi-ink-tertiary)" }}
                    >
                      <span>
                        {isFollowUp ? t("chat.followUpPendingHint") : t("chat.steerPendingHint")}
                      </span>
                      {isFollowUp && onPromoteQueued && (
                        <button
                          type="button"
                          onClick={() => void onPromoteQueued(queued.text)}
                          className="font-medium transition-opacity hover:opacity-80"
                          style={{ color: "var(--pi-accent)" }}
                        >
                          {t("chat.promoteToSteer")}
                        </button>
                      )}
                      {onWithdrawQueued && (
                        <button
                          type="button"
                          onClick={() => void onWithdrawQueued(queued.kind, queued.text)}
                          className="transition-colors hover:text-[var(--pi-ink)]"
                          style={{ color: "var(--pi-ink-secondary)" }}
                        >
                          {t("chat.withdrawQueued")}
                        </button>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          )}

          {interruptedRun && !hasLiveRun && onResumeInterrupted && onDismissInterrupted && (
            <div
              data-ui-id="MessageList > InterruptedRunCard"
              className="my-3.5 rounded-[12px] px-4 py-3.5"
              style={{
                background: "var(--pi-surface)",
                boxShadow:
                  "0 2px 14px -6px rgba(15, 23, 42, 0.1), 0 0 0 1px var(--pi-canvas-border)",
              }}
            >
              <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
                <div className="min-w-0 space-y-1">
                  <div className="flex items-center gap-2">
                    <StatusDot tone="warning" />
                    <span className="text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
                      {t("chat.interruptedTitle")}
                    </span>
                  </div>
                  <div
                    className="text-[12px] leading-[1.55]"
                    style={{ color: "var(--pi-ink-secondary)" }}
                  >
                    {interruptedRun.lastToolName
                      ? t("chat.interruptedDescTool", { tool: interruptedRun.lastToolName })
                      : t("chat.interruptedDesc")}
                  </div>
                </div>
                <div className="flex shrink-0 items-center gap-1.5 self-end sm:self-center">
                  <Button
                    variant="ghost"
                    size="sm"
                    disabled={interruptedAction !== null}
                    onClick={() => {
                      if (interruptedAction !== null) return;
                      setInterruptedAction("dismiss");
                      setInterruptedError(null);
                      void Promise.resolve(onDismissInterrupted())
                        .catch((err) => {
                          setInterruptedError(
                            err instanceof Error ? err.message : t("chat.interruptedFailed"),
                          );
                        })
                        .finally(() => setInterruptedAction(null));
                    }}
                  >
                    {t("chat.interruptedDismiss")}
                  </Button>
                  <Button
                    variant="primary"
                    size="sm"
                    disabled={interruptedAction !== null}
                    onClick={() => {
                      if (interruptedAction !== null) return;
                      setInterruptedAction("resume");
                      setInterruptedError(null);
                      void Promise.resolve(onResumeInterrupted())
                        .catch((err) => {
                          setInterruptedError(
                            err instanceof Error ? err.message : t("chat.interruptedFailed"),
                          );
                        })
                        .finally(() => setInterruptedAction(null));
                    }}
                  >
                    {interruptedAction === "resume" && (
                      <IconLoader2 size={13} className="animate-spin" />
                    )}
                    <span>
                      {interruptedAction === "resume"
                        ? t("chat.interruptedResuming")
                        : t("chat.interruptedResume")}
                    </span>
                  </Button>
                </div>
              </div>
              {interruptedError && (
                <div className="mt-2.5">
                  <NoticeBar tone="danger" message={interruptedError} />
                </div>
              )}
            </div>
          )}

          {pendingQuestion && (
            <AskQuestionCard
              key={pendingQuestion.requestId}
              question={pendingQuestion}
              onSubmit={onAnswerQuestion}
              onDismiss={onDismissQuestion}
            />
          )}

          {footerSlot}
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
            color: "var(--pi-ink)",
            border: "1px solid var(--pi-canvas-border)",
            boxShadow: "var(--pi-composer-shadow)",
          }}
        >
          <IconArrowDown size={16} stroke={1.8} />
        </button>
      )}

      <MessageAnchorRail
        turns={turns}
        activeTurnId={activeTurnId}
        onJumpToIndex={handleJumpToIndex}
      />
    </div>
  );
}
