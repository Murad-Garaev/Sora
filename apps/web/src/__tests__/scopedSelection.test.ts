import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import {
  readScopedSelection,
  resolveContextCopyText,
  resolveContextQuoteText,
  type ScopedContainerLike,
} from "../features/chat/useScopedSelection";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const srcRoot = path.resolve(__dirname, "..");

function makeContainer(ownedNodes: Set<unknown>): ScopedContainerLike<unknown> {
  return {
    contains(node: unknown) {
      return ownedNodes.has(node);
    },
  };
}

describe("scoped selection for right-click context menus", () => {
  it("captures selection when highlighted inside the right-clicked container", () => {
    const nodeInTurnA = { id: "a" };
    const turnA = makeContainer(new Set([nodeInTurnA]));

    const selected = readScopedSelection(turnA, {
      isCollapsed: false,
      anchorNode: nodeInTurnA,
      focusNode: nodeInTurnA,
      toString: () => "selected snippet",
    });

    expect(selected).toBe("selected snippet");
  });

  it("ignores selection inside a different turn or collapsed/whitespace selections", () => {
    const nodeInTurnA = { id: "a" };
    const nodeInTurnB = { id: "b" };
    const turnB = makeContainer(new Set([nodeInTurnB]));

    expect(
      readScopedSelection(turnB, {
        isCollapsed: false,
        anchorNode: nodeInTurnA,
        focusNode: nodeInTurnA,
        toString: () => "stale selection from turn A",
      }),
    ).toBeNull();

    expect(
      readScopedSelection(turnB, {
        isCollapsed: true,
        anchorNode: nodeInTurnB,
        focusNode: nodeInTurnB,
        toString: () => "collapsed",
      }),
    ).toBeNull();

    expect(
      readScopedSelection(turnB, {
        isCollapsed: false,
        anchorNode: nodeInTurnB,
        focusNode: nodeInTurnB,
        toString: () => "   \n  ",
      }),
    ).toBeNull();
  });

  it("supports partial selection overlap touching the container", () => {
    const nodeInside = { id: "code" };
    const nodeOutside = { id: "prose" };
    const codeContainer = makeContainer(new Set([nodeInside]));

    expect(
      readScopedSelection(codeContainer, {
        isCollapsed: false,
        anchorNode: nodeInside,
        focusNode: nodeOutside,
        toString: () => "partial code line",
      }),
    ).toBe("partial code line");
  });

  it("uses scoped selection when present and falls back to message display text", () => {
    expect(resolveContextCopyText("selected bit", "full turn body")).toBe("selected bit");
    expect(resolveContextCopyText(null, "clean user displayText")).toBe("clean user displayText");
    expect(resolveContextCopyText(null, "")).toBeNull();

    expect(resolveContextQuoteText("  quoted part  ", "full turn body", 10)).toBe("quoted part");
    expect(resolveContextQuoteText(null, "0123456789abcdef", 10)).toBe("0123456789");
    expect(resolveContextQuoteText(null, "   ", 140)).toBeNull();
  });

  it("removes SelectionReplyBar completely from codebase", () => {
    expect(fs.existsSync(path.join(srcRoot, "features", "chat", "SelectionReplyBar.tsx"))).toBe(false);

    const files: string[] = [];
    const walk = (dir: string) => {
      for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
        const full = path.join(dir, entry.name);
        if (entry.isDirectory()) {
          if (entry.name !== "__tests__") walk(full);
        } else if (entry.name.endsWith(".ts") || entry.name.endsWith(".tsx")) {
          files.push(full);
        }
      }
    };
    walk(srcRoot);
    const importers = files.filter((file) =>
      fs.readFileSync(file, "utf8").includes("SelectionReplyBar"),
    );
    expect(importers).toEqual([]);
  });
});
