import { create } from "zustand";
import { checkDesktopUpdates, type DesktopUpdateCheckResult } from "../platform/bridge";

export type DesktopUpdateCheckReason =
  | "manual"
  | "page"
  | "online"
  | "startup"
  | "focus"
  | "resume"
  | "interval";

export interface ShouldCheckDesktopUpdateInput {
  reason: DesktopUpdateCheckReason;
  now: number;
  lastCheckedAt: number | null;
  lastAttemptAt: number | null;
  checking: boolean;
  lastFailed: boolean;
  hasKnownUpdate?: boolean;
}

export const DESKTOP_UPDATE_INTERVAL_MS = 4 * 60 * 60 * 1000;
export const DESKTOP_UPDATE_RETRY_MS = 15 * 60 * 1000;
export const DESKTOP_UPDATE_PAGE_STALE_MS = 10 * 60 * 1000;
export const DESKTOP_UPDATE_ONLINE_COOLDOWN_MS = 30 * 1000;

const STORAGE_KEY = "sora:desktopUpdate:v1";

interface PersistedUpdateSnapshot {
  lastCheckedAt: number | null;
  lastAttemptAt: number | null;
  result: DesktopUpdateCheckResult | null;
}

function readPersistedSnapshot(): PersistedUpdateSnapshot {
  if (typeof window === "undefined") {
    return { lastCheckedAt: null, lastAttemptAt: null, result: null };
  }
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY);
    if (!raw) return { lastCheckedAt: null, lastAttemptAt: null, result: null };
    const parsed = JSON.parse(raw) as Partial<PersistedUpdateSnapshot> | null;
    return {
      lastCheckedAt: typeof parsed?.lastCheckedAt === "number" ? parsed.lastCheckedAt : null,
      lastAttemptAt: typeof parsed?.lastAttemptAt === "number" ? parsed.lastAttemptAt : null,
      result: parsed?.result && typeof parsed.result === "object" ? parsed.result : null,
    };
  } catch {
    return { lastCheckedAt: null, lastAttemptAt: null, result: null };
  }
}

function writePersistedSnapshot(snapshot: PersistedUpdateSnapshot): void {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify(snapshot));
  } catch {
    return;
  }
}

export function shouldRunDesktopUpdateCheck(input: ShouldCheckDesktopUpdateInput): boolean {
  if (input.checking) return false;
  if (input.reason === "manual") return true;

  const { now, lastCheckedAt, lastAttemptAt, lastFailed, reason, hasKnownUpdate } = input;
  if (reason === "online" && (lastFailed || lastCheckedAt === null)) {
    return lastAttemptAt === null || now - lastAttemptAt >= DESKTOP_UPDATE_ONLINE_COOLDOWN_MS;
  }
  if (reason === "page") {
    if (hasKnownUpdate) return false;
    if (lastAttemptAt !== null && now - lastAttemptAt < DESKTOP_UPDATE_ONLINE_COOLDOWN_MS) {
      return false;
    }
    return lastCheckedAt === null || now - lastCheckedAt >= DESKTOP_UPDATE_PAGE_STALE_MS;
  }
  if (lastCheckedAt !== null && now - lastCheckedAt < DESKTOP_UPDATE_INTERVAL_MS) {
    return false;
  }
  if (lastAttemptAt !== null && now - lastAttemptAt < DESKTOP_UPDATE_RETRY_MS) {
    return false;
  }
  return true;
}

interface UpdateStoreState {
  checking: boolean;
  result: DesktopUpdateCheckResult | null;
  lastCheckedAt: number | null;
  lastAttemptAt: number | null;
  syncAppVersion: (currentVersion?: string | null) => void;
  checkIfDue: (
    reason: DesktopUpdateCheckReason,
    options?: { currentVersion?: string | null },
  ) => Promise<DesktopUpdateCheckResult | null>;
}

const initial = readPersistedSnapshot();

export const useUpdateStore = create<UpdateStoreState>((set, get) => ({
  checking: false,
  result: initial.result,
  lastCheckedAt: initial.lastCheckedAt,
  lastAttemptAt: initial.lastAttemptAt,

  syncAppVersion: (currentVersion) => {
    const clean = currentVersion?.trim();
    if (!clean) return;
    const prev = get().result;
    if (prev && prev.currentVersion && prev.currentVersion !== clean) {
      const resetSnapshot: PersistedUpdateSnapshot = {
        lastCheckedAt: null,
        lastAttemptAt: null,
        result: null,
      };
      writePersistedSnapshot(resetSnapshot);
      set(resetSnapshot);
    }
  },

  checkIfDue: async (reason, options) => {
    const currentVersion = options?.currentVersion?.trim();
    if (currentVersion) {
      get().syncAppVersion(currentVersion);
    }
    const now = Date.now();
    const state = get();
    const lastFailed = state.result?.status === "error";
    const hasKnownUpdate = state.result?.status === "update_available";

    if (
      !shouldRunDesktopUpdateCheck({
        reason,
        now,
        lastCheckedAt: state.lastCheckedAt,
        lastAttemptAt: state.lastAttemptAt,
        checking: state.checking,
        lastFailed,
        hasKnownUpdate,
      })
    ) {
      return state.result;
    }

    set({ checking: true, lastAttemptAt: now });
    try {
      const res = await checkDesktopUpdates();
      if (!res) {
        set({ checking: false });
        return get().result;
      }
      const prev = get().result;
      const preserveKnownUpdate =
        reason !== "manual" &&
        res.status === "error" &&
        prev?.status === "update_available" &&
        (!currentVersion || !prev.currentVersion || prev.currentVersion === currentVersion);

      const nextResult = preserveKnownUpdate ? prev : res;
      const nextCheckedAt =
        res.status === "error" ? get().lastCheckedAt : (res.checkedAt || Date.now());
      const snapshot: PersistedUpdateSnapshot = {
        lastCheckedAt: nextCheckedAt,
        lastAttemptAt: now,
        result: nextResult,
      };
      writePersistedSnapshot(snapshot);
      set({
        checking: false,
        result: nextResult,
        lastCheckedAt: nextCheckedAt,
        lastAttemptAt: now,
      });
      return nextResult;
    } catch {
      set({ checking: false });
      return get().result;
    }
  },
}));
