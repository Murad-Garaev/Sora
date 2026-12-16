import { type RefObject, useCallback, useRef, useState } from "react";

export interface ScopedContainerLike<TNode = unknown> {
  contains(node: TNode | null): boolean;
}

export interface ScopedSelectionLike<TNode = unknown> {
  isCollapsed: boolean;
  anchorNode: TNode | null;
  focusNode: TNode | null;
  toString(): string;
}

export function readScopedSelection<TNode = Node>(
  container: ScopedContainerLike<TNode> | null | undefined,
  selection: ScopedSelectionLike<TNode> | null | undefined,
): string | null {
  if (!container || !selection || selection.isCollapsed) return null;
  const text = selection.toString();
  if (!text.trim()) return null;
  const touchesContainer =
    (selection.anchorNode !== null && container.contains(selection.anchorNode)) ||
    (selection.focusNode !== null && container.contains(selection.focusNode));
  return touchesContainer ? text : null;
}

export function resolveContextCopyText(
  selectedText: string | null | undefined,
  fallbackText: string | null | undefined,
): string | null {
  if (selectedText && selectedText.trim().length > 0) {
    return selectedText;
  }
  const fallback = fallbackText ?? "";
  return fallback.length > 0 ? fallback : null;
}

export function resolveContextQuoteText(
  selectedText: string | null | undefined,
  fallbackText: string | null | undefined,
  fallbackMaxLen = 140,
): string | null {
  const trimmedSelected = selectedText?.trim() ?? "";
  if (trimmedSelected.length > 0) {
    return trimmedSelected;
  }
  const trimmedFallback = (fallbackText ?? "").trim();
  if (trimmedFallback.length === 0) return null;
  return trimmedFallback.slice(0, fallbackMaxLen);
}

export function useScopedSelection<T extends HTMLElement = HTMLDivElement>(
  externalRef?: RefObject<T | null>,
) {
  const internalRef = useRef<T | null>(null);
  const containerRef = externalRef ?? internalRef;
  const selectedRef = useRef<string | null>(null);
  const [selectedText, setSelectedText] = useState<string | null>(null);

  const captureSelection = useCallback(() => {
    const next = readScopedSelection(containerRef.current, window.getSelection());
    selectedRef.current = next;
    setSelectedText(next);
    return next;
  }, [containerRef]);

  const handleMenuOpenChange = useCallback(
    (open: boolean) => {
      if (open) {
        if (selectedRef.current === null) {
          const next = readScopedSelection(containerRef.current, window.getSelection());
          selectedRef.current = next;
          setSelectedText(next);
        }
      } else {
        selectedRef.current = null;
        setSelectedText(null);
      }
    },
    [containerRef],
  );

  const resolveCopyText = useCallback(
    (fallbackText: string | null | undefined) =>
      resolveContextCopyText(selectedRef.current ?? selectedText, fallbackText),
    [selectedText],
  );

  const resolveQuoteText = useCallback(
    (fallbackText: string | null | undefined, fallbackMaxLen = 140) =>
      resolveContextQuoteText(selectedRef.current ?? selectedText, fallbackText, fallbackMaxLen),
    [selectedText],
  );

  return {
    containerRef,
    selectedText,
    captureSelection,
    handleMenuOpenChange,
    resolveCopyText,
    resolveQuoteText,
  };
}
