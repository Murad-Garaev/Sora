import { useEffect, useMemo, useState } from "react";
import { IconCheck, IconChevronDown, IconChevronLeft, IconChevronRight, IconCopy, IconPlus, IconTrash } from "@tabler/icons-react";
import type {
  HostCustomModelDto,
  HostCustomProviderDto,
  SaveCustomProviderPayload,
} from "../../api/types";
import type { HostClient } from "../../api/hostClient";
import { useAutoSave } from "../../hooks/useAutoSave";
import { useI18n } from "../../i18n";
import { Badge, Button, Dialog, Input, Select, Switch, Textarea } from "../../ui";
import { AutoSaveBadge } from "../shared/AutoSaveBadge";
import { BrandIcon } from "../shared/BrandAssets";
import {
  COMPAT_BOOLEAN_KEYS,
  COMPAT_MAX_TOKENS_FIELDS,
  COMPAT_THINKING_FORMATS,
  CUSTOM_PROTOCOL_OPTIONS,
  DEFAULT_REASONING_LEVELS,
  type HeaderRow,
  THINKING_LEVELS,
  type ThinkingLevelName,
  createEmptyCustomModel,
  formatCompatJson,
  formatCostSummary,
  formatTokenCount,
  headersMapToRows,
  isValidHttpUrl,
  mergeDiscoveredCustomModels,
  nextDuplicateModelId,
  normalizeCustomModelsForSave,
  parseCompatJson,
  protocolShortLabel,
  rowsToHeadersMap,
  sanitizeCost,
  serializeCustomProviderDraft,
  updateCompatKey,
  validateCustomProviderDraft,
} from "./customProviderUtils";

type TranslationFn = ReturnType<typeof useI18n>["t"];

function thinkingLevelLabel(t: TranslationFn, level: ThinkingLevelName): string {
  switch (level) {
    case "OFF":
      return t("providers.customModelLevelOff");
    case "LOW":
      return t("providers.customModelLevelLow");
    case "MEDIUM":
      return t("providers.customModelLevelMedium");
    case "HIGH":
      return t("providers.customModelLevelHigh");
    case "XHIGH":
      return t("providers.customModelLevelXHigh");
    case "MAX":
      return t("providers.customModelLevelMax");
  }
}

const INHERIT_OPTION_VALUE = "__inherit__";
const AUTO_OPTION_VALUE = "__auto__";

function buildProtocolOptions(t: TranslationFn, currentApi?: string | null) {
  const base = CUSTOM_PROTOCOL_OPTIONS.map((opt) => ({
    value: opt.value as string,
    label: t(opt.labelKey),
  }));
  const clean = currentApi?.trim();
  if (clean && !base.some((o) => o.value === clean)) {
    base.push({ value: clean, label: clean });
  }
  return base;
}

function HeadersEditor({
  rows,
  onChange,
  t,
}: {
  rows: HeaderRow[];
  onChange: (next: HeaderRow[]) => void;
  t: TranslationFn;
}) {
  return (
    <div className="space-y-1.5">
      <div className="flex items-center justify-between">
        <label className="text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
          {t("providers.customHeaders")}
        </label>
        <Button
          variant="ghost"
          size="sm"
          onClick={() =>
            onChange([...rows, { id: `hdr-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`, key: "", value: "" }])
          }
        >
          <IconPlus size={13} />
          <span>{t("providers.customHeaderAdd")}</span>
        </Button>
      </div>
      {rows.map((row) => (
        <div key={row.id} className="flex items-center gap-2">
          <Input
            value={row.key}
            placeholder={t("providers.customHeaderName")}
            onChange={(e) =>
              onChange(rows.map((r) => (r.id === row.id ? { ...r, key: e.target.value } : r)))
            }
            className="flex-1"
            style={{ fontFamily: "var(--pi-font-mono)" }}
          />
          <Input
            value={row.value}
            placeholder={t("providers.customHeaderValue")}
            onChange={(e) =>
              onChange(rows.map((r) => (r.id === row.id ? { ...r, value: e.target.value } : r)))
            }
            className="flex-1"
            style={{ fontFamily: "var(--pi-font-mono)" }}
          />
          <Button
            variant="ghost"
            size="sm"
            aria-label={t("common.delete")}
            onClick={() => onChange(rows.filter((r) => r.id !== row.id))}
          >
            <IconTrash size={13} />
          </Button>
        </div>
      ))}
    </div>
  );
}

function modelBadges(model: HostCustomModelDto, t: TranslationFn): string[] {
  const tags: string[] = [];
  const ctx = formatTokenCount(model.contextWindow);
  const maxOut = formatTokenCount(model.maxTokens);
  if (ctx && maxOut) tags.push(`${ctx} / ${maxOut}`);
  else if (ctx) tags.push(ctx);
  else if (maxOut) tags.push(`out ${maxOut}`);
  if (model.supportsImages) tags.push(t("providers.customModelImageTag"));
  if (model.reasoning) {
    if (model.thinkingLevels.length > 0) {
      const levels = model.thinkingLevels
        .map((l) => thinkingLevelLabel(t, l as ThinkingLevelName))
        .join("/");
      tags.push(`${t("providers.customModelThinkingTag")} ${levels}`);
    } else {
      tags.push(t("providers.customModelThinkingTag"));
    }
  }
  if (model.api) tags.push(protocolShortLabel(model.api));
  const cost = formatCostSummary(model.cost);
  if (cost) tags.push(cost);
  return tags;
}

function ModelEditorSubView({
  initial,
  isNew,
  existingModelIds,
  onBack,
  onApply,
  onDelete,
  t,
}: {
  initial: HostCustomModelDto;
  isNew: boolean;
  existingModelIds: Set<string>;
  onBack: () => void;
  onApply: (model: HostCustomModelDto) => void;
  onDelete?: () => void;
  t: TranslationFn;
}) {
  const [id, setId] = useState(initial.id);
  const [name, setName] = useState(initial.name === initial.id ? "" : initial.name);
  const [contextWindow, setContextWindow] = useState(initial.contextWindow ? String(initial.contextWindow) : "");
  const [maxTokens, setMaxTokens] = useState(initial.maxTokens ? String(initial.maxTokens) : "");
  const [supportsImages, setSupportsImages] = useState(Boolean(initial.supportsImages));
  const [reasoning, setReasoning] = useState(Boolean(initial.reasoning));
  const [thinkingLevels, setThinkingLevels] = useState<string[]>(initial.thinkingLevels ?? []);
  const [apiOverride, setApiOverride] = useState(initial.api ?? "");
  const [baseUrlOverride, setBaseUrlOverride] = useState(initial.baseUrl ?? "");
  const [costInput, setCostInput] = useState(initial.cost?.input ? String(initial.cost.input) : "");
  const [costOutput, setCostOutput] = useState(initial.cost?.output ? String(initial.cost.output) : "");
  const [costCacheRead, setCostCacheRead] = useState(initial.cost?.cacheRead ? String(initial.cost.cacheRead) : "");
  const [costCacheWrite, setCostCacheWrite] = useState(initial.cost?.cacheWrite ? String(initial.cost.cacheWrite) : "");
  const [headerRows, setHeaderRows] = useState<HeaderRow[]>(() => headersMapToRows(initial.headers));
  const [compatJson, setCompatJson] = useState(() => formatCompatJson(initial.compat));
  const [advancedOpen, setAdvancedOpen] = useState(false);

  const compatParsed = useMemo(() => parseCompatJson(compatJson), [compatJson]);
  const parsedContext = contextWindow.trim() ? Number(contextWindow.trim()) : null;
  const parsedMaxTokens = maxTokens.trim() ? Number(maxTokens.trim()) : null;

  const modelError = useMemo(() => {
    const cleanId = id.trim();
    if (!cleanId) return "providers.customErrorModelId";
    if (existingModelIds.has(cleanId)) return "providers.customErrorDuplicateModelId";
    if (parsedContext !== null && (!Number.isInteger(parsedContext) || parsedContext <= 0)) {
      return "providers.customErrorContext";
    }
    if (parsedMaxTokens !== null && (!Number.isInteger(parsedMaxTokens) || parsedMaxTokens <= 0)) {
      return "providers.customErrorMaxTokens";
    }
    if (reasoning && thinkingLevels.length === 0) return "providers.customErrorThinkingLevels";
    if (baseUrlOverride.trim() && !isValidHttpUrl(baseUrlOverride)) return "providers.customErrorModelBaseUrl";
    if (compatParsed.error) return "providers.customErrorCompatJson";
    return null;
  }, [id, existingModelIds, parsedContext, parsedMaxTokens, reasoning, thinkingLevels, baseUrlOverride, compatParsed.error]);

  const hasAdvancedValues = Boolean(
    apiOverride.trim() ||
      baseUrlOverride.trim() ||
      costInput.trim() ||
      costOutput.trim() ||
      costCacheRead.trim() ||
      costCacheWrite.trim() ||
      Object.keys(rowsToHeadersMap(headerRows)).length > 0 ||
      compatJson.trim(),
  );

  const buildModel = (): HostCustomModelDto => {
    const cleanId = id.trim();
    const parsePrice = (raw: string) => {
      const n = Number(raw.trim());
      return Number.isFinite(n) && n > 0 ? n : 0;
    };
    const cost = sanitizeCost({
      input: parsePrice(costInput),
      output: parsePrice(costOutput),
      cacheRead: parsePrice(costCacheRead),
      cacheWrite: parsePrice(costCacheWrite),
    });
    return {
      id: cleanId,
      name: name.trim() || cleanId,
      contextWindow: parsedContext,
      maxTokens: parsedMaxTokens,
      supportsImages,
      reasoning,
      thinkingLevels: reasoning ? [...thinkingLevels] : [],
      api: apiOverride.trim() || null,
      baseUrl: baseUrlOverride.trim() || null,
      cost,
      headers: rowsToHeadersMap(headerRows),
      compat: compatParsed.value,
    };
  };

  const protocolOptions = useMemo(
    () => [
      { value: INHERIT_OPTION_VALUE, label: t("providers.customModelInherit") },
      ...buildProtocolOptions(t, apiOverride),
    ],
    [t, apiOverride],
  );

  const thinkingFormatVal = typeof compatParsed.value?.thinkingFormat === "string"
    ? compatParsed.value.thinkingFormat
    : "";
  const maxTokensFieldVal = typeof compatParsed.value?.maxTokensField === "string"
    ? compatParsed.value.maxTokensField
    : "";

  const toggleLevel = (lvl: string) => {
    setThinkingLevels((prev) =>
      prev.includes(lvl) ? prev.filter((item) => item !== lvl) : [...prev, lvl],
    );
  };

  return (
    <div className="space-y-4">
      <div className="flex items-center gap-2 pb-1" style={{ borderBottom: "0.5px solid var(--pi-hairline)" }}>
        <Button variant="ghost" size="sm" onClick={onBack}>
          <IconChevronLeft size={15} />
          <span>{t("common.back")}</span>
        </Button>
        <div className="min-w-0 truncate text-[13.5px] font-semibold" style={{ color: "var(--pi-ink)" }}>
          {isNew ? t("providers.customModelNew") : t("providers.customModelEdit")}
        </div>
      </div>

      <div className="max-h-[64vh] space-y-3.5 overflow-y-auto pr-1">
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <div className="space-y-1">
            <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
              {t("providers.customModelId")}
            </label>
            <Input
              value={id}
              onChange={(e) => setId(e.target.value)}
              placeholder="gpt-4o"
              style={{ fontFamily: "var(--pi-font-mono)" }}
            />
          </div>
          <div className="space-y-1">
            <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
              {t("providers.customModelName")}
            </label>
            <Input
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder={t("providers.customModelNamePlaceholder")}
            />
          </div>
        </div>

        <div className="grid grid-cols-2 gap-3">
          <div className="space-y-1">
            <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
              {t("providers.customModelContext")}
            </label>
            <Input
              value={contextWindow}
              inputMode="numeric"
              onChange={(e) => setContextWindow(e.target.value.replace(/\D+/g, ""))}
              placeholder="128000"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
              {t("providers.customModelMaxTokens")}
            </label>
            <Input
              value={maxTokens}
              inputMode="numeric"
              onChange={(e) => setMaxTokens(e.target.value.replace(/\D+/g, ""))}
              placeholder="16384"
            />
          </div>
        </div>

        <div
          className="space-y-3 rounded-[12px] p-3"
          style={{ background: "var(--pi-paper)", border: "0.5px solid var(--pi-hairline)" }}
        >
          <div className="flex items-center justify-between">
            <span className="text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
              {t("providers.customModelImages")}
            </span>
            <Switch checked={supportsImages} onCheckedChange={setSupportsImages} />
          </div>
          <div style={{ borderTop: "0.5px solid var(--pi-hairline)" }} />
          <div className="flex items-center justify-between">
            <span className="text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
              {t("providers.customModelReasoning")}
            </span>
            <Switch
              checked={reasoning}
              onCheckedChange={(checked) => {
                setReasoning(checked);
                if (checked && thinkingLevels.length === 0) {
                  setThinkingLevels([...DEFAULT_REASONING_LEVELS]);
                }
              }}
            />
          </div>
          {reasoning && (
            <div className="space-y-2 pt-1">
              <div className="text-[11.5px] font-medium" style={{ color: "var(--pi-ink-tertiary)" }}>
                {t("providers.customModelThinkingLevels")}
              </div>
              <div className="flex flex-wrap gap-1.5">
                {THINKING_LEVELS.map((lvl) => {
                  const selected = thinkingLevels.includes(lvl);
                  return (
                    <button
                      key={lvl}
                      type="button"
                      onClick={() => toggleLevel(lvl)}
                      className="rounded-full px-3 py-1 text-[12px] font-medium transition-colors"
                      style={{
                        background: selected ? "var(--pi-ink)" : "var(--pi-surface)",
                        color: selected ? "var(--pi-paper)" : "var(--pi-ink-secondary)",
                        border: `0.5px solid ${selected ? "var(--pi-ink)" : "var(--pi-hairline)"}`,
                      }}
                    >
                      {thinkingLevelLabel(t, lvl)}
                    </button>
                  );
                })}
              </div>
            </div>
          )}
        </div>

        <div
          className="rounded-[12px]"
          style={{ background: "var(--pi-paper)", border: "0.5px solid var(--pi-hairline)" }}
        >
          <button
            type="button"
            onClick={() => setAdvancedOpen((v) => !v)}
            className="flex w-full items-center justify-between px-3 py-2.5 text-left text-[12.5px] font-medium"
            style={{ color: "var(--pi-ink-secondary)" }}
          >
            <span className="flex items-center gap-2">
              <span>{t("providers.customAdvanced")}</span>
              {hasAdvancedValues && (
                <span className="h-1.5 w-1.5 rounded-full" style={{ background: "var(--pi-accent)" }} />
              )}
            </span>
            {advancedOpen ? <IconChevronDown size={15} /> : <IconChevronRight size={15} />}
          </button>

          {advancedOpen && (
            <div className="space-y-3.5 px-3 pb-3.5 pt-1" style={{ borderTop: "0.5px solid var(--pi-hairline)" }}>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <div className="space-y-1">
                  <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                    {t("providers.customModelProtocolOverride")}
                  </label>
                  <Select
                    value={apiOverride || INHERIT_OPTION_VALUE}
                    onValueChange={(v) => setApiOverride(v === INHERIT_OPTION_VALUE ? "" : v)}
                    options={protocolOptions}
                    className="w-full"
                  />
                </div>
                <div className="space-y-1">
                  <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                    {t("providers.customModelBaseUrlOverride")}
                  </label>
                  <Input
                    value={baseUrlOverride}
                    onChange={(e) => setBaseUrlOverride(e.target.value)}
                    placeholder="https://..."
                  />
                </div>
              </div>

              <div className="space-y-1.5">
                <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                  {t("providers.customModelPricing")}
                </label>
                <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                  <div className="space-y-1">
                    <span className="block text-[11px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                      {t("providers.customModelCostInput")}
                    </span>
                    <Input
                      value={costInput}
                      inputMode="decimal"
                      onChange={(e) => setCostInput(e.target.value)}
                      placeholder="0"
                    />
                  </div>
                  <div className="space-y-1">
                    <span className="block text-[11px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                      {t("providers.customModelCostOutput")}
                    </span>
                    <Input
                      value={costOutput}
                      inputMode="decimal"
                      onChange={(e) => setCostOutput(e.target.value)}
                      placeholder="0"
                    />
                  </div>
                  <div className="space-y-1">
                    <span className="block text-[11px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                      {t("providers.customModelCostCacheRead")}
                    </span>
                    <Input
                      value={costCacheRead}
                      inputMode="decimal"
                      onChange={(e) => setCostCacheRead(e.target.value)}
                      placeholder="0"
                    />
                  </div>
                  <div className="space-y-1">
                    <span className="block text-[11px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                      {t("providers.customModelCostCacheWrite")}
                    </span>
                    <Input
                      value={costCacheWrite}
                      inputMode="decimal"
                      onChange={(e) => setCostCacheWrite(e.target.value)}
                      placeholder="0"
                    />
                  </div>
                </div>
              </div>

              <HeadersEditor rows={headerRows} onChange={setHeaderRows} t={t} />

              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                <div className="space-y-1">
                  <label className="block text-[11.5px] font-medium" style={{ color: "var(--pi-ink-tertiary)" }}>
                    thinkingFormat
                  </label>
                  <Select
                    value={thinkingFormatVal || AUTO_OPTION_VALUE}
                    disabled={compatParsed.error}
                    onValueChange={(v) =>
                      setCompatJson(
                        updateCompatKey(
                          compatJson,
                          "thinkingFormat",
                          v === AUTO_OPTION_VALUE ? undefined : v,
                        ),
                      )
                    }
                    options={[
                      { value: AUTO_OPTION_VALUE, label: t("providers.customModelAuto") },
                      ...COMPAT_THINKING_FORMATS.map((fmt) => ({ value: fmt, label: fmt })),
                    ]}
                    className="w-full"
                  />
                </div>
                <div className="space-y-1">
                  <label className="block text-[11.5px] font-medium" style={{ color: "var(--pi-ink-tertiary)" }}>
                    maxTokensField
                  </label>
                  <Select
                    value={maxTokensFieldVal || AUTO_OPTION_VALUE}
                    disabled={compatParsed.error}
                    onValueChange={(v) =>
                      setCompatJson(
                        updateCompatKey(
                          compatJson,
                          "maxTokensField",
                          v === AUTO_OPTION_VALUE ? undefined : v,
                        ),
                      )
                    }
                    options={[
                      { value: AUTO_OPTION_VALUE, label: t("providers.customModelAuto") },
                      ...COMPAT_MAX_TOKENS_FIELDS.map((f) => ({ value: f, label: f })),
                    ]}
                    className="w-full"
                  />
                </div>
              </div>

              <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                {COMPAT_BOOLEAN_KEYS.map((key) => {
                  const rawVal = compatParsed.value?.[key];
                  const selectVal = rawVal === true ? "true" : rawVal === false ? "false" : AUTO_OPTION_VALUE;
                  return (
                    <div key={key} className="space-y-0.5">
                      <label
                        className="block truncate text-[11px]"
                        style={{ color: "var(--pi-ink-tertiary)", fontFamily: "var(--pi-font-mono)" }}
                        title={key}
                      >
                        {key}
                      </label>
                      <Select
                        value={selectVal}
                        disabled={compatParsed.error}
                        onValueChange={(v) =>
                          setCompatJson(
                            updateCompatKey(
                              compatJson,
                              key,
                              v === "true" ? true : v === "false" ? false : undefined,
                            ),
                          )
                        }
                        options={[
                          { value: AUTO_OPTION_VALUE, label: t("providers.customModelAuto") },
                          { value: "true", label: t("providers.customModelOn") },
                          { value: "false", label: t("providers.customModelOff") },
                        ]}
                        className="w-full"
                      />
                    </div>
                  );
                })}
              </div>

              <div className="space-y-1">
                <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                  {t("providers.customCompatJson")}
                </label>
                <Textarea
                  value={compatJson}
                  onChange={(e) => setCompatJson(e.target.value)}
                  rows={4}
                  placeholder="{}"
                  style={{ fontFamily: "var(--pi-font-mono)", fontSize: "12px" }}
                />
              </div>
            </div>
          )}
        </div>
      </div>

      {modelError && (
        <div className="text-[12.5px]" style={{ color: "var(--pi-danger)" }}>
          {t(modelError)}
        </div>
      )}

      <div className="flex items-center justify-between gap-2 pt-1">
        <div>
          {onDelete && (
            <Button variant="ghost" size="sm" onClick={onDelete} style={{ color: "var(--pi-danger)" }}>
              <IconTrash size={14} />
              <span>{t("providers.customModelDelete")}</span>
            </Button>
          )}
        </div>
        <div className="flex gap-2">
          <Button variant="ghost" onClick={onBack}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="primary"
            disabled={Boolean(modelError)}
            onClick={() => onApply(buildModel())}
          >
            {isNew ? t("common.save") : t("common.done")}
          </Button>
        </div>
      </div>
    </div>
  );
}

export function CustomProviderModal({
  open,
  editingCustom,
  client,
  onOpenChange,
  onSaveProvider,
}: {
  open: boolean;
  editingCustom: HostCustomProviderDto | null;
  client: HostClient | null;
  onOpenChange: (open: boolean) => void;
  onSaveProvider: (client: HostClient, body: SaveCustomProviderPayload) => Promise<void>;
}) {
  const { t } = useI18n();
  const [name, setName] = useState("");
  const [protocol, setProtocol] = useState("openai-completions");
  const [baseUrl, setBaseUrl] = useState("");
  const [apiKeyDraft, setApiKeyDraft] = useState("");
  const [hasStoredKey, setHasStoredKey] = useState(false);
  const [storedKeyHint, setStoredKeyHint] = useState<string | null>(null);
  const [headerRows, setHeaderRows] = useState<HeaderRow[]>([]);
  const [authHeader, setAuthHeader] = useState(false);
  const [compatJson, setCompatJson] = useState("");
  const [models, setModels] = useState<HostCustomModelDto[]>([]);
  const [modelSearch, setModelSearch] = useState("");
  const [providerAdvancedOpen, setProviderAdvancedOpen] = useState(false);
  const [modelEditorState, setModelEditorState] = useState<{ index: number; model: HostCustomModelDto; isNew: boolean } | null>(null);
  const [discovered, setDiscovered] = useState<HostCustomModelDto[] | null>(null);
  const [discoverSelectedIds, setDiscoverSelectedIds] = useState<Set<string>>(() => new Set());
  const [discoverQuery, setDiscoverQuery] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [localEditing, setLocalEditing] = useState<HostCustomProviderDto | null>(null);

  useEffect(() => {
    if (!open) return;
    setLocalEditing(editingCustom);
    setName(editingCustom?.name ?? "");
    setProtocol(editingCustom?.api ?? "openai-completions");
    setBaseUrl(editingCustom?.baseUrl ?? "");
    setApiKeyDraft("");
    setHasStoredKey(Boolean(editingCustom?.hasApiKey ?? editingCustom?.keyHint));
    setStoredKeyHint(editingCustom?.keyHint ?? null);
    setHeaderRows(headersMapToRows(editingCustom?.headers));
    setAuthHeader(Boolean(editingCustom?.authHeader));
    setCompatJson(formatCompatJson(editingCustom?.compat));
    setModels(editingCustom?.models ? editingCustom.models.map((m) => ({ ...m })) : []);
    setModelSearch("");
    setProviderAdvancedOpen(false);
    setModelEditorState(null);
    setDiscovered(null);
    setDiscoverSelectedIds(new Set());
    setDiscoverQuery("");
    setError(null);
  }, [open, editingCustom?.id]);

  const headersMap = useMemo(() => rowsToHeadersMap(headerRows), [headerRows]);
  const compatParsed = useMemo(() => parseCompatJson(compatJson), [compatJson]);
  const normalizedModels = useMemo(() => normalizeCustomModelsForSave(models), [models]);

  const validationErrorKey = useMemo(
    () =>
      validateCustomProviderDraft({
        name,
        baseUrl,
        models,
        compatJson,
      }),
    [name, baseUrl, models, compatJson],
  );
  const customValid = validationErrorKey === null;

  const customDraftKey = useMemo(
    () =>
      serializeCustomProviderDraft({
        name,
        api: protocol,
        baseUrl,
        headers: headersMap,
        authHeader,
        compat: compatParsed.value,
        models,
      }),
    [name, protocol, baseUrl, headersMap, authHeader, compatParsed.value, models],
  );

  const customBaselineKey = useMemo(() => {
    if (!localEditing) return "";
    return serializeCustomProviderDraft({
      name: localEditing.name,
      api: localEditing.api,
      baseUrl: localEditing.baseUrl,
      headers: localEditing.headers ?? {},
      authHeader: Boolean(localEditing.authHeader),
      compat: localEditing.compat ?? null,
      models: localEditing.models,
    });
  }, [localEditing]);

  const customAutoSave = useAutoSave({
    value: {
      name: name.trim(),
      api: protocol,
      baseUrl: baseUrl.trim(),
      headers: headersMap,
      authHeader,
      compat: compatParsed.value,
      models: normalizedModels,
    },
    serializedKey: customDraftKey,
    baselineKey: customBaselineKey,
    resetKey: localEditing?.id ?? "new",
    enabled: Boolean(client && open && localEditing && customValid && !modelEditorState),
    debounceMs: 500,
    onSave: async (draft) => {
      if (!client || !localEditing) return;
      const target = localEditing;
      await onSaveProvider(client, {
        id: target.id,
        name: draft.name,
        api: draft.api,
        baseUrl: draft.baseUrl,
        apiKey: "",
        headers: draft.headers,
        authHeader: draft.authHeader,
        compat: draft.compat,
        models: draft.models,
      });
      setLocalEditing((prev) =>
        prev && prev.id === target.id
          ? {
              ...prev,
              name: draft.name,
              api: draft.api,
              baseUrl: draft.baseUrl,
              headers: draft.headers,
              authHeader: draft.authHeader,
              compat: draft.compat,
              models: draft.models,
            }
          : prev,
      );
    },
  });

  const handleClose = (nextOpen: boolean) => {
    if (!nextOpen && localEditing) {
      const pendingKey = apiKeyDraft.trim();
      if (client && customValid && pendingKey.length > 0) {
        const target = localEditing;
        void onSaveProvider(client, {
          id: target.id,
          name: name.trim(),
          api: protocol,
          baseUrl: baseUrl.trim(),
          apiKey: pendingKey,
          headers: headersMap,
          authHeader,
          compat: compatParsed.value,
          models: normalizedModels,
        }).catch(() => undefined);
      } else {
        void customAutoSave.flush();
      }
    }
    onOpenChange(nextOpen);
  };

  const protocolOptions = useMemo(() => buildProtocolOptions(t, protocol), [t, protocol]);
  const hasProviderAdvancedValues = Boolean(
    authHeader || Object.keys(headersMap).length > 0 || compatJson.trim(),
  );

  const existingModelIds = useMemo(() => new Set(models.map((m) => m.id.trim())), [models]);

  const filteredModels = useMemo(() => {
    const q = modelSearch.trim().toLowerCase();
    if (!q) return models.map((m, idx) => ({ model: m, index: idx }));
    return models
      .map((m, idx) => ({ model: m, index: idx }))
      .filter(({ model }) => model.id.toLowerCase().includes(q) || model.name.toLowerCase().includes(q));
  }, [models, modelSearch]);

  const filteredDiscovered = useMemo(() => {
    if (!discovered) return [];
    const q = discoverQuery.trim().toLowerCase();
    if (!q) return discovered;
    return discovered.filter(
      (m) => m.id.toLowerCase().includes(q) || m.name.toLowerCase().includes(q),
    );
  }, [discovered, discoverQuery]);

  const handleDiscover = async () => {
    if (!client || !isValidHttpUrl(baseUrl)) return;
    setBusy(true);
    setError(null);
    try {
      const res = await client.discoverCustomModels({
        providerId: localEditing?.id,
        baseUrl: baseUrl.trim(),
        apiKey: apiKeyDraft.trim(),
        api: protocol,
        headers: headersMap,
        authHeader,
      });
      const list = res.detailedModels?.length
        ? res.detailedModels
        : res.models.map((id) => createEmptyCustomModel(id));
      if (list.length === 0) {
        setDiscovered(null);
        setError(t("providers.customDiscoverEmpty"));
      } else {
        setDiscovered(list);
        setDiscoverSelectedIds(new Set());
        setDiscoverQuery("");
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed");
    } finally {
      setBusy(false);
    }
  };

  const handleSaveKey = async (clear: boolean) => {
    if (!client || !localEditing || !customValid) return;
    setBusy(true);
    setError(null);
    try {
      const target = localEditing;
      const nextKey = clear ? "" : apiKeyDraft.trim();
      const draftName = name.trim();
      const draftBaseUrl = baseUrl.trim();
      await onSaveProvider(client, {
        id: target.id,
        name: draftName,
        api: protocol,
        baseUrl: draftBaseUrl,
        apiKey: nextKey,
        clearApiKey: clear,
        headers: headersMap,
        authHeader,
        compat: compatParsed.value,
        models: normalizedModels,
      });
      setLocalEditing((prev) =>
        prev && prev.id === target.id
          ? {
              ...prev,
              name: draftName,
              api: protocol,
              baseUrl: draftBaseUrl,
              headers: headersMap,
              authHeader,
              compat: compatParsed.value,
              models: normalizedModels,
              hasApiKey: clear ? false : nextKey ? true : prev.hasApiKey,
              keyHint: clear ? null : nextKey ? `${nextKey.slice(0, 3)}•••` : prev.keyHint,
            }
          : prev,
      );
      setApiKeyDraft("");
      if (clear) {
        setHasStoredKey(false);
        setStoredKeyHint(null);
      } else if (nextKey) {
        setHasStoredKey(true);
        setStoredKeyHint(`${nextKey.slice(0, 3)}•••`);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed");
    } finally {
      setBusy(false);
    }
  };

  const handleCreate = async () => {
    if (!client || !customValid) return;
    setBusy(true);
    setError(null);
    try {
      await onSaveProvider(client, {
        name: name.trim(),
        api: protocol,
        baseUrl: baseUrl.trim(),
        apiKey: apiKeyDraft.trim(),
        headers: headersMap,
        authHeader,
        compat: compatParsed.value,
        models: normalizedModels,
      });
      onOpenChange(false);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed");
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog
      open={open}
      onOpenChange={handleClose}
      title={localEditing ? t("common.edit") : t("providers.addCustom")}
      maxWidthClass="max-w-[660px]"
    >
      {modelEditorState ? (
        <ModelEditorSubView
          initial={modelEditorState.model}
          isNew={modelEditorState.isNew}
          existingModelIds={
            new Set(
              models
                .filter((_, idx) => modelEditorState.isNew || idx !== modelEditorState.index)
                .map((m) => m.id.trim())
                .filter(Boolean),
            )
          }
          t={t}
          onBack={() => setModelEditorState(null)}
          onApply={(updated) => {
            setModels((prev) => {
              if (modelEditorState.isNew || modelEditorState.index >= prev.length) {
                return [...prev, updated];
              }
              return prev.map((item, idx) => (idx === modelEditorState.index ? updated : item));
            });
            setModelEditorState(null);
          }}
          onDelete={
            !modelEditorState.isNew
              ? () => {
                  setModels((prev) => prev.filter((_, idx) => idx !== modelEditorState.index));
                  setModelEditorState(null);
                }
              : undefined
          }
        />
      ) : (
        <div className="space-y-3.5">
          <div className="max-h-[70vh] space-y-3.5 overflow-y-auto pr-1">
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div className="space-y-1">
                <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                  {t("providers.customName")}
                </label>
                <Input
                  value={name}
                  onChange={(e) => setName(e.target.value)}
                  onBlur={() => {
                    if (localEditing) void customAutoSave.flush();
                  }}
                />
              </div>
              <div className="space-y-1">
                <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                  {t("providers.customProtocol")}
                </label>
                <Select
                  value={protocol}
                  onValueChange={setProtocol}
                  options={protocolOptions}
                  className="w-full"
                />
              </div>
            </div>

            <div className="space-y-1">
              <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                {t("providers.customBaseUrl")}
              </label>
              <Input
                value={baseUrl}
                onChange={(e) => setBaseUrl(e.target.value)}
                onBlur={() => {
                  if (localEditing) void customAutoSave.flush();
                }}
                placeholder="https://api.openai.com/v1"
              />
              {baseUrl.trim().toLowerCase().startsWith("http://") && (
                <div className="text-[11.5px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                  {t("providers.customBaseUrlCleartext")}
                </div>
              )}
            </div>

            <div className="space-y-1">
              <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                {t("providers.apiKey")}
              </label>
              <div className="flex items-center gap-2">
                <Input
                  type="password"
                  value={apiKeyDraft}
                  onChange={(e) => setApiKeyDraft(e.target.value)}
                  placeholder={storedKeyHint || t("providers.customKeyOptional")}
                  className="flex-1"
                />
                {localEditing && apiKeyDraft.trim() && (
                  <Button
                    variant="secondary"
                    size="sm"
                    disabled={busy || !customValid}
                    onClick={() => void handleSaveKey(false)}
                  >
                    {t("providers.saveKey")}
                  </Button>
                )}
                {localEditing && hasStoredKey && !apiKeyDraft.trim() && (
                  <Button
                    variant="ghost"
                    size="sm"
                    disabled={busy || !customValid}
                    onClick={() => void handleSaveKey(true)}
                  >
                    {t("providers.clearKey")}
                  </Button>
                )}
              </div>
            </div>

            <div
              className="rounded-[12px]"
              style={{ background: "var(--pi-paper)", border: "0.5px solid var(--pi-hairline)" }}
            >
              <button
                type="button"
                onClick={() => setProviderAdvancedOpen((v) => !v)}
                className="flex w-full items-center justify-between px-3 py-2 text-left text-[12.5px] font-medium"
                style={{ color: "var(--pi-ink-secondary)" }}
              >
                <span className="flex items-center gap-2">
                  <span>{t("providers.customAdvanced")}</span>
                  {hasProviderAdvancedValues && (
                    <span className="h-1.5 w-1.5 rounded-full" style={{ background: "var(--pi-accent)" }} />
                  )}
                </span>
                {providerAdvancedOpen ? <IconChevronDown size={15} /> : <IconChevronRight size={15} />}
              </button>
              {providerAdvancedOpen && (
                <div className="space-y-3 px-3 pb-3 pt-2" style={{ borderTop: "0.5px solid var(--pi-hairline)" }}>
                  <div className="flex items-center justify-between">
                    <span className="text-[12.5px] font-medium" style={{ color: "var(--pi-ink)" }}>
                      {t("providers.customAuthHeader")}
                    </span>
                    <Switch checked={authHeader} onCheckedChange={setAuthHeader} />
                  </div>
                  <HeadersEditor rows={headerRows} onChange={setHeaderRows} t={t} />
                  <div className="space-y-1">
                    <label className="block text-[12px] font-medium" style={{ color: "var(--pi-ink-secondary)" }}>
                      {t("providers.customCompatJson")}
                    </label>
                    <Textarea
                      value={compatJson}
                      onChange={(e) => setCompatJson(e.target.value)}
                      rows={3}
                      placeholder="{}"
                      style={{ fontFamily: "var(--pi-font-mono)", fontSize: "12px" }}
                    />
                  </div>
                </div>
              )}
            </div>

            <div className="space-y-2 pt-1">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2">
                  <span className="text-[12.5px] font-semibold" style={{ color: "var(--pi-ink)" }}>
                    {t("providers.customModelsSection")}
                  </span>
                  <Badge>{models.length}</Badge>
                </div>
                <div className="flex items-center gap-1.5">
                  <Button
                    variant="ghost"
                    size="sm"
                    disabled={busy || !isValidHttpUrl(baseUrl)}
                    onClick={() => void handleDiscover()}
                  >
                    {t("providers.discover")}
                  </Button>
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() =>
                      setModelEditorState({
                        index: models.length,
                        model: createEmptyCustomModel(),
                        isNew: true,
                      })
                    }
                  >
                    <IconPlus size={13} />
                    <span>{t("providers.customModelAdd")}</span>
                  </Button>
                </div>
              </div>

              {discovered && (
                <div
                  className="space-y-2 rounded-[12px] p-3"
                  style={{ background: "var(--pi-paper)", border: "0.5px solid var(--pi-hairline)" }}
                >
                  <div className="flex items-center gap-2">
                    <Input
                      value={discoverQuery}
                      onChange={(e) => setDiscoverQuery(e.target.value)}
                      placeholder={t("providers.customModelSearch")}
                      className="flex-1"
                    />
                    <Button
                      variant="ghost"
                      size="sm"
                      onClick={() => {
                        setDiscoverSelectedIds(new Set(filteredDiscovered.map((m) => m.id)));
                      }}
                    >
                      {t("providers.customDiscoverSelectAll")}
                    </Button>
                    <Button variant="ghost" size="sm" onClick={() => setDiscoverSelectedIds(new Set())}>
                      {t("providers.customDiscoverClear")}
                    </Button>
                  </div>
                  <div className="max-h-48 space-y-1 overflow-y-auto pr-1">
                    {filteredDiscovered.map((dm) => {
                      const checked = discoverSelectedIds.has(dm.id);
                      const added = existingModelIds.has(dm.id);
                      const tags = modelBadges(dm, t);
                      return (
                        <button
                          key={dm.id}
                          type="button"
                          onClick={() => {
                            setDiscoverSelectedIds((prev) => {
                              const next = new Set(prev);
                              if (next.has(dm.id)) next.delete(dm.id);
                              else next.add(dm.id);
                              return next;
                            });
                          }}
                          className="flex w-full items-center justify-between gap-2 rounded-[8px] px-2.5 py-1.5 text-left transition-colors hover:bg-[var(--pi-hover)]"
                          style={{
                            background: checked ? "var(--pi-surface)" : "transparent",
                            border: `0.5px solid ${checked ? "var(--pi-accent)" : "transparent"}`,
                          }}
                        >
                          <div className="flex min-w-0 items-center gap-2">
                            <span
                              className="flex h-4 w-4 shrink-0 items-center justify-center rounded-[4px]"
                              style={{
                                background: checked ? "var(--pi-accent)" : "transparent",
                                border: `1px solid ${checked ? "var(--pi-accent)" : "var(--pi-hairline)"}`,
                                color: "var(--pi-paper)",
                              }}
                            >
                              {checked && <IconCheck size={11} />}
                            </span>
                            <div className="min-w-0">
                              <div className="truncate text-[12.5px] font-medium" style={{ color: "var(--pi-ink)" }}>
                                {dm.name || dm.id}
                              </div>
                              <div className="flex flex-wrap items-center gap-1 text-[11px]" style={{ color: "var(--pi-ink-tertiary)" }}>
                                {dm.name && dm.name !== dm.id && (
                                  <span style={{ fontFamily: "var(--pi-font-mono)" }}>{dm.id}</span>
                                )}
                                {tags.map((tag) => (
                                  <Badge key={tag}>{tag}</Badge>
                                ))}
                              </div>
                            </div>
                          </div>
                          {added && <Badge>{t("providers.customDiscoverAdded")}</Badge>}
                        </button>
                      );
                    })}
                  </div>
                  <div className="flex justify-end gap-2 pt-1">
                    <Button variant="ghost" size="sm" onClick={() => setDiscovered(null)}>
                      {t("common.cancel")}
                    </Button>
                    <Button
                      variant="primary"
                      size="sm"
                      disabled={discoverSelectedIds.size === 0}
                      onClick={() => {
                        const chosen = discovered.filter((m) => discoverSelectedIds.has(m.id));
                        setModels((prev) => mergeDiscoveredCustomModels(prev, chosen));
                        setDiscovered(null);
                      }}
                    >
                      {t("providers.customDiscoverImport", { count: discoverSelectedIds.size })}
                    </Button>
                  </div>
                </div>
              )}

              {models.length > 6 && (
                <Input
                  value={modelSearch}
                  onChange={(e) => setModelSearch(e.target.value)}
                  placeholder={t("providers.customModelSearch")}
                />
              )}

              {filteredModels.length > 0 && (
                <div className="space-y-1.5">
                  {filteredModels.map(({ model, index }) => {
                    const tags = modelBadges(model, t);
                    return (
                      <div
                        key={`${model.id}-${index}`}
                        className="flex items-center justify-between gap-2 rounded-[10px] px-3 py-2 transition-colors hover:bg-[var(--pi-hover)]"
                        style={{ background: "var(--pi-paper)", border: "0.5px solid var(--pi-hairline)" }}
                      >
                        <button
                          type="button"
                          onClick={() =>
                            setModelEditorState({
                              index,
                              model: { ...model, thinkingLevels: [...model.thinkingLevels], headers: { ...(model.headers ?? {}) } },
                              isNew: false,
                            })
                          }
                          className="min-w-0 flex-1 text-left"
                        >
                          <div className="flex items-center gap-2">
                            <span className="truncate text-[13px] font-medium" style={{ color: "var(--pi-ink)" }}>
                              {model.name || model.id}
                            </span>
                            {model.name && model.name !== model.id && (
                              <span
                                className="truncate text-[11px]"
                                style={{ color: "var(--pi-ink-tertiary)", fontFamily: "var(--pi-font-mono)" }}
                              >
                                {model.id}
                              </span>
                            )}
                          </div>
                          {tags.length > 0 && (
                            <div className="mt-1 flex flex-wrap gap-1">
                              {tags.map((tag) => (
                                <Badge key={tag}>{tag}</Badge>
                              ))}
                            </div>
                          )}
                        </button>
                        <div className="flex shrink-0 items-center gap-1">
                          <Button
                            variant="ghost"
                            size="sm"
                            aria-label={t("providers.customModelDuplicate")}
                            onClick={() =>
                              setModels((prev) => [
                                ...prev,
                                {
                                  ...model,
                                  id: nextDuplicateModelId(model.id, prev),
                                  thinkingLevels: [...model.thinkingLevels],
                                  headers: { ...(model.headers ?? {}) },
                                },
                              ])
                            }
                          >
                            <IconCopy size={13} />
                          </Button>
                          <Button
                            variant="ghost"
                            size="sm"
                            aria-label={t("providers.customModelDelete")}
                            onClick={() => setModels((prev) => prev.filter((_, i) => i !== index))}
                          >
                            <BrandIcon name="action/delete" size={13} />
                          </Button>
                        </div>
                      </div>
                    );
                  })}
                </div>
              )}
            </div>
          </div>

          {(error || (localEditing && validationErrorKey)) && (
            <div className="text-[12.5px]" style={{ color: "var(--pi-danger)" }}>
              {error || (validationErrorKey ? t(validationErrorKey) : "")}
            </div>
          )}

          <div className="flex items-center justify-between gap-2 pt-2">
            <div>
              {localEditing && (
                <AutoSaveBadge
                  status={customAutoSave.status}
                  error={customAutoSave.error}
                  onRetry={() => void customAutoSave.saveNow()}
                />
              )}
            </div>
            <div className="flex justify-end gap-2">
              {localEditing ? (
                <Button variant="secondary" onClick={() => handleClose(false)}>
                  {t("common.done")}
                </Button>
              ) : (
                <>
                  <Button variant="ghost" onClick={() => handleClose(false)}>
                    {t("common.cancel")}
                  </Button>
                  <Button
                    variant="primary"
                    disabled={busy || !customValid}
                    onClick={() => void handleCreate()}
                  >
                    {t("common.save")}
                  </Button>
                </>
              )}
            </div>
          </div>
        </div>
      )}
    </Dialog>
  );
}
