package io.github.sadami3066.sora.ui.navigation.routes

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.core.AppDependencies
import io.github.sadami3066.sora.data.BotAvatarStore
import io.github.sadami3066.sora.data.relay.RelayLiveState
import io.github.sadami3066.sora.data.relay.RemoteCallCodes
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.remote.RemoteAdminResult
import io.github.sadami3066.sora.remote.RemoteBotAdminClient
import io.github.sadami3066.sora.remote.RemoteBotControlClient
import io.github.sadami3066.sora.remote.RemoteControlResult
import io.github.sadami3066.sora.remote.RemoteFileClient
import io.github.sadami3066.sora.runtime.ArchivedSessionSummary
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.RuntimeWorkspace
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.host.HostAccess
import io.github.sadami3066.sora.ui.chat.ChatViewModel
import io.github.sadami3066.sora.ui.common.BotAvatarPresets
import io.github.sadami3066.sora.ui.common.encodeAvatarBitmapDataUrl
import io.github.sadami3066.sora.ui.navigation.AppDestination
import io.github.sadami3066.sora.ui.navigation.AppNavigator
import io.github.sadami3066.sora.ui.sessions.ArchivedSessionsScreen
import io.github.sadami3066.sora.ui.timers.TimerScreen
import io.github.sadami3066.sora.ui.workspaces.BotCreateScreen
import io.github.sadami3066.sora.ui.workspaces.RemoteBotSettingsScreen
import io.github.sadami3066.sora.ui.workspaces.RemoteHostTarget
import io.github.sadami3066.sora.ui.workspaces.WorkspaceSettingsScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BotCreateRoute(
    dependencies: AppDependencies,
    chatViewModel: ChatViewModel,
    workspaces: List<RuntimeWorkspace>,
    initialTargetDeviceId: String?,
    selfDeviceId: String = "",
    localDeviceName: String = "",
    onSelectBot: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val darkTheme = soraColors().dark
    val scope = rememberCoroutineScope()
    val botAvatarStore = remember(context) { BotAvatarStore(context) }
    val remoteDevices by dependencies.remoteTransport.devices.collectAsStateWithLifecycle()
    val relayState by dependencies.relayLive.state.collectAsStateWithLifecycle()
    val offlineText = stringResource(R.string.drawer_remote_device_offline)
    val upgradeText = stringResource(R.string.drawer_remote_peer_upgrade)
    val timeoutText = stringResource(R.string.drawer_remote_timeout)
    val actionFailedText = stringResource(R.string.drawer_remote_action_failed)
    fun localizeError(code: String, message: String): String = when (code) {
        RemoteCallCodes.NOT_CONNECTED,
        RemoteCallCodes.DISCONNECTED,
        "device_offline",
        -> offlineText

        "capability_unavailable" -> upgradeText
        RemoteCallCodes.TIMEOUT -> timeoutText
        else -> message.takeIf { it.isNotBlank() } ?: actionFailedText
    }

    val remoteTargets = remember(remoteDevices, relayState) {
        if (relayState != RelayLiveState.Online) {
            emptyList()
        } else {
            remoteDevices
                .filter {
                    it.online &&
                        dependencies.remoteTransport.supportsPeerCapability(
                            it.deviceId,
                            RemoteBotAdminClient.CAP_BOT_MANAGE,
                        )
                }
                .map {
                    RemoteHostTarget(
                        deviceId = it.deviceId,
                        deviceName = it.name,
                        platform = it.platform.ifBlank {
                            io.github.sadami3066.sora.data.relay.resolveDeviceOs(it.platform, it.capabilities)
                        },
                    )
                }
        }
    }
    val localExistingNames = remember(workspaces) {
        workspaces.filter { it.remote == null }.map { it.name }
    }
    val remoteBotNamesByDevice = remember(workspaces) {
        workspaces
            .mapNotNull { ws -> ws.remote?.let { it.deviceId to ws.name } }
            .groupBy({ it.first }, { it.second })
    }
    var submitting by remember { mutableStateOf(false) }
    var remoteError by remember { mutableStateOf<String?>(null) }
    val remoteDeviceFsIds = remember(remoteDevices, relayState) {
        if (relayState != RelayLiveState.Online) {
            emptySet()
        } else {
            remoteDevices
                .filter {
                    it.online &&
                        dependencies.remoteTransport.supportsPeerCapability(
                            it.deviceId,
                            RemoteFileClient.CAP_DEVICE_FS,
                        )
                }
                .mapTo(mutableSetOf()) { it.deviceId }
        }
    }

    BotCreateScreen(
        existingNames = localExistingNames,
        remoteTargets = remoteTargets,
        remoteBotNamesByDevice = remoteBotNamesByDevice,
        initialTargetDeviceId = initialTargetDeviceId,
        selfDeviceId = selfDeviceId,
        localDeviceName = localDeviceName,
        remoteDevices = remoteDevices,
        localDeviceFileSystem = dependencies.localDeviceFileSystem,
        remoteFileClient = dependencies.remoteFileClient,
        remoteDeviceFsIds = remoteDeviceFsIds,
        submitting = submitting,
        remoteError = remoteError,
        onConfirm = { name, avatar, presetId, intro, enabledInSuper, customCwd ->
            submitting = true
            remoteError = null
            scope.launch {
                val avatarPath = when {
                    presetId != null -> botAvatarStore.savePreset(context, presetId, darkTheme)
                    avatar != null -> withContext(Dispatchers.IO) { botAvatarStore.save(avatar) }
                    else -> null
                }
                chatViewModel.createWorkspace(name, avatarPath, intro, enabledInSuper, customCwd) {
                    submitting = false
                    val createdId = chatViewModel.state.value.workspaces
                        .lastOrNull { it.remote == null && it.name == name }
                        ?.id
                    if (createdId != null) {
                        onSelectBot(createdId)
                    }
                    Toast.makeText(context, R.string.bot_created_toast, Toast.LENGTH_LONG).show()
                    onBack()
                }
            }
        },
        onConfirmRemote = { target, name, avatar, presetId, intro, enabledInSuper, customCwd ->
            submitting = true
            remoteError = null
            scope.launch {
                val dataUrl = when {
                    presetId != null -> withContext(Dispatchers.IO) {
                        BotAvatarPresets.loadAssetDataUrl(context, presetId, darkTheme)
                    }
                    avatar != null -> withContext(Dispatchers.IO) { encodeAvatarBitmapDataUrl(avatar) }
                    else -> null
                }
                when (
                    val res = dependencies.remoteBotAdminClient.createBot(
                        deviceId = target.deviceId,
                        name = name,
                        avatarDataUrl = dataUrl,
                        intro = intro,
                        enabledInSuper = enabledInSuper,
                        customCwd = customCwd,
                    )
                ) {
                    is RemoteAdminResult.Ok -> {
                        submitting = false
                        remoteError = null
                        chatViewModel.refreshWorkspaces()
                        Toast.makeText(context, R.string.bot_created_toast, Toast.LENGTH_SHORT).show()
                        onBack()
                    }
                    is RemoteAdminResult.Error -> {
                        submitting = false
                        remoteError = localizeError(res.code, res.message)
                    }
                }
            }
        },
        onBack = onBack,
    )
}

@Composable
internal fun BotArchivesRoute(
    dependencies: AppDependencies,
    chatViewModel: ChatViewModel,
    workspaces: List<RuntimeWorkspace>,
    botId: String,
    onSelectBot: (String) -> Unit,
    onOpenChat: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val workspace = workspaces.firstOrNull { it.id == botId }
    val remote = workspace?.remote
    val loadFailedText = stringResource(R.string.drawer_remote_action_failed)
    val offlineText = stringResource(R.string.drawer_remote_device_offline)
    val timeoutText = stringResource(R.string.drawer_remote_timeout)
    fun localizeError(code: String, message: String): String = when (code) {
        RemoteCallCodes.NOT_CONNECTED,
        RemoteCallCodes.DISCONNECTED,
        "device_offline",
        -> offlineText
        RemoteCallCodes.TIMEOUT -> timeoutText
        else -> message.takeIf { it.isNotBlank() } ?: loadFailedText
    }

    var archives by remember(botId) { mutableStateOf<List<ArchivedSessionSummary>>(emptyList()) }
    var loading by remember(botId) { mutableStateOf(true) }
    var error by remember(botId) { mutableStateOf<String?>(null) }

    LaunchedEffect(botId, remote?.deviceId, remote?.botId) {
        loading = true
        error = null
        if (remote != null) {
            when (val res = dependencies.remoteBotAdminClient.listArchives(remote.deviceId, remote.botId)) {
                is RemoteAdminResult.Ok -> {
                    archives = res.value.map { item ->
                        ArchivedSessionSummary(
                            archiveId = item.archiveId,
                            botId = botId,
                            archivedAt = item.archivedAt,
                            filePath = "",
                            messageCount = item.messageCount,
                            preview = item.preview,
                        )
                    }
                }
                is RemoteAdminResult.Error -> {
                    error = localizeError(res.code, res.message)
                }
            }
        } else {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { dependencies.host.archivedBotSessions(botId) }.getOrNull()
            }
            if (loaded != null) {
                archives = loaded
            } else {
                error = loadFailedText
            }
        }
        loading = false
    }

    ArchivedSessionsScreen(
        botName = workspace?.name.orEmpty(),
        archives = archives,
        loading = loading,
        error = error,
        onBack = onBack,
        onOpenArchive = { archive ->
            if (remote != null) {
                scope.launch {
                    when (
                        val res = dependencies.remoteBotAdminClient.readArchiveHistory(
                            remote.deviceId,
                            remote.botId,
                            archive.archiveId,
                        )
                    ) {
                        is RemoteAdminResult.Ok -> {
                            onSelectBot(botId)
                            chatViewModel.openArchiveMessages(botId, archive, res.value)
                            onOpenChat()
                        }
                        is RemoteAdminResult.Error -> {
                            Toast.makeText(
                                context,
                                localizeError(res.code, res.message),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
            } else {
                onSelectBot(botId)
                chatViewModel.openArchive(archive)
                onOpenChat()
            }
        },
    )
}

@Composable
internal fun TimersRoute(
    dependencies: AppDependencies,
    initialTargetBotId: String?,
    onSelectSora: () -> Unit,
    onSelectBot: (String) -> Unit,
    onSelectGroup: (String) -> Unit = {},
    navigator: AppNavigator,
    onBack: () -> Unit,
) {
    TimerScreen(
        service = dependencies.timerService,
        runtime = dependencies.host,
        initialTargetBotId = initialTargetBotId,
        onBack = onBack,
        onOpenTarget = { targetBotId ->
            val groupId = SuperRuntime.groupIdFromTimerTarget(targetBotId)
            when {
                targetBotId == SuperRuntime.SORA_TIMER_TARGET -> onSelectSora()
                groupId != null -> onSelectGroup(groupId)
                else -> onSelectBot(targetBotId)
            }
            navigator.reset(AppDestination.Chat)
        },
        superRuntime = dependencies.superRuntime,
        federatedGateway = dependencies.federatedTimerGateway,
        devicesProvider = { dependencies.relayLive.devices.value },
        remoteBotsProvider = { dependencies.relayLive.remoteBots.value },
        localDeviceNameProvider = {
            dependencies.relayLive.currentAccount()?.deviceName?.takeIf { it.isNotBlank() }
                ?: android.os.Build.MODEL?.takeIf { it.isNotBlank() }
                ?: "This phone"
        },
        localDeviceIdProvider = {
            dependencies.relayLive.currentAccount()?.deviceId?.takeIf { it.isNotBlank() }
                ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
        },
        groupsProvider = { dependencies.groupCoordinator?.groups?.value.orEmpty() },
        groupsRefresh = { dependencies.groupCoordinator?.listGroups().orEmpty() },
    )
}

@Composable
internal fun WorkspaceSettingsRoute(
    dependencies: AppDependencies,
    navigator: AppNavigator,
    chatViewModel: ChatViewModel,
    workspaces: List<RuntimeWorkspace>,
    workspaceId: String,
    selfDeviceId: String = "",
    localDeviceName: String = "",
    configuredProviderIds: Set<String> = emptySet(),
    globalModelConfig: ModelConfig = ModelConfig(),
    onUpdateProfile: (String, String?, String?) -> Unit,
    onUpdateDefaultModel: (String, ModelConfig?) -> Unit = { _, _ -> },
    onRenameWorkspace: (String, String) -> Unit,
    onBack: () -> Unit,
) {
    val workspace = workspaces.firstOrNull { it.id == workspaceId }
    val context = LocalContext.current
    val darkTheme = soraColors().dark
    val botAvatars = remember { BotAvatarStore(context) }
    val scope = rememberCoroutineScope()
    val hostState by dependencies.hostAccess.state.collectAsStateWithLifecycle()
    val remoteDevices by dependencies.remoteTransport.devices.collectAsStateWithLifecycle()
    val screenToolsReady = hostState.effective == HostAccess.ADB || hostState.effective == HostAccess.ROOT
    if (workspace == null) {
        LaunchedEffect(workspaceId) { navigator.pop() }
        return
    }
    val remote = workspace.remote
    if (remote != null) {
        val offlineMsg = stringResource(R.string.drawer_remote_device_offline)
        val upgradeMsg = stringResource(R.string.drawer_remote_peer_upgrade)
        val timeoutMsg = stringResource(R.string.drawer_remote_timeout)
        val failedMsg = stringResource(R.string.drawer_remote_action_failed)
        fun localizeError(code: String, message: String): String = when (code) {
            RemoteCallCodes.NOT_CONNECTED,
            RemoteCallCodes.DISCONNECTED,
            "device_offline",
            -> offlineMsg
            "capability_unavailable" -> upgradeMsg
            RemoteCallCodes.TIMEOUT -> timeoutMsg
            else -> message.takeIf { it.isNotBlank() } ?: failedMsg
        }
        val peerDevice = remoteDevices.firstOrNull { it.deviceId == remote.deviceId }
        val isAndroidPeer = peerDevice?.platform?.trim()?.equals("android", ignoreCase = true) == true
        val supportsBotManage = dependencies.remoteTransport.supportsPeerCapability(
            remote.deviceId,
            RemoteBotAdminClient.CAP_BOT_MANAGE,
        )
        val supportsBotCapabilities = dependencies.remoteTransport.supportsPeerCapability(
            remote.deviceId,
            RemoteBotControlClient.CAP_BOT_CAPABILITIES,
        )
        val supportsBotControls = dependencies.remoteTransport.supportsPeerCapability(
            remote.deviceId,
            RemoteBotControlClient.CAP_BOT_CONTROLS,
        )
        val supportsDeviceFs = dependencies.remoteTransport.supportsPeerCapability(
            remote.deviceId,
            RemoteFileClient.CAP_DEVICE_FS,
        )
        val existingNamesOnDevice = remember(workspaces, workspace.id, remote.deviceId) {
            workspaces
                .filter { it.id != workspace.id && it.remote?.deviceId == remote.deviceId }
                .map { it.name }
        }
        RemoteBotSettingsScreen(
            workspace = workspace,
            existingNamesOnDevice = existingNamesOnDevice,
            supportsBotManage = supportsBotManage,
            supportsBotCapabilities = supportsBotCapabilities,
            supportsBotControls = supportsBotControls,
            isAndroidPeer = isAndroidPeer,
            syncEvents = dependencies.remoteTransport.syncEvents,
            onUpdateRemoteBot = { name, intro, clearIntro, avatarDataUrl, clearAvatar ->
                when (
                    val res = dependencies.remoteBotAdminClient.updateBot(
                        deviceId = remote.deviceId,
                        botId = remote.botId,
                        name = name,
                        avatarDataUrl = avatarDataUrl,
                        clearAvatar = clearAvatar,
                        intro = intro,
                        clearIntro = clearIntro,
                    )
                ) {
                    is RemoteAdminResult.Ok -> Result.success(Unit)
                    is RemoteAdminResult.Error ->
                        Result.failure(IllegalStateException(localizeError(res.code, res.message)))
                }
            },
            loadCapabilities = {
                when (val res = dependencies.remoteBotControlClient.getCapabilities(remote.deviceId, remote.botId)) {
                    is RemoteControlResult.Ok -> Result.success(res.value)
                    is RemoteControlResult.Error ->
                        Result.failure(IllegalStateException(localizeError(res.code, res.message)))
                }
            },
            saveCapabilities = { nextPolicy ->
                when (
                    val res = dependencies.remoteBotControlClient.setCapabilities(
                        remote.deviceId,
                        remote.botId,
                        nextPolicy,
                    )
                ) {
                    is RemoteControlResult.Ok -> Result.success(res.value)
                    is RemoteControlResult.Error ->
                        Result.failure(IllegalStateException(localizeError(res.code, res.message)))
                }
            },
            loadInstructions = {
                when (val res = dependencies.remoteBotControlClient.readInstructions(remote.deviceId, remote.botId)) {
                    is RemoteControlResult.Ok -> Result.success(res.value.content)
                    is RemoteControlResult.Error ->
                        Result.failure(IllegalStateException(localizeError(res.code, res.message)))
                }
            },
            saveInstructions = { content ->
                when (val res = dependencies.remoteBotControlClient.writeInstructions(remote.deviceId, remote.botId, content)) {
                    is RemoteControlResult.Ok -> {
                        Toast.makeText(context, R.string.agents_doc_remote_saved, Toast.LENGTH_SHORT).show()
                        Result.success(res.value.content)
                    }
                    is RemoteControlResult.Error ->
                        Result.failure(IllegalStateException(localizeError(res.code, res.message)))
                }
            },
            onUpdateSuperEnabled = { enabled ->
                when (
                    val res = dependencies.remoteBotAdminClient.updateBot(
                        deviceId = remote.deviceId,
                        botId = remote.botId,
                        enabledInSuper = enabled,
                    )
                ) {
                    is RemoteAdminResult.Ok -> {
                        chatViewModel.refreshWorkspaces()
                        if (!dependencies.superRuntime.hostStatus.value.isReadOnlyOffline) {
                            runCatching {
                                dependencies.superRuntime.setBotEnabledInSuper(
                                    SuperRuntime.canonicalBotRef(remote.deviceId, remote.botId),
                                    enabled,
                                )
                            }
                        }
                        Result.success(Unit)
                    }
                    is RemoteAdminResult.Error ->
                        Result.failure(IllegalStateException(localizeError(res.code, res.message)))
                }
            },
            selfDeviceId = selfDeviceId,
            localDeviceName = localDeviceName,
            remoteDevices = remoteDevices,
            remoteFileClient = dependencies.remoteFileClient,
            supportsDeviceFs = supportsDeviceFs,
            onUpdateRemoteCustomCwd = if (supportsBotManage) {
                { nextCwd ->
                    when (
                        val res = dependencies.remoteBotAdminClient.updateBot(
                            deviceId = remote.deviceId,
                            botId = remote.botId,
                            customCwd = nextCwd,
                            clearCustomCwd = nextCwd == null,
                        )
                    ) {
                        is RemoteAdminResult.Ok -> {
                            chatViewModel.refreshWorkspaces()
                            Result.success(Unit)
                        }
                        is RemoteAdminResult.Error ->
                            Result.failure(IllegalStateException(localizeError(res.code, res.message)))
                    }
                }
            } else {
                null
            },
            onOpenArchives = { navigator.push(AppDestination.BotArchives(workspaceId)) },
            onArchiveAndReset = {
                when (val res = dependencies.remoteBotAdminClient.archiveAndReset(remote.deviceId, remote.botId)) {
                    is RemoteAdminResult.Ok -> {
                        dependencies.relayLive.clearRemoteBotPreview(remote.deviceId, remote.botId)
                        chatViewModel.resetRemoteBotMirror(workspaceId, res.value.newSessionId)
                        Result.success(Unit)
                    }
                    is RemoteAdminResult.Error ->
                        Result.failure(IllegalStateException(localizeError(res.code, res.message)))
                }
            },
            onDeleteBot = if (supportsBotManage && remote.botId != "home") {
                {
                    when (val res = dependencies.remoteBotAdminClient.deleteBot(remote.deviceId, remote.botId)) {
                        is RemoteAdminResult.Ok -> {
                            runCatching {
                                dependencies.groupCoordinator?.removeBotReferences("bot:${remote.deviceId}:${remote.botId}")
                            }
                            dependencies.relayLive.pruneRemoteBot(remote.deviceId, remote.botId)
                            chatViewModel.onRemoteBotDeleted(workspaceId)
                            navigator.pop()
                            Result.success(Unit)
                        }
                        is RemoteAdminResult.Error ->
                            Result.failure(IllegalStateException(localizeError(res.code, res.message)))
                    }
                }
            } else {
                null
            },
            onBack = onBack,
        )
        return
    }
    var archiveRefreshEpoch by remember(workspaceId) { mutableIntStateOf(0) }
    var archiveCount by remember(workspaceId) { mutableIntStateOf(0) }
    LaunchedEffect(workspaceId, archiveRefreshEpoch) {
        archiveCount = withContext(Dispatchers.IO) {
            try {
                dependencies.host.archivedBotSessions(workspaceId).size
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                0
            }
        }
    }
    WorkspaceSettingsScreen(
        workspace = workspace,
        skillRepository = dependencies.skillRepository,
        agentDocStore = dependencies.agentDocStore,
        workspaceToolPolicies = dependencies.workspaceToolPolicies,
        pluginManager = dependencies.pluginManager,
        mcpConfigStore = dependencies.mcpConfigStore,
        providerCatalog = dependencies.providerCatalog,
        configuredProviderIds = configuredProviderIds,
        globalModelConfig = globalModelConfig,
        existingNames = workspaces.filterNot { it.id == workspaceId }.map { it.name },
        screenToolsReady = screenToolsReady,
        onRename = { name -> onRenameWorkspace(workspaceId, name) },
        onUpdateDefaultModel = { model -> onUpdateDefaultModel(workspaceId, model) },
        onAvatarPicked = { bitmap ->
            scope.launch {
                val previous = workspace.avatar
                val path = if (bitmap == null) null else botAvatars.save(bitmap)
                if (bitmap == null || path != null) {
                    onUpdateProfile(workspaceId, path, workspace.intro)
                    if (previous != null && workspaces.none { it.id != workspaceId && it.avatar == previous }) {
                        botAvatars.delete(previous)
                    }
                }
            }
        },
        onPresetAvatarPicked = { presetId ->
            scope.launch {
                val previous = workspace.avatar
                val path = botAvatars.savePreset(context, presetId, darkTheme)
                if (path != null) {
                    onUpdateProfile(workspaceId, path, workspace.intro)
                    if (previous != null && previous != path && workspaces.none { it.id != workspaceId && it.avatar == previous }) {
                        botAvatars.delete(previous)
                    }
                }
            }
        },
        onIntroChange = { intro ->
            onUpdateProfile(workspaceId, workspace.avatar, intro.trim().takeIf { it.isNotEmpty() })
        },
        onUpdateSuperEnabled = { enabled ->
            chatViewModel.updateWorkspaceSuperEnabled(workspaceId, enabled)
            if (!dependencies.superRuntime.hostStatus.value.isReadOnlyOffline) {
                scope.launch {
                    runCatching {
                        dependencies.superRuntime.setBotEnabledInSuper(
                            SuperRuntime.canonicalBotRef(selfDeviceId, workspaceId),
                            enabled,
                        )
                    }
                }
            }
        },
        selfDeviceId = selfDeviceId,
        localDeviceName = localDeviceName,
        localDeviceFileSystem = dependencies.localDeviceFileSystem,
        onUpdateCustomCwd = { nextCwd ->
            chatViewModel.updateWorkspaceCustomCwd(workspaceId, nextCwd)
        },
        archiveCount = archiveCount,
        onOpenArchives = { navigator.push(AppDestination.BotArchives(workspaceId)) },
        onArchiveAndReset = {
            chatViewModel.archiveAndResetBot(workspaceId) { archiveRefreshEpoch += 1 }
        },
        onDeleteBot = if (workspace.isHome) {
            null
        } else {
            {
                chatViewModel.deleteWorkspace(workspaceId) {
                    val avatarPath = workspace.avatar
                    if (avatarPath != null && workspaces.none { it.id != workspaceId && it.avatar == avatarPath }) {
                        scope.launch(Dispatchers.IO) { botAvatars.delete(avatarPath) }
                    }
                }
                navigator.pop()
            }
        },
        onBack = onBack,
    )
}
