import type { HostCustomModelCostDto, HostCustomModelDto } from "../../api/types";

export const CUSTOM_PROTOCOL_OPTIONS = [
  { value: "openai-completions", labelKey: "providers.customProtocolOpenAiCompletions" },
  { value: "openai-responses", labelKey: "providers.customProtocolOpenAiResponses" },
  { value: "anthropic-messages", labelKey: "providers.customProtocolAnthropic" },
  { value: "google-generative-ai", labelKey: "providers.customProtocolGoogle" },
  { value: "mistral-conversations", labelKey: "providers.customProtocolMistral" },
] as const;

export const THINKING_LEVELS = ["OFF", "LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"] as const;
export type ThinkingLevelName = (typeof THINKING_LEVELS)[number];

export const DEFAULT_REASONING_LEVELS: ThinkingLevelName[] = ["OFF", "LOW", "MEDIUM", "HIGH"];

export const COMPAT_THINKING_FORMATS = [
  "openai",
  "openrouter",
  "deepseek",
  "together",
  "baseten",
  "zai",
  "qwen",
  "chat-template",
  "qwen-chat-template",
  "string-thinking",
  "ant-ling",
] as const;

export const COMPAT_MAX_TOKENS_FIELDS = ["max_completion_tokens", "max_tokens"] as const;

export const COMPAT_BOOLEAN_KEYS = [
  "supportsDeveloperRole",
  "supportsStore",
  "supportsReasoningEffort",
  "supportsUsageInStreaming",
  "requiresReasoningContentOnAssistantMessages",
  "requiresToolResultName",
  "requiresAssistantAfterToolResult",
  "requiresThinkingAsText",
  "requiresNonNullAssistantContent",
  "supportsStrictMode",
] as const;

export interface HeaderRow {
  id: string;
  key: string;
  value: string;
}

export function headersMapToRows(map?: Record<string, string> | null): HeaderRow[] {
  if (!map) return [];
  return Object.entries(map).map(([key, value], idx) => ({
    id: `hdr-${idx}-${key}`,
    key,
    value,
  }));
}

export function rowsToHeadersMap(rows: HeaderRow[]): Record<string, string> {
  const out: Record<string, string> = {};
  for (const row of rows) {
    const k = row.key.trim();
    const v = row.value.trim();
    if (k && v) out[k] = v;
  }
  return out;
}

export function createEmptyCustomModel(id = ""): HostCustomModelDto {
  return {
    id,
    name: id,
    contextWindow: null,
    maxTokens: null,
    supportsImages: false,
    reasoning: false,
    thinkingLevels: [],
    api: null,
    baseUrl: null,
    cost: null,
    headers: {},
    compat: null,
  };
}

export function sanitizeCost(cost?: HostCustomModelCostDto | null): HostCustomModelCostDto | null {
  if (!cost) return null;
  const input = Number.isFinite(cost.input) && cost.input > 0 ? cost.input : 0;
  const output = Number.isFinite(cost.output) && cost.output > 0 ? cost.output : 0;
  const cacheRead = Number.isFinite(cost.cacheRead) && cost.cacheRead > 0 ? cost.cacheRead : 0;
  const cacheWrite = Number.isFinite(cost.cacheWrite) && cost.cacheWrite > 0 ? cost.cacheWrite : 0;
  if (input === 0 && output === 0 && cacheRead === 0 && cacheWrite === 0) return null;
  return { input, output, cacheRead, cacheWrite };
}

export function normalizeCustomModelsForSave(models: HostCustomModelDto[]): HostCustomModelDto[] {
  return models
    .map((m) => {
      const id = m.id.trim();
      if (!id) return null;
      const levels = m.reasoning
        ? m.thinkingLevels.filter((lvl) => (THINKING_LEVELS as readonly string[]).includes(lvl))
        : [];
      const headers: Record<string, string> = {};
      if (m.headers) {
        for (const [k, v] of Object.entries(m.headers)) {
          const ck = k.trim();
          const cv = v.trim();
          if (ck && cv) headers[ck] = cv;
        }
      }
      const compat = m.compat && Object.keys(m.compat).length > 0 ? m.compat : null;
      return {
        id,
        name: m.name.trim() || id,
        contextWindow: m.contextWindow && m.contextWindow > 0 ? Math.floor(m.contextWindow) : null,
        maxTokens: m.maxTokens && m.maxTokens > 0 ? Math.floor(m.maxTokens) : null,
        supportsImages: Boolean(m.supportsImages),
        reasoning: Boolean(m.reasoning && levels.length > 0),
        thinkingLevels: levels,
        api: m.api?.trim() || null,
        baseUrl: m.baseUrl?.trim() || null,
        cost: sanitizeCost(m.cost),
        headers,
        compat,
      } satisfies HostCustomModelDto;
    })
    .filter((m): m is NonNullable<typeof m> => m !== null);
}

export function mergeDiscoveredCustomModels(
  existing: HostCustomModelDto[],
  selected: HostCustomModelDto[],
): HostCustomModelDto[] {
  const existingIds = new Set(existing.map((m) => m.id.trim()).filter(Boolean));
  const merged = [...existing];
  for (const candidate of selected) {
    const id = candidate.id.trim();
    if (!id || existingIds.has(id)) continue;
    existingIds.add(id);
    merged.push({
      ...createEmptyCustomModel(id),
      ...candidate,
      id,
      name: candidate.name?.trim() || id,
      thinkingLevels: candidate.reasoning
        ? candidate.thinkingLevels.length > 0
          ? [...candidate.thinkingLevels]
          : [...DEFAULT_REASONING_LEVELS]
        : [],
    });
  }
  return merged;
}

export function parseCompatJson(raw: string): { value: Record<string, unknown> | null; error: boolean } {
  const trimmed = raw.trim();
  if (!trimmed) return { value: null, error: false };
  try {
    const parsed: unknown = JSON.parse(trimmed);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return { value: null, error: true };
    }
    return { value: parsed as Record<string, unknown>, error: false };
  } catch {
    return { value: null, error: true };
  }
}

export function formatCompatJson(obj?: Record<string, unknown> | null): string {
  if (!obj || Object.keys(obj).length === 0) return "";
  return JSON.stringify(obj, null, 2);
}

export function nextDuplicateModelId(baseId: string, existing: HostCustomModelDto[]): string {
  const used = new Set(existing.map((m) => m.id.trim()).filter(Boolean));
  const cleanBase = baseId.trim() || "model";
  const first = `${cleanBase}-copy`;
  if (!used.has(first)) return first;
  let counter = 2;
  while (used.has(`${cleanBase}-copy-${counter}`)) {
    counter += 1;
  }
  return `${cleanBase}-copy-${counter}`;
}

export function updateCompatKey(
  rawJson: string,
  key: string,
  value: unknown | undefined,
): string {
  const parsed = parseCompatJson(rawJson);
  if (parsed.error) return rawJson;
  const next: Record<string, unknown> = parsed.value ? { ...parsed.value } : {};
  if (value === undefined || value === "") {
    delete next[key];
  } else {
    next[key] = value;
  }
  return Object.keys(next).length > 0 ? JSON.stringify(next, null, 2) : "";
}

export function isValidHttpUrl(raw: string): boolean {
  const trimmed = raw.trim();
  return trimmed.startsWith("http://") || trimmed.startsWith("https://");
}

export type CustomProviderValidationErrorKey =
  | "providers.customErrorName"
  | "providers.customErrorBaseUrl"
  | "providers.customErrorCompatJson"
  | "providers.customErrorModels"
  | "providers.customErrorModelId"
  | "providers.customErrorDuplicateModelId"
  | "providers.customErrorContext"
  | "providers.customErrorMaxTokens"
  | "providers.customErrorThinkingLevels"
  | "providers.customErrorModelBaseUrl";

export function validateCustomProviderDraft(draft: {
  name: string;
  baseUrl: string;
  models: HostCustomModelDto[];
  compatJson: string;
}): CustomProviderValidationErrorKey | null {
  if (!draft.name.trim()) return "providers.customErrorName";
  if (!isValidHttpUrl(draft.baseUrl)) return "providers.customErrorBaseUrl";
  if (parseCompatJson(draft.compatJson).error) return "providers.customErrorCompatJson";
  if (draft.models.length === 0) return "providers.customErrorModels";
  const seenIds = new Set<string>();
  for (const model of draft.models) {
    const cleanId = model.id.trim();
    if (!cleanId) return "providers.customErrorModelId";
    if (seenIds.has(cleanId)) return "providers.customErrorDuplicateModelId";
    seenIds.add(cleanId);
    if (model.contextWindow != null && (!Number.isInteger(model.contextWindow) || model.contextWindow <= 0)) {
      return "providers.customErrorContext";
    }
    if (model.maxTokens != null && (!Number.isInteger(model.maxTokens) || model.maxTokens <= 0)) {
      return "providers.customErrorMaxTokens";
    }
    if (model.reasoning && model.thinkingLevels.length === 0) {
      return "providers.customErrorThinkingLevels";
    }
    if (model.baseUrl?.trim() && !isValidHttpUrl(model.baseUrl)) {
      return "providers.customErrorModelBaseUrl";
    }
  }
  return null;
}

export function formatTokenCount(n?: number | null): string | null {
  if (!n || n <= 0) return null;
  if (n >= 1_000_000) {
    const m = n / 1_000_000;
    return `${Number.isInteger(m) ? m : m.toFixed(1)}M`;
  }
  if (n >= 1_000) {
    const k = n / 1_000;
    return `${Number.isInteger(k) ? k : k.toFixed(1)}K`;
  }
  return String(n);
}

export function formatCostSummary(cost?: HostCustomModelCostDto | null): string | null {
  const clean = sanitizeCost(cost);
  if (!clean) return null;
  const fmt = (v: number) => (Number.isInteger(v) ? String(v) : String(Number(v.toFixed(4))));
  return `$${fmt(clean.input)}/$${fmt(clean.output)}`;
}

export function serializeCustomProviderDraft(draft: {
  name: string;
  api: string;
  baseUrl: string;
  headers: Record<string, string>;
  authHeader: boolean;
  compat: Record<string, unknown> | null;
  models: HostCustomModelDto[];
}): string {
  const sortObj = (obj?: Record<string, unknown> | null): unknown => {
    if (!obj) return null;
    const keys = Object.keys(obj).sort();
    if (keys.length === 0) return null;
    const out: Record<string, unknown> = {};
    for (const k of keys) {
      const val = obj[k];
      out[k] = val && typeof val === "object" && !Array.isArray(val)
        ? sortObj(val as Record<string, unknown>)
        : val;
    }
    return out;
  };
  return JSON.stringify({
    name: draft.name.trim(),
    api: draft.api.trim(),
    baseUrl: draft.baseUrl.trim(),
    headers: sortObj(draft.headers),
    authHeader: Boolean(draft.authHeader),
    compat: sortObj(draft.compat),
    models: normalizeCustomModelsForSave(draft.models).map((m) => ({
      ...m,
      thinkingLevels: [...m.thinkingLevels].sort(),
      headers: sortObj(m.headers),
      compat: sortObj(m.compat),
    })),
  });
}

export function protocolShortLabel(api: string): string {
  switch (api) {
    case "openai-completions":
      return "OpenAI Chat";
    case "openai-responses":
      return "Responses";
    case "anthropic-messages":
      return "Anthropic";
    case "google-generative-ai":
      return "Gemini";
    case "mistral-conversations":
      return "Mistral";
    default:
      return api;
  }
}
