import { describe, expect, it } from "vitest";
import type { HostCustomModelDto } from "../api/types";
import {
  formatCostSummary,
  formatTokenCount,
  mergeDiscoveredCustomModels,
  nextDuplicateModelId,
  parseCompatJson,
  serializeCustomProviderDraft,
  updateCompatKey,
  validateCustomProviderDraft,
} from "../features/settings/customProviderUtils";

describe("customProviderUtils", () => {
  it("merges discovered models non-destructively while keeping capabilities", () => {
    const existing: HostCustomModelDto[] = [
      {
        id: "m1",
        name: "My Custom M1",
        contextWindow: 64000,
        maxTokens: 4096,
        supportsImages: true,
        reasoning: true,
        thinkingLevels: ["OFF", "HIGH"],
      },
    ];
    const discovered: HostCustomModelDto[] = [
      {
        id: "m1",
        name: "Server M1",
        contextWindow: 128000,
        maxTokens: 8192,
        supportsImages: false,
        reasoning: false,
        thinkingLevels: [],
      },
      {
        id: "m2",
        name: "Vision R1",
        contextWindow: 200000,
        maxTokens: 32768,
        supportsImages: true,
        reasoning: true,
        thinkingLevels: [],
        cost: { input: 1.5, output: 6, cacheRead: 0, cacheWrite: 0 },
      },
    ];

    const merged = mergeDiscoveredCustomModels(existing, discovered);
    expect(merged).toHaveLength(2);
    expect(merged[0]).toEqual(existing[0]);
    expect(merged[1]?.id).toBe("m2");
    expect(merged[1]?.supportsImages).toBe(true);
    expect(merged[1]?.reasoning).toBe(true);
    expect(merged[1]?.thinkingLevels).toEqual(["OFF", "LOW", "MEDIUM", "HIGH"]);
    expect(merged[1]?.cost?.input).toBe(1.5);
  });

  it("parses and updates compat JSON without losing unknown keys", () => {
    expect(parseCompatJson("   ")).toEqual({ value: null, error: false });
    expect(parseCompatJson("[]").error).toBe(true);
    expect(parseCompatJson("{bad").error).toBe(true);

    const initial = JSON.stringify({
      openRouterRouting: { order: ["anthropic"] },
      supportsDeveloperRole: false,
    });
    const updated = updateCompatKey(initial, "thinkingFormat", "qwen");
    expect(parseCompatJson(updated).value).toEqual({
      openRouterRouting: { order: ["anthropic"] },
      supportsDeveloperRole: false,
      thinkingFormat: "qwen",
    });

    const cleared = updateCompatKey(updated, "supportsDeveloperRole", undefined);
    expect(parseCompatJson(cleared).value).toEqual({
      openRouterRouting: { order: ["anthropic"] },
      thinkingFormat: "qwen",
    });

    // Preserves invalid JSON unchanged instead of wiping it
    const invalidRaw = "{broken json";
    expect(updateCompatKey(invalidRaw, "thinkingFormat", "openai")).toBe(invalidRaw);
  });

  it("validates drafts cleanly and allows keyless local providers", () => {
    const validKeyless = validateCustomProviderDraft({
      name: "Ollama",
      baseUrl: "http://127.0.0.1:11434/v1",
      compatJson: "",
      models: [
        {
          id: "qwen3",
          name: "Qwen3",
          contextWindow: 65536,
          maxTokens: 8192,
          supportsImages: false,
          reasoning: true,
          thinkingLevels: ["OFF", "HIGH"],
        },
      ],
    });
    expect(validKeyless).toBeNull();

    expect(
      validateCustomProviderDraft({
        name: "Ollama",
        baseUrl: "http://127.0.0.1:11434/v1",
        compatJson: "{bad",
        models: [{ id: "qwen3", name: "Qwen3", supportsImages: false, reasoning: false, thinkingLevels: [] }],
      }),
    ).toBe("providers.customErrorCompatJson");

    expect(
      validateCustomProviderDraft({
        name: "Ollama",
        baseUrl: "http://127.0.0.1:11434/v1",
        compatJson: "",
        models: [{ id: "qwen3", name: "Qwen3", supportsImages: false, reasoning: true, thinkingLevels: [] }],
      }),
    ).toBe("providers.customErrorThinkingLevels");

    expect(
      validateCustomProviderDraft({
        name: "Ollama",
        baseUrl: "http://127.0.0.1:11434/v1",
        compatJson: "",
        models: [{ id: "qwen3", name: "Qwen3", supportsImages: false, reasoning: false, thinkingLevels: [], baseUrl: "ftp://bad" }],
      }),
    ).toBe("providers.customErrorModelBaseUrl");

    expect(
      validateCustomProviderDraft({
        name: "Ollama",
        baseUrl: "http://127.0.0.1:11434/v1",
        compatJson: "",
        models: [
          { id: "qwen3", name: "Qwen3", supportsImages: false, reasoning: false, thinkingLevels: [] },
          { id: "qwen3", name: "Qwen3 Dup", supportsImages: false, reasoning: false, thinkingLevels: [] },
        ],
      }),
    ).toBe("providers.customErrorDuplicateModelId");

    expect(
      nextDuplicateModelId("m1", [
        { id: "m1", name: "M1", supportsImages: false, reasoning: false, thinkingLevels: [] },
      ]),
    ).toBe("m1-copy");
    expect(
      nextDuplicateModelId("m1", [
        { id: "m1", name: "M1", supportsImages: false, reasoning: false, thinkingLevels: [] },
        { id: "m1-copy", name: "M1 copy", supportsImages: false, reasoning: false, thinkingLevels: [] },
      ]),
    ).toBe("m1-copy-2");
  });

  it("detects per-model field mutations in serialized draft key", () => {
    const base = {
      name: "Custom",
      api: "openai-completions",
      baseUrl: "https://api.example.com/v1",
      headers: { "X-A": "1" },
      authHeader: false,
      compat: null,
      models: [
        {
          id: "m1",
          name: "M1",
          contextWindow: 128000,
          maxTokens: 16384,
          supportsImages: false,
          reasoning: false,
          thinkingLevels: [],
        },
      ],
    };
    const key1 = serializeCustomProviderDraft(base);
    const key2 = serializeCustomProviderDraft({
      ...base,
      models: [{ ...base.models[0]!, supportsImages: true }],
    });
    const key3 = serializeCustomProviderDraft({
      ...base,
      models: [{ ...base.models[0]!, compat: { thinkingFormat: "qwen" } }],
    });
    expect(key1).not.toBe(key2);
    expect(key1).not.toBe(key3);
    expect(formatTokenCount(128000)).toBe("128K");
    expect(formatTokenCount(1000000)).toBe("1M");
    expect(formatCostSummary({ input: 1.5, output: 6, cacheRead: 0, cacheWrite: 0 })).toBe("$1.5/$6");
    expect(formatCostSummary({ input: 0, output: 0, cacheRead: 0, cacheWrite: 0 })).toBeNull();
  });
});
