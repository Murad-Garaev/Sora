package io.github.sadami3066.sora.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRouteSelectorTest {
    @Test
    fun ranksResponsiveApkMirrorsByLatencyAndKeepsUnreachableFallbacks() = runBlocking {
        val latencies = mapOf(
            "https://mirrors.aliyun.com/alpine/v3.24/main/aarch64/APKINDEX.tar.gz" to 180L,
            "https://mirrors.cloud.tencent.com/alpine/v3.24/main/aarch64/APKINDEX.tar.gz" to null,
            "https://mirrors.tuna.tsinghua.edu.cn/alpine/v3.24/main/aarch64/APKINDEX.tar.gz" to 45L,
            "https://mirrors.ustc.edu.cn/alpine/v3.24/main/aarch64/APKINDEX.tar.gz" to 90L,
            "https://mirrors.huaweicloud.com/alpine/v3.24/main/aarch64/APKINDEX.tar.gz" to 220L,
            "https://mirrors.nju.edu.cn/alpine/v3.24/main/aarch64/APKINDEX.tar.gz" to null,
            "https://dl-cdn.alpinelinux.org/alpine/v3.24/main/aarch64/APKINDEX.tar.gz" to 400L,
        )
        val selector = DownloadRouteSelector(
            probe = { url -> latencies[url] },
        )

        val ranked = selector.selectApkMirrors()

        assertEquals(
            listOf("tuna", "ustc", "aliyun", "huawei", "official", "tencent", "nju"),
            ranked.map { it.id },
        )
    }

    @Test
    fun cachesRouteRankingUntilTtlExpires() = runBlocking {
        var now = 1_000_000L
        var probes = 0
        var firstPhase = true
        val selector = DownloadRouteSelector(
            probe = { url ->
                probes += 1
                if (firstPhase) {
                    if (url.contains("aliyun")) 20L else 150L
                } else {
                    if (url.contains("ustc")) 10L else 200L
                }
            },
            clock = { now },
        )

        val initial = selector.selectApkMirrors()
        assertEquals("aliyun", initial.first().id)
        val initialProbeCount = probes

        now += DownloadRouteSelector.CACHE_TTL_MS - 1_000L
        val cached = selector.selectApkMirrors()
        assertEquals("aliyun", cached.first().id)
        assertEquals(initialProbeCount, probes)

        firstPhase = false
        now += 2_000L
        val refreshed = selector.selectApkMirrors()
        assertEquals("ustc", refreshed.first().id)
        assertTrue(probes > initialProbeCount)
    }

    @Test
    fun expandsGithubReleasePagesAndroidAndGradleUrlsAcrossRoutes() = runBlocking {
        val latencies = mapOf(
            "https://ghfast.top/https://github.com/Sadami3066/Sora/releases/download/v0.1.3/Sora.apk" to 25L,
            "https://gh-proxy.com/https://github.com/Sadami3066/Sora/releases/download/v0.1.3/Sora.apk" to 80L,
            "https://gh-proxy.com/https://sadami3066.github.io/Sora-Market/icons/amap.png" to 30L,
            "https://mirrors.tuna.tsinghua.edu.cn/android/repository/platform-36_r02.zip" to 15L,
            "https://mirrors.huaweicloud.com/gradle/gradle-9.8.2-bin.zip" to 12L,
        )
        val selector = DownloadRouteSelector(probe = { latencies[it] })

        val apkUrls = selector.selectUrlsFor("https://github.com/Sadami3066/Sora/releases/download/v0.1.3/Sora.apk")
        assertEquals(
            "https://ghfast.top/https://github.com/Sadami3066/Sora/releases/download/v0.1.3/Sora.apk",
            apkUrls.first(),
        )
        assertTrue(apkUrls.contains("https://github.com/Sadami3066/Sora/releases/download/v0.1.3/Sora.apk"))

        val iconUrls = selector.selectUrlsFor("https://sadami3066.github.io/Sora-Market/icons/amap.png")
        assertEquals(
            "https://gh-proxy.com/https://sadami3066.github.io/Sora-Market/icons/amap.png",
            iconUrls.first(),
        )
        assertEquals(
            "https://gh-proxy.com/https://sadami3066.github.io/Sora-Market/",
            selector.selectMarketBaseUrls().first(),
        )

        val platformUrls = selector.selectUrlsFor("https://dl.google.com/android/repository/platform-36_r02.zip")
        assertEquals(
            "https://mirrors.tuna.tsinghua.edu.cn/android/repository/platform-36_r02.zip",
            platformUrls.first(),
        )

        val gradleUrls = selector.selectUrlsFor("https://services.gradle.org/distributions/gradle-9.8.2-bin.zip")
        assertEquals(
            "https://mirrors.huaweicloud.com/gradle/gradle-9.8.2-bin.zip",
            gradleUrls.first(),
        )

        assertEquals(
            listOf("https://example.com/custom.tar.gz"),
            selector.selectUrlsFor("https://example.com/custom.tar.gz"),
        )
    }

    @Test
    fun ranksPypiAndNpmMirrorsByLatency() = runBlocking {
        val latencies = mapOf(
            "https://pypi.tuna.tsinghua.edu.cn/simple" to 15L,
            "https://mirrors.aliyun.com/pypi/simple" to 60L,
            "https://mirrors.cloud.tencent.com/npm" to 20L,
            "https://registry.npmmirror.com" to 70L,
        )
        val selector = DownloadRouteSelector(probe = { latencies[it] })

        assertEquals("https://pypi.tuna.tsinghua.edu.cn/simple", selector.selectPypiUrls().first())
        assertEquals("https://mirrors.cloud.tencent.com/npm", selector.selectNpmUrls().first())
    }

    @Test
    fun skipsHeadProbeForGithubApiAndKeepsDirectFirst() = runBlocking {
        var probes = 0
        val selector = DownloadRouteSelector(
            probe = {
                probes += 1
                10L
            },
        )

        val urls = selector.selectUrlsFor("https://api.github.com/repos/Sadami3066/Sora/releases/latest")

        assertEquals(0, probes)
        assertEquals(
            listOf(
                "https://api.github.com/repos/Sadami3066/Sora/releases/latest",
                "https://gh-proxy.com/https://api.github.com/repos/Sadami3066/Sora/releases/latest",
                "https://ghfast.top/https://api.github.com/repos/Sadami3066/Sora/releases/latest",
            ),
            urls,
        )
    }
}
