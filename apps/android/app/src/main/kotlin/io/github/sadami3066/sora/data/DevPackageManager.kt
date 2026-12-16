package io.github.sadami3066.sora.data

import androidx.annotation.StringRes
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.runtime.host.HostAccessUnavailableException
import io.github.sadami3066.sora.runtime.host.HostEnvironment
import io.github.sadami3066.sora.runtime.host.HostEnvironmentProvider
import io.github.sadami3066.sora.sdk.coding.tools.ShellResult
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DevPackageOperation(
    val label: String,
    val stage: String? = null,
    val progress: Int? = null,
)

data class DevPackagesState(
    val installed: Set<String> = emptySet(),
    val installedDownloads: Set<String> = emptySet(),
    val checking: Boolean = false,
    val operation: DevPackageOperation? = null,
    val error: String? = null,
) {
    val busy: Boolean get() = operation != null

    fun installedItemCount(bundle: DevBundle): Int =
        bundle.packageIds.count { it in installed } + bundle.downloads.count { it.id in installedDownloads }

    fun totalItemCount(bundle: DevBundle): Int =
        bundle.packageIds.size + bundle.downloads.size

    fun isBundleInstalled(bundle: DevBundle): Boolean {
        val total = totalItemCount(bundle)
        return total > 0 && installedItemCount(bundle) == total
    }
}

private data class InstalledInventory(
    val packages: Set<String>,
    val downloads: Set<String>,
)

fun interface DevPackageStrings {
    fun text(@StringRes resId: Int, vararg args: Any): String
}

interface DevPackageNotifier {
    fun clearInstallNotification()
    fun notifyInstall(label: String, stage: String?, progress: Int?)
    fun notifyInstallFinished(label: String, success: Boolean, error: String? = null)
}

class DevPackageManager(
    private val strings: DevPackageStrings,
    private val hostEnvironment: HostEnvironmentProvider,
    private val cwd: () -> String,
    private val ready: () -> Boolean,
    private val notifier: DevPackageNotifier,
    private val routeSelector: DownloadRouteSelector? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(DevPackagesState())
    val state: StateFlow<DevPackagesState> = _state.asStateFlow()
    private val running = AtomicBoolean(false)

    init {
        notifier.clearInstallNotification()
    }

    fun refresh() {
        if (running.get()) return
        val environment = environmentOrNull()
        if (environment == null || !ready()) {
            _state.update { it.copy(checking = false) }
            return
        }
        running.set(true)
        _state.update { it.copy(checking = true, error = null) }
        scope.launch {
            try {
                val inventory = queryInstalled(environment)
                _state.update {
                    it.copy(
                        installed = inventory.packages,
                        installedDownloads = inventory.downloads,
                        checking = false,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unavailable: HostAccessUnavailableException) {
                _state.update {
                    it.copy(checking = false, error = strings.text(R.string.dev_error_linux_missing))
                }
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        checking = false,
                        error = error.message ?: error.javaClass.simpleName,
                    )
                }
            } finally {
                running.set(false)
            }
        }
    }

    suspend fun refreshAndAwait() {
        refresh()
        state.first { !it.checking && !it.busy }
    }

    fun installBundle(bundle: DevBundle) {
        install(
            packageIds = bundle.packageIds,
            label = strings.text(bundle.titleRes),
            postInstall = bundle.postInstallCommand,
            mirrorUrls = bundle.mirrorUrls,
            downloads = bundle.downloads,
            autoSelectMirror = bundle.autoSelectMirror,
        )
    }

    fun installPackage(packageId: String) {
        val packageInfo = DevPackageCatalog.packageById(packageId) ?: return
        install(listOf(packageId), packageLabel(packageInfo))
    }

    fun uninstallPackage(packageId: String) {
        val packageInfo = DevPackageCatalog.packageById(packageId) ?: return
        if (running.get()) return
        val environment = environmentOrNull()
        if (environment == null || !ready()) {
            _state.update { it.copy(error = strings.text(R.string.dev_error_linux_missing)) }
            return
        }
        running.set(true)
        scope.launch {
            _state.update {
                it.copy(
                    operation = DevPackageOperation(strings.text(R.string.dev_uninstalling, packageLabel(packageInfo))),
                    error = null,
                )
            }
            try {
                val result = execute(environment, "apk del $packageId", TIMEOUT_UNINSTALL_SECONDS)
                if (result.exitCode != 0) {
                    _state.update { it.copy(error = failureMessage(result)) }
                } else {
                    val inventory = queryInstalled(environment)
                    _state.update {
                        it.copy(
                            installed = inventory.packages,
                            installedDownloads = inventory.downloads,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unavailable: HostAccessUnavailableException) {
                _state.update { it.copy(error = strings.text(R.string.dev_error_linux_missing)) }
            } catch (error: Exception) {
                _state.update { it.copy(error = error.message ?: error.javaClass.simpleName) }
            } finally {
                _state.update { it.copy(operation = null) }
                running.set(false)
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    private fun install(
        packageIds: List<String>,
        label: String,
        postInstall: String? = null,
        mirrorUrls: List<String> = emptyList(),
        downloads: List<DevDownload> = emptyList(),
        autoSelectMirror: Boolean = false,
    ) {
        val ids = packageIds.distinct().filter { DevPackageCatalog.packageById(it) != null }
        if (ids.isEmpty() && mirrorUrls.isEmpty() && downloads.isEmpty() && !autoSelectMirror) return
        if (running.get()) {
            _state.update { it.copy(error = strings.text(R.string.dev_error_busy)) }
            return
        }
        val environment = environmentOrNull()
        if (environment == null || !ready()) {
            _state.update { it.copy(error = strings.text(R.string.dev_error_linux_missing)) }
            return
        }
        running.set(true)
        scope.launch {
            _state.update {
                it.copy(
                    operation = DevPackageOperation(
                        label = label,
                        stage = strings.text(R.string.dev_stage_updating),
                    ),
                    error = null,
                )
            }
            notifier.notifyInstall(label, strings.text(R.string.dev_stage_updating), null)
            try {
                val rankedMirrors = if (mirrorUrls.isEmpty() && routeSelector != null) {
                    routeSelector.selectApkMirrors()
                } else {
                    emptyList()
                }
                var activeMirrorIndex = -1
                if (mirrorUrls.isNotEmpty()) {
                    val stage = strings.text(R.string.dev_stage_mirror)
                    _state.update { it.copy(operation = it.operation?.copy(stage = stage)) }
                    notifier.notifyInstall(label, stage, null)
                    val mirror = execute(environment, writeRepositoriesCommand(mirrorUrls), TIMEOUT_UPDATE_SECONDS)
                    if (mirror.exitCode != 0) throw IllegalStateException(failureMessage(mirror))
                    val updateStage = strings.text(R.string.dev_stage_updating)
                    _state.update { it.copy(operation = it.operation?.copy(stage = updateStage)) }
                    notifier.notifyInstall(label, updateStage, null)
                    val update = execute(environment, "apk update", TIMEOUT_UPDATE_SECONDS)
                    if (update.exitCode != 0) throw IllegalStateException(failureMessage(update))
                } else if (autoSelectMirror && rankedMirrors.isNotEmpty()) {
                    val stage = strings.text(R.string.dev_stage_mirror)
                    _state.update { it.copy(operation = it.operation?.copy(stage = stage)) }
                    notifier.notifyInstall(label, stage, null)
                    val updateStage = strings.text(R.string.dev_stage_updating)
                    _state.update { it.copy(operation = it.operation?.copy(stage = updateStage)) }
                    notifier.notifyInstall(label, updateStage, null)
                    activeMirrorIndex = runApkUpdateWithFailover(environment, rankedMirrors)
                } else {
                    val updateStage = strings.text(R.string.dev_stage_updating)
                    _state.update { it.copy(operation = it.operation?.copy(stage = updateStage)) }
                    notifier.notifyInstall(label, updateStage, null)
                    val update = execute(environment, "apk update", TIMEOUT_UPDATE_SECONDS)
                    if (update.exitCode != 0) {
                        if (rankedMirrors.isNotEmpty()) {
                            activeMirrorIndex = runApkUpdateWithFailover(
                                environment = environment,
                                mirrors = rankedMirrors,
                                initialFailure = update,
                            )
                        } else {
                            throw IllegalStateException(failureMessage(update))
                        }
                    }
                }
                if (ids.isNotEmpty()) {
                    val stage = strings.text(R.string.dev_stage_installing)
                    _state.update { it.copy(operation = it.operation?.copy(stage = stage)) }
                    notifier.notifyInstall(label, stage, null)
                    val addCommand = "apk add ${ids.joinToString(" ")}"
                    var addResult = execute(environment, addCommand, TIMEOUT_INSTALL_SECONDS)
                    if (addResult.exitCode != 0 && mirrorUrls.isEmpty() && rankedMirrors.isNotEmpty()) {
                        for ((idx, mirror) in rankedMirrors.withIndex()) {
                            if (idx == activeMirrorIndex) continue
                            val mirrorResult = execute(
                                environment,
                                writeRepositoriesCommand(mirror.repositoryLines),
                                TIMEOUT_UPDATE_SECONDS,
                            )
                            if (mirrorResult.exitCode != 0) {
                                addResult = mirrorResult
                                continue
                            }
                            val updateRetry = execute(environment, "apk update", TIMEOUT_UPDATE_SECONDS)
                            if (updateRetry.exitCode != 0) {
                                addResult = updateRetry
                                continue
                            }
                            val addRetry = execute(environment, addCommand, TIMEOUT_INSTALL_SECONDS)
                            addResult = addRetry
                            if (addRetry.exitCode == 0) break
                        }
                    }
                    if (addResult.exitCode != 0) throw IllegalStateException(failureMessage(addResult))
                }
                if (routeSelector != null && (autoSelectMirror || "py3-pip" in ids || "npm" in ids)) {
                    configurePackageRegistries(environment, routeSelector)
                }
                downloads.forEachIndexed { index, download ->
                    val stage = strings.text(
                        R.string.dev_stage_download_progress,
                        index + 1,
                        downloads.size,
                    )
                    val progress = (index * 100 / downloads.size).coerceIn(0, 100)
                    _state.update {
                        it.copy(operation = it.operation?.copy(stage = stage, progress = progress))
                    }
                    notifier.notifyInstall(label, stage, progress)
                    val urls = routeSelector?.selectUrlsFor(download.url) ?: listOf(download.url)
                    val downloadResult = execute(environment, download.installCommand(urls), TIMEOUT_DOWNLOAD_SECONDS)
                    if (downloadResult.exitCode != 0) throw IllegalStateException(failureMessage(downloadResult))
                }
                if (!postInstall.isNullOrBlank()) {
                    val stage = strings.text(R.string.dev_stage_python)
                    _state.update { it.copy(operation = it.operation?.copy(stage = stage, progress = null)) }
                    notifier.notifyInstall(label, stage, null)
                    runPostInstall(environment, postInstall)
                }
                val inventory = queryInstalled(environment)
                _state.update {
                    it.copy(
                        installed = inventory.packages,
                        installedDownloads = inventory.downloads,
                        operation = null,
                    )
                }
                notifier.notifyInstallFinished(label, success = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unavailable: HostAccessUnavailableException) {
                val message = strings.text(R.string.dev_error_linux_missing)
                _state.update { it.copy(error = message, operation = null) }
                notifier.notifyInstallFinished(label, success = false, error = message)
            } catch (error: Exception) {
                val message = error.message ?: error.javaClass.simpleName
                val partial = runCatching { queryInstalled(environment) }.getOrNull()
                _state.update {
                    it.copy(
                        installed = partial?.packages ?: it.installed,
                        installedDownloads = partial?.downloads ?: it.installedDownloads,
                        error = message,
                        operation = null,
                    )
                }
                notifier.notifyInstallFinished(label, success = false, error = message)
            } finally {
                running.set(false)
            }
        }
    }

    private suspend fun queryInstalled(environment: HostEnvironment): InstalledInventory {
        val names = DevPackageCatalog.packages.joinToString(" ") { it.id }
        val downloadChecks = DevPackageCatalog.buildTools.joinToString("; ") { download ->
            "if ${download.installedCheckExpr()}; then echo \"$DOWNLOAD_LINE_PREFIX${download.id}\"; fi"
        }
        val command = "for p in $names; do apk info -e \"\$p\" >/dev/null 2>&1 && echo \"\$p\"; done; $downloadChecks; true"
        val result = execute(environment, command, TIMEOUT_QUERY_SECONDS)
        if (result.exitCode != 0) return InstalledInventory(emptySet(), emptySet())
        val knownPackages = DevPackageCatalog.packages.mapTo(mutableSetOf()) { it.id }
        val knownDownloads = DevPackageCatalog.buildTools.mapTo(mutableSetOf()) { it.id }
        val packages = LinkedHashSet<String>()
        val downloads = LinkedHashSet<String>()
        result.output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { line ->
                when {
                    line.startsWith(DOWNLOAD_LINE_PREFIX) -> {
                        val id = line.removePrefix(DOWNLOAD_LINE_PREFIX)
                        if (id in knownDownloads) downloads += id
                    }
                    line in knownPackages -> packages += line
                }
            }
        return InstalledInventory(packages = packages, downloads = downloads)
    }

    private suspend fun execute(environment: HostEnvironment, command: String, timeoutSeconds: Long): ShellResult =
        environment.bash(workingDirectory()).run(command, timeoutSeconds, null)

    private fun environmentOrNull(): HostEnvironment? = runCatching { hostEnvironment.current() }.getOrNull()

    private fun workingDirectory(): String = cwd().ifBlank { "/" }

    private fun packageLabel(packageInfo: DevPackage): String =
        packageInfo.displayNameRes?.let(strings::text) ?: packageInfo.displayName

    private fun failureMessage(result: ShellResult): String =
        extractFailureMessage(result.output, strings.text(R.string.dev_error_generic))

    private suspend fun runApkUpdateWithFailover(
        environment: HostEnvironment,
        mirrors: List<ApkMirror>,
        initialFailure: ShellResult? = null,
    ): Int {
        var lastFailure: ShellResult? = initialFailure
        for ((index, mirror) in mirrors.withIndex()) {
            val writeResult = execute(
                environment,
                writeRepositoriesCommand(mirror.repositoryLines),
                TIMEOUT_UPDATE_SECONDS,
            )
            if (writeResult.exitCode != 0) {
                lastFailure = writeResult
                continue
            }
            val update = execute(environment, "apk update", TIMEOUT_UPDATE_SECONDS)
            if (update.exitCode == 0) return index
            lastFailure = update
        }
        throw IllegalStateException(
            lastFailure?.let(::failureMessage) ?: strings.text(R.string.dev_error_generic),
        )
    }

    private suspend fun configurePackageRegistries(
        environment: HostEnvironment,
        selector: DownloadRouteSelector,
    ) {
        val pypi = selector.selectPypiUrls().firstOrNull()
        val npm = selector.selectNpmUrls().firstOrNull()
        val commands = buildList {
            if (pypi != null) {
                val pipConf = "[global]\nindex-url = $pypi\n"
                add("mkdir -p /etc && printf '%s' ${shellQuote(pipConf)} > /etc/pip.conf")
            }
            if (npm != null) {
                val npmRc = "registry=$npm\n"
                add("mkdir -p /root && printf '%s' ${shellQuote(npmRc)} > /root/.npmrc")
            }
        }
        if (commands.isNotEmpty()) {
            execute(environment, commands.joinToString(" && "), TIMEOUT_UPDATE_SECONDS)
        }
    }

    private suspend fun runPostInstall(environment: HostEnvironment, postInstall: String) {
        if (routeSelector != null && postInstall.contains("pip install")) {
            val pypiUrls = routeSelector.selectPypiUrls()
            var lastFailure: ShellResult? = null
            for (indexUrl in pypiUrls) {
                val rewritten = postInstall.replaceFirst("pip install", "pip install -i ${shellQuote(indexUrl)}")
                val result = execute(environment, rewritten, TIMEOUT_POST_SECONDS)
                if (result.exitCode == 0) return
                lastFailure = result
            }
            throw IllegalStateException(
                lastFailure?.let(::failureMessage) ?: strings.text(R.string.dev_error_generic),
            )
        }
        val post = execute(environment, postInstall, TIMEOUT_POST_SECONDS)
        if (post.exitCode != 0) throw IllegalStateException(failureMessage(post))
    }

    private fun writeRepositoriesCommand(lines: List<String>): String {
        val content = lines.joinToString(separator = "\n", postfix = "\n")
        return "mkdir -p /etc/apk && printf '%s' ${shellQuote(content)} > /etc/apk/repositories"
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

    companion object {
        internal const val DOWNLOAD_LINE_PREFIX = "download:"
        private const val TIMEOUT_QUERY_SECONDS = 60L
        private const val TIMEOUT_UPDATE_SECONDS = 120L
        private const val TIMEOUT_INSTALL_SECONDS = 600L
        private const val TIMEOUT_UNINSTALL_SECONDS = 120L
        private const val TIMEOUT_POST_SECONDS = 600L
        private const val TIMEOUT_DOWNLOAD_SECONDS = 600L
        private const val MAX_FAILURE_CHARS = 300
        private val ERROR_LINE_HINTS = listOf(
            "error:",
            "failed",
            "fatal",
            "dns:",
            "curl:",
            "timed out",
            "could not resolve",
            "unable to",
            "permission denied",
            "no space left",
            "checksum",
            "mismatch",
            "404",
            "403",
            "429",
            "502",
            "503",
            "失败",
        )
        private val NOISE_LINE_HINTS = listOf(
            "% total",
            "--:--:--",
        )

        internal fun extractFailureMessage(output: String, fallback: String): String {
            val lines = output.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
            if (lines.isEmpty()) return fallback
            val errorLines = lines
                .filter { line ->
                    val lower = line.lowercase()
                    ERROR_LINE_HINTS.any { hint -> lower.contains(hint) }
                }
                .distinct()
                .take(3)
            val chosen = if (errorLines.isNotEmpty()) {
                errorLines
            } else {
                lines.filterNot { line ->
                    val lower = line.lowercase()
                    NOISE_LINE_HINTS.any { hint -> lower.contains(hint) }
                }.takeLast(3).ifEmpty { lines.takeLast(3) }
            }
            val joined = chosen.joinToString("\n").trim()
            if (joined.isEmpty()) return fallback
            return if (joined.length <= MAX_FAILURE_CHARS) {
                joined
            } else {
                joined.take(MAX_FAILURE_CHARS).trimEnd()
            }
        }
    }
}
