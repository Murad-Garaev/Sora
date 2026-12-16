package io.github.sadami3066.sora.ui.navigation.routes
import androidx.compose.runtime.getValue

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sadami3066.sora.BuildConfig
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.adb.AdbBridgeRuntime
import io.github.sadami3066.sora.core.AppDependencies
import io.github.sadami3066.sora.design.DdFontStyle
import io.github.sadami3066.sora.data.OverlayEntryMode
import io.github.sadami3066.sora.data.PersonalizationUi
import io.github.sadami3066.sora.data.StorageMount
import io.github.sadami3066.sora.data.UiPreferences
import io.github.sadami3066.sora.data.update.releaseOrNull
import io.github.sadami3066.sora.runtime.MemoryModelMode
import io.github.sadami3066.sora.runtime.MemorySettings
import io.github.sadami3066.sora.runtime.SuperHostCandidate
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperRuntimeSettings
import io.github.sadami3066.sora.runtime.SuperSwitchHostResult
import io.github.sadami3066.sora.runtime.host.HostAccess
import io.github.sadami3066.sora.runtime.memory.MemoryModelTier
import io.github.sadami3066.sora.service.AgentService
import io.github.sadami3066.sora.ui.navigation.AppNavigator
import io.github.sadami3066.sora.ui.navigation.ShellRouteUi
import io.github.sadami3066.sora.ui.settings.AndroidSettingsScreen
import io.github.sadami3066.sora.ui.settings.ChatSettingsScreen
import io.github.sadami3066.sora.ui.settings.FontScreen
import io.github.sadami3066.sora.ui.settings.MemorySettingsScreen
import io.github.sadami3066.sora.ui.settings.PersonalizationScreen
import io.github.sadami3066.sora.ui.settings.SettingsScreen
import io.github.sadami3066.sora.ui.settings.SystemAccessScreen
import io.github.sadami3066.sora.ui.settings.ScanSettingsScreen
import io.github.sadami3066.sora.ui.settings.SoftwareUpdateScreen
import io.github.sadami3066.sora.ui.settings.SuperSettingsScreen
import io.github.sadami3066.sora.ui.settings.ThemeScreen
import io.github.sadami3066.sora.ui.navigation.AppDestination
import io.github.sadami3066.sora.ui.workspaces.AgentsDocSheet
import io.github.sadami3066.sora.ui.workspaces.RemoteAgentsDocSheet
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SettingsRoute(
    dependencies: AppDependencies,
    navigator: AppNavigator,
    scope: CoroutineScope,
    ui: ShellRouteUi,
    onBack: () -> Unit,
) {
    val hostState by dependencies.hostAccess.state.collectAsStateWithLifecycle()
    val accessLabel = stringResource(
        when (hostState.effective) {
            HostAccess.LOCAL -> R.string.access_level_local
            HostAccess.ADB -> R.string.access_level_adb
            HostAccess.ROOT -> R.string.access_level_root
        },
    )
    val updateUi by dependencies.updateManager.ui.collectAsStateWithLifecycle()
    LaunchedEffect(dependencies.updateManager) { dependencies.updateManager.maybeAutoCheck() }
    SettingsScreen(
        nickname = ui.nickname,
        avatar = ui.avatar,
        providerName = ui.providerName,
        modelName = ui.modelLabel,
        configured = ui.modelConfig.providerId in ui.configuredProviderIds,
        themeLabel = ui.themeLabel,
        versionName = BuildConfig.VERSION_NAME,
        fontLabel = if (ui.fontStyle == DdFontStyle.SYSTEM) {
            stringResource(R.string.settings_font_system)
        } else {
            ui.fontStyle.displayName
        },
        onBack = onBack,
        onOpenTheme = { navigator.push(AppDestination.Theme) },
        onOpenChatSettings = { navigator.push(AppDestination.ChatSettings) },
        onOpenScan = { navigator.push(AppDestination.Scan) },
        onOpenProviders = { navigator.push(AppDestination.Providers) },
        onOpenAccess = { navigator.push(AppDestination.SystemAccess) },
        accessLabel = accessLabel,
        onOpenAgentSettings = { navigator.push(AppDestination.AgentSettings) },
        onOpenSuperSettings = { navigator.push(AppDestination.SuperSettings) },
        onOpenMemorySettings = { navigator.push(AppDestination.MemorySettings) },
        onOpenAndroidSettings = { navigator.push(AppDestination.AndroidSettings) },
        onOpenPersonalization = { navigator.push(AppDestination.Personalization) },
        onOpenFonts = { navigator.push(AppDestination.Fonts) },
        onOpenPrivacy = { navigator.push(AppDestination.Privacy) },
        onLanguageChange = {
            dependencies.pluginManager.refresh()
            dependencies.themeController.refresh()
        },
        updateVersion = updateUi.phase.releaseOrNull?.versionName,
        onOpenUpdate = { navigator.push(AppDestination.Update) },
        crashLogs = dependencies.crashLogs,
    )
}

@Composable
internal fun SoftwareUpdateRoute(dependencies: AppDependencies, onBack: () -> Unit) {
    val ui by dependencies.updateManager.ui.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { dependencies.updateManager.onPageOpened() }
    SoftwareUpdateScreen(
        ui = ui,
        currentVersion = BuildConfig.VERSION_NAME,
        onBack = onBack,
        onCheck = dependencies.updateManager::checkManually,
        onRetry = dependencies.updateManager::retry,
        onDownload = dependencies.updateManager::download,
        onInstall = dependencies.updateManager::install,
        onOpenInstallPermission = dependencies.updateManager::openInstallPermission,
        onResume = dependencies.updateManager::onScreenResumed,
    )
}

@Composable
internal fun SuperSettingsRoute(
    dependencies: AppDependencies,
    scope: CoroutineScope,
    onBack: () -> Unit,
    onOpenTeam: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val preferences by dependencies.appPreferences.preferences.collectAsStateWithLifecycle(
        initialValue = UiPreferences(),
    )
    val hostStatus by dependencies.superRuntime.hostStatus.collectAsStateWithLifecycle()
    val hostCandidates by dependencies.superHostCandidates.collectAsStateWithLifecycle()
    var remoteSettings by remember { mutableStateOf<SuperRuntimeSettings?>(null) }
    var remoteSettingsError by remember { mutableStateOf<String?>(null) }
    var remoteReloadEpoch by remember { mutableIntStateOf(0) }
    var switchingHost by remember { mutableStateOf(false) }
    var hostError by remember { mutableStateOf<String?>(null) }
    var busyConfirmTarget by remember { mutableStateOf<Pair<SuperHostCandidate, String>?>(null) }
    var showInstructions by rememberSaveable { mutableStateOf(false) }
    val routerWorkspaceCwd = remember(dependencies.agentDir) {
        File(dependencies.agentDir, "super/router/workspace").absolutePath
    }

    LaunchedEffect(hostStatus.mode, hostStatus.hostDeviceId, hostStatus.epoch, remoteReloadEpoch) {
        if (hostStatus.mode == SuperHostMode.REMOTE_CLIENT) {
            remoteSettingsError = null
            runCatching { dependencies.superRuntime.readSuperSettings() }.fold(
                onSuccess = { loaded ->
                    remoteSettings = loaded
                    if (loaded == null) {
                        remoteSettingsError = "Failed to load Sora settings from host"
                    }
                },
                onFailure = { err ->
                    remoteSettings = null
                    remoteSettingsError = err.message?.takeIf { it.isNotBlank() } ?: "Failed to load Sora settings"
                },
            )
        } else {
            remoteSettings = null
            remoteSettingsError = null
        }
    }

    val effectivePreferences = remember(preferences, remoteSettings, hostStatus.mode) {
        val remote = remoteSettings
        if (hostStatus.mode == SuperHostMode.REMOTE_CLIENT && remote != null) {
            preferences.copy(
                superStallTimeoutMinutes = (remote.stallTimeoutMs / 60_000L).toInt(),
                superQuestionTimeoutMinutes = (remote.questionTimeoutMs / 60_000L).toInt(),
                superCoalesceWindowMs = remote.coalesceWindowMs,
                superReceiptMaxChars = remote.receiptMaxChars,
            )
        } else {
            preferences
        }
    }

    fun applySuperPatch(
        localUpdate: suspend () -> Unit,
        patch: io.github.sadami3066.sora.runtime.SuperSettingsPatch,
        transform: (SuperRuntimeSettings) -> SuperRuntimeSettings,
    ) {
        if (hostStatus.isReadOnlyOffline) return
        if (hostStatus.mode == SuperHostMode.REMOTE_CLIENT) {
            val previous = remoteSettings ?: return
            val next = transform(previous).normalized()
            remoteSettings = next
            hostError = null
            scope.launch {
                runCatching { dependencies.superRuntime.patchSuperSettings(patch) }.fold(
                    onSuccess = { saved ->
                        if (saved != null) {
                            remoteSettings = saved
                        }
                    },
                    onFailure = { err ->
                        remoteSettings = previous
                        hostError = err.message?.takeIf { it.isNotBlank() }
                    },
                )
            }
        } else {
            scope.launch {
                localUpdate()
                if (hostStatus.mode == SuperHostMode.LOCAL_HOST) {
                    runCatching { dependencies.superRuntime.patchSuperSettings(patch) }
                }
            }
        }
    }

    fun resetSuperDefaults() {
        if (hostStatus.isReadOnlyOffline) return
        if (hostStatus.mode == SuperHostMode.REMOTE_CLIENT) {
            val previous = remoteSettings ?: return
            val defaults = SuperRuntimeSettings().normalized()
            remoteSettings = defaults
            hostError = null
            scope.launch {
                runCatching { dependencies.superRuntime.updateSuperSettings(defaults) }.fold(
                    onSuccess = { saved -> if (saved != null) remoteSettings = saved },
                    onFailure = { err ->
                        remoteSettings = previous
                        hostError = err.message?.takeIf { it.isNotBlank() }
                    },
                )
            }
        } else {
            scope.launch {
                dependencies.appPreferences.resetSuperDefaults()
                if (hostStatus.mode == SuperHostMode.LOCAL_HOST) {
                    runCatching { dependencies.superRuntime.updateSuperSettings(SuperRuntimeSettings().normalized()) }
                }
            }
        }
    }

    val settingsReadOnly = hostStatus.isReadOnlyOffline ||
        (hostStatus.mode == SuperHostMode.REMOTE_CLIENT && (remoteSettings == null || remoteSettingsError != null))

    SuperSettingsScreen(
        preferences = effectivePreferences,
        onStallTimeoutMinutesChange = { value ->
            applySuperPatch(
                localUpdate = { dependencies.appPreferences.setSuperStallTimeoutMinutes(value) },
                patch = io.github.sadami3066.sora.runtime.SuperSettingsPatch(stallTimeoutMs = value * 60_000L),
                transform = { it.copy(stallTimeoutMs = value * 60_000L) },
            )
        },
        onQuestionTimeoutMinutesChange = { value ->
            applySuperPatch(
                localUpdate = { dependencies.appPreferences.setSuperQuestionTimeoutMinutes(value) },
                patch = io.github.sadami3066.sora.runtime.SuperSettingsPatch(questionTimeoutMs = value * 60_000L),
                transform = { it.copy(questionTimeoutMs = value * 60_000L) },
            )
        },
        onCoalesceWindowMsChange = { value ->
            applySuperPatch(
                localUpdate = { dependencies.appPreferences.setSuperCoalesceWindowMs(value) },
                patch = io.github.sadami3066.sora.runtime.SuperSettingsPatch(coalesceWindowMs = value),
                transform = { it.copy(coalesceWindowMs = value) },
            )
        },
        onReceiptMaxCharsChange = { value ->
            applySuperPatch(
                localUpdate = { dependencies.appPreferences.setSuperReceiptMaxChars(value) },
                patch = io.github.sadami3066.sora.runtime.SuperSettingsPatch(receiptMaxChars = value),
                transform = { it.copy(receiptMaxChars = value) },
            )
        },
        onSoraAvatarPresetChange = { presetId ->
            scope.launch {
                dependencies.appPreferences.setSoraAvatarPresetId(presetId)
                io.github.sadami3066.sora.data.AppIconController.applyIcon(
                    context,
                    presetId,
                )
            }
        },
        onResetDefaults = ::resetSuperDefaults,
        onOpenInstructions = { showInstructions = true },
        onOpenTeam = onOpenTeam,
        onBack = onBack,
        hostStatus = hostStatus,
        hostCandidates = hostCandidates,
        switchingHost = switchingHost,
        hostError = hostError ?: remoteSettingsError,
        onDismissHostError = {
            hostError = null
            remoteSettingsError = null
            if (remoteSettings == null && hostStatus.mode == SuperHostMode.REMOTE_CLIENT) {
                remoteReloadEpoch += 1
            }
        },
        readOnlyControls = settingsReadOnly,
        onSwitchHost = { targetDeviceId, abortIfBusy ->
            if (!switchingHost) {
                switchingHost = true
                hostError = null
                scope.launch {
                    try {
                        when (val result = dependencies.switchSuperHost(targetDeviceId, abortIfBusy)) {
                            is SuperSwitchHostResult.Switched -> {
                                busyConfirmTarget = null
                            }
                            is SuperSwitchHostResult.NeedsBusyConfirmation -> {
                                val target = hostCandidates.firstOrNull { it.deviceId == targetDeviceId }
                                if (target != null) {
                                    busyConfirmTarget = target to result.hostDeviceName
                                }
                            }
                            is SuperSwitchHostResult.Failed -> {
                                hostError = result.message
                            }
                        }
                    } finally {
                        switchingHost = false
                    }
                }
            }
        },
        busyConfirmTarget = busyConfirmTarget,
        onDismissBusyConfirm = { busyConfirmTarget = null },
    )
    if (showInstructions) {
        if (hostStatus.mode == SuperHostMode.REMOTE_CLIENT) {
            RemoteAgentsDocSheet(
                botName = "Sora",
                deviceName = hostStatus.hostDeviceName.ifBlank { "Sora" },
                loadContent = {
                    runCatching {
                        dependencies.superRuntime.readSuperInstructions()
                            ?: throw IllegalStateException("Failed to load Sora instructions")
                    }
                },
                saveContent = { content ->
                    runCatching {
                        dependencies.superRuntime.writeSuperInstructions(content)
                        content
                    }
                },
                onDismiss = { showInstructions = false },
            )
        } else {
            AgentsDocSheet(
                cwd = routerWorkspaceCwd,
                agentDocStore = dependencies.agentDocStore,
                onSaved = {
                    if (hostStatus.mode == SuperHostMode.LOCAL_HOST) {
                        scope.launch {
                            runCatching {
                                val doc = withContext(Dispatchers.IO) {
                                    dependencies.agentDocStore.read(routerWorkspaceCwd)
                                }
                                dependencies.superRuntime.writeSuperInstructions(doc?.content.orEmpty())
                            }
                        }
                    }
                },
                onDismiss = { showInstructions = false },
                noteRes = R.string.super_agents_doc_note,
            )
        }
    }
}

@Composable
internal fun MemorySettingsRoute(
    dependencies: AppDependencies,
    scope: CoroutineScope,
    configuredProviderIds: Set<String>,
    onBack: () -> Unit,
) {
    val settings by dependencies.memoryPreferences.settings.collectAsStateWithLifecycle(
        initialValue = MemorySettings(),
    )
    val modelConfig by dependencies.modelConfigStore.config.collectAsStateWithLifecycle(
        initialValue = io.github.sadami3066.sora.runtime.ModelConfig(),
    )
    val storeRevision by dependencies.memory.changes.collectAsStateWithLifecycle()
    val memoryDirPath = remember(dependencies.agentDir) {
        File(dependencies.agentDir, "memory").apply { mkdirs() }.absolutePath
    }
    var showGuidanceSheet by rememberSaveable { mutableStateOf(false) }
    var guidanceNonce by rememberSaveable { mutableStateOf(0) }
    var guidanceSet by remember { mutableStateOf(false) }
    var pendingJobs by remember { mutableStateOf(0) }
    var retryingQueue by remember { mutableStateOf(false) }
    var autoHotLabel by remember { mutableStateOf<String?>(null) }
    var autoColdLabel by remember { mutableStateOf<String?>(null) }

    val catalogRevision by dependencies.providerCatalog.revision.collectAsStateWithLifecycle()
    val configuredProviders = remember(configuredProviderIds, catalogRevision) {
        dependencies.providerCatalog.summaries.filter { it.id in configuredProviderIds }
    }
    val modelsByProvider = remember(configuredProviders, catalogRevision) {
        configuredProviders.associate { summary ->
            summary.id to dependencies.providerCatalog.models(summary.id)
        }
    }

    LaunchedEffect(guidanceNonce) {
        guidanceSet = withContext(Dispatchers.IO) {
            runCatching { dependencies.agentDocStore.read(memoryDirPath) != null }.getOrDefault(false)
        }
    }

    LaunchedEffect(storeRevision, settings.mode) {
        pendingJobs = if (settings.mode == MemoryModelMode.PAUSED) {
            0
        } else {
            withContext(Dispatchers.IO) {
                runCatching { dependencies.memoryAgent.pendingDispatchCount() }.getOrDefault(0)
            }
        }
    }

    LaunchedEffect(settings, configuredProviderIds, modelConfig, catalogRevision) {
        val hot = dependencies.memoryModelRouter.resolve(MemoryModelTier.HOT)
        val cold = dependencies.memoryModelRouter.resolve(MemoryModelTier.COLD)
        autoHotLabel = hot?.let { resolved ->
            val pName = dependencies.providerCatalog.summary(resolved.providerId)?.name ?: resolved.providerId
            val mName = dependencies.providerCatalog.models(resolved.providerId)
                .firstOrNull { it.id == resolved.modelId }
                ?.displayName ?: resolved.modelId
            "$pName · $mName"
        }
        autoColdLabel = cold?.let { resolved ->
            val pName = dependencies.providerCatalog.summary(resolved.providerId)?.name ?: resolved.providerId
            val mName = dependencies.providerCatalog.models(resolved.providerId)
                .firstOrNull { it.id == resolved.modelId }
                ?.displayName ?: resolved.modelId
            "$pName · $mName"
        }
    }

    MemorySettingsScreen(
        settings = settings,
        configuredProviders = configuredProviders,
        modelsByProvider = modelsByProvider,
        autoHotModelLabel = autoHotLabel,
        autoColdModelLabel = autoColdLabel,
        guidanceSet = guidanceSet,
        pendingDispatchJobs = pendingJobs,
        retryingQueue = retryingQueue,
        onSaveSettings = { next ->
            scope.launch { dependencies.memoryPreferences.save(next) }
        },
        onOpenGuidance = { showGuidanceSheet = true },
        onRetryPendingJobs = {
            if (!retryingQueue) {
                retryingQueue = true
                scope.launch {
                    try {
                        dependencies.memoryAgent.retryPendingNow()
                    } finally {
                        retryingQueue = false
                    }
                }
            }
        },
        onBack = onBack,
    )

    if (showGuidanceSheet) {
        AgentsDocSheet(
            cwd = memoryDirPath,
            agentDocStore = dependencies.agentDocStore,
            onSaved = { guidanceNonce += 1 },
            onDismiss = { showGuidanceSheet = false },
            noteRes = R.string.memory_agents_doc_note,
        )
    }
}

@Composable
internal fun ChatSettingsRoute(dependencies: AppDependencies, scope: CoroutineScope, onBack: () -> Unit) {
    val context = LocalContext.current
    val preferences by dependencies.appPreferences.preferences.collectAsStateWithLifecycle(
        initialValue = UiPreferences(),
    )
    val voiceAutoSpeak by dependencies.voicePreferences.autoSpeak.collectAsStateWithLifecycle(
        initialValue = false,
    )
    ChatSettingsScreen(
        preferences = preferences,
        sendWhileRunning = preferences.sendWhileRunning,
        processDetail = preferences.processDetail,
        onBack = onBack,
        onToggle = { toggle, enabled -> scope.launch { dependencies.appPreferences.set(toggle, enabled) } },
        voiceAutoSpeak = voiceAutoSpeak,
        onVoiceAutoSpeakChange = { enabled -> scope.launch { dependencies.voicePreferences.setAutoSpeak(enabled) } },
        onChatFontScaleChange = { value -> scope.launch { dependencies.appPreferences.setChatFontScale(value) } },
        onSendWhileRunningChange = { value ->
            scope.launch { dependencies.appPreferences.setSendWhileRunning(value) }
        },
        onProcessDetailChange = { value ->
            scope.launch { dependencies.appPreferences.setProcessDetail(value) }
        },
    )
}

@Composable
internal fun AndroidSettingsRoute(dependencies: AppDependencies, scope: CoroutineScope, onBack: () -> Unit) {
    val mode by dependencies.overlayEntryPreferences.mode.collectAsStateWithLifecycle(
        initialValue = OverlayEntryMode.VOICE,
    )
    AndroidSettingsScreen(
        overlayEntryMode = mode,
        onOverlayEntryModeChange = { value -> scope.launch { dependencies.overlayEntryPreferences.setMode(value) } },
        onBack = onBack,
    )
}

@Composable
internal fun ThemeRoute(dependencies: AppDependencies, onBack: () -> Unit) {
    val state by dependencies.themeController.state.collectAsStateWithLifecycle()
    val systemDark = isSystemInDarkTheme()
    ThemeScreen(
        builtIn = dependencies.themeController.builtInOptions(systemDark),
        fromPlugins = dependencies.themeController.pluginOptions(),
        current = state.choice,
        appearance = state.appearance,
        onSelectAppearance = dependencies.themeController::setAppearance,
        onBack = onBack,
        onSelect = dependencies.themeController::setChoice,
    )
}

@Composable
internal fun FontsRoute(ui: ShellRouteUi, onBack: () -> Unit) {
    FontScreen(
        current = ui.fontStyle,
        onBack = onBack,
        onSelect = ui.onFontStyleChange,
    )
}

@Composable
internal fun PersonalizationRoute(dependencies: AppDependencies, scope: CoroutineScope, onBack: () -> Unit) {
    val value by dependencies.personalizationStore.personalization.collectAsStateWithLifecycle(
        initialValue = PersonalizationUi(),
    )
    PersonalizationScreen(
        value = value,
        onBack = onBack,
        onSave = { next ->
            scope.launch {
                val nicknameChanged = next.nickname.trim() != value.nickname.trim()
                val ts = if (nicknameChanged) {
                    maxOf(System.currentTimeMillis(), value.profileUpdatedAt + 1L)
                } else {
                    value.profileUpdatedAt
                }
                dependencies.personalizationStore.save(next.copy(profileUpdatedAt = ts))
                if (nicknameChanged) {
                    dependencies.relayLive.updateUserProfile(
                        nickname = next.nickname.trim(),
                        updatedAt = ts,
                    )
                }
            }
        },
        onAvatarUpdated = { dataUrl, cleared ->
            scope.launch {
                val ts = maxOf(System.currentTimeMillis(), value.profileUpdatedAt + 1L)
                dependencies.personalizationStore.touchProfileUpdatedAt(ts)
                dependencies.relayLive.updateUserProfile(
                    avatarDataUrl = dataUrl,
                    clearAvatar = cleared,
                    updatedAt = ts,
                )
            }
        },
    )
}

@Composable
internal fun ScanSettingsRoute(onBack: () -> Unit) {
    ScanSettingsScreen(onBack = onBack)
}

@Composable
internal fun SystemAccessRoute(dependencies: AppDependencies, scope: CoroutineScope, onBack: () -> Unit) {
    val context = LocalContext.current
    val adbBridge = remember { AdbBridgeRuntime.get(context) }
    val hostState by dependencies.hostAccess.state.collectAsStateWithLifecycle()
    val adb by adbBridge.state.collectAsStateWithLifecycle()
    val rootfs by dependencies.rootfsBootstrap.status.collectAsStateWithLifecycle()
    val linuxState by dependencies.linuxEnvironment.state.collectAsStateWithLifecycle()
    val linuxEnabled by dependencies.linuxSettings.enabled.collectAsStateWithLifecycle(initialValue = false)
    val sharedStorageEnabled by dependencies.linuxSettings.sharedStorageEnabled.collectAsStateWithLifecycle(
        initialValue = false,
    )
    val devPackages by dependencies.devPackageManager.state.collectAsStateWithLifecycle()
    val devPackagesAvailable = remember(hostState.effective, linuxState, rootfs.state) {
        dependencies.hostEnvironmentProvider.current().capabilities.bashAvailable
    }
    val mounts by dependencies.storageMounts.mounts.collectAsStateWithLifecycle(initialValue = emptyList())
    LaunchedEffect(Unit) { dependencies.linuxEnvironment.refreshState() }
    LaunchedEffect(hostState.effective, linuxState, rootfs.state) { dependencies.devPackageManager.refresh() }
    SystemAccessScreen(
        state = hostState,
        adb = adb,
        rootfs = rootfs,
        linuxState = linuxState,
        linuxSupported = dependencies.linuxEnvironment.isSupported,
        linuxEnabled = linuxEnabled,
        sharedStorageEnabled = sharedStorageEnabled,
        mounts = mounts,
        devPackages = devPackages,
        devPackagesAvailable = devPackagesAvailable,
        onSelect = { access -> scope.launch { dependencies.hostAccess.select(access) } },
        onRefresh = { scope.launch { dependencies.hostAccess.refresh() } },
        onPair = { dependencies.hostAccess.startAdbPairing() },
        onPairingCode = { code -> AgentService.applyPairingCode(context, code) },
        onConnect = { scope.launch { dependencies.hostAccess.connectAdb() } },
        onAdbModeChange = { mode -> scope.launch { adbBridge.selectMode(mode) } },
        onAdbConnectLocal = { host, port -> scope.launch { adbBridge.connectLocalAndStart(host, port) } },
        onOpenWirelessDebugging = { dependencies.hostAccess.openWirelessDebugging(context) },
        onRetryRootfs = { scope.launch { dependencies.rootfsBootstrap.ensureReady() } },
        onRebuildRootfs = { scope.launch { dependencies.rootfsBootstrap.rebuild() } },
        onLinuxInstall = { scope.launch { dependencies.linuxEnvironment.install() } },
        onLinuxReset = {
            scope.launch {
                dependencies.linuxSettings.setEnabled(false)
                dependencies.linuxEnvironment.reset()
                dependencies.host.reconfigure()
            }
        },
        onLinuxEnabledChange = { enabled ->
            scope.launch {
                dependencies.linuxSettings.setEnabled(enabled)
                dependencies.host.reconfigure()
            }
        },
        onSharedStorageChange = { enabled -> scope.launch { dependencies.linuxSettings.setSharedStorageEnabled(enabled) } },
        onSaveMount = { mount -> scope.launch { dependencies.storageMounts.save(mergeMount(mounts, mount)) } },
        onRemoveMount = { id -> scope.launch { dependencies.storageMounts.remove(id) } },
        onInstallBundle = dependencies.devPackageManager::installBundle,
        onRefreshPackages = dependencies.devPackageManager::refresh,
        onBack = onBack,
    )
}


private fun mergeMount(mounts: List<StorageMount>, mount: StorageMount): List<StorageMount> =
    mounts.filterNot { it.id == mount.id } + mount
