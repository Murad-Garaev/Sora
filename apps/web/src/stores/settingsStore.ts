import { create } from "zustand";
import type { HostClient } from "../api/hostClient";
import type {
  HostCustomProviderDto,
  HostProviderDto,
  HostRelayDeviceDto,
  HostRelayStatusDto,
  HostSettingsDto,
  SaveCustomProviderPayload,
} from "../api/types";
import { resolveLocale, type AppLanguagePreference, type ResolvedLocale } from "../i18n";
import {
  DEFAULT_SORA_AVATAR_PRESET_ID,
  normalizeSoraAvatarPresetId,
  type BotAvatarPresetId,
} from "../lib/botAvatarPresets";
import { syncNativeAppIcon, syncNativeLanguage } from "../platform/bridge";
import {
  applyThemeTokens,
  normalizeThemePresetId,
  type AppearanceMode,
  type FontStyleId,
  type ThemePresetId,
} from "../platform/theme";

function readStored<T extends string>(key: string, fallback: T): T {
  if (typeof window === "undefined") return fallback;
  try {
    return (window.localStorage.getItem(key) as T) || fallback;
  } catch {
    return fallback;
  }
}

function writeStored(key: string, value: string): void {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(key, value);
  } catch {
    return;
  }
}

export type BrowserSearchEngine = "google" | "bing" | "duckduckgo" | "baidu";
export const DEFAULT_BROWSER_HOMEPAGE = "https://www.google.com";

export interface SettingsStoreState {
  themePreset: ThemePresetId;
  appearance: AppearanceMode;
  fontStyle: FontStyleId;
  customAccent: string | null;
  soraAvatarPresetId: BotAvatarPresetId;
  browserSearchEngine: BrowserSearchEngine;
  browserHomepage: string;
  languagePref: AppLanguagePreference;
  locale: ResolvedLocale;
  dark: boolean;

  hostSettings: HostSettingsDto | null;
  providers: HostProviderDto[];
  customProviders: HostCustomProviderDto[];
  relayStatus: HostRelayStatusDto | null;
  relayDevices: HostRelayDeviceDto[];
  settingsError: string | null;

  clearSettingsError: () => void;
  applyLocalTheme: () => void;
  setThemePreset: (preset: ThemePresetId) => void;
  setAppearance: (appearance: AppearanceMode) => void;
  setFontStyle: (font: FontStyleId) => void;
  setCustomAccent: (hex: string | null) => void;
  setSoraAvatarPresetId: (presetId: BotAvatarPresetId) => void;
  setBrowserSearchEngine: (engine: BrowserSearchEngine) => void;
  setBrowserHomepage: (url: string) => void;
  resetAppearance: () => void;
  setLanguagePref: (client: HostClient | null, pref: AppLanguagePreference) => Promise<void>;

  refreshSettingsData: (client: HostClient) => Promise<void>;
  refreshRelay: (client: HostClient) => Promise<void>;
  patchHostSettings: (client: HostClient, patch: Record<string, unknown>) => Promise<boolean>;

  saveProviderKey: (client: HostClient, providerId: string, apiKey: string) => Promise<void>;
  clearProviderKey: (client: HostClient, providerId: string) => Promise<void>;
  saveCustomProvider: (client: HostClient, body: SaveCustomProviderPayload) => Promise<void>;
  deleteCustomProvider: (client: HostClient, id: string) => Promise<void>;
  logoutOAuth: (client: HostClient, providerId: string) => Promise<void>;

  generatePairCode: (client: HostClient) => Promise<{ link: string; expiresAt?: number | null }>;
  pairRelay: (
    client: HostClient,
    link: string,
    deviceName?: string,
    loginSecret?: string,
  ) => Promise<void>;
  logoutRelay: (client: HostClient) => Promise<void>;
  renameRelayDevice: (client: HostClient, deviceId: string, name: string) => Promise<void>;
  revokeRelayDevice: (client: HostClient, deviceId: string) => Promise<void>;
  setRelayAllowRemote: (client: HostClient, allowRemote: boolean) => Promise<void>;
}

const initialLanguagePref = readStored<AppLanguagePreference>("sora:language", "system");
const initialCustomAccent = readStored<string>("sora:customAccent", "") || null;
const initialSoraAvatarPresetId = normalizeSoraAvatarPresetId(
  readStored<string>("sora:appIconPreset", DEFAULT_SORA_AVATAR_PRESET_ID),
);

function applyAppIconPreference(presetId: BotAvatarPresetId): void {
  if (typeof document !== "undefined") {
    const link = document.querySelector<HTMLLinkElement>('link[rel="icon"]');
    if (link) {
      link.href = `/brand/sora_icon_${presetId}.png`;
    }
  }
  void syncNativeAppIcon(presetId);
}

if (typeof window !== "undefined") {
  applyAppIconPreference(initialSoraAvatarPresetId);
}
const initialSearchEngine = readStored<BrowserSearchEngine>(
  "sora:browserSearchEngine",
  "google",
);
const initialBrowserHomepage = (() => {
  if (typeof window === "undefined") return DEFAULT_BROWSER_HOMEPAGE;
  try {
    const raw = window.localStorage.getItem("sora:browserHomepage");
    return raw === null ? DEFAULT_BROWSER_HOMEPAGE : raw;
  } catch {
    return DEFAULT_BROWSER_HOMEPAGE;
  }
})();

async function syncMeshStoresAfterDeviceChange(client: HostClient, locale: ResolvedLocale): Promise<void> {
  await Promise.allSettled([
    import("./botStore").then(async ({ useBotStore }) => {
      const bots = await useBotStore.getState().refreshBots(client);
      const { useSessionStore } = await import("./sessionStore");
      useSessionStore.getState().syncBots(bots, locale, client);
    }),
    import("./groupStore").then(({ useGroupStore }) => useGroupStore.getState().refreshGroups(client)),
    import("./superStore").then(({ useSuperStore }) => {
      const sup = useSuperStore.getState();
      return Promise.allSettled([sup.refreshHost(client), sup.refreshState(client), sup.refreshTeam(client)]);
    }),
  ]);
}

export const useSettingsStore = create<SettingsStoreState>((set, get) => ({
  themePreset: normalizeThemePresetId(readStored<string>("sora:themePreset", "minimal")),
  appearance: readStored<AppearanceMode>("sora:appearance", "system"),
  fontStyle: readStored<FontStyleId>("sora:fontStyle", "manrope"),
  customAccent: initialCustomAccent,
  soraAvatarPresetId: initialSoraAvatarPresetId,
  browserSearchEngine: initialSearchEngine,
  browserHomepage: initialBrowserHomepage,
  languagePref: initialLanguagePref,
  locale: resolveLocale(initialLanguagePref),
  dark: false,

  hostSettings: null,
  providers: [],
  customProviders: [],
  relayStatus: null,
  relayDevices: [],
  settingsError: null,

  clearSettingsError: () => set({ settingsError: null }),

  applyLocalTheme: () => {
    const { themePreset, appearance, fontStyle, customAccent, hostSettings } = get();
    const dark = applyThemeTokens(themePreset, appearance, fontStyle, customAccent);
    if (typeof document !== "undefined") {
      const scale = (hostSettings?.chatFontScale ?? 100) / 100;
      document.documentElement.style.setProperty("--pi-chat-scale", String(scale));
    }
    set({ dark });
  },

  setThemePreset: (themePreset) => {
    writeStored("sora:themePreset", themePreset);
    set({ themePreset });
    get().applyLocalTheme();
  },

  setAppearance: (appearance) => {
    writeStored("sora:appearance", appearance);
    set({ appearance });
    get().applyLocalTheme();
  },

  setFontStyle: (fontStyle) => {
    writeStored("sora:fontStyle", fontStyle);
    set({ fontStyle });
    get().applyLocalTheme();
  },

  setCustomAccent: (hex) => {
    const clean = hex && /^#[0-9a-fA-F]{6}$/.test(hex.trim()) ? hex.trim() : null;
    writeStored("sora:customAccent", clean ?? "");
    set({ customAccent: clean });
    get().applyLocalTheme();
  },

  setSoraAvatarPresetId: (presetId) => {
    const normalized = normalizeSoraAvatarPresetId(presetId);
    writeStored("sora:appIconPreset", normalized);
    set({ soraAvatarPresetId: normalized });
    applyAppIconPreference(normalized);
  },

  setBrowserSearchEngine: (browserSearchEngine) => {
    writeStored("sora:browserSearchEngine", browserSearchEngine);
    set({ browserSearchEngine });
  },

  setBrowserHomepage: (url) => {
    const clean = url.trim();
    writeStored("sora:browserHomepage", clean);
    set({ browserHomepage: clean });
  },

  resetAppearance: () => {
    writeStored("sora:themePreset", "minimal");
    writeStored("sora:appearance", "system");
    writeStored("sora:fontStyle", "manrope");
    writeStored("sora:customAccent", "");
    set({
      themePreset: "minimal",
      appearance: "system",
      fontStyle: "manrope",
      customAccent: null,
    });
    get().applyLocalTheme();
  },

  setLanguagePref: async (client, pref) => {
    writeStored("sora:language", pref);
    const locale = resolveLocale(pref);
    set({ languagePref: pref, locale });
    if (typeof document !== "undefined") {
      document.documentElement.lang = locale;
    }
    void syncNativeLanguage(locale);
    if (client) {
      const updated = await client.patchSettings({ language: pref }).catch(() => null);
      if (updated) set({ hostSettings: updated });
    }
  },

  refreshSettingsData: async (client) => {
    const [settings, providers, customProviders, relayStatus, relayDevices] = await Promise.all([
      client.getSettings(),
      client.listProviders().catch(() => [] as HostProviderDto[]),
      client.listCustomProviders().catch(() => [] as HostCustomProviderDto[]),
      client.getRelayStatus().catch(() => null),
      client.listRelayDevices().catch(() => [] as HostRelayDeviceDto[]),
    ]);
    const nextPref =
      settings.language === "zh-CN" || settings.language === "en" || settings.language === "system"
        ? (settings.language as AppLanguagePreference)
        : get().languagePref;
    const locale = resolveLocale(nextPref);
    writeStored("sora:language", nextPref);
    if (typeof document !== "undefined") {
      document.documentElement.lang = locale;
      document.documentElement.style.setProperty(
        "--pi-chat-scale",
        String((settings.chatFontScale ?? 100) / 100),
      );
    }
    void syncNativeLanguage(locale);
    set({
      hostSettings: settings,
      languagePref: nextPref,
      locale,
      providers,
      customProviders,
      relayStatus,
      relayDevices,
    });
  },

  refreshRelay: async (client) => {
    const [relayStatus, relayDevices] = await Promise.all([
      client.getRelayStatus().catch(() => null),
      client.listRelayDevices().catch(() => [] as HostRelayDeviceDto[]),
    ]);
    set({ relayStatus, relayDevices });
  },

  patchHostSettings: async (client, patch) => {
    set({ settingsError: null });
    try {
      const updated = await client.patchSettings(patch);
      if (typeof document !== "undefined") {
        document.documentElement.style.setProperty(
          "--pi-chat-scale",
          String((updated.chatFontScale ?? 100) / 100),
        );
      }
      set({ hostSettings: updated });
      return true;
    } catch (err) {
      set({ settingsError: err instanceof Error ? err.message : "Failed to save settings" });
      return false;
    }
  },

  saveProviderKey: async (client, providerId, apiKey) => {
    await client.saveProviderKey(providerId, apiKey);
    await get().refreshSettingsData(client);
  },

  clearProviderKey: async (client, providerId) => {
    await client.clearProviderKey(providerId);
    await get().refreshSettingsData(client);
  },

  saveCustomProvider: async (client, body) => {
    await client.saveCustomProvider(body);
    await get().refreshSettingsData(client);
  },

  deleteCustomProvider: async (client, id) => {
    await client.deleteCustomProvider(id);
    await get().refreshSettingsData(client);
  },

  logoutOAuth: async (client, providerId) => {
    await client.logoutOAuth(providerId);
    await get().refreshSettingsData(client);
  },

  generatePairCode: (client) => client.generatePairCode(),

  pairRelay: async (client, link, deviceName, loginSecret) => {
    const status = await client.pairRelay({
      link,
      deviceName: deviceName?.trim() || undefined,
      loginSecret: loginSecret?.trim() || undefined,
    });
    set({ relayStatus: status });
    await Promise.all([get().refreshRelay(client), get().refreshSettingsData(client)]);
  },

  logoutRelay: async (client) => {
    await client.logoutRelay();
    await get().refreshRelay(client);
    await syncMeshStoresAfterDeviceChange(client, get().locale);
    void import("./workbenchStore").then(({ useWorkbenchStore }) => {
      useWorkbenchStore.getState().pruneRemoteScopes();
    });
  },

  renameRelayDevice: async (client, deviceId, name) => {
    await client.renameRelayDevice(deviceId, name);
    await Promise.all([get().refreshRelay(client), get().refreshSettingsData(client)]);
  },

  revokeRelayDevice: async (client, deviceId) => {
    await client.revokeRelayDevice(deviceId);
    await get().refreshRelay(client);
    await syncMeshStoresAfterDeviceChange(client, get().locale);
    void import("./workbenchStore").then(({ useWorkbenchStore }) => {
      useWorkbenchStore.getState().pruneDeviceScopes(deviceId);
    });
  },

  setRelayAllowRemote: async (client, allowRemote) => {
    const status = await client.setRelayAllowRemote(allowRemote);
    set({ relayStatus: status });
  },
}));
