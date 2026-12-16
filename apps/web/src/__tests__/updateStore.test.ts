import { describe, expect, it } from "vitest";
import {
  DESKTOP_UPDATE_INTERVAL_MS,
  DESKTOP_UPDATE_ONLINE_COOLDOWN_MS,
  DESKTOP_UPDATE_PAGE_STALE_MS,
  DESKTOP_UPDATE_RETRY_MS,
  shouldRunDesktopUpdateCheck,
} from "../stores/updateStore";

describe("desktop updateStore policy", () => {
  it("always allows manual checks unless a check is already running", () => {
    const now = 1_000_000;
    expect(
      shouldRunDesktopUpdateCheck({
        reason: "manual",
        now,
        lastCheckedAt: now - 1000,
        lastAttemptAt: now - 500,
        checking: false,
        lastFailed: false,
      }),
    ).toBe(true);

    expect(
      shouldRunDesktopUpdateCheck({
        reason: "manual",
        now,
        lastCheckedAt: null,
        lastAttemptAt: null,
        checking: true,
        lastFailed: false,
      }),
    ).toBe(false);
  });

  it("throttles background checks to 4h after success and 15m after failure", () => {
    const now = 100_000_000;
    expect(
      shouldRunDesktopUpdateCheck({
        reason: "startup",
        now,
        lastCheckedAt: now - (DESKTOP_UPDATE_INTERVAL_MS - 1_000),
        lastAttemptAt: null,
        checking: false,
        lastFailed: false,
      }),
    ).toBe(false);

    expect(
      shouldRunDesktopUpdateCheck({
        reason: "focus",
        now,
        lastCheckedAt: now - (DESKTOP_UPDATE_INTERVAL_MS + 1_000),
        lastAttemptAt: null,
        checking: false,
        lastFailed: false,
      }),
    ).toBe(true);

    expect(
      shouldRunDesktopUpdateCheck({
        reason: "resume",
        now,
        lastCheckedAt: null,
        lastAttemptAt: now - (DESKTOP_UPDATE_RETRY_MS - 1_000),
        checking: false,
        lastFailed: true,
      }),
    ).toBe(false);

    expect(
      shouldRunDesktopUpdateCheck({
        reason: "interval",
        now,
        lastCheckedAt: null,
        lastAttemptAt: now - (DESKTOP_UPDATE_RETRY_MS + 1_000),
        checking: false,
        lastFailed: true,
      }),
    ).toBe(true);
  });

  it("recovers quickly on online event after prior failure and refreshes stale page opens after 10m", () => {
    const now = 50_000_000;
    expect(
      shouldRunDesktopUpdateCheck({
        reason: "online",
        now,
        lastCheckedAt: null,
        lastAttemptAt: now - (DESKTOP_UPDATE_ONLINE_COOLDOWN_MS + 500),
        checking: false,
        lastFailed: true,
      }),
    ).toBe(true);

    expect(
      shouldRunDesktopUpdateCheck({
        reason: "online",
        now,
        lastCheckedAt: null,
        lastAttemptAt: now - 5_000,
        checking: false,
        lastFailed: true,
      }),
    ).toBe(false);

    expect(
      shouldRunDesktopUpdateCheck({
        reason: "page",
        now,
        lastCheckedAt: now - (DESKTOP_UPDATE_PAGE_STALE_MS - 1_000),
        lastAttemptAt: now - (DESKTOP_UPDATE_ONLINE_COOLDOWN_MS + 500),
        checking: false,
        lastFailed: false,
      }),
    ).toBe(false);

    expect(
      shouldRunDesktopUpdateCheck({
        reason: "page",
        now,
        lastCheckedAt: now - (DESKTOP_UPDATE_PAGE_STALE_MS + 1_000),
        lastAttemptAt: now - (DESKTOP_UPDATE_ONLINE_COOLDOWN_MS + 500),
        checking: false,
        lastFailed: false,
      }),
    ).toBe(true);

    expect(
      shouldRunDesktopUpdateCheck({
        reason: "page",
        now,
        lastCheckedAt: now - (DESKTOP_UPDATE_PAGE_STALE_MS + 1_000),
        lastAttemptAt: null,
        checking: false,
        lastFailed: false,
        hasKnownUpdate: true,
      }),
    ).toBe(false);
  });
});
