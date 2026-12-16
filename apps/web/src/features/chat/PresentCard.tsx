import { useEffect, useState } from "react";
import { IconBrowser, IconMovie } from "@tabler/icons-react";
import type { HostDispatchedCardDto, PresentedItem } from "../../api/types";
import { useI18n } from "../../i18n";
import { useConnectionStore } from "../../stores/connectionStore";
import { useSessionStore } from "../../stores/sessionStore";
import { useSuperStore } from "../../stores/superStore";
import { useWorkbenchStore } from "../../stores/workbenchStore";
import { Button } from "../../ui";
import { BrandIcon } from "../shared/BrandAssets";

const VIDEO_EXT_RE = /\.(mp4|webm|mov|m4v|mkv)$/i;
const HTML_EXT_RE = /\.html?$/i;

function isHtmlDeliverable(item: PresentedItem): boolean {
  const mime = (item.mime ?? "").toLowerCase();
  return item.type === "html" || mime === "text/html" || HTML_EXT_RE.test(item.name || item.path || "");
}

function isVideoDeliverable(item: PresentedItem): boolean {
  const mime = (item.mime ?? "").toLowerCase();
  return item.type === "video" || mime.startsWith("video/") || VIDEO_EXT_RE.test(item.name || item.path || "");
}

function triggerBlobDownload(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement("a");
  anchor.href = url;
  anchor.download = filename;
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1200);
}

export interface PresentGroupContext {
  groupId: string;
  botRef: string;
}

function openPresentedPreview(
  sessionId: string,
  item: PresentedItem,
  groupContext?: PresentGroupContext,
): void {
  if (!item.path && !item.artifactId) return;
  if (groupContext) {
    useWorkbenchStore.getState().openFileInPreview({
      source: "group-artifact",
      groupId: groupContext.groupId,
      botRef: groupContext.botRef,
      artifactId: item.artifactId,
      path: item.path ?? "",
      name: item.name || item.title || "artifact",
      mime: item.mime,
    });
    return;
  }
  useWorkbenchStore.getState().openFileInPreview({
    source: "artifact",
    sessionId,
    artifactId: item.artifactId,
    path: item.path ?? "",
    name: item.name || item.title || "artifact",
    mime: item.mime,
  });
}

function ImageArtifactCard({
  sessionId,
  item,
  fetchArtifact,
  groupContext,
}: {
  sessionId: string;
  item: PresentedItem;
  fetchArtifact?: (item: PresentedItem, download: boolean) => Promise<Blob>;
  groupContext?: PresentGroupContext;
}) {
  const { t } = useI18n();
  const client = useConnectionStore((s) => s.client);
  const [srcUrl, setSrcUrl] = useState<string | null>(null);
  const [error, setError] = useState(false);

  useEffect(() => {
    setError(false);
    setSrcUrl(null);
    if ((!client && !fetchArtifact) || (!item.path && !item.artifactId)) return;
    let revoked = false;
    let createdUrl: string | null = null;
    const loader = fetchArtifact
      ? fetchArtifact(item, false)
      : client!.fetchSessionArtifact(sessionId, item.path ?? "", false, item.artifactId);
    void loader
      .then((blob) => {
        if (revoked) return;
        createdUrl = URL.createObjectURL(blob);
        setSrcUrl(createdUrl);
      })
      .catch(() => {
        if (!revoked) setError(true);
      });

    return () => {
      revoked = true;
      if (createdUrl) URL.revokeObjectURL(createdUrl);
    };
  }, [client, fetchArtifact, item.path, item.artifactId, item.name, sessionId]);

  const handleDownload = async () => {
    if ((!client && !fetchArtifact) || (!item.path && !item.artifactId)) return;
    try {
      const blob = fetchArtifact
        ? await fetchArtifact(item, true)
        : await client!.fetchSessionArtifact(sessionId, item.path ?? "", true, item.artifactId);
      triggerBlobDownload(blob, item.name);
    } catch (err) {
      useSessionStore.setState({
        actionError: err instanceof Error ? err.message : "Failed to download file",
      });
    }
  };

  const handleOpenPreview = () => {
    openPresentedPreview(sessionId, item, groupContext);
  };

  return (
    <div
      className="overflow-hidden rounded-[14px]"
      style={{
        background: "var(--pi-canvas)",
        border: "1px solid var(--pi-canvas-border)",
      }}
    >
      {srcUrl ? (
        <button type="button" onClick={handleOpenPreview} className="block w-full">
          <img
            src={srcUrl}
            alt={item.title || item.name}
            className="max-h-[360px] w-full object-contain"
            style={{ background: "var(--pi-code-bg)" }}
          />
        </button>
      ) : (
        <div
          className="flex h-32 items-center justify-center gap-2 text-[12.5px]"
          style={{ color: "var(--pi-ink-tertiary)" }}
        >
          <BrandIcon name="file/image" size={18} />
          <span>{error ? t("present.cardUnavailable") : t("common.loading")}</span>
        </div>
      )}
      <div
        className="flex items-center justify-between gap-2 px-3 py-2"
        style={{ borderTop: "0.5px solid var(--pi-hairline)" }}
      >
        <span className="truncate text-[12.5px] font-medium" style={{ color: "var(--pi-ink)" }}>
          {item.title || item.name}
        </span>
        {(item.path || item.artifactId) && (
          <Button variant="ghost" size="sm" onClick={() => void handleDownload()}>
            <BrandIcon name="action/download" size={14} />
            <span>{t("present.download")}</span>
          </Button>
        )}
      </div>
    </div>
  );
}

function DispatchedCardRow({
  sessionId,
  item,
}: {
  sessionId: string;
  item: PresentedItem;
}) {
  const client = useConnectionStore((s) => s.client);
  const presentedCards = useSuperStore((s) => s.state?.presentedCards);
  const cardId = item.id ?? "";
  const storePayload = cardId ? presentedCards?.[cardId] : undefined;
  const [fetchedCard, setFetchedCard] = useState<HostDispatchedCardDto | null>(null);
  const [expanded, setExpanded] = useState(false);

  useEffect(() => {
    if (!client || !cardId || sessionId !== "__super__" || storePayload !== undefined) return;
    let cancelled = false;
    void client
      .getSuperCard(cardId)
      .then((res) => {
        if (!cancelled) setFetchedCard(res);
      })
      .catch(() => void 0);
    return () => {
      cancelled = true;
    };
  }, [cardId, client, sessionId, storePayload]);

  const rawPayload = storePayload !== undefined ? storePayload : fetchedCard?.payload;
  const payloadObj =
    rawPayload && typeof rawPayload === "object" && !Array.isArray(rawPayload)
      ? (rawPayload as Record<string, unknown>)
      : null;
  const title =
    (payloadObj && typeof payloadObj.title === "string" && payloadObj.title.trim()) ||
    fetchedCard?.title ||
    item.title ||
    item.name;
  const toolLabel =
    (payloadObj && typeof payloadObj.toolName === "string" && payloadObj.toolName.trim()) ||
    fetchedCard?.toolName ||
    "";
  const outputPreview =
    (payloadObj && typeof payloadObj.outputText === "string" && payloadObj.outputText.trim()) ||
    fetchedCard?.outputText ||
    (payloadObj ? JSON.stringify(payloadObj, null, 2) : "");

  return (
    <div
      className="rounded-[14px] px-3.5 py-2.5"
      style={{
        background: "var(--pi-chrome)",
        border: "1px solid var(--pi-canvas-border)",
      }}
    >
      <button
        type="button"
        onClick={() => setExpanded((v) => !v)}
        className="flex w-full items-center justify-between gap-2 text-left"
      >
        <div className="flex min-w-0 items-center gap-2.5">
          <BrandIcon name="file/plain" size={16} style={{ color: "var(--pi-accent)" }} />
          <div className="min-w-0">
            <div className="truncate text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
              {title}
            </div>
            {toolLabel && (
              <div className="truncate text-[11px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                {toolLabel}
              </div>
            )}
          </div>
        </div>
      </button>
      {expanded && outputPreview && (
        <pre
          className="mt-2 max-h-60 overflow-auto rounded-[10px] p-2.5 text-[11.5px] whitespace-pre-wrap"
          style={{
            background: "var(--pi-code-bg)",
            color: "var(--pi-ink-secondary)",
            fontFamily: "var(--pi-font-mono)",
          }}
        >
          {outputPreview}
        </pre>
      )}
    </div>
  );
}

export function PresentCard({
  sessionId,
  items,
  fetchArtifact,
  groupContext,
}: {
  sessionId: string;
  items: PresentedItem[];
  fetchArtifact?: (item: PresentedItem, download: boolean) => Promise<Blob>;
  groupContext?: PresentGroupContext;
}) {
  const { t } = useI18n();
  const client = useConnectionStore((s) => s.client);

  const handleDownload = async (item: PresentedItem) => {
    if ((!client && !fetchArtifact) || (!item.path && !item.artifactId)) return;
    try {
      const blob = fetchArtifact
        ? await fetchArtifact(item, true)
        : await client!.fetchSessionArtifact(sessionId, item.path ?? "", true, item.artifactId);
      triggerBlobDownload(blob, item.name);
    } catch (err) {
      useSessionStore.setState({
        actionError: err instanceof Error ? err.message : "Failed to download file",
      });
    }
  };

  const handleOpenPreview = (item: PresentedItem) => {
    openPresentedPreview(sessionId, item, groupContext);
  };

  return (
    <div className="my-2.5 space-y-2">
      {items.map((item, idx) => {
        if (item.type === "card" && item.id) {
          return <DispatchedCardRow key={`card-${item.id}-${idx}`} sessionId={sessionId} item={item} />;
        }
        const hasTarget = Boolean(item.path || item.artifactId);
        if (item.type === "image" && hasTarget) {
          return (
            <ImageArtifactCard
              key={`${item.path || item.artifactId}-${idx}`}
              sessionId={sessionId}
              item={item}
              fetchArtifact={fetchArtifact}
              groupContext={groupContext}
            />
          );
        }
        const isHtml = hasTarget && isHtmlDeliverable(item);
        const isVideo = hasTarget && !isHtml && isVideoDeliverable(item);
        return (
          <div
            key={`${item.path || item.artifactId || item.id || item.name}-${idx}`}
            className="flex items-center justify-between gap-3 rounded-[14px] px-3.5 py-2.5 transition-[background-color,border-color] duration-150"
            style={{
              background: "var(--pi-chrome)",
              border: "1px solid var(--pi-canvas-border)",
            }}
          >
            <button
              type="button"
              disabled={!hasTarget}
              onClick={() => handleOpenPreview(item)}
              className="flex min-w-0 flex-1 items-center gap-2.5 text-left"
            >
              <div
                className="flex h-6 w-6 shrink-0 items-center justify-center"
                style={{
                  color: isHtml || isVideo ? "var(--pi-accent)" : "var(--pi-ink-secondary)",
                }}
              >
                {isHtml ? (
                  <IconBrowser size={16} stroke={1.7} />
                ) : isVideo ? (
                  <IconMovie size={16} stroke={1.7} />
                ) : (
                  <BrandIcon name="file/plain" size={16} />
                )}
              </div>
              <div className="min-w-0">
                <div className="truncate text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
                  {item.title || item.name}
                </div>
                {(isHtml || isVideo) ? (
                  <div className="truncate text-[11px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                    {isHtml ? t("present.htmlDesc") : t("present.videoDesc")}
                  </div>
                ) : (
                  item.path && (
                    <div
                      className="truncate text-[11px]"
                      style={{ color: "var(--pi-ink-tertiary)", fontFamily: "var(--pi-font-mono)" }}
                    >
                      {item.path}
                    </div>
                  )
                )}
              </div>
            </button>
            {hasTarget && (
              <div className="flex shrink-0 items-center gap-1">
                <Button variant={isHtml || isVideo ? "primary" : "secondary"} size="sm" onClick={() => handleOpenPreview(item)}>
                  <BrandIcon name="navigation/external_link" size={13.5} />
                  <span>
                    {isHtml
                      ? t("present.previewInWorkbench")
                      : isVideo
                        ? t("present.playInWorkbench")
                        : t("present.open")}
                  </span>
                </Button>
                <Button variant="ghost" size="sm" onClick={() => void handleDownload(item)}>
                  <BrandIcon name="action/download" size={14} />
                </Button>
              </div>
            )}
          </div>
        );
      })}
    </div>
  );
}
