import { describe, expect, it } from "vitest";
import {
  buildGitHubApiCandidateUrls,
  checkGitHubUpdate,
  compareSemver,
  evaluateGitHubRelease,
  LATEST_RELEASE_API,
  LATEST_RELEASE_PAGE,
  selectPlatformAsset,
} from "../src/main/updater.js";

describe("desktop GitHub release updater", () => {
  it("compares semantic versions accurately", () => {
    expect(compareSemver("2.1.0", "2.0.3")).toBe(1);
    expect(compareSemver("v2.0.3", "2.0.3")).toBe(0);
    expect(compareSemver("2.0.2", "2.0.3")).toBe(-1);
    expect(compareSemver("v1.2.3foo", "1.2.3")).toBe(0);
  });

  it("matches amd64/aarch64 aliases and excludes non-darwin zip assets", () => {
    const mixed = [
      {
        name: "sora-host-0.1.2-windows-x64.zip",
        browser_download_url: "https://github.com/example/sora-host-0.1.2-windows-x64.zip",
      },
      {
        name: "Sora-0.1.2-arm64.deb",
        browser_download_url: "https://github.com/example/Sora-0.1.2-arm64.deb",
      },
      {
        name: "Sora-0.1.2-amd64.deb",
        browser_download_url: "https://github.com/example/Sora-0.1.2-amd64.deb",
      },
      {
        name: "Sora-0.1.2-mac-arm64.zip",
        browser_download_url: "https://github.com/example/Sora-0.1.2-mac-arm64.zip",
      },
    ];
    expect(selectPlatformAsset(mixed, "linux", "x64")).toContain("-amd64.deb");
    expect(selectPlatformAsset(mixed, "darwin", "arm64")).toContain("-mac-arm64.zip");
    expect(
      selectPlatformAsset(
        [
          {
            name: "sora-host-0.1.2-windows-x64.zip",
            browser_download_url: "https://github.com/example/sora-host-0.1.2-windows-x64.zip",
          },
        ],
        "darwin",
        "arm64",
      ),
    ).toBeNull();
  });

  it("selects matching platform installer assets cleanly", () => {
    const assets = [
      {
        name: "Sora-2.1.0-x86_64.AppImage",
        browser_download_url: "https://github.com/example/Sora-2.1.0-x86_64.AppImage",
      },
      {
        name: "Sora-2.1.0-arm64.dmg",
        browser_download_url: "https://github.com/example/Sora-2.1.0-arm64.dmg",
      },
      {
        name: "Sora-2.1.0-x64.dmg",
        browser_download_url: "https://github.com/example/Sora-2.1.0-x64.dmg",
      },
      {
        name: "Sora-0.1.0-x64-portable.exe",
        browser_download_url: "https://github.com/example/Sora-0.1.0-x64-portable.exe",
      },
      {
        name: "Sora-0.1.0-x64-setup.exe",
        browser_download_url: "https://github.com/example/Sora-0.1.0-x64-setup.exe",
      },
    ];

    expect(selectPlatformAsset(assets, "linux", "x64")).toContain(".AppImage");
    expect(selectPlatformAsset(assets, "darwin", "arm64")).toContain("arm64.dmg");
    expect(selectPlatformAsset(assets, "darwin", "x64")).toContain("x64.dmg");
    expect(selectPlatformAsset(assets, "win32", "x64")).toContain("-setup.exe");
    expect(
      selectPlatformAsset(
        [{ name: "Sora-0.1.0-x86_64.rpm", browser_download_url: "https://github.com/example/Sora-0.1.0-x86_64.rpm" }],
        "linux",
        "x64",
      ),
    ).toContain(".rpm");
  });

  it("evaluates release payload, skips drafts, and detects updates", () => {
    expect(
      evaluateGitHubRelease({ draft: true, tag_name: "v9.9.9" }, "2.0.3", "linux", "x64", 100),
    ).toMatchObject({ status: "up_to_date", releaseUrl: LATEST_RELEASE_PAGE });

    expect(
      evaluateGitHubRelease(
        { tag_name: "v2.0.3", html_url: "https://github.com/Sadami3066/Sora/releases/tag/v2.0.3" },
        "2.0.3",
        "linux",
        "x64",
        100,
      ),
    ).toMatchObject({ status: "up_to_date", latestVersion: "2.0.3" });

    expect(
      evaluateGitHubRelease(
        {
          tag_name: "v2.2.0",
          body: "New features",
          html_url: "https://github.com/Sadami3066/Sora/releases/tag/v2.2.0",
          assets: [
            {
              name: "Sora-2.2.0.AppImage",
              browser_download_url: "https://github.com/Sadami3066/Sora/releases/download/v2.2.0/Sora-2.2.0.AppImage",
            },
          ],
        },
        "2.0.3",
        "linux",
        "x64",
        200,
      ),
    ).toMatchObject({
      status: "update_available",
      latestVersion: "2.2.0",
      releaseNotes: "New features",
      downloadUrl: "https://github.com/Sadami3066/Sora/releases/download/v2.2.0/Sora-2.2.0.AppImage",
    });
  });

  it("expands GitHub API candidates and fails over when direct route fails or returns invalid payload", async () => {
    expect(buildGitHubApiCandidateUrls()).toEqual([
      LATEST_RELEASE_API,
      `https://gh-proxy.com/${LATEST_RELEASE_API}`,
      `https://ghfast.top/${LATEST_RELEASE_API}`,
    ]);

    const seen: string[] = [];
    const result = await checkGitHubUpdate("0.1.3", "linux", "x64", async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      seen.push(url);
      if (url === LATEST_RELEASE_API) {
        throw new Error("ETIMEDOUT");
      }
      if (url.startsWith("https://gh-proxy.com/")) {
        return new Response(JSON.stringify({ invalid: true }), { status: 200 });
      }
      return new Response(
        JSON.stringify({
          tag_name: "v0.1.4",
          body: "Fixes",
          assets: [
            {
              name: "Sora-0.1.4-x86_64.AppImage",
              browser_download_url: "https://github.com/Sadami3066/Sora/releases/download/v0.1.4/Sora-0.1.4-x86_64.AppImage",
            },
          ],
        }),
        { status: 200 },
      );
    });

    expect(seen).toEqual(buildGitHubApiCandidateUrls());
    expect(result).toMatchObject({
      status: "update_available",
      latestVersion: "0.1.4",
      downloadUrl: "https://github.com/Sadami3066/Sora/releases/download/v0.1.4/Sora-0.1.4-x86_64.AppImage",
    });

    const direct404Seen: string[] = [];
    const notFound = await checkGitHubUpdate("0.1.3", "linux", "x64", async (input) => {
      direct404Seen.push(typeof input === "string" ? input : input.toString());
      return new Response("Not Found", { status: 404 });
    });
    expect(direct404Seen).toEqual([LATEST_RELEASE_API]);
    expect(notFound).toMatchObject({ status: "error", error: "HTTP 404" });
  });
});
