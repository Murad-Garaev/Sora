package io.github.sadami3066.sora.shell

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

class LinuxEnvironment(
    context: Context,
    val workspaceDir: File = File(context.applicationContext.filesDir, "workspace"),
    private val sharedStorageEnabled: () -> Boolean = { false },
    private val extraBinds: () -> List<Pair<File, String>> = { emptyList() },
) : LinuxExecutor {
    private val appContext = context.applicationContext
    val rootfsDir: File = File(appContext.filesDir, "linux/rootfs")
    val prootBinary: File = File(appContext.applicationInfo.nativeLibraryDir, "libproot.so")
    val prootLoader: File = File(appContext.applicationInfo.nativeLibraryDir, "libproot-loader.so")

    private val installer = LinuxRootfsInstaller(
        rootfsDir = rootfsDir,
        assetOpener = { appContext.assets.open(LinuxRootfsInstaller.ROOTFS_ASSET) },
        expectedSha256 = LinuxRootfsInstaller.EXPECTED_SHA256,
    )

    private val prootTempDir: File = File(appContext.cacheDir, "proot-tmp")
    private val lastDnsRefreshMs = AtomicLong(0L)
    private val lastResolvContent = AtomicReference<String?>(null)

    private val executor = PRootExecutor(
        prootBinary = prootBinary,
        prootLoader = prootLoader,
        rootfsDir = rootfsDir,
        workspaceDir = workspaceDir,
        tempDir = prootTempDir,
        logDir = File(appContext.cacheDir, "tool-output"),
        sharedStorageEnabled = sharedStorageEnabled,
        extraBinds = extraBinds,
    )

    fun reapOrphanProcesses(): Int = PRootExecutor.reapOrphans(prootTempDir, rootfsDir)

    val state: StateFlow<LinuxInstallState> = installer.state

    val isSupported: Boolean
        get() = Build.SUPPORTED_ABIS.contains("arm64-v8a")

    suspend fun install(): LinuxInstallState {
        requireSupported()
        val result = installer.install()
        if (result is LinuxInstallState.Installed) {
            workspaceDir.mkdirs()
            prepareBindDirectories(rootfsDir, listOf(workspaceDir to workspaceDir.absolutePath))
            prepareBindDirectories(rootfsDir, extraBinds())
            writeNotices()
            refreshDns()
        }
        return result
    }

    suspend fun reset(): LinuxInstallState = installer.reset()

    suspend fun refreshState(): LinuxInstallState = installer.refreshState()

    override suspend fun execute(
        command: String,
        timeoutMillis: Long,
    ): LinuxResult {
        requireSupported()
        require(installer.quickState() is LinuxInstallState.Installed) {
            "Linux environment is not installed"
        }
        refreshDnsIfNeeded()
        return executor.execute(command, timeoutMillis)
    }

    suspend fun executeStreaming(
        command: String,
        timeoutMillis: Long,
        onOutputLine: (String) -> Unit,
    ): LinuxResult {
        requireSupported()
        require(installer.quickState() is LinuxInstallState.Installed) {
            "Linux environment is not installed"
        }
        refreshDnsIfNeeded()
        return executor.executeStreaming(command, timeoutMillis, onOutputLine)
    }

    suspend fun applyApkRepositories(lines: List<String>): Boolean {
        if (lines.isEmpty()) return false
        if (installer.quickState() !is LinuxInstallState.Installed) return false
        return withContext(Dispatchers.IO) {
            runCatching {
                val etcApk = File(rootfsDir, "etc/apk")
                etcApk.mkdirs()
                File(etcApk, "repositories").writeText(
                    lines.joinToString(separator = "\n", postfix = "\n"),
                )
            }.isSuccess
        }
    }

    suspend fun refreshDns() {
        if (!rootfsDir.isDirectory) return
        val content = resolvConfContent()
        withContext(Dispatchers.IO) {
            runCatching {
                val etcDir = File(rootfsDir, "etc")
                etcDir.mkdirs()
                val resolvFile = File(etcDir, "resolv.conf")
                if (lastResolvContent.get() != content || !resolvFile.isFile) {
                    resolvFile.writeText(content)
                    lastResolvContent.set(content)
                }
                lastDnsRefreshMs.set(System.currentTimeMillis())
            }
        }
    }

    suspend fun refreshDnsIfNeeded(force: Boolean = false) {
        if (!rootfsDir.isDirectory) return
        val elapsed = System.currentTimeMillis() - lastDnsRefreshMs.get()
        if (!force && lastResolvContent.get() != null && elapsed in 0 until DNS_REFRESH_TTL_MS) return
        refreshDns()
    }

    fun exportResolvConf(): File? {
        val content = resolvConfContent()
        return runCatching {
            val file = File(appContext.cacheDir, "root-bash/resolv.conf")
            file.parentFile?.mkdirs()
            file.writeText(content)
            file
        }.getOrNull()
    }

    private fun resolvConfContent(): String {
        val servers = runCatching {
            val manager = appContext.getSystemService(ConnectivityManager::class.java)
            val network = manager?.activeNetwork
            manager?.getLinkProperties(network)?.dnsServers
                ?.mapNotNull { it.hostAddress }
                .orEmpty()
        }.getOrDefault(emptyList())
        return Companion.resolvConfContent(servers)
    }

    private fun writeNotices() {
        runCatching {
            val text = appContext.assets.open("THIRD_PARTY_NOTICES.txt")
                .bufferedReader()
                .use { it.readText() }
            File(rootfsDir, "THIRD_PARTY_NOTICES").writeText(text)
        }
    }

    private fun requireSupported() {
        check(isSupported) { "Linux environment requires arm64-v8a" }
    }

    companion object {
        internal const val MAX_NAMESERVERS = 3
        internal const val DNS_REFRESH_TTL_MS = 30_000L
        private val FALLBACK_DNS_SERVERS = listOf("223.5.5.5", "119.29.29.29", "1.1.1.1", "8.8.8.8")

        /**
         * Builds a musl-safe `resolv.conf` payload:
         * strips IPv6 `%iface` zone IDs, drops loopback addresses, orders IPv4 before IPv6,
         * appends resilient fallbacks, deduplicates, and caps at musl `MAXNS` (3).
         */
        internal fun resolvConfContent(dnsServers: List<String>): String {
            val normalized = dnsServers
                .map { it.trim().substringBefore('%').trim() }
                .filter { addr -> addr.isNotBlank() && !isLoopbackDns(addr) }
            val ipv4 = normalized.filter { '.' in it && ':' !in it }
            val ipv6 = normalized.filter { ':' in it }
            val ordered = (ipv4 + ipv6 + FALLBACK_DNS_SERVERS)
                .distinct()
                .take(MAX_NAMESERVERS)
            return ordered.joinToString(separator = "\n", postfix = "\n") { "nameserver $it" }
        }

        private fun isLoopbackDns(address: String): Boolean {
            val lower = address.lowercase()
            return lower.startsWith("127.") ||
                lower == "::1" ||
                lower == "0:0:0:0:0:0:0:1"
        }
    }
}
