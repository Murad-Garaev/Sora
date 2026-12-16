package io.github.sadami3066.sora.ui.shell

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.core.AppDependencies
import io.github.sadami3066.sora.core.resolveAttachmentRoot
import io.github.sadami3066.sora.data.AttachmentExport
import io.github.sadami3066.sora.data.AttachmentKind
import io.github.sadami3066.sora.data.LanguagePreferences
import io.github.sadami3066.sora.data.PersonalizationUi
import io.github.sadami3066.sora.data.ProfileAvatarStore
import io.github.sadami3066.sora.data.SORA_CHAT_TARGET
import io.github.sadami3066.sora.data.SharePayload
import io.github.sadami3066.sora.data.UiPreferences
import io.github.sadami3066.sora.data.activeGroupIdFromTarget
import io.github.sadami3066.sora.data.exportShareIntent
import io.github.sadami3066.sora.data.groupChatTarget
import io.github.sadami3066.sora.data.normalizeCompactionTriggerPercent
import io.github.sadami3066.sora.data.relay.RelayLiveState
import io.github.sadami3066.sora.data.relay.RemoteCallCodes
import io.github.sadami3066.sora.data.session.SessionExporter
import io.github.sadami3066.sora.data.update.hasUpdate
import io.github.sadami3066.sora.design.DdFontStyle
import io.github.sadami3066.sora.design.DdFonts
import io.github.sadami3066.sora.design.LocalDdMotionEnabled
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.plugin.host.services.PluginUiBridge
import io.github.sadami3066.sora.remote.RemoteBotAdminClient
import io.github.sadami3066.sora.remote.RemoteBotControlClient
import io.github.sadami3066.sora.remote.RemoteControlResult
import io.github.sadami3066.sora.remote.RemoteFileClient
import io.github.sadami3066.sora.remote.RemoteModelRef
import io.github.sadami3066.sora.remote.RemoteModelsSnapshot
import io.github.sadami3066.sora.remote.RemoteSessionRegistry
import io.github.sadami3066.sora.remote.RemoteSlashCommand
import io.github.sadami3066.sora.runtime.AgentRuntime
import io.github.sadami3066.sora.runtime.AgentRuntimeHost
import io.github.sadami3066.sora.runtime.GroupReplyStatus
import io.github.sadami3066.sora.runtime.GroupRuntimeEvent
import io.github.sadami3066.sora.runtime.JobStatus
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.resolveThinkingLevel
import io.github.sadami3066.sora.ui.botIdsWithEnabledTimers
import io.github.sadami3066.sora.ui.botIdsWithRunningJobs
import io.github.sadami3066.sora.ui.chat.ChatScreen
import io.github.sadami3066.sora.ui.chat.ChatScreenActions
import io.github.sadami3066.sora.ui.chat.ChatScreenOverlay
import io.github.sadami3066.sora.ui.chat.ChatViewModel
import io.github.sadami3066.sora.ui.chat.CommandItem
import io.github.sadami3066.sora.ui.common.LocalHapticsEnabled
import io.github.sadami3066.sora.ui.common.LocalSoraAvatarPresetId
import io.github.sadami3066.sora.ui.common.chat.ChatUiState
import io.github.sadami3066.sora.ui.common.rememberAvatarBitmap
import io.github.sadami3066.sora.ui.common.shareChooser
import io.github.sadami3066.sora.ui.groups.GroupChatScreen
import io.github.sadami3066.sora.ui.groups.PendingGroupShare
import io.github.sadami3066.sora.ui.navigation.AnimatedScreenHost
import io.github.sadami3066.sora.ui.navigation.AppDestination
import io.github.sadami3066.sora.ui.navigation.AppRouteContent
import io.github.sadami3066.sora.ui.navigation.AppRouteHost
import io.github.sadami3066.sora.ui.navigation.ChatRouteData
import io.github.sadami3066.sora.ui.navigation.ShellRouteUi
import io.github.sadami3066.sora.ui.navigation.deepLinkStack
import io.github.sadami3066.sora.ui.navigation.rememberAppNavigator
import io.github.sadami3066.sora.ui.navigation.rememberRemotePresentContext
import io.github.sadami3066.sora.ui.superagent.SuperChatScreen
import io.github.sadami3066.sora.ui.superagent.SuperChatViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AppShell(
    graph: AppDependencies,
    chatViewModel: ChatViewModel,
    state: ChatUiState,
    openSessionId: String? = null,
    onOpenSessionConsumed: () -> Unit = {},
    pendingDeepDestination: AppDestination? = null,
    onDeepDestinationConsumed: () -> Unit = {},
    pendingShare: SharePayload? = null,
    onShareConsumed: () -> Unit = {},
    pendingPluginImportUri: String? = null,
    onPluginImportConsumed: () -> Unit = {},
    onFontStyleChange: (DdFontStyle) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val themeState by graph.themeController.state.collectAsStateWithLifecycle()
    val overlays = rememberSaveable(saver = AppOverlaysState.Saver) { AppOverlaysState() }
    var pluginImportUri by remember { mutableStateOf<String?>(null) }
    val reloadDoneMessage = stringResource(R.string.chat_reload_done)
    val reloadFailedMessage = stringResource(R.string.chat_reload_failed)
    val reloadBusyMessage = stringResource(R.string.chat_reload_busy)
    val switchModelFailedMessage = stringResource(R.string.chat_error_switch_model)
    val switchThinkingFailedMessage = stringResource(R.string.chat_error_switch_thinking)
    val sessionMissingMessage = stringResource(R.string.chat_error_session_missing)
    val shareImportTimeoutMessage = stringResource(R.string.chat_share_import_timeout)
    val availableSkills by chatViewModel.availableSkills.collectAsStateWithLifecycle()
    val attachmentRoot = remember(state.conversationCwd) {
        resolveAttachmentRoot(state.conversationCwd, graph.homeDir)
    }
    val context = LocalContext.current
    val avatarStore = remember(context) { ProfileAvatarStore(context) }
    val shareChooserTitle = stringResource(R.string.assistant_attach_share)
    val authKinds by graph.credentials.authKinds.collectAsStateWithLifecycle(initialValue = emptyMap())
    val avatarRevision by ProfileAvatarStore.revision.collectAsStateWithLifecycle(initialValue = 0L)
    val avatarKey = remember(avatarRevision) { "profile:${avatarStore.current()?.lastModified() ?: 0L}" }
    val avatarBitmap by rememberAvatarBitmap(avatarKey) { avatarStore.load() }
    val catalogRevision by graph.providerCatalog.revision.collectAsStateWithLifecycle()
    val customProviders by graph.customProviderStore.entries.collectAsStateWithLifecycle(initialValue = emptyList())
    val configuredProviders = remember(authKinds, customProviders, catalogRevision) {
        graph.configuredProviderIds()
    }
    val configuredProviderList = remember(catalogRevision, configuredProviders) {
        graph.providerCatalog.summaries.filter { it.id in configuredProviders }
    }
    LaunchedEffect(catalogRevision) {
        chatViewModel.refreshModelCatalog()
    }
    val storedModelConfig by graph.modelConfigStore.config.collectAsStateWithLifecycle(initialValue = null)
    val defaultModelConfig = storedModelConfig ?: ModelConfig()
    val hasConfiguredDefault = defaultModelConfig.providerId in configuredProviders
    val defaultProvider = remember(catalogRevision, defaultModelConfig.providerId, hasConfiguredDefault) {
        if (hasConfiguredDefault) graph.providerCatalog.summary(defaultModelConfig.providerId) else null
    }
    val defaultModelLabel = remember(catalogRevision, defaultModelConfig, hasConfiguredDefault) {
        if (!hasConfiguredDefault) {
            ""
        } else {
            graph.providerCatalog.models(defaultModelConfig.providerId)
                .firstOrNull { it.id == defaultModelConfig.modelId }
                ?.displayName
                ?: defaultModelConfig.modelId
        }
    }
    val activeLocalWorkspace = remember(state.workspaces, state.currentWorkspaceId) {
        state.workspaces.firstOrNull { it.id == state.currentWorkspaceId }
    }
    val expectedEmptyModel = remember(
        activeLocalWorkspace?.defaultModel,
        storedModelConfig,
        configuredProviders,
    ) {
        val botOverride = activeLocalWorkspace?.defaultModel
            ?.takeIf { it.providerId in configuredProviders }
        val globalDefault = storedModelConfig
            ?.takeIf { it.providerId in configuredProviders }
        botOverride ?: globalDefault
    }
    var lastAdoptedDefault by remember(state.conversationId) { mutableStateOf<ModelConfig?>(null) }
    val credentialsPreloaded by graph.credentials.preloaded.collectAsStateWithLifecycle()
    LaunchedEffect(
        credentialsPreloaded,
        expectedEmptyModel,
        state.conversationId,
        state.ready,
        state.historyLoaded,
    ) {
        if (!credentialsPreloaded) return@LaunchedEffect
        val target = expectedEmptyModel ?: return@LaunchedEffect
        val workspace = state.workspaces.firstOrNull { it.id == state.currentWorkspaceId }
        if (workspace?.remote != null) return@LaunchedEffect
        if (!state.ready || !state.historyLoaded || state.messages.isNotEmpty() || state.sending) return@LaunchedEffect
        val currentInvalid = state.providerId.isBlank() || state.providerId !in configuredProviders
        val defaultChanged = lastAdoptedDefault != null && lastAdoptedDefault != target
        val matchesTarget = state.providerId == target.providerId &&
            state.modelId == target.modelId &&
            state.thinkingLevel == target.thinkingLevel
        if (!matchesTarget && (currentInvalid || defaultChanged || lastAdoptedDefault == null)) {
            chatViewModel.adoptConfiguredModel(target)
        }
        lastAdoptedDefault = target
    }
    val timers by graph.timerService.timers.collectAsStateWithLifecycle()
    val remoteBots by graph.relayLive.remoteBots.collectAsStateWithLifecycle()
    val remoteDevices by graph.remoteTransport.devices.collectAsStateWithLifecycle()
    val relayState by graph.relayLive.state.collectAsStateWithLifecycle()
    val groupCoordinator = graph.groupCoordinator
    val groups by remember(groupCoordinator) {
        groupCoordinator?.groups ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList())
    }.collectAsStateWithLifecycle()
    var groupsReady by remember(groupCoordinator) { mutableStateOf(groupCoordinator == null) }
    var pendingGroupShare by remember { mutableStateOf<PendingGroupShare?>(null) }
    LaunchedEffect(groupCoordinator) {
        if (groupCoordinator != null) {
            runCatching { groupCoordinator.listGroups() }
            groupsReady = true
        }
    }
    LaunchedEffect(remoteBots) { chatViewModel.refreshWorkspaces() }
    val updateUi by graph.updateManager.ui.collectAsStateWithLifecycle()
    val appLanguage = remember(context) { LanguagePreferences(context).read() }
    val colors = soraColors()
    val attachmentMissingMessage = stringResource(R.string.assistant_attach_missing)
    val presentOpenFailed = stringResource(R.string.present_open_failed)
    val presentShareFailed = stringResource(R.string.present_share_failed)
    val filesExportDone = stringResource(R.string.files_export_done)
    val filesExportDonePathFormat = stringResource(R.string.files_export_done_path)
    val openWorkspaceFile: (String) -> Unit = { raw ->
        scope.launch {
            val resolved = graph.attachmentStore.resolve(raw, attachmentRoot)
            if (resolved == null) {
                Toast.makeText(context, attachmentMissingMessage, Toast.LENGTH_SHORT).show()
            } else {
                overlays.previewRoot = attachmentRoot
                overlays.previewAttachment = resolved
            }
        }
    }
    val navigator = rememberAppNavigator()
    var drawerOpen by rememberSaveable { mutableStateOf(false) }
    val pendingPluginPage by PluginUiBridge.pendingPage.collectAsStateWithLifecycle()
    LaunchedEffect(pendingPluginPage) {
        val request = pendingPluginPage ?: return@LaunchedEffect
        drawerOpen = false
        navigator.push(
            AppDestination.PluginPage(
                pluginId = request.pluginId,
                pageId = request.pageId,
                arguments = request.arguments,
            ),
        )
        PluginUiBridge.consumePage(request)
    }
    val pendingPluginSheet by PluginUiBridge.pendingSheet.collectAsStateWithLifecycle()
    LaunchedEffect(pendingPluginSheet) {
        val request = pendingPluginSheet ?: return@LaunchedEffect
        drawerOpen = false
        overlays.pluginPage = request
        PluginUiBridge.consumeSheet(request)
    }
    val pendingPluginPageClose by PluginUiBridge.pendingClosePage.collectAsStateWithLifecycle()
    LaunchedEffect(pendingPluginPageClose) {
        if (!pendingPluginPageClose) return@LaunchedEffect
        if (overlays.pluginPage != null) {
            overlays.pluginPage = null
        } else if (navigator.current is AppDestination.PluginPage) {
            navigator.pop()
        }
        PluginUiBridge.consumeClosePage()
    }
    val uiPreferences by graph.appPreferences.preferences.collectAsStateWithLifecycle(initialValue = UiPreferences())
    var optimisticChatTarget by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(uiPreferences.activeChatTarget) {
        if (optimisticChatTarget == uiPreferences.activeChatTarget) {
            optimisticChatTarget = null
        }
    }
    val effectiveChatTarget = optimisticChatTarget ?: uiPreferences.activeChatTarget
    val isSoraActive = effectiveChatTarget == SORA_CHAT_TARGET
    val activeGroupId = activeGroupIdFromTarget(effectiveChatTarget)
    var mountedRootTarget by remember { mutableStateOf(effectiveChatTarget) }
    val superDir = remember(graph.agentDir) { File(graph.agentDir, "super") }
    val superRouterWorkspace = remember(superDir) { File(superDir, "router/workspace") }
    val shellConversationStrings = rememberShellConversationStrings()
    val superChatViewModel = remember(graph, scope, superDir, superRouterWorkspace) {
        SuperChatViewModel(
            superRuntime = graph.superRuntime,
            providers = graph.providerCatalog,
            configuredProviderIds = graph::configuredProviderIds,
            attachmentStore = graph.attachmentStore,
            superDir = superDir,
            routerWorkspaceDir = superRouterWorkspace,
            scope = scope,
            strings = shellConversationStrings,
            switchSuperHost = graph::switchSuperHost,
            groupsFlow = graph.groupCoordinator?.groups ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList()),
        )
    }
    LaunchedEffect(shellConversationStrings) {
        superChatViewModel.updateStrings(shellConversationStrings)
    }
    LaunchedEffect(catalogRevision) {
        superChatViewModel.refreshModelCatalog()
    }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching { graph.superRuntime.ensureStarted() }
        }
    }
    LaunchedEffect(effectiveChatTarget) {
        if (mountedRootTarget != effectiveChatTarget) {
            if (drawerOpen) delay(180)
            mountedRootTarget = effectiveChatTarget
        }
    }
    val mountedIsSora = mountedRootTarget == SORA_CHAT_TARGET
    val mountedGroupId = activeGroupIdFromTarget(mountedRootTarget)
    val superUiState by superChatViewModel.state.collectAsStateWithLifecycle()
    val activeDispatches by graph.superRuntime.activeDispatches.collectAsStateWithLifecycle()
    val superBlueprints by graph.superRuntime.blueprints.collectAsStateWithLifecycle()
    val pendingQuestions by graph.questionCenter.pending.collectAsStateWithLifecycle()
    val activeQuestions = pendingQuestions.filter { it.sessionId == state.conversationId }
    val foreignQuestion = pendingQuestions.firstOrNull { it.sessionId != state.conversationId }
    val goals by graph.goalService.goals.collectAsStateWithLifecycle()
    val activeGoal = state.conversationId?.let { goals[it] }?.takeIf {
        it.goal.phase != io.github.sadami3066.sora.runtime.GoalPhase.COMPLETE
    }
    val allJobs by graph.jobRegistry.jobs.collectAsStateWithLifecycle()
    val activeJobs = remember(allJobs, state.conversationId) {
        allJobs.filter { it.sessionId == state.conversationId }
    }
    val timerBotIds = remember(timers) { botIdsWithEnabledTimers(timers) }
    val jobBotIds = remember(allJobs) { botIdsWithRunningJobs(allJobs) }
    var remoteBusyWorkspaceIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val busyBotIds = remember(state.busySessionIds, remoteBusyWorkspaceIds) {
        val localBusy = state.busySessionIds.mapNotNullTo(mutableSetOf()) { sid ->
            graph.host.botIdForSession(sid) ?: AgentRuntime.parseBotSessionId(sid)
        }
        localBusy + remoteBusyWorkspaceIds
    }
    var busyGroupReplyKeys by remember(groupCoordinator) { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    var questionGroupReplyKeys by remember(groupCoordinator) { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    var unreadGroupIds by remember(groupCoordinator) { mutableStateOf<Set<String>>(emptySet()) }
    val viewingGroupId = (navigator.current as? AppDestination.GroupChat)?.groupId
        ?: if (navigator.current == AppDestination.Chat) activeGroupId else null
    val currentViewingGroupId by rememberUpdatedState(viewingGroupId)
    LaunchedEffect(viewingGroupId) {
        if (viewingGroupId != null && viewingGroupId in unreadGroupIds) {
            unreadGroupIds = unreadGroupIds - viewingGroupId
        }
    }
    LaunchedEffect(groupCoordinator) {
        val coord = groupCoordinator ?: return@LaunchedEffect
        coord.events.collect { event ->
            when (event) {
                is GroupRuntimeEvent.MessageAdded -> {
                    val activeKeys = event.message.replies.mapNotNullTo(mutableSetOf()) { r ->
                        if (!r.status.isTerminal) "${event.message.id}|${r.botRef}" else null
                    }
                    val qKeys = event.message.replies.mapNotNullTo(mutableSetOf()) { r ->
                        if (r.pendingQuestion != null) "${event.message.id}|${r.botRef}" else null
                    }
                    if (activeKeys.isNotEmpty()) {
                        busyGroupReplyKeys = busyGroupReplyKeys +
                            (event.groupId to ((busyGroupReplyKeys[event.groupId] ?: emptySet()) + activeKeys))
                    }
                    if (qKeys.isNotEmpty()) {
                        questionGroupReplyKeys = questionGroupReplyKeys +
                            (event.groupId to ((questionGroupReplyKeys[event.groupId] ?: emptySet()) + qKeys))
                    }
                    if (currentViewingGroupId != event.groupId) {
                        unreadGroupIds = unreadGroupIds + event.groupId
                    }
                }

                is GroupRuntimeEvent.ReplyUpdated -> {
                    val key = "${event.messageId}|${event.reply.botRef}"
                    val prevBusy = busyGroupReplyKeys[event.groupId] ?: emptySet()
                    val nextBusy = if (!event.reply.status.isTerminal) prevBusy + key else prevBusy - key
                    busyGroupReplyKeys = if (nextBusy.isEmpty()) {
                        busyGroupReplyKeys - event.groupId
                    } else {
                        busyGroupReplyKeys + (event.groupId to nextBusy)
                    }
                    val prevQ = questionGroupReplyKeys[event.groupId] ?: emptySet()
                    val nextQ = if (event.reply.pendingQuestion != null) prevQ + key else prevQ - key
                    questionGroupReplyKeys = if (nextQ.isEmpty()) {
                        questionGroupReplyKeys - event.groupId
                    } else {
                        questionGroupReplyKeys + (event.groupId to nextQ)
                    }
                    if (currentViewingGroupId != event.groupId &&
                        (event.reply.pendingQuestion != null ||
                            (event.reply.status == GroupReplyStatus.DONE && event.reply.text.isNotBlank()))
                    ) {
                        unreadGroupIds = unreadGroupIds + event.groupId
                    }
                }

                is GroupRuntimeEvent.GroupPreviewUpdated -> {
                    if (currentViewingGroupId != event.groupId &&
                        !event.lastMessagePreview.isNullOrBlank() &&
                        (event.lastMessageAt ?: 0L) > 0L
                    ) {
                        unreadGroupIds = unreadGroupIds + event.groupId
                    }
                }

                is GroupRuntimeEvent.GroupsChanged -> {
                    val activeIds = event.groups.mapTo(mutableSetOf()) { it.id }
                    busyGroupReplyKeys = busyGroupReplyKeys.filterKeys { it in activeIds }
                    questionGroupReplyKeys = questionGroupReplyKeys.filterKeys { it in activeIds }
                    unreadGroupIds = unreadGroupIds.filterTo(mutableSetOf()) { it in activeIds }
                }

                else -> Unit
            }
        }
    }
    val busyGroupIds = remember(busyGroupReplyKeys) { busyGroupReplyKeys.keys }
    val questionGroupIds = remember(questionGroupReplyKeys) { questionGroupReplyKeys.keys }
    var modelsOpen by remember { mutableStateOf(false) }
    var remoteControlJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var remoteControlSeq by remember { mutableStateOf(0L) }
    var exportTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val target = exportTarget
        exportTarget = null
        if (uri != null && target != null) {
            scope.launch {
                val ok = runCatching {
                    SessionExporter.write(context.contentResolver, uri, target.first)
                }.isSuccess
                Toast.makeText(
                    context,
                    if (ok) R.string.assistant_export_done else R.string.assistant_export_failed,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val personalization by graph.personalizationStore.personalization.collectAsStateWithLifecycle(
        initialValue = PersonalizationUi(),
    )
    val nickname = personalization.nickname.trim().ifBlank { "Sora" }
    val remotePeerUpgradeMessage = stringResource(R.string.drawer_remote_peer_upgrade)
    val remoteActionFailedMessage = stringResource(R.string.drawer_remote_action_failed)
    val remoteOfflineMessage = stringResource(R.string.drawer_remote_device_offline)
    val remoteTimeoutMessage = stringResource(R.string.drawer_remote_timeout)
    fun localizeRemoteError(code: String, fallback: String): String = when (code) {
        RemoteCallCodes.NOT_CONNECTED,
        RemoteCallCodes.DISCONNECTED,
        "device_offline",
        -> remoteOfflineMessage

        "capability_unavailable" -> remotePeerUpgradeMessage
        RemoteCallCodes.TIMEOUT -> remoteTimeoutMessage
        else -> fallback
    }
    val remoteTargetsAvailable = remember(remoteDevices, relayState) {
        if (relayState != RelayLiveState.Online) {
            emptySet()
        } else {
            remoteDevices
                .filter {
                    it.online &&
                        graph.remoteTransport.supportsPeerCapability(it.deviceId, RemoteBotAdminClient.CAP_BOT_MANAGE)
                }
                .map { it.deviceId }
                .toSet()
        }
    }
    val remoteBotManageWorkspaceIds = remember(state.workspaces, remoteDevices, relayState) {
        if (relayState != RelayLiveState.Online) {
            emptySet()
        } else {
            state.workspaces.filter { ws ->
                val remote = ws.remote ?: return@filter false
                remote.online &&
                    graph.remoteTransport.supportsPeerCapability(remote.deviceId, RemoteBotAdminClient.CAP_BOT_MANAGE)
            }.map { it.id }.toSet()
        }
    }
    val remoteFilesWorkspaceIds = remember(state.workspaces, remoteDevices, relayState) {
        if (relayState != RelayLiveState.Online) {
            emptySet()
        } else {
            state.workspaces.filter { ws ->
                val remote = ws.remote ?: return@filter false
                remote.online &&
                    graph.remoteTransport.supportsPeerCapability(remote.deviceId, RemoteFileClient.CAP_WORKSPACE_FILES)
            }.map { it.id }.toSet()
        }
    }
    val remoteControlsWorkspaceIds = remember(state.workspaces, remoteDevices, relayState) {
        if (relayState != RelayLiveState.Online) {
            emptySet()
        } else {
            state.workspaces.filter { ws ->
                val remote = ws.remote ?: return@filter false
                remote.online &&
                    graph.remoteTransport.supportsPeerCapability(remote.deviceId, RemoteBotControlClient.CAP_BOT_CONTROLS)
            }.map { it.id }.toSet()
        }
    }
    val remoteCapabilitiesWorkspaceIds = remember(state.workspaces, remoteDevices, relayState) {
        if (relayState != RelayLiveState.Online) {
            emptySet()
        } else {
            state.workspaces.filter { ws ->
                val remote = ws.remote ?: return@filter false
                remote.online &&
                    graph.remoteTransport.supportsPeerCapability(
                        remote.deviceId,
                        RemoteBotControlClient.CAP_BOT_CAPABILITIES,
                    )
            }.map { it.id }.toSet()
        }
    }
    val activeWorkspace = remember(state.workspaces, state.currentWorkspaceId) {
        state.workspaces.firstOrNull { it.id == state.currentWorkspaceId }
    }
    val activeRemote = activeWorkspace?.remote
    var remoteModelsSnapshot by remember { mutableStateOf<RemoteModelsSnapshot?>(null) }
    var remoteCurrentModel by remember { mutableStateOf<RemoteModelRef?>(null) }
    var remoteCurrentThinking by remember { mutableStateOf<ThinkingLevel?>(null) }
    var remoteCommands by remember { mutableStateOf<List<RemoteSlashCommand>>(emptyList()) }
    var remoteModelsLoading by remember { mutableStateOf(false) }
    var remoteReloading by remember { mutableStateOf(false) }
    var remoteControlRefreshEpoch by remember { mutableIntStateOf(0) }
    var remoteActiveSyncEpoch by remember { mutableIntStateOf(0) }
    var remoteLoadedWorkspaceId by remember { mutableStateOf<String?>(null) }
    var remoteLoadedConversationId by remember { mutableStateOf<String?>(null) }
    val latestWorkspaces by rememberUpdatedState(state.workspaces)
    val latestActiveWorkspace by rememberUpdatedState(activeWorkspace)
    LaunchedEffect(state.workspaces) {
        val validIds = state.workspaces.mapTo(mutableSetOf()) { it.id }
        val pruned = remoteBusyWorkspaceIds.filterTo(mutableSetOf()) { it in validIds }
        if (pruned.size != remoteBusyWorkspaceIds.size) {
            remoteBusyWorkspaceIds = pruned
        }
    }
    LaunchedEffect(graph.relayLive) {
        kotlinx.coroutines.flow.combine(graph.relayLive.state, graph.relayLive.devices) { relayState, devices ->
            relayState to devices
        }.collect { (relayState, devices) ->
            if (relayState != io.github.sadami3066.sora.data.relay.RelayLiveState.Online) {
                if (remoteBusyWorkspaceIds.isNotEmpty()) {
                    remoteBusyWorkspaceIds = emptySet()
                }
            } else {
                val offlineDeviceIds = devices.filter { !it.online }.mapTo(mutableSetOf()) { it.deviceId }
                if (offlineDeviceIds.isNotEmpty() && remoteBusyWorkspaceIds.isNotEmpty()) {
                    val keep = latestWorkspaces
                        .filter { ws -> ws.id in remoteBusyWorkspaceIds && ws.remote?.deviceId !in offlineDeviceIds }
                        .mapTo(mutableSetOf()) { it.id }
                    if (keep.size != remoteBusyWorkspaceIds.size) {
                        remoteBusyWorkspaceIds = keep
                    }
                }
            }
        }
    }
    LaunchedEffect(graph.remoteTransport) {
        graph.remoteTransport.syncEvents.collect { event ->
            val targetWorkspaceIds = latestWorkspaces
                .filter { ws ->
                    val remote = ws.remote ?: return@filter false
                    remote.deviceId == event.deviceId && remote.botId == event.botId
                }
                .map { it.id }
            val currentRemote = latestActiveWorkspace?.remote
            val matchesActive =
                currentRemote != null && currentRemote.deviceId == event.deviceId && currentRemote.botId == event.botId
            when (event.kind) {
                "bot_activity" -> {
                    val busy = event.busy
                    if (busy != null && targetWorkspaceIds.isNotEmpty()) {
                        remoteBusyWorkspaceIds = if (busy) {
                            remoteBusyWorkspaceIds + targetWorkspaceIds
                        } else {
                            remoteBusyWorkspaceIds - targetWorkspaceIds.toSet()
                        }
                    }
                    if (busy == false && matchesActive) {
                        remoteControlRefreshEpoch += 1
                        remoteActiveSyncEpoch += 1
                    }
                }

                "model_changed" -> {
                    val parsedThinking = event.thinkingLevel?.let { raw ->
                        ThinkingLevel.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
                    }
                    targetWorkspaceIds.forEach { wsId ->
                        val mirrorSid = graph.host.botSessionId(wsId)
                        if (mirrorSid != null) {
                            RemoteSessionRegistry.updateRemoteModel(
                                sessionId = mirrorSid,
                                providerId = event.provider,
                                modelId = event.modelId,
                                thinkingLevel = parsedThinking,
                                peerSessionId = event.sessionId,
                            )
                        }
                    }
                    if (matchesActive) {
                        val nextProvider = event.provider?.trim()?.takeIf {
                            it.isNotEmpty() && !it.equals("remote", ignoreCase = true)
                        }
                        val nextModelId = event.modelId?.trim()?.takeIf {
                            it.isNotEmpty() && !it.equals("remote", ignoreCase = true)
                        }
                        if (nextProvider != null && nextModelId != null) {
                            val displayName = remoteModelsSnapshot?.models
                                ?.firstOrNull { it.providerId == nextProvider && it.id == nextModelId }
                                ?.displayName
                                ?: nextModelId
                            remoteCurrentModel = RemoteModelRef(
                                providerId = nextProvider,
                                modelId = nextModelId,
                                name = displayName,
                                sessionId = event.sessionId,
                            )
                        }
                        if (parsedThinking != null) {
                            remoteCurrentThinking = parsedThinking
                        }
                        remoteControlRefreshEpoch += 1
                    }
                }

                "capabilities_changed" -> {
                    if (matchesActive) {
                        remoteControlRefreshEpoch += 1
                    }
                }

                "sessions_changed" -> {
                    if (matchesActive) {
                        remoteControlRefreshEpoch += 1
                        remoteActiveSyncEpoch += 1
                    }
                }
            }
        }
    }
    LaunchedEffect(
        activeWorkspace?.id,
        activeRemote?.deviceId,
        activeRemote?.botId,
        activeRemote?.online,
        state.conversationId,
        relayState,
        remoteControlRefreshEpoch,
        state.sending,
    ) {
        val workspace = activeWorkspace
        val remote = workspace?.remote
        if (workspace == null || remote == null) {
            remoteLoadedWorkspaceId = null
            remoteLoadedConversationId = null
            remoteModelsSnapshot = null
            remoteCurrentModel = null
            remoteCurrentThinking = null
            remoteCommands = emptyList()
            remoteModelsLoading = false
            return@LaunchedEffect
        }
        if (remoteLoadedWorkspaceId != workspace.id) {
            remoteLoadedWorkspaceId = workspace.id
            remoteLoadedConversationId = state.conversationId
            remoteModelsSnapshot = null
            remoteCurrentModel = null
            remoteCurrentThinking = null
            remoteCommands = emptyList()
        } else if (remoteLoadedConversationId != state.conversationId) {
            remoteLoadedConversationId = state.conversationId
            remoteCurrentModel = null
            remoteCurrentThinking = null
        }
        if (!remote.online || relayState != RelayLiveState.Online) {
            remoteModelsLoading = false
            return@LaunchedEffect
        }
        val canControl = workspace.id in remoteControlsWorkspaceIds
        if (state.sending && (!canControl || remoteModelsSnapshot != null)) {
            return@LaunchedEffect
        }
        val conversationId = state.conversationId
        val peerSid = conversationId?.let(RemoteSessionRegistry::peerSessionId)
        val stateSessionId = peerSid ?: "__active__"
        if (canControl && remoteModelsSnapshot == null) {
            remoteModelsLoading = true
        }
        coroutineScope {
            val stateDeferred = async {
                graph.remoteBotControlClient.fetchState(remote.deviceId, remote.botId, stateSessionId)
            }
            val modelsDeferred = if (canControl) {
                async { graph.remoteBotControlClient.fetchModels(remote.deviceId, remote.botId, peerSid) }
            } else {
                null
            }
            val commandsDeferred = if (canControl) {
                async { graph.remoteBotControlClient.fetchCommands(remote.deviceId, remote.botId) }
            } else {
                null
            }
            val stateRes = stateDeferred.await()
            val modelsRes = modelsDeferred?.await()
            val commandsRes = commandsDeferred?.await()
            if (stateRes is RemoteControlResult.Ok) {
                stateRes.value.model?.takeIf {
                    !it.providerId.equals("remote", ignoreCase = true) && !it.modelId.equals("remote", ignoreCase = true)
                }?.let { remoteCurrentModel = it }
                stateRes.value.thinkingLevel?.let { remoteCurrentThinking = it }
                if (conversationId != null) {
                    RemoteSessionRegistry.updateUsage(conversationId, stateRes.value.usage)
                    chatViewModel.updateSessionUsage(conversationId, stateRes.value.usage)
                    RemoteSessionRegistry.updateRemoteModel(
                        sessionId = conversationId,
                        providerId = stateRes.value.model?.providerId,
                        modelId = stateRes.value.model?.modelId,
                        thinkingLevel = stateRes.value.thinkingLevel,
                        peerSessionId = stateRes.value.sessionId.takeIf { it.isNotBlank() },
                    )
                }
            }
            if (modelsRes is RemoteControlResult.Ok) {
                remoteModelsSnapshot = modelsRes.value
                if (remoteCurrentModel == null) {
                    remoteCurrentModel = modelsRes.value.currentModel?.takeIf {
                        !it.providerId.equals("remote", ignoreCase = true) && !it.modelId.equals("remote", ignoreCase = true)
                    }
                }
                if (remoteCurrentThinking == null) remoteCurrentThinking = modelsRes.value.currentThinkingLevel
                if (conversationId != null) {
                    RemoteSessionRegistry.updateRemoteModel(
                        sessionId = conversationId,
                        providerId = remoteCurrentModel?.providerId,
                        modelId = remoteCurrentModel?.modelId,
                        thinkingLevel = remoteCurrentThinking,
                    )
                }
            }
            if (peerSid == null && conversationId != null) {
                val pending = RemoteSessionRegistry.pendingModelSelection(conversationId)
                val pendingProvider = pending?.providerId
                val pendingModelId = pending?.modelId
                if (!pendingProvider.isNullOrBlank() && !pendingModelId.isNullOrBlank()) {
                    val displayName = remoteModelsSnapshot?.models
                        ?.firstOrNull { it.providerId == pendingProvider && it.id == pendingModelId }
                        ?.displayName
                        ?: pendingModelId
                    remoteCurrentModel = RemoteModelRef(pendingProvider, pendingModelId, displayName)
                }
                pending?.thinkingLevel?.let { remoteCurrentThinking = it }
            }
            if (commandsRes is RemoteControlResult.Ok) {
                remoteCommands = commandsRes.value
            }
            remoteModelsLoading = false
        }
    }
    LaunchedEffect(
        activeWorkspace?.id,
        activeRemote?.deviceId,
        activeRemote?.botId,
        activeRemote?.online,
        state.conversationId,
        relayState,
        remoteActiveSyncEpoch,
    ) {
        val workspace = activeWorkspace ?: return@LaunchedEffect
        val remote = workspace.remote ?: return@LaunchedEffect
        if (!remote.online || relayState != RelayLiveState.Online) return@LaunchedEffect
        val conversationId = state.conversationId ?: return@LaunchedEffect
        if (state.sending || state.switchingConversation || state.viewingArchive != null) return@LaunchedEffect
        if (conversationId in state.busySessionIds || RemoteSessionRegistry.isPassiveStreaming(conversationId)) {
            return@LaunchedEffect
        }
        val updated = withContext(Dispatchers.IO) {
            runCatching { graph.syncRemoteBotHistoryIfNeeded(workspace) }.getOrDefault(false)
        }
        if (updated) {
            chatViewModel.reloadBotSessionIfActive(workspace.id)
        }
    }

    fun selectSora() {
        drawerOpen = false
        optimisticChatTarget = SORA_CHAT_TARGET
        scope.launch(Dispatchers.IO) { graph.appPreferences.setActiveChatTarget(SORA_CHAT_TARGET) }
        if (navigator.current != AppDestination.Chat) {
            navigator.reset(AppDestination.Chat)
        }
    }

    fun selectBot(botId: String) {
        drawerOpen = false
        optimisticChatTarget = botId
        scope.launch(Dispatchers.IO) { graph.appPreferences.setActiveChatTarget(botId) }
        chatViewModel.closeArchive()
        chatViewModel.selectBot(botId)
        if (navigator.current != AppDestination.Chat) {
            navigator.reset(AppDestination.Chat)
        }
    }

    fun selectGroup(groupId: String) {
        drawerOpen = false
        val target = groupChatTarget(groupId)
        optimisticChatTarget = target
        scope.launch(Dispatchers.IO) { graph.appPreferences.setActiveChatTarget(target) }
        if (navigator.current != AppDestination.Chat) {
            navigator.reset(AppDestination.Chat)
        }
    }

    LaunchedEffect(groupsReady, groups, activeGroupId) {
        if (groupsReady && activeGroupId != null && groups.none { it.id == activeGroupId }) {
            selectBot(AgentRuntimeHost.HOME_ID)
        }
    }

    fun openBotFromGroup(botId: String, groupId: String) {
        drawerOpen = false
        chatViewModel.closeArchive()
        chatViewModel.selectBot(botId)
        navigator.push(AppDestination.GroupMemberChat(groupId = groupId, botId = botId))
    }

    fun openDispatchedBot(botId: String, deviceId: String) {
        val selfDeviceId = superUiState.hostStatus.selfDeviceId
        val isLocalDevice = deviceId.isBlank() ||
            deviceId == SuperRuntime.DEFAULT_LOCAL_DEVICE_ID ||
            deviceId == selfDeviceId
        val targetWorkspace = state.workspaces.firstOrNull { ws ->
            if (isLocalDevice) {
                ws.remote == null && ws.id == botId
            } else {
                ws.remote?.deviceId == deviceId && ws.remote?.botId == botId
            }
        } ?: state.workspaces.firstOrNull { it.id == botId }
        if (targetWorkspace != null) {
            selectBot(targetWorkspace.id)
        } else {
            Toast.makeText(context, sessionMissingMessage, Toast.LENGTH_SHORT).show()
        }
    }

    val appResources = LocalResources.current
    val intakeChat = ShellIntakeChatState(
        ready = state.ready,
        historyLoaded = state.historyLoaded,
        sending = state.sending,
        switchingConversation = state.switchingConversation,
        conversationId = state.conversationId,
        conversationCwd = state.conversationCwd,
        workspaces = state.workspaces,
        isSoraActive = isSoraActive,
        superReady = superUiState.thread.ready,
    )
    ShellIntakeHost(
        openSessionId = openSessionId,
        pendingShare = pendingShare,
        pendingDeepDestination = pendingDeepDestination,
        pendingPluginImportUri = pendingPluginImportUri,
        chat = intakeChat,
        chatSnapshot = {
            val latest = chatViewModel.state.value
            val latestSuper = superChatViewModel.state.value
            ShellIntakeChatState(
                ready = latest.ready,
                historyLoaded = latest.historyLoaded,
                sending = latest.sending,
                switchingConversation = latest.switchingConversation,
                conversationId = latest.conversationId,
                conversationCwd = latest.conversationCwd,
                workspaces = latest.workspaces,
                isSoraActive = uiPreferences.isSoraActive,
                superReady = latestSuper.thread.ready,
            )
        },
        actions = ShellIntakeActions(
            onOpenSession = { sessionId ->
                drawerOpen = false
                when {
                    sessionId == SuperRuntime.SUPER_THREAD_SESSION_ID -> selectSora()
                    sessionId.startsWith("group:") -> selectGroup(sessionId.removePrefix("group:"))
                    else -> {
                        val botId = graph.host.botIdForSession(sessionId)
                            ?: AgentRuntime.parseBotSessionId(sessionId)
                            ?: sessionId
                        selectBot(botId)
                    }
                }
                onOpenSessionConsumed()
            },
            onSessionMissing = {
                Toast.makeText(context, sessionMissingMessage, Toast.LENGTH_SHORT).show()
                onOpenSessionConsumed()
            },
            onRefreshSessions = chatViewModel::requestSessionsRefresh,
            onApplyDeepLink = { destination ->
                drawerOpen = false
                navigator.reset(AppDestination.Chat)
                deepLinkStack(destination).forEach(navigator::push)
                onDeepDestinationConsumed()
            },
            onPluginImport = { uri ->
                drawerOpen = false
                navigator.push(AppDestination.Plugins)
                pluginImportUri = uri
                onPluginImportConsumed()
            },
            onShareStaged = { payload ->
                val targetGroupId = activeGroupIdFromTarget(optimisticChatTarget ?: uiPreferences.activeChatTarget)
                val toSuper = uiPreferences.isSoraActive
                val staged = withContext(Dispatchers.IO) { graph.shareStaging.stage(payload.streams) }
                if (targetGroupId != null) {
                    val uris = staged.files.mapNotNull { graph.shareStaging.shareUri(it.file) }
                    if (uris.isNotEmpty() || payload.text.isNotBlank()) {
                        pendingGroupShare = PendingGroupShare(
                            groupId = targetGroupId,
                            uris = uris,
                            text = payload.text,
                        )
                    }
                    staged.failures.forEach { failure ->
                        Toast.makeText(context, graph.shareStaging.messageFor(failure), Toast.LENGTH_SHORT).show()
                    }
                    if (payload.streams.isEmpty() && payload.text.isBlank()) {
                        Toast.makeText(context, R.string.share_error_no_content, Toast.LENGTH_SHORT).show()
                    }
                    navigator.reset(AppDestination.Chat)
                    onShareConsumed()
                    return@ShellIntakeActions
                }
                staged.files.forEach { stagedFile ->
                    graph.shareStaging.shareUri(stagedFile.file)?.let { uri ->
                        if (toSuper) {
                            superChatViewModel.attach(uri)
                        } else {
                            chatViewModel.attach(uri)
                        }
                    }
                }
                if (payload.text.isNotBlank()) {
                    if (toSuper) {
                        superChatViewModel.onInputChange(payload.text)
                    } else {
                        chatViewModel.onInputChange(payload.text)
                    }
                }
                staged.failures.forEach { failure ->
                    Toast.makeText(context, graph.shareStaging.messageFor(failure), Toast.LENGTH_SHORT).show()
                }
                if (payload.streams.isEmpty() && payload.text.isBlank()) {
                    Toast.makeText(context, R.string.share_error_no_content, Toast.LENGTH_SHORT).show()
                }
                navigator.reset(AppDestination.Chat)
                onShareConsumed()
            },
            onShareTimeout = {
                Toast.makeText(context, shareImportTimeoutMessage, Toast.LENGTH_SHORT).show()
                onShareConsumed()
            },
        ),
    )
    LaunchedEffect(state.ready, state.conversationId, state.conversationCwd) {
        if (state.ready) chatViewModel.refreshAvailableSkills()
    }
    ShellCommandPalette(input = state.input) { chatViewModel.refreshAvailableSkills() }

    val compactTitle = stringResource(R.string.chat_cmd_compact)
    val compactDescription = stringResource(R.string.chat_cmd_compact_desc)
    val goalTitle = stringResource(R.string.chat_cmd_goal)
    val goalDescription = stringResource(R.string.chat_cmd_goal_desc)
    val isRemoteWorkspace = activeRemote != null
    val canCompactRemote = activeWorkspace != null && activeWorkspace.id in remoteControlsWorkspaceIds
    val canCompactCommand = !isRemoteWorkspace || canCompactRemote
    val commandItems = remember(
        state.conversationId,
        state.sending,
        state.compacting,
        availableSkills,
        compactTitle,
        compactDescription,
        goalTitle,
        goalDescription,
        isRemoteWorkspace,
        canCompactCommand,
        remoteCommands,
    ) {
        buildCommandItems(
            conversationId = state.conversationId,
            sending = state.sending,
            compacting = state.compacting,
            skills = availableSkills,
            compactTitle = compactTitle,
            compactDescription = compactDescription,
            goalTitle = goalTitle,
            goalDescription = goalDescription,
            isRemote = isRemoteWorkspace,
            canCompact = canCompactCommand,
            remoteCommands = remoteCommands,
        )
    }
    val commandExecutor = object : ShellCommandExecutor {
        override fun perform(action: ShellCommandAction) {
            val sessionId = chatViewModel.state.value.conversationId
            when (action) {
                ShellCommandAction.Compact -> {
                    if (activeRemote != null && !canCompactRemote) {
                        chatViewModel.showCommandError(remotePeerUpgradeMessage)
                    } else {
                        chatViewModel.compactContext()
                    }
                }
                ShellCommandAction.GoalPause,
                ShellCommandAction.GoalResume,
                ShellCommandAction.GoalClear,
                ShellCommandAction.GoalInvalid,
                is ShellCommandAction.GoalCreate,
                -> if (sessionId == null) {
                    chatViewModel.showCommandError(appResources.getString(R.string.chat_error_session_not_ready))
                } else {
                    when (action) {
                        ShellCommandAction.GoalPause -> scope.launch { graph.goalService.pause(sessionId) }
                        ShellCommandAction.GoalResume -> scope.launch {
                            val current = graph.goalService.goals.value[sessionId]?.goal
                            val extra = if (current != null && current.maxRounds > 0 && current.roundsStarted >= current.maxRounds) 10 else null
                            graph.host.resumeGoalAndRun(sessionId, extra)
                        }
                        ShellCommandAction.GoalClear -> scope.launch { graph.goalService.clear(sessionId) }
                        is ShellCommandAction.GoalCreate -> scope.launch {
                            if (graph.goalService.create(sessionId, action.objective) == null) {
                                chatViewModel.showCommandError(appResources.getString(R.string.chat_cmd_goal_invalid))
                            } else if (!chatViewModel.state.value.sending) {
                                graph.host.resumeArmedGoal(sessionId)
                            }
                        }
                        else -> chatViewModel.showCommandError(appResources.getString(R.string.chat_cmd_goal_invalid))
                    }
                }
            }
        }
    }

    fun pickCommand(item: CommandItem) {
        chatViewModel.onInputChange(commandInsertion(state.input, item.insertText))
    }

    fun submitChatInput() {
        when (val plan = planSubmission(state.input, state.sending, isRemote = isRemoteWorkspace)) {
            ShellSubmitPlan.Send -> chatViewModel.send(uiPreferences.sendWhileRunning)
            ShellSubmitPlan.RejectWhileSending ->
                chatViewModel.showCommandError(appResources.getString(R.string.chat_error_stop_before_command))
            is ShellSubmitPlan.RunCommand -> {
                chatViewModel.onInputChange("")
                commandExecutor.perform(plan.action)
            }
            is ShellSubmitPlan.UnknownCommand ->
                chatViewModel.showCommandError(appResources.getString(R.string.chat_cmd_unknown, plan.name))
        }
    }

    fun openMiniappCreate() {
        drawerOpen = false
        if (uiPreferences.isSoraActive) {
            superChatViewModel.onInputChange(appResources.getString(R.string.super_miniapp_create_prompt))
            navigator.reset(AppDestination.Chat)
        } else {
            optimisticChatTarget = AgentRuntimeHost.HOME_ID
            scope.launch(Dispatchers.IO) { graph.appPreferences.setActiveChatTarget(AgentRuntimeHost.HOME_ID) }
            chatViewModel.closeArchive()
            chatViewModel.selectBot(AgentRuntimeHost.HOME_ID, MINIAPP_SKILL_COMMAND)
            navigator.reset(AppDestination.Chat)
        }
    }

    fun openChat() {
        drawerOpen = false
        navigator.reset(AppDestination.Chat)
    }

    fun openSettings() {
        drawerOpen = false
        navigator.push(AppDestination.Settings)
    }

    fun openProviders() {
        drawerOpen = false
        navigator.push(AppDestination.Providers)
    }

    fun back() {
        if (drawerOpen) {
            drawerOpen = false
        } else {
            navigator.pop()
        }
    }

    ShellNavigationBackHandler(navigator = navigator, drawerOpen = drawerOpen, onBack = ::back)
    ShellNavigationChrome(navigator = navigator)
    val keyboard = LocalSoftwareKeyboardController.current
    val drawerController = rememberShellDrawerController(
        open = drawerOpen,
        onOpen = { drawerOpen = true },
        onDismiss = { drawerOpen = false },
        onSwipeStart = { keyboard?.hide() },
    )
    val canSwipeOpenDrawer =
        navigator.current == AppDestination.Chat &&
            !drawerOpen &&
            !modelsOpen &&
            !superUiState.draft.modelsOpen &&
            !overlays.anyModalOpen

    val motionEnabled = LocalDdMotionEnabled.current
    val drawerParallaxShape = remember { RoundedCornerShape(24.dp) }
    CompositionLocalProvider(
        LocalHapticsEnabled provides true,
        LocalSoraAvatarPresetId provides uiPreferences.soraAvatarPresetId,
    ) {
        Box(Modifier.fillMaxSize().background(colors.paper)) {
            val reminderCount = remember(timers, state.currentWorkspaceId) {
                timers.count { it.enabled && it.targetBotId == state.currentWorkspaceId }
            }
            val runningJobCount = remember(activeJobs) {
                activeJobs.count { it.status == JobStatus.RUNNING }
            }
            @Composable
            fun RenderBotChat(frozen: Boolean, onBack: (() -> Unit)?) {
                val frozenState = rememberFrozenChatState(state, frozen)
                val remoteWs = activeRemote
                val effectiveProviders = if (remoteWs != null) {
                    remoteModelsSnapshot?.providers.orEmpty()
                } else {
                    configuredProviderList
                }
                val canControlRemoteModel = activeWorkspace != null && activeWorkspace.id in remoteControlsWorkspaceIds
                val remoteFilesVisible = activeWorkspace != null && activeWorkspace.id in remoteFilesWorkspaceIds
                val reloadVisible = remoteWs == null || canControlRemoteModel
                val remotePresentContext = rememberRemotePresentContext(
                    deviceId = remoteWs?.deviceId,
                    deviceName = remoteWs?.deviceName.orEmpty(),
                    botId = remoteWs?.botId,
                    attachmentRoot = attachmentRoot,
                    isRemoteOnline = remoteWs?.online == true,
                    relayState = relayState,
                    remoteTransport = graph.remoteTransport,
                    remoteArtifactClient = graph.remoteArtifactClient,
                    remoteFileClient = graph.remoteFileClient,
                )
                val effectiveCompactionPercent = normalizeCompactionTriggerPercent(uiPreferences.compactionTriggerPercent)
                val effectiveState = remember(
                    frozenState,
                    configuredProviders,
                    remoteWs,
                    remoteModelsSnapshot,
                    remoteCurrentModel,
                    remoteCurrentThinking,
                    remoteReloading,
                ) {
                    if (remoteWs != null) {
                        val snapshotProviders = remoteModelsSnapshot?.providers
                        if (snapshotProviders != null && snapshotProviders.isEmpty()) {
                            frozenState.copy(
                                configured = false,
                                providerId = "",
                                modelId = "",
                                modelLabel = "",
                                models = emptyList(),
                                thinkingLevel = ThinkingLevel.OFF,
                                reloading = frozenState.reloading || remoteReloading,
                            )
                        } else {
                            val availableProviderIds = snapshotProviders?.mapTo(HashSet()) { it.id }
                            val validCurrent = remoteCurrentModel?.takeIf { ref ->
                                availableProviderIds == null || ref.providerId in availableProviderIds
                            }
                            val validSnapCurrent = remoteModelsSnapshot?.currentModel?.takeIf { ref ->
                                availableProviderIds == null || ref.providerId in availableProviderIds
                            }
                            val fallbackModel = remoteModelsSnapshot?.models?.firstOrNull()
                            val resolvedModelRef = validCurrent ?: validSnapCurrent
                            val selectedProviderId = resolvedModelRef?.providerId
                                ?: fallbackModel?.providerId
                                ?: snapshotProviders?.firstOrNull()?.id.orEmpty()
                            val filteredModels = remoteModelsSnapshot?.models
                                ?.filter { selectedProviderId.isBlank() || it.providerId == selectedProviderId }
                                .orEmpty()
                                .ifEmpty { remoteModelsSnapshot?.models.orEmpty() }
                            val selectedModelId = resolvedModelRef?.modelId
                                ?: fallbackModel?.id.orEmpty()
                            val selectedModelLabel = resolvedModelRef?.name?.takeIf { it.isNotBlank() }
                                ?: filteredModels.firstOrNull { it.id == selectedModelId }?.displayName
                                ?: fallbackModel?.displayName
                                ?: selectedModelId
                            frozenState.copy(
                                configured = snapshotProviders == null || snapshotProviders.isNotEmpty(),
                                providerId = selectedProviderId,
                                modelId = selectedModelId,
                                modelLabel = selectedModelLabel,
                                models = filteredModels,
                                thinkingLevel = remoteCurrentThinking ?: ThinkingLevel.OFF,
                                reloading = frozenState.reloading || remoteReloading,
                            )
                        }
                    } else {
                        frozenState.copy(configured = frozenState.providerId in configuredProviders)
                    }
                }
                ChatScreen(
                    state = effectiveState,
                    nickname = nickname,
                    avatar = avatarBitmap,
                    providers = effectiveProviders,
                    attachmentRoot = attachmentRoot,
                    canControlRemoteModel = canControlRemoteModel,
                    remoteFilesVisible = remoteFilesVisible,
                    reloadVisible = reloadVisible,
                    remoteModelsLoading = remoteModelsLoading,
                    remoteThinkingLevels = remoteModelsSnapshot?.thinkingLevels.orEmpty(),
                    remotePresentContext = remotePresentContext,
                    localDeviceName = graph.relayLive.currentAccount()?.deviceName?.takeIf { it.isNotBlank() }.orEmpty(),
                    onBack = onBack,
                    actions = ChatScreenActions(
                                onInputChange = chatViewModel::onInputChange,
                                onSend = ::submitChatInput,
                                onStop = chatViewModel::stop,
                                onDismissError = chatViewModel::clearError,
                                onRetryLoad = chatViewModel::retryCurrentSession,
                                onOpenDrawer = { drawerOpen = true },
                                onManageProviders = ::openProviders,
                                onReload = {
                                    if (remoteWs != null) {
                                        if (state.sending) {
                                            Toast.makeText(context, reloadBusyMessage, Toast.LENGTH_SHORT).show()
                                        } else if (!canControlRemoteModel) {
                                            Toast.makeText(context, remotePeerUpgradeMessage, Toast.LENGTH_SHORT).show()
                                        } else {
                                            val peerSid = state.conversationId?.let(RemoteSessionRegistry::peerSessionId)
                                            remoteReloading = true
                                            scope.launch {
                                                val res = graph.remoteBotControlClient.reloadBot(
                                                    remoteWs.deviceId,
                                                    remoteWs.botId,
                                                    peerSid,
                                                )
                                                remoteReloading = false
                                                when (res) {
                                                    is RemoteControlResult.Ok -> {
                                                        remoteControlRefreshEpoch += 1
                                                        Toast.makeText(context, reloadDoneMessage, Toast.LENGTH_SHORT).show()
                                                    }
                                                    is RemoteControlResult.Error -> {
                                                        Toast.makeText(
                                                            context,
                                                            localizeRemoteError(res.code, reloadFailedMessage),
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        scope.launch {
                                            val result = chatViewModel.reloadSession()
                                            Toast.makeText(
                                                context,
                                                result.exceptionOrNull()?.message ?: reloadDoneMessage,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                },
                                onModelChange = { modelId ->
                                    if (remoteWs != null) {
                                        val option = effectiveState.models.firstOrNull { it.id == modelId }
                                            ?: remoteModelsSnapshot?.models?.firstOrNull { it.id == modelId }
                                        if (option != null) {
                                            val previousModel = remoteCurrentModel
                                            val previousThinking = remoteCurrentThinking
                                            val targetProvider = option.providerId.ifBlank { effectiveState.providerId }
                                            val targetThinking = option.thinkingLevels.resolveThinkingLevel(effectiveState.thinkingLevel)
                                            val conversationId = state.conversationId
                                            val peerSid = conversationId?.let(RemoteSessionRegistry::peerSessionId)
                                            remoteCurrentModel = RemoteModelRef(targetProvider, option.id, option.displayName)
                                            remoteCurrentThinking = targetThinking
                                            val seq = ++remoteControlSeq
                                            remoteControlJob?.cancel()
                                            remoteControlJob = scope.launch {
                                                when (
                                                    val res = graph.remoteBotControlClient.setModel(
                                                        remoteWs.deviceId,
                                                        remoteWs.botId,
                                                        targetProvider,
                                                        option.id,
                                                        peerSid,
                                                        targetThinking,
                                                    )
                                                ) {
                                                    is RemoteControlResult.Ok -> {
                                                        if (seq != remoteControlSeq) return@launch
                                                        res.value.first?.let { remoteCurrentModel = it }
                                                        res.value.second?.let { remoteCurrentThinking = it }
                                                        if (conversationId != null) {
                                                            RemoteSessionRegistry.updateRemoteModel(
                                                                sessionId = conversationId,
                                                                providerId = res.value.first?.providerId ?: targetProvider,
                                                                modelId = res.value.first?.modelId ?: option.id,
                                                                thinkingLevel = res.value.second ?: targetThinking,
                                                                peerSessionId = res.value.first?.sessionId,
                                                            )
                                                        }
                                                        remoteControlRefreshEpoch += 1
                                                    }
                                                    is RemoteControlResult.Error -> {
                                                        if (seq != remoteControlSeq) return@launch
                                                        if (res.code in setOf("unsupported", "capability_unsupported") &&
                                                            peerSid == null && conversationId != null
                                                        ) {
                                                            RemoteSessionRegistry.setPendingModel(
                                                                conversationId,
                                                                targetProvider,
                                                                option.id,
                                                                targetThinking,
                                                            )
                                                        } else {
                                                            remoteCurrentModel = previousModel
                                                            remoteCurrentThinking = previousThinking
                                                            Toast.makeText(
                                                                context,
                                                                localizeRemoteError(res.code, switchModelFailedMessage),
                                                                Toast.LENGTH_SHORT,
                                                            ).show()
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        chatViewModel.setModel(modelId)
                                    }
                                },
                                onProviderChange = { providerId ->
                                    if (remoteWs != null) {
                                        val providerModels = remoteModelsSnapshot?.models
                                            ?.filter { it.providerId == providerId }
                                            .orEmpty()
                                        val targetModel = providerModels.firstOrNull { it.id == effectiveState.modelId }
                                            ?: providerModels.firstOrNull()
                                        if (targetModel != null) {
                                            val previousModel = remoteCurrentModel
                                            val previousThinking = remoteCurrentThinking
                                            val targetThinking = targetModel.thinkingLevels.resolveThinkingLevel(effectiveState.thinkingLevel)
                                            val conversationId = state.conversationId
                                            val peerSid = conversationId?.let(RemoteSessionRegistry::peerSessionId)
                                            remoteCurrentModel = RemoteModelRef(providerId, targetModel.id, targetModel.displayName)
                                            remoteCurrentThinking = targetThinking
                                            val seq = ++remoteControlSeq
                                            remoteControlJob?.cancel()
                                            remoteControlJob = scope.launch {
                                                when (
                                                    val res = graph.remoteBotControlClient.setModel(
                                                        remoteWs.deviceId,
                                                        remoteWs.botId,
                                                        providerId,
                                                        targetModel.id,
                                                        peerSid,
                                                        targetThinking,
                                                    )
                                                ) {
                                                    is RemoteControlResult.Ok -> {
                                                        if (seq != remoteControlSeq) return@launch
                                                        res.value.first?.let { remoteCurrentModel = it }
                                                        res.value.second?.let { remoteCurrentThinking = it }
                                                        if (conversationId != null) {
                                                            RemoteSessionRegistry.updateRemoteModel(
                                                                sessionId = conversationId,
                                                                providerId = res.value.first?.providerId ?: providerId,
                                                                modelId = res.value.first?.modelId ?: targetModel.id,
                                                                thinkingLevel = res.value.second ?: targetThinking,
                                                                peerSessionId = res.value.first?.sessionId,
                                                            )
                                                        }
                                                        remoteControlRefreshEpoch += 1
                                                    }
                                                    is RemoteControlResult.Error -> {
                                                        if (seq != remoteControlSeq) return@launch
                                                        if (res.code in setOf("unsupported", "capability_unsupported") &&
                                                            peerSid == null && conversationId != null
                                                        ) {
                                                            RemoteSessionRegistry.setPendingModel(
                                                                conversationId,
                                                                providerId,
                                                                targetModel.id,
                                                                targetThinking,
                                                            )
                                                        } else {
                                                            remoteCurrentModel = previousModel
                                                            remoteCurrentThinking = previousThinking
                                                            Toast.makeText(
                                                                context,
                                                                localizeRemoteError(res.code, switchModelFailedMessage),
                                                                Toast.LENGTH_SHORT,
                                                            ).show()
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        chatViewModel.setProvider(providerId)
                                    }
                                },
                                onThinkingLevelChange = { level ->
                                    if (remoteWs != null) {
                                        val previousThinking = remoteCurrentThinking
                                        val conversationId = state.conversationId
                                        val peerSid = conversationId?.let(RemoteSessionRegistry::peerSessionId)
                                        remoteCurrentThinking = level
                                        val seq = ++remoteControlSeq
                                        remoteControlJob?.cancel()
                                        remoteControlJob = scope.launch {
                                            when (
                                                val res = graph.remoteBotControlClient.setThinkingLevel(
                                                    remoteWs.deviceId,
                                                    remoteWs.botId,
                                                    level,
                                                    peerSid,
                                                )
                                            ) {
                                                is RemoteControlResult.Ok -> {
                                                    if (seq != remoteControlSeq) return@launch
                                                    remoteCurrentThinking = res.value
                                                    if (conversationId != null) {
                                                        RemoteSessionRegistry.updateRemoteModel(
                                                            sessionId = conversationId,
                                                            providerId = null,
                                                            modelId = null,
                                                            thinkingLevel = res.value,
                                                        )
                                                    }
                                                    remoteControlRefreshEpoch += 1
                                                }
                                                is RemoteControlResult.Error -> {
                                                    if (seq != remoteControlSeq) return@launch
                                                    if (res.code in setOf("unsupported", "capability_unsupported") &&
                                                        peerSid == null && conversationId != null
                                                    ) {
                                                        RemoteSessionRegistry.setPendingThinking(conversationId, level)
                                                    } else {
                                                        remoteCurrentThinking = previousThinking
                                                        Toast.makeText(
                                                            context,
                                                            localizeRemoteError(res.code, switchThinkingFailedMessage),
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        chatViewModel.setThinkingLevel(level)
                                    }
                                },
                                onToggleStep = chatViewModel::toggleStep,
                                onQuoteMessage = chatViewModel::quote,
                                onClearQuote = chatViewModel::clearQuote,
                                onPickAttachment = { overlays.attachmentSheetOpen = true },
                                onRemoveAttachment = chatViewModel::removeAttachment,
                                onOpenAttachment = { attachment ->
                                    val targetFile = graph.attachmentStore.file(attachment, attachmentRoot)
                                    val remote = remoteWs
                                    if (!targetFile.isFile && remote != null && !File(attachment.path).isAbsolute) {
                                        scope.launch {
                                            val cached = withContext(Dispatchers.IO) {
                                                targetFile.parentFile?.mkdirs()
                                                val tmp = File(targetFile.parentFile ?: attachmentRoot, ".tmp-${targetFile.name}.part")
                                                val outcome = try {
                                                    tmp.outputStream().use { out ->
                                                        graph.remoteFileClient.downloadToStream(
                                                            deviceId = remote.deviceId,
                                                            botId = remote.botId,
                                                            remotePath = attachment.path,
                                                            outputStream = out,
                                                        )
                                                    }
                                                } catch (e: Exception) {
                                                    tmp.delete()
                                                    io.github.sadami3066.sora.remote.RemoteFileResult.Error("io_error", e.message.orEmpty())
                                                }
                                                when (outcome) {
                                                    is io.github.sadami3066.sora.remote.RemoteFileResult.Ok -> {
                                                        if (!tmp.renameTo(targetFile)) {
                                                            tmp.copyTo(targetFile, overwrite = true)
                                                            tmp.delete()
                                                        }
                                                        outcome
                                                    }
                                                    is io.github.sadami3066.sora.remote.RemoteFileResult.Error -> {
                                                        tmp.delete()
                                                        outcome
                                                    }
                                                }
                                            }
                                            when (cached) {
                                                is io.github.sadami3066.sora.remote.RemoteFileResult.Ok -> {
                                                    overlays.previewRoot = attachmentRoot
                                                    overlays.previewAttachment = attachment
                                                }
                                                is io.github.sadami3066.sora.remote.RemoteFileResult.Error -> {
                                                    Toast.makeText(
                                                        context,
                                                        localizeRemoteError(cached.code, remoteActionFailedMessage),
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                }
                                            }
                                        }
                                    } else {
                                        overlays.previewRoot = attachmentRoot
                                        overlays.previewAttachment = attachment
                                    }
                                },
                                onOpenFile = openWorkspaceFile,
                                onOpenTimers = { navigator.push(AppDestination.Timers) },
                                onRetry = chatViewModel::retry,
                                onPickCommand = ::pickCommand,
                                onPauseGoal = {
                                    state.conversationId?.let { id -> scope.launch { graph.goalService.pause(id) } }
                                },
                                onResumeGoal = {
                                    state.conversationId?.let { id ->
                                        scope.launch { graph.host.resumeGoalAndRun(id) }
                                    }
                                },
                                onExtendGoal = {
                                    state.conversationId?.let { id ->
                                        scope.launch { graph.host.resumeGoalAndRun(id, extraRounds = 10) }
                                    }
                                },
                                onEndGoal = {
                                    state.conversationId?.let { id -> scope.launch { graph.goalService.clear(id) } }
                                },
                                onOpenJobs = {
                                    overlays.selectedJobId = null
                                    overlays.jobOutput = null
                                    overlays.jobsSheetOpen = true
                                },
                                onModelsOpenChange = { modelsOpen = it },
                                onOpenUsage = { overlays.usageSheetOpen = true },
                                onAnswerQuestion = { pending, answers ->
                                    graph.questionCenter.answer(pending.requestId, answers)
                                },
                                onOpenForeignQuestion = { sessionId ->
                                    val botId = graph.host.botIdForSession(sessionId)
                                        ?: AgentRuntime.parseBotSessionId(sessionId)
                                        ?: sessionId
                                    selectBot(botId)
                                },
                                onOpenPresentFile = { raw ->
                                    scope.launch {
                                        val resolved = graph.attachmentStore.resolve(raw, attachmentRoot)
                                        if (resolved == null) {
                                            Toast.makeText(
                                                context,
                                                attachmentMissingMessage,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        } else if (
                                            resolved.kind != AttachmentKind.OTHER ||
                                            resolved.mime.startsWith("video/")
                                        ) {
                                            overlays.previewRoot = attachmentRoot
                                            overlays.previewAttachment = resolved
                                        } else {
                                            val intent = graph.attachmentStore.viewIntent(resolved, attachmentRoot)
                                            val opened = intent != null && runCatching { context.startActivity(intent) }.isSuccess
                                            if (!opened) {
                                                Toast.makeText(context, presentOpenFailed, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                },
                                onSharePresentFile = { raw ->
                                    scope.launch {
                                        val resolved = graph.attachmentStore.resolve(raw, attachmentRoot)
                                        if (resolved == null) {
                                            Toast.makeText(
                                                context,
                                                attachmentMissingMessage,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        } else {
                                            val intent = graph.attachmentStore.shareIntent(resolved, attachmentRoot)
                                            if (intent != null) {
                                                context.startActivity(shareChooser(context, intent, shareChooserTitle))
                                            } else {
                                                val export = graph.attachmentStore.export(resolved, attachmentRoot)
                                                val exportIntent = export?.let {
                                                    exportShareIntent(context, it, resolved.name, resolved.mime)
                                                }
                                                if (export != null && exportIntent != null) {
                                                    val message = if (export is AttachmentExport.SharedStorage) {
                                                        String.format(filesExportDonePathFormat, export.file.absolutePath)
                                                    } else {
                                                        filesExportDone
                                                    }
                                                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                                                    context.startActivity(shareChooser(context, exportIntent, shareChooserTitle))
                                                } else {
                                                    Toast.makeText(context, presentShareFailed, Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    }
                                },
                                onOpenMiniapp = { id -> navigator.push(AppDestination.MiniappDetail(id)) },
                                onOpenPluginPage = { pluginId, pageId ->
                                    navigator.push(AppDestination.PluginPage(pluginId, pageId))
                                },
                                onOpenFiles = {
                                    val workspace = state.workspaces.firstOrNull { it.id == state.currentWorkspaceId }
                                    val remote = workspace?.remote
                                    if (remote != null) {
                                        if (remote.online && workspace.id in remoteFilesWorkspaceIds) {
                                            navigator.push(
                                                AppDestination.RemoteFiles(
                                                    deviceId = remote.deviceId,
                                                    deviceName = remote.deviceName,
                                                    botId = remote.botId,
                                                    botName = remote.botName,
                                                ),
                                            )
                                        }
                                    } else if (workspace != null) {
                                        scope.launch {
                                            val effectiveDir = withContext(Dispatchers.IO) {
                                                groupCoordinator?.resolveWorkingDirForLocalBot(
                                                    workspace.id,
                                                    workspace.defaultWorkingDir(),
                                                ) ?: workspace.defaultWorkingDir()
                                            }
                                            navigator.push(
                                                AppDestination.Files(
                                                    rootPath = effectiveDir,
                                                    title = workspace.name,
                                                ),
                                            )
                                        }
                                    } else {
                                        navigator.push(AppDestination.Files(attachmentRoot.absolutePath))
                                    }
                                },
                                onExportSession = {
                                    scope.launch {
                                        val opened = runCatching {
                                            withContext(Dispatchers.IO) { graph.host.openBotSession(state.currentWorkspaceId) }
                                        }.getOrNull()
                                        val path = opened?.filePath?.takeIf { it.isNotBlank() }
                                        if (path == null) {
                                            Toast.makeText(context, R.string.assistant_export_failed, Toast.LENGTH_SHORT).show()
                                        } else {
                                            val title = activeWorkspace?.name ?: state.conversationTitle
                                            exportTarget = path to opened.sessionId
                                            exportLauncher.launch(SessionExporter.suggestedFileName(title, opened.sessionId))
                                        }
                                    }
                                },
                                onRemoveQueued = chatViewModel::removeQueuedInput,
                                onSendQueued = chatViewModel::sendQueuedNow,
                                onFollowUp = chatViewModel::followUpNow,
                                onScrollAnchorChange = chatViewModel::updateScrollAnchor,
                                onOpenBotSettings = { id -> navigator.push(AppDestination.WorkspaceSettings(id)) },
                                onRewindMessage = if (remoteWs == null) {
                                    { messageId ->
                                        chatViewModel.rewindToUserMessage(messageId) { ok ->
                                            Toast.makeText(
                                                context,
                                                if (ok) R.string.chat_rewind_done else R.string.chat_rewind_failed,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                } else if (
                                    remoteWs.online &&
                                    relayState == RelayLiveState.Online &&
                                    graph.remoteTransport.supportsPeerCapability(
                                        remoteWs.deviceId,
                                        io.github.sadami3066.sora.remote.RemoteBotAdminClient.CAP_BOT_MANAGE,
                                    )
                                ) {
                                    { messageId ->
                                        chatViewModel.rewindRemoteToUserMessage(
                                            messageId = messageId,
                                            remoteRewind = { beforeTurnIdx ->
                                                graph.remoteBotAdminClient.rewind(
                                                    remoteWs.deviceId,
                                                    remoteWs.botId,
                                                    beforeTurnIdx,
                                                ) is io.github.sadami3066.sora.remote.RemoteAdminResult.Ok
                                            },
                                        ) { ok ->
                                            Toast.makeText(
                                                context,
                                                if (ok) R.string.chat_rewind_done else R.string.chat_rewind_failed,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                } else {
                                    null
                                },
                                onOpenArchives = { navigator.push(AppDestination.BotArchives(state.currentWorkspaceId)) },
                                onArchiveAndReset = {
                                    activeWorkspace?.let {
                                        overlays.remoteOpSubmitting = false
                                        overlays.remoteOpError = null
                                        overlays.botResetTarget = it
                                    }
                                },
                                onCloseArchive = chatViewModel::closeArchive,
                                onResumeInterruptedRun = if (remoteWs == null) {
                                    chatViewModel::resumeInterruptedCurrentSession
                                } else {
                                    null
                                },
                                onDismissInterruptedRun = if (remoteWs == null) {
                                    chatViewModel::dismissInterruptedCurrentSession
                                } else {
                                    null
                                },
                            ),
                            overlay = ChatScreenOverlay(
                                reminderCount = reminderCount,
                                reloading = effectiveState.reloading,
                                compacting = frozenState.compacting,
                                commandItems = commandItems,
                                goal = activeGoal,
                                jobCount = runningJobCount,
                                modelsOpen = modelsOpen,
                                pendingQuestions = activeQuestions,
                                foreignQuestion = foreignQuestion,
                                memoryExcluded = false,
                                memoryToggleVisible = false,
                            ),
                    scrollAnchorFor = chatViewModel::scrollAnchorFor,
                    processDetail = uiPreferences.processDetail,
                    chatFontScale = uiPreferences.chatFontScale,
                    voiceLanguage = appLanguage,
                )
            }
            AnimatedScreenHost(
                navigator = navigator,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = if (motionEnabled) drawerController.progress.coerceIn(0f, 1f) else 0f
                        val scale = 1f - 0.035f * p
                        scaleX = scale
                        scaleY = scale
                        if (p > 0.001f) {
                            clip = true
                            shape = drawerParallaxShape
                        } else {
                            clip = false
                        }
                    }
                    .drawerOpenSwipeGesture(
                        enabled = canSwipeOpenDrawer,
                        controller = drawerController,
                    ),
                predictiveBackEnabled = !drawerOpen,
                base = { baseFrozen ->
                    if (mountedIsSora) {
                        val effectiveCompactionPercent = normalizeCompactionTriggerPercent(uiPreferences.compactionTriggerPercent)
                        SuperChatScreen(
                            viewModel = superChatViewModel,
                            attachmentStore = graph.attachmentStore,
                            superDir = superDir,
                            attachmentRoot = superRouterWorkspace,
                            configuredProviders = configuredProviderList,
                            nickname = nickname,
                            processDetail = uiPreferences.processDetail,
                            chatFontScale = uiPreferences.chatFontScale,
                            voiceLanguage = appLanguage,
                            onOpenDrawer = { drawerOpen = true },
                            onOpenTeam = { navigator.push(AppDestination.SuperTeam) },
                            onOpenSettings = { navigator.push(AppDestination.SuperSettings) },
                            onOpenBot = ::openDispatchedBot,
                            onManageProviders = ::openProviders,
                            onOpenMiniapp = { id -> navigator.push(AppDestination.MiniappDetail(id)) },
                            onOpenPluginPage = { pluginId, pageId ->
                                navigator.push(AppDestination.PluginPage(pluginId, pageId))
                            },
                            compactionTriggerPercent = effectiveCompactionPercent,
                        )
                    } else if (mountedGroupId != null) {
                        val selfDevId = graph.relayLive.currentAccount()?.deviceId?.takeIf { it.isNotBlank() }
                            ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
                        val localDevName = graph.relayLive.currentAccount()?.deviceName?.takeIf { it.isNotBlank() }
                            ?: android.os.Build.MODEL.orEmpty()
                        val currentGroup = groups.firstOrNull { it.id == mountedGroupId }
                        val openGroupFile: (String) -> Unit = { raw ->
                            scope.launch {
                                val roots = buildList {
                                    val wd = currentGroup?.workingDir
                                    if (wd != null && (wd.deviceId == selfDevId || wd.deviceId == "local")) {
                                        val dir = File(wd.path)
                                        if (dir.isDirectory) add(dir)
                                    }
                                    add(File(context.filesDir, "group-artifacts/$mountedGroupId"))
                                    add(attachmentRoot)
                                }.distinctBy { it.absolutePath }
                                var matchedRoot: File? = null
                                var resolved: io.github.sadami3066.sora.data.AttachmentRef? = null
                                for (root in roots) {
                                    val candidate = graph.attachmentStore.resolve(raw, root)
                                    if (candidate != null) {
                                        matchedRoot = root
                                        resolved = candidate
                                        break
                                    }
                                }
                                if (resolved == null || matchedRoot == null) {
                                    Toast.makeText(context, attachmentMissingMessage, Toast.LENGTH_SHORT).show()
                                } else {
                                    overlays.previewRoot = matchedRoot
                                    overlays.previewAttachment = resolved
                                }
                            }
                        }
                        GroupChatScreen(
                            group = currentGroup,
                            coordinator = groupCoordinator,
                            workspaces = state.workspaces,
                            selfDeviceId = selfDevId,
                            localDeviceName = localDevName,
                            relayState = relayState,
                            remoteTransport = graph.remoteTransport,
                            remoteArtifactClient = graph.remoteArtifactClient,
                            remoteFileClient = graph.remoteFileClient,
                            attachmentStore = graph.attachmentStore,
                            remoteDevices = remoteDevices,
                            voiceLanguage = appLanguage,
                            pendingShare = pendingGroupShare,
                            onPendingShareConsumed = { pendingGroupShare = null },
                            onOpenMemberBot = ::openBotFromGroup,
                            onOpenWorkingDir = { devId, path ->
                                val activeGroup = currentGroup
                                val isRemote = devId.isNotBlank() && devId != selfDevId && devId != "local"
                                if (isRemote && activeGroup != null) {
                                    val devName = remoteDevices.firstOrNull { it.deviceId == devId }?.name ?: devId
                                    navigator.push(
                                        AppDestination.RemoteFiles(
                                            deviceId = devId,
                                            deviceName = devName,
                                            botId = "group:${activeGroup.id}",
                                            botName = activeGroup.name,
                                        ),
                                    )
                                } else {
                                    navigator.push(
                                        AppDestination.Files(
                                            rootPath = path,
                                            title = activeGroup?.name,
                                        ),
                                    )
                                }
                            },
                            onOpenSettings = { gid -> navigator.push(AppDestination.GroupSettings(gid)) },
                            onOpenFile = openGroupFile,
                            onOpenDrawer = { drawerOpen = true },
                        )
                    } else {
                        RenderBotChat(frozen = baseFrozen, onBack = null)
                    }
                },
            ) { destination ->
                val selfDeviceIdNow = graph.relayLive.currentAccount()?.deviceId?.takeIf { it.isNotBlank() }
                    ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
                val localDeviceNameNow = graph.relayLive.currentAccount()?.deviceName?.takeIf { it.isNotBlank() }
                    ?: android.os.Build.MODEL.orEmpty()
                if (destination is AppDestination.GroupMemberChat) {
                    LaunchedEffect(destination.botId) {
                        if (state.currentWorkspaceId != destination.botId) {
                            chatViewModel.closeArchive()
                            chatViewModel.selectBot(destination.botId)
                        }
                    }
                    RenderBotChat(frozen = false, onBack = ::back)
                } else {
                    AppRouteContent(
                        destination = destination,
                        host = AppRouteHost(
                            navigator = navigator,
                            dependencies = graph,
                            scope = scope,
                            chatViewModel = chatViewModel,
                            chat = ChatRouteData(
                                conversationId = state.conversationId,
                                currentWorkspaceId = state.currentWorkspaceId,
                                workspaces = state.workspaces,
                            ),
                            ui = ShellRouteUi(
                                themeLabel = themeState.label,
                                fontStyle = DdFonts.style,
                                onFontStyleChange = onFontStyleChange,
                                nickname = nickname,
                                avatar = avatarBitmap,
                                providerName = defaultProvider?.name,
                                modelLabel = defaultModelLabel,
                                modelConfig = defaultModelConfig,
                                configuredProviderIds = configuredProviders,
                                processDetail = uiPreferences.processDetail,
                                chatFontScale = uiPreferences.chatFontScale,
                                voiceLanguage = appLanguage,
                                isSoraActive = isSoraActive,
                                compactionTriggerPercent = normalizeCompactionTriggerPercent(uiPreferences.compactionTriggerPercent),
                                conversationStrings = shellConversationStrings,
                            ),
                            onOpenChat = ::openChat,
                            onSelectSora = ::selectSora,
                            onSelectBot = { botId -> selectBot(botId) },
                            onOpenMiniappCreate = ::openMiniappCreate,
                            onOpenFile = openWorkspaceFile,
                            onOpenAssistantSettings = { navigator.push(AppDestination.AndroidSettings) },
                            pluginImportUri = pluginImportUri,
                            onPluginImportHandled = { pluginImportUri = null },
                            onSelectGroup = ::selectGroup,
                            onOpenBotFromGroup = ::openBotFromGroup,
                            selfDeviceId = selfDeviceIdNow,
                            localDeviceName = localDeviceNameNow,
                        ),
                    )
                }
            }

            val selfDeviceIdDrawer = graph.relayLive.currentAccount()?.deviceId?.takeIf { it.isNotBlank() }
                ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
            val drawerActiveGroupId = activeGroupId
                ?: (navigator.current as? AppDestination.GroupSettings)?.groupId
                ?: (navigator.current as? AppDestination.GroupChat)?.groupId
            val drawerState = ShellDrawerState(
                open = drawerOpen,
                workspaces = state.workspaces,
                activeWorkspaceId = state.currentWorkspaceId,
                isSoraActive = isSoraActive,
                superBusy = superUiState.thread.busy,
                activeDispatches = activeDispatches,
                superBlueprints = superBlueprints,
                pinnedWorkspaceIds = uiPreferences.pinnedWorkspaceIds,
                busyBotIds = busyBotIds,
                timerBotIds = timerBotIds,
                jobBotIds = jobBotIds,
                userName = nickname,
                avatar = avatarBitmap,
                hasUpdate = updateUi.hasUpdate,
                relayOnline = relayState == RelayLiveState.Online,
                remoteBotManageWorkspaceIds = remoteBotManageWorkspaceIds,
                remoteFilesWorkspaceIds = remoteFilesWorkspaceIds,
                remoteControlsWorkspaceIds = remoteControlsWorkspaceIds,
                remoteCapabilitiesWorkspaceIds = remoteCapabilitiesWorkspaceIds,
                canCreateRemoteBotDeviceIds = remoteTargetsAvailable,
                localDeviceName = graph.relayLive.currentAccount()?.deviceName?.takeIf { it.isNotBlank() }
                    ?: android.os.Build.MODEL.orEmpty(),
                userSubtitle = if (state.providerId in configuredProviders) state.modelLabel else "",
                groups = groups,
                activeGroupId = drawerActiveGroupId,
                busyGroupIds = busyGroupIds,
                questionGroupIds = questionGroupIds,
                unreadGroupIds = unreadGroupIds,
                selfDeviceId = selfDeviceIdDrawer,
            )
            val drawerActions = ShellDrawerActions(
                onNavigate = { destination -> drawerOpen = false; navigator.push(destination) },
                onDismiss = { drawerOpen = false },
                onOpen = { drawerOpen = true },
                onSelectSora = ::selectSora,
                onOpenSuperTeam = {
                    drawerOpen = false
                    navigator.push(AppDestination.SuperTeam)
                },
                onOpenDispatchedBot = ::openDispatchedBot,
                onSelectBot = { botId -> selectBot(botId) },
                onSelectGroup = ::selectGroup,
                onCreateGroup = {
                    drawerOpen = false
                    navigator.push(AppDestination.GroupCreate)
                },
                onGroupSettings = { groupId ->
                    drawerOpen = false
                    navigator.push(AppDestination.GroupSettings(groupId))
                },
                onResetBot = { id ->
                    drawerOpen = false
                    overlays.remoteOpSubmitting = false
                    overlays.remoteOpError = null
                    overlays.botResetTarget = state.workspaces.firstOrNull { it.id == id }
                },
                onCreateWorkspace = {
                    drawerOpen = false
                    navigator.push(AppDestination.BotCreate())
                },
                onCreateWorkspaceForDevice = { deviceId ->
                    drawerOpen = false
                    navigator.push(AppDestination.BotCreate(deviceId))
                },
                onToggleWorkspacePinned = { id ->
                    val pinned = id in uiPreferences.pinnedWorkspaceIds
                    scope.launch { graph.appPreferences.setWorkspacePinned(id, !pinned) }
                },
                onWorkspaceSettings = { id ->
                    drawerOpen = false
                    navigator.push(AppDestination.WorkspaceSettings(id))
                },
                onRenameWorkspace = { id -> drawerOpen = false; overlays.workspaceRenameId = id },
                onDeleteWorkspace = { id ->
                    drawerOpen = false
                    overlays.remoteOpSubmitting = false
                    overlays.remoteOpError = null
                    state.workspaces.firstOrNull { it.id == id }?.let {
                        overlays.workspaceDeleteTarget = it
                    }
                },
                onOpenRemoteFiles = { workspace ->
                    drawerOpen = false
                    val remote = workspace.remote
                    if (remote != null) {
                        navigator.push(
                            AppDestination.RemoteFiles(
                                deviceId = remote.deviceId,
                                deviceName = remote.deviceName,
                                botId = remote.botId,
                                botName = remote.botName,
                            ),
                        )
                    } else {
                        scope.launch {
                            val effectiveDir = withContext(Dispatchers.IO) {
                                groupCoordinator?.resolveWorkingDirForLocalBot(
                                    workspace.id,
                                    workspace.defaultWorkingDir(),
                                ) ?: workspace.defaultWorkingDir()
                            }
                            navigator.push(
                                AppDestination.Files(
                                    rootPath = effectiveDir,
                                    title = workspace.name,
                                ),
                            )
                        }
                    }
                },
                onSettings = ::openSettings,
            )
            AppOverlays(
                graph = graph,
                chatViewModel = chatViewModel,
                state = state,
                activeJobs = activeJobs,
                attachmentRoot = attachmentRoot,
                drawer = drawerState,
                drawerActions = drawerActions,
                overlays = overlays,
                drawerController = drawerController,
                compactionTriggerPercent = normalizeCompactionTriggerPercent(uiPreferences.compactionTriggerPercent),
            )
        }
    }
}

private const val MINIAPP_SKILL_COMMAND = "/skill:miniapp "
