package io.github.sadami3066.sora.data

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal enum class RouteGroup {
    ALPINE_APK,
    PYPI,
    NPM,
    GITHUB_RELEASE,
    GITHUB_RAW,
    GITHUB_API,
    GITHUB_PAGES,
    ANDROID_SDK_REPO,
    GRADLE_DIST,
}

/**
 * Probes candidate mirrors/routes concurrently via lightweight `HEAD` requests, caches the fastest
 * route ordering per [RouteGroup] for 10 minutes, and always preserves full ordered failover lists.
 */
class DownloadRouteSelector(
    private val probe: suspend (String) -> Long? = defaultHeadProbe(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val probeTimeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
    private val cacheTtlMs: Long = CACHE_TTL_MS,
) {
    private data class CachedOrder(
        val routeIds: List<String>,
        val recordedAtMs: Long,
    )

    private data class RouteEntry(
        val id: String,
        val url: String,
    )

    private val cache = ConcurrentHashMap<RouteGroup, CachedOrder>()
    private val groupLocks = ConcurrentHashMap<RouteGroup, Mutex>()

    suspend fun selectApkMirrors(): List<ApkMirror> {
        val candidates = ApkMirrors.all.map { mirror ->
            RouteEntry(
                id = mirror.id,
                url = "${mirror.baseUrl}/${ApkMirrors.BRANCH}/main/aarch64/APKINDEX.tar.gz",
            )
        }
        val rankedIds = rankedIds(RouteGroup.ALPINE_APK, candidates)
        val byId = ApkMirrors.all.associateBy { it.id }
        return rankedIds.mapNotNull(byId::get)
    }

    suspend fun selectPypiUrls(): List<String> {
        val candidates = PYPI_MIRRORS.mapIndexed { idx, base -> RouteEntry(id = "pypi_$idx", url = base) }
        val rankedIds = rankedIds(RouteGroup.PYPI, candidates)
        val byId = candidates.associateBy { it.id }
        return rankedIds.mapNotNull { byId[it]?.url }
    }

    suspend fun selectNpmUrls(): List<String> {
        val candidates = NPM_MIRRORS.mapIndexed { idx, base -> RouteEntry(id = "npm_$idx", url = base) }
        val rankedIds = rankedIds(RouteGroup.NPM, candidates)
        val byId = candidates.associateBy { it.id }
        return rankedIds.mapNotNull { byId[it]?.url }
    }

    suspend fun selectMarketBaseUrls(): List<String> {
        val candidates = GITHUB_PAGES_PREFIXES.map { (id, base) ->
            RouteEntry(id = id, url = base + "registry.json.sig")
        }
        val rankedIds = rankedIds(RouteGroup.GITHUB_PAGES, candidates)
        val byId = GITHUB_PAGES_PREFIXES.toMap()
        return rankedIds.mapNotNull(byId::get)
    }

    suspend fun selectUrlsFor(url: String): List<String> {
        val resolved = classify(url) ?: return listOf(url)
        val (group, candidates) = resolved
        if (group == RouteGroup.GITHUB_API) {
            return candidates.map { it.url }
        }
        val rankedIds = rankedIds(group, candidates)
        val byId = candidates.associateBy { it.id }
        return rankedIds.mapNotNull { byId[it]?.url }
    }

    internal fun invalidate(group: RouteGroup) {
        cache.remove(group)
    }

    fun invalidateAll() {
        cache.clear()
    }

    private suspend fun rankedIds(group: RouteGroup, candidates: List<RouteEntry>): List<String> {
        val validIds = candidates.map { it.id }
        val now = clock()
        cache[group]?.takeIf { now - it.recordedAtMs in 0 until cacheTtlMs }?.let { cached ->
            return mergeRankedOrder(cached.routeIds, validIds)
        }
        val mutex = groupLocks.computeIfAbsent(group) { Mutex() }
        return mutex.withLock {
            val recheckNow = clock()
            cache[group]?.takeIf { recheckNow - it.recordedAtMs in 0 until cacheTtlMs }?.let { cached ->
                return@withLock mergeRankedOrder(cached.routeIds, validIds)
            }
            val measured = coroutineScope {
                candidates.mapIndexed { index, entry ->
                    async {
                        val latency = withTimeoutOrNull(probeTimeoutMs) {
                            runCatching { probe(entry.url) }
                                .onFailure { if (it is CancellationException) throw it }
                                .getOrNull()
                        }
                        MeasuredRoute(entry.id, index, latency)
                    }
                }.map { it.await() }
            }
            val ordered = buildList {
                measured
                    .filter { it.latencyMs != null }
                    .sortedWith(compareBy<MeasuredRoute> { it.latencyMs }.thenBy { it.defaultIndex })
                    .forEach { add(it.id) }
                measured
                    .filter { it.latencyMs == null }
                    .sortedBy { it.defaultIndex }
                    .forEach { add(it.id) }
            }
            cache[group] = CachedOrder(routeIds = ordered, recordedAtMs = clock())
            ordered
        }
    }

    private fun mergeRankedOrder(cachedIds: List<String>, validIds: List<String>): List<String> {
        val validSet = validIds.toSet()
        val head = cachedIds.filter { it in validSet }
        val tail = validIds.filter { it !in head }
        return head + tail
    }

    private fun classify(url: String): Pair<RouteGroup, List<RouteEntry>>? {
        if (url.startsWith(MARKET_PAGES_BASE)) {
            val rel = url.removePrefix(MARKET_PAGES_BASE)
            return RouteGroup.GITHUB_PAGES to GITHUB_PAGES_PREFIXES.map { (id, base) ->
                RouteEntry(id = id, url = base + rel)
            }
        }
        if (url.startsWith(GITHUB_API_BASE)) {
            return RouteGroup.GITHUB_API to GITHUB_API_PREFIXES.map { (id, prefix) ->
                RouteEntry(id = id, url = prefix + url)
            }
        }
        if (url.startsWith(GITHUB_RAW_BASE)) {
            val rel = url.removePrefix(GITHUB_RAW_BASE)
            val segments = rel.split('/', limit = 4)
            val jsdelivrUrl = if (segments.size == 4 && segments[2] != "refs") {
                "https://cdn.jsdelivr.net/gh/${segments[0]}/${segments[1]}@${segments[2]}/${segments[3]}"
            } else {
                null
            }
            val candidates = buildList {
                add(RouteEntry(id = "direct", url = url))
                if (jsdelivrUrl != null) {
                    add(RouteEntry(id = "jsdelivr", url = jsdelivrUrl))
                }
                GITHUB_PROXY_PREFIXES.forEach { (id, prefix) ->
                    add(RouteEntry(id = id, url = prefix + url))
                }
            }
            return RouteGroup.GITHUB_RAW to candidates
        }
        if (isGitHubReleaseDownload(url)) {
            val candidates = buildList {
                add(RouteEntry(id = "direct", url = url))
                GITHUB_PROXY_PREFIXES.forEach { (id, prefix) ->
                    add(RouteEntry(id = id, url = prefix + url))
                }
            }
            return RouteGroup.GITHUB_RELEASE to candidates
        }
        if (url.startsWith(ANDROID_REPO_BASE)) {
            val rel = url.removePrefix(ANDROID_REPO_BASE)
            return RouteGroup.ANDROID_SDK_REPO to ANDROID_REPO_BASES.map { (id, base) ->
                RouteEntry(id = id, url = base + rel)
            }
        }
        if (url.startsWith(GRADLE_DIST_BASE)) {
            val rel = url.removePrefix(GRADLE_DIST_BASE)
            return RouteGroup.GRADLE_DIST to GRADLE_DIST_BASES.map { (id, base) ->
                RouteEntry(id = id, url = base + rel)
            }
        }
        return null
    }

    private fun isGitHubReleaseDownload(url: String): Boolean =
        (url.startsWith("https://github.com/") && "/releases/download/" in url) ||
            url.startsWith("https://objects.githubusercontent.com/") ||
            url.startsWith("https://release-assets.githubusercontent.com/")

    private data class MeasuredRoute(
        val id: String,
        val defaultIndex: Int,
        val latencyMs: Long?,
    )

    companion object {
        internal const val CACHE_TTL_MS = 10L * 60L * 1000L
        internal const val DEFAULT_PROBE_TIMEOUT_MS = 2_500L
        private const val USER_AGENT = "Sora-Android"

        private const val MARKET_PAGES_BASE = "https://sadami3066.github.io/Sora-Market/"
        private const val GITHUB_API_BASE = "https://api.github.com/"
        private const val GITHUB_RAW_BASE = "https://raw.githubusercontent.com/"
        private const val ANDROID_REPO_BASE = "https://dl.google.com/android/repository/"
        private const val GRADLE_DIST_BASE = "https://services.gradle.org/distributions/"

        private val PYPI_MIRRORS = listOf(
            "https://mirrors.aliyun.com/pypi/simple",
            "https://pypi.tuna.tsinghua.edu.cn/simple",
            "https://mirrors.cloud.tencent.com/pypi/simple",
            "https://pypi.mirrors.ustc.edu.cn/simple",
            "https://pypi.org/simple",
        )

        private val NPM_MIRRORS = listOf(
            "https://registry.npmmirror.com",
            "https://mirrors.cloud.tencent.com/npm",
            "https://repo.huaweicloud.com/repository/npm",
            "https://registry.npmjs.org",
        )

        private val GITHUB_PROXY_PREFIXES = listOf(
            "gh-proxy" to "https://gh-proxy.com/",
            "ghfast" to "https://ghfast.top/",
            "hk-gh-proxy" to "https://hk.gh-proxy.com/",
            "cdn-gh-proxy" to "https://cdn.gh-proxy.org/",
        )

        private val GITHUB_API_PREFIXES = listOf(
            "direct" to "",
            "gh-proxy" to "https://gh-proxy.com/",
            "ghfast" to "https://ghfast.top/",
        )

        private val GITHUB_PAGES_PREFIXES = listOf(
            "direct" to MARKET_PAGES_BASE,
            "gh-proxy" to "https://gh-proxy.com/$MARKET_PAGES_BASE",
            "ghfast" to "https://ghfast.top/$MARKET_PAGES_BASE",
        )

        private val ANDROID_REPO_BASES = listOf(
            "direct" to ANDROID_REPO_BASE,
            "tuna" to "https://mirrors.tuna.tsinghua.edu.cn/android/repository/",
            "bfsu" to "https://mirrors.bfsu.edu.cn/android/repository/",
        )

        private val GRADLE_DIST_BASES = listOf(
            "tencent" to "https://mirrors.cloud.tencent.com/gradle/",
            "huawei" to "https://mirrors.huaweicloud.com/gradle/",
            "direct" to GRADLE_DIST_BASE,
        )

        @Volatile
        private var sharedInstance: DownloadRouteSelector? = null

        fun shared(): DownloadRouteSelector =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: DownloadRouteSelector().also { sharedInstance = it }
            }

        private fun defaultHeadProbe(): suspend (String) -> Long? {
            val client = OkHttpClient.Builder()
                .connectTimeout(DEFAULT_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(DEFAULT_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
            return { url ->
                val startNs = System.nanoTime()
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .head()
                    .build()
                runCatching {
                    client.newCall(request).execute().use { response ->
                        if (response.code in 200..399) {
                            ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                        } else {
                            null
                        }
                    }
                }.getOrNull()
            }
        }
    }
}
