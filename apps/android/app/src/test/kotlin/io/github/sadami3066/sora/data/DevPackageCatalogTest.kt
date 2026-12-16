package io.github.sadami3066.sora.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DevPackageCatalogTest {
    @Test
    fun packageIdsAreUnique() {
        val ids = DevPackageCatalog.packages.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
    }

    @Test
    fun everyPackageExplainsItsPurpose() {
        DevPackageCatalog.packages.forEach { packageInfo ->
            assertTrue("package ${packageInfo.id} has no description", packageInfo.descriptionRes != 0)
        }
    }

    @Test
    fun bundlesReferenceKnownPackages() {
        assertEquals(4, DevPackageCatalog.bundles.size)
        val known = DevPackageCatalog.packages.map { it.id }.toSet()
        DevPackageCatalog.bundles.forEach { bundle ->
            assertTrue("bundle ${bundle.id} is empty", bundle.packageIds.isNotEmpty())
            assertTrue(
                "bundle ${bundle.id} references unknown package",
                known.containsAll(bundle.packageIds),
            )
            assertEquals(bundle.packageIds.size, bundle.packageIds.distinct().size)
        }
    }

    @Test
    fun baseBundleCoversRuntimeBasics() {
        val base = DevPackageCatalog.bundleById("base")!!
        assertTrue(
            base.packageIds.containsAll(
                listOf(
                    "curl", "wget", "python3", "py3-pip", "nodejs", "npm",
                    "ripgrep", "fd", "ffmpeg", "openssh-client",
                ),
            ),
        )
    }

    @Test
    fun officeBundleCoversDocumentsAndExcel() {
        val office = DevPackageCatalog.bundleById("office")!!
        assertTrue(office.packageIds.containsAll(listOf("poppler-utils", "py3-openpyxl", "tesseract-ocr")))
        val command = office.postInstallCommand.orEmpty()
        assertTrue(command.isNotBlank())
        assertTrue(command.contains("python-docx"))
        assertTrue(command.contains("python-pptx"))
    }

    @Test
    fun devBundleCoversBuildAndGitHub() {
        val dev = DevPackageCatalog.bundleById("dev")!!
        assertTrue(dev.packageIds.containsAll(listOf("git", "github-cli", "build-base", "make")))
    }

    @Test
    fun apkDevBundleCoversBuildTools() {
        val apkDev = DevPackageCatalog.bundleById("apkdev")!!
        assertTrue(
            apkDev.packageIds.containsAll(
                listOf("bash", "coreutils", "findutils", "procps", "xz", "tar", "gcc", "musl-dev"),
            ),
        )
        assertEquals(4, apkDev.downloads.size)
        val sdk = apkDev.downloads.first { it.id == "android-sdk" }
        assertEquals(
            "https://github.com/Sadami3066/Sora-Market/releases/download/toolchains-20261201/android-sdk-aarch64-linux-musl.tar.xz",
            sdk.url,
        )
        assertEquals(
            "11639af20443660678e1bd26bf67ac08ee706552bb40d39ed4c6f1f9f994fa87",
            sdk.sha256,
        )
        apkDev.downloads.forEach { download ->
            assertTrue("download ${download.id} url", download.url.startsWith("https://"))
            assertEquals(64, download.sha256.length)
            val command = download.installCommand()
            assertTrue(command.contains("sha256sum -c -"))
            assertTrue(command.contains("-fsSL"))
            assertTrue(command.contains("--retry-all-errors"))
            assertTrue(command.contains(download.markerPath))
            assertTrue(command.contains("rm -f /tmp/sora-downloads/${download.fileName}.part; exit 1"))
            assertTrue(command.indexOf("sha256sum -c - >/dev/null 2>&1") < command.indexOf("-C -"))
            assertTrue(download.installedCheckExpr().contains(download.markerPath))
        }
    }

    @Test
    fun composeBundleMergesExtrasOverlaysAndDownloads() {
        val base = DevPackageCatalog.bundleById("base")!!
        val composed = DevPackageCatalog.composeBundle(
            base,
            extraPackageIds = listOf("tesseract-ocr", "not-a-package", "tesseract-ocr"),
            overlayBundleIds = listOf("dev", "base"),
        )
        val catalogOrder = DevPackageCatalog.packages.map { it.id }
        assertEquals(composed.packageIds.sortedBy(catalogOrder::indexOf), composed.packageIds)
        assertTrue(composed.packageIds.contains("tesseract-ocr"))
        assertTrue(composed.packageIds.containsAll(listOf("git", "github-cli")))
        assertTrue(composed.packageIds.none { it == "not-a-package" })
        assertEquals(composed.packageIds.size, composed.packageIds.distinct().size)
        assertTrue(composed.downloads.isEmpty())
    }

    @Test
    fun composeApkDevBundleKeepsBuildToolsAndMirrors() {
        val apkDev = DevPackageCatalog.bundleById("apkdev")!!
        val composedAuto = DevPackageCatalog.composeBundle(
            apkDev,
            extraPackageIds = listOf("git"),
        )
        assertEquals(4, composedAuto.downloads.size)
        assertTrue(composedAuto.packageIds.contains("git"))
        assertTrue(composedAuto.autoSelectMirror)
        assertTrue(composedAuto.mirrorUrls.isEmpty())

        val composedPinned = DevPackageCatalog.composeBundle(
            apkDev,
            mirrorId = "tuna",
        )
        assertTrue(!composedPinned.autoSelectMirror)
        assertEquals(
            listOf(
                "https://mirrors.tuna.tsinghua.edu.cn/alpine/v3.24/main",
                "https://mirrors.tuna.tsinghua.edu.cn/alpine/v3.24/community",
            ),
            composedPinned.mirrorUrls,
        )
    }

    @Test
    fun apkMirrorsCoverSevenSourcesAndAutoDefault() {
        assertEquals(
            listOf("aliyun", "tencent", "tuna", "ustc", "huawei", "nju", "official"),
            ApkMirrors.all.map { it.id },
        )
        assertEquals(ApkMirrors.AUTO_ID, ApkMirrors.defaultId)
        assertEquals(2, ApkMirrors.lines("aliyun").size)
        assertEquals(14, ApkMirrors.lines(ApkMirrors.all.map { it.id }).size)
        assertTrue(ApkMirrors.lines("nope").isEmpty())
    }

    @Test
    fun multiUrlInstallCommandTriesAllRoutesWithShaCheck() {
        val sdk = DevPackageCatalog.buildTools.first { it.id == "android-sdk" }
        val command = sdk.installCommand(
            listOf(
                "https://ghfast.top/${sdk.url}",
                sdk.url,
            ),
        )
        assertTrue(command.contains("https://ghfast.top/${sdk.url}"))
        assertTrue(command.contains(sdk.url))
        assertTrue(command.contains("sha256sum -c -"))
    }

    @Test
    fun estimatedSizeLabelSumsCatalogSizes() {
        assertEquals("~3 MB", DevPackageCatalog.estimatedSizeLabel(listOf("curl", "wget", "jq")))
        assertEquals(
            "~140 MB",
            DevPackageCatalog.estimatedSizeLabel(listOf("gcc", "musl-dev")),
        )
    }
}
