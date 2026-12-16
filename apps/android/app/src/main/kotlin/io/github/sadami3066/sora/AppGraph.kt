package io.github.sadami3066.sora

import android.content.Context
import io.github.sadami3066.sora.sdk.ai.auth.oauth.OAuthRuntime
import io.github.sadami3066.sora.conversation.ConversationState
import io.github.sadami3066.sora.core.AppDependencies
import io.github.sadami3066.sora.runtime.MemoryAccessScope
import io.github.sadami3066.sora.runtime.memory.MemoryAgentService
import io.github.sadami3066.sora.runtime.memory.MemoryPreferencesStore
import io.github.sadami3066.sora.runtime.memory.MemoryStore
import io.github.sadami3066.sora.conversation.ConversationStore
import io.github.sadami3066.sora.conversation.nextMessageId
import io.github.sadami3066.sora.data.AppLanguage
import io.github.sadami3066.sora.data.AppPreferences
import io.github.sadami3066.sora.data.BundledSkills
import io.github.sadami3066.sora.data.CustomProviderStore
import io.github.sadami3066.sora.data.AttachmentStore
import io.github.sadami3066.sora.data.AgentDocStore
import io.github.sadami3066.sora.data.DevPackageManager
import io.github.sadami3066.sora.data.HostFiles
import io.github.sadami3066.sora.data.LanguagePreferences
import io.github.sadami3066.sora.data.LinuxSettingsStore
import io.github.sadami3066.sora.data.StorageMountStore
import io.github.sadami3066.sora.data.crash.CrashLogStore
import io.github.sadami3066.sora.data.WorkspaceToolPolicyStore
import io.github.sadami3066.sora.data.LocalizedContext
import io.github.sadami3066.sora.data.OverlayEntryPreferences
import io.github.sadami3066.sora.data.PersonalizationStore
import io.github.sadami3066.sora.data.ShareStaging
import io.github.sadami3066.sora.data.SkillRepository
import io.github.sadami3066.sora.data.ThemePreferences
import io.github.sadami3066.sora.data.VoicePreferences
import io.github.sadami3066.sora.data.update.AndroidUpdateInstaller
import io.github.sadami3066.sora.data.update.DataStoreUpdateStore
import io.github.sadami3066.sora.data.update.UpdateManager
import io.github.sadami3066.sora.floating.FloatingWindowCaptureGate
import io.github.sadami3066.sora.graph.DataGraph
import io.github.sadami3066.sora.graph.DataGraphDeps
import io.github.sadami3066.sora.graph.PlatformGraph
import io.github.sadami3066.sora.graph.PlatformGraphDeps
import io.github.sadami3066.sora.graph.PluginGraph
import io.github.sadami3066.sora.graph.PluginGraphDeps
import io.github.sadami3066.sora.market.MarketRepository
import io.github.sadami3066.sora.market.MarketRepositoryImpl
import io.github.sadami3066.sora.graph.RuntimeGraph
import io.github.sadami3066.sora.graph.RuntimeGraphDeps
import io.github.sadami3066.sora.graph.ServiceGraph
import io.github.sadami3066.sora.graph.ServiceGraphDeps
import io.github.sadami3066.sora.plugin.manager.PluginHostManager
import io.github.sadami3066.sora.host.AndroidHostAccessController
import io.github.sadami3066.sora.runtime.AgentRuntimeHost
import io.github.sadami3066.sora.runtime.GroupStore
import io.github.sadami3066.sora.runtime.ProjectGroup
import io.github.sadami3066.sora.remote.GroupBotTarget
import io.github.sadami3066.sora.remote.GroupCoordinator
import io.github.sadami3066.sora.runtime.host.HostAccess
import io.github.sadami3066.sora.runtime.host.HostEnvironmentProvider
import io.github.sadami3066.sora.runtime.host.systemShellTier
import io.github.sadami3066.sora.runtime.AssistantMessage
import io.github.sadami3066.sora.runtime.AssistantRole
import io.github.sadami3066.sora.runtime.SoraOAuthCallbackServerFactory
import io.github.sadami3066.sora.runtime.GoalService
import io.github.sadami3066.sora.runtime.JobRegistry
import io.github.sadami3066.sora.runtime.MessageStatus
import io.github.sadami3066.sora.runtime.ModelSettings
import io.github.sadami3066.sora.runtime.ProviderCatalog
import io.github.sadami3066.sora.runtime.ProviderDirectory
import io.github.sadami3066.sora.runtime.ProviderOAuthService
import io.github.sadami3066.sora.runtime.QuestionCenter
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotCapabilitiesSummary
import io.github.sadami3066.sora.runtime.McpConfigStore
import io.github.sadami3066.sora.runtime.McpOAuthService
import io.github.sadami3066.sora.runtime.McpServerProbe
import io.github.sadami3066.sora.runtime.SdkCredentialStore
import io.github.sadami3066.sora.runtime.SkillCatalog
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.TimerService
import io.github.sadami3066.sora.runtime.TurnNotice
import io.github.sadami3066.sora.runtime.MiniappAgentService
import io.github.sadami3066.sora.runtime.MiniappStore
import io.github.sadami3066.sora.service.Diagnostics
import io.github.sadami3066.sora.service.NotificationCenter
import io.github.sadami3066.sora.service.ProcessRuntime
import io.github.sadami3066.sora.service.ProcessState
import io.github.sadami3066.sora.shell.LinuxEnvironment
import io.github.sadami3066.sora.shell.RootfsBootstrap
import io.github.sadami3066.sora.shell.shouldAutoInstallLinux
import io.github.sadami3066.sora.theme.ThemeCatalog
import io.github.sadami3066.sora.theme.ThemeController
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AppGraph(context: Context) : AppDependencies {
    private val appContext = context.applicationContext
    val uiContext: Context = LocalizedContext(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val appScope: CoroutineScope get() = scope
    val activeSessionId = MutableStateFlow<String?>(null)
    private val prepareMutex = Mutex()
    @Volatile
    private var questionRecoveryLoaded = false

    private val dataGraph by lazy {
        DataGraph(
            DataGraphDeps(
                appContext = appContext,
                uiContext = uiContext,
                scope = scope,
                hostEnvironmentProvider = { platformGraph.hostEnvironmentProvider },
                stagingRoot = File(appContext.cacheDir, "handoff").apply { mkdirs() },
            ),
        )
    }
    private val platformGraph by lazy { PlatformGraph(platformGraphDeps()) }
    private val runtimeGraph by lazy { RuntimeGraph(runtimeGraphDeps()) }
    private val serviceGraph by lazy { ServiceGraph(serviceGraphDeps()) }

    override val homeDir: File get() = dataGraph.homeDir
    val botsDir: File get() = dataGraph.botsDir
    override val agentDir: File get() = dataGraph.agentDir

    fun linuxBinds(): () -> List<Pair<File, String>> = platformGraph.linuxBinds()

    override val crashLogs: CrashLogStore = CrashLogStore(File(appContext.filesDir, "crash"))

    override val attachmentStore: AttachmentStore get() = dataGraph.attachmentStore
    override val hostFiles: HostFiles get() = dataGraph.hostFiles
    val themePreferences: ThemePreferences get() = dataGraph.themePreferences
    override val appPreferences: AppPreferences get() = dataGraph.appPreferences
    override val voicePreferences: VoicePreferences get() = dataGraph.voicePreferences
    override val overlayEntryPreferences: OverlayEntryPreferences get() = dataGraph.overlayEntryPreferences
    override val shareStaging: ShareStaging get() = dataGraph.shareStaging
    override val personalizationStore: PersonalizationStore get() = dataGraph.personalizationStore
    val fontPreferences get() = dataGraph.fontPreferences
    override val modelConfigStore: ModelSettings get() = dataGraph.modelConfigStore
    override val linuxSettings: LinuxSettingsStore get() = dataGraph.linuxSettings

    override val storageMounts: StorageMountStore get() = dataGraph.storageMountStore
    override val workspaceToolPolicies: WorkspaceToolPolicyStore get() = dataGraph.workspaceToolPolicies
    override val credentials: SdkCredentialStore get() = dataGraph.credentials
    override val providerCatalog: ProviderDirectory get() = dataGraph.providerCatalog
    override val customProviderStore: CustomProviderStore get() = dataGraph.customProviderStore

    override fun configuredProviderIds(): Set<String> =
        credentials.authKinds.value.keys + customProviderStore.entries.value.map { it.id }

    override suspend fun reloadCustomProviders() {
        dataGraph.reloadCustomProviders()
        reconcileModelSelection()
        val customProviders = dataGraph.providerCatalog.customSdkProviders()
        host.syncCustomProviders(customProviders)
        runtimeGraph.syncCustomProviders(customProviders)
    }
    override val providerOAuthService: ProviderOAuthService get() = dataGraph.providerOAuthService
    override val mcpConfigStore: McpConfigStore get() = dataGraph.mcpConfigStore
    override val mcpServerProbe: McpServerProbe get() = dataGraph.mcpServerProbe
    override val mcpOAuthService: McpOAuthService get() = dataGraph.mcpOAuthService
    override val skillRepository: SkillRepository get() = dataGraph.skillRepository
    override val agentDocStore: AgentDocStore get() = dataGraph.agentDocStore
    override val webSearchSettings: io.github.sadami3066.sora.data.WebSearchSettingsStore get() = dataGraph.webSearchSettings
    override val miniappStore: MiniappStore get() = dataGraph.miniappStore
    override val skillCatalog: SkillCatalog get() = dataGraph.skillCatalog
    override val questionCenter: QuestionCenter get() = dataGraph.questionCenter
    override val goalService: GoalService get() = dataGraph.goalService
    override val floatingWindowCaptureGate: FloatingWindowCaptureGate get() = platformGraph.floatingWindowCaptureGate
    override val mainScreenCaptureService: io.github.sadami3066.sora.screen.MainScreenCaptureService
        get() = platformGraph.mainScreenCaptureService
    override val relayController: io.github.sadami3066.sora.data.relay.RelayController get() = dataGraph.relayController

    private val remoteBots = MutableStateFlow<List<io.github.sadami3066.sora.data.relay.RemoteBot>>(emptyList())
    private val remoteHydrateLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private val cachedRelayDeviceId = java.util.concurrent.atomic.AtomicReference<String?>(null)
    @Volatile
    private var cachedLocalBots: List<io.github.sadami3066.sora.runtime.RuntimeWorkspace> = emptyList()
    private val profileAvatarStore by lazy { io.github.sadami3066.sora.data.ProfileAvatarStore(appContext) }

    private fun currentSelfDeviceId(): String =
        (if (relayLiveLazy.isInitialized()) relayLive.currentAccount()?.deviceId else null)
            ?.takeIf { it.isNotBlank() }
            ?: cachedRelayDeviceId.get()?.takeIf { it.isNotBlank() }
            ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID

    private val groupStore by lazy { GroupStore(File(agentDir, "groups")) }

    private val groupCoordinatorLazy: Lazy<GroupCoordinator> = lazy {
        GroupCoordinator(
            scope = scope,
            groupStore = groupStore,
            runtimeHost = host,
            questionCenter = dataGraph.questionCenter,
            botsProvider = {
                val selfId = currentSelfDeviceId()
                val selfName = localDeviceDisplayName()
                val localWorkspaces = cachedLocalBots.ifEmpty {
                    listOf(
                        io.github.sadami3066.sora.runtime.RuntimeWorkspace(
                            id = AgentRuntimeHost.HOME_ID,
                            name = "Sora",
                            cwd = homeDir.absolutePath,
                            isHome = true,
                        ),
                    )
                }
                val local = localWorkspaces.map { ws ->
                    GroupBotTarget(
                        botRef = SuperRuntime.canonicalBotRef(selfId, ws.id),
                        botId = ws.id,
                        botName = ws.name,
                        botAvatar = io.github.sadami3066.sora.data.relay.AvatarCodec.normalizeToDataUrl(ws.avatar),
                        deviceId = selfId,
                        deviceName = selfName,
                        isLocal = true,
                        isHome = ws.isHome,
                        online = true,
                        cwd = ws.defaultWorkingDir(),
                    )
                }
                val remote = remoteBots.value.map { rb ->
                    GroupBotTarget(
                        botRef = SuperRuntime.canonicalBotRef(rb.deviceId, rb.botId),
                        botId = rb.botId,
                        botName = rb.botName,
                        botAvatar = io.github.sadami3066.sora.data.relay.AvatarCodec.normalizeToDataUrl(rb.avatar),
                        deviceId = rb.deviceId,
                        deviceName = rb.deviceName,
                        isLocal = false,
                        isHome = rb.botId == AgentRuntimeHost.HOME_ID,
                        online = rb.online,
                        cwd = io.github.sadami3066.sora.data.relay.RemoteWorkspaces.directory(remoteWorkspaceRoot, rb).absolutePath,
                    )
                }
                local + remote
            },
            selfDeviceIdProvider = ::currentSelfDeviceId,
            selfDeviceNameProvider = ::localDeviceDisplayName,
            relayGateway = relayLive,
            remoteTransport = remoteTransport,
            remoteFileClient = remoteFileClient,
            registerPresentedArtifact = { botId, path, mime, name, cwd ->
                if (relayLiveLazy.isInitialized()) {
                    relayLive.registerPresentedFile(botId, path, mime, name, cwd)
                } else {
                    null
                }
            },
            deviceNameProvider = { devId ->
                if (devId == currentSelfDeviceId()) {
                    localDeviceDisplayName().takeIf { it.isNotBlank() }
                } else {
                    remoteBots.value.firstOrNull { it.deviceId == devId }?.deviceName?.takeIf { it.isNotBlank() }
                        ?: relayLive.devices.value.firstOrNull { it.deviceId == devId }?.name?.takeIf { it.isNotBlank() }
                }
            },
            onDeleteGroupTimers = { groupId ->
                runCatching { serviceGraph.timerService.deleteByTarget(SuperRuntime.groupTimerTarget(groupId)) }
            },
            onPruneGroupTimerMembers = { groupId, remainingRefs ->
                runCatching { serviceGraph.timerService.pruneGroupMemberRefs(groupId, remainingRefs) }
            },
        )
    }

    override val groupCoordinator: GroupCoordinator by groupCoordinatorLazy

    private val groupSuperGateway by lazy {
        io.github.sadami3066.sora.remote.GroupCoordinatorSuperGateway(
            coordinatorProvider = { groupCoordinator },
            coordinatorInitialized = { groupCoordinatorLazy.isInitialized() },
            selfDeviceIdProvider = ::currentSelfDeviceId,
            blueprintsProvider = {
                if (unifiedSuperRuntimeLazy.isInitialized()) unifiedSuperRuntime.blueprints.value
                else emptyList()
            },
            attachmentRootProvider = { File(appContext.filesDir, "group-artifacts") },
            artifactResolver = { ref ->
                if (unifiedSuperRuntimeLazy.isInitialized()) unifiedSuperRuntime.resolveArtifactFile(ref)
                else null
            },
            imageNormalizer = { file ->
                val normalized = io.github.sadami3066.sora.data.ImageNormalizer.normalize(
                    file,
                    io.github.sadami3066.sora.data.guessMime(file.name),
                ) ?: return@GroupCoordinatorSuperGateway null
                io.github.sadami3066.sora.runtime.GroupMessageImage(
                    data = normalized.data,
                    mimeType = normalized.mimeType,
                    name = file.name,
                )
            },
        )
    }

    override val relayMemorySync: io.github.sadami3066.sora.data.relay.RelayMemorySync by lazy {
        val client = io.github.sadami3066.sora.data.relay.RelayMemoryClient(
            tokenProvider = dataGraph.relayStore::token,
        )
        io.github.sadami3066.sora.data.relay.RelayMemorySync(
            scope = scope,
            accounts = dataGraph.relayStore,
            memory = memory,
            client = client,
            relayCapabilities = { relayLive.relayCapabilities.value.toSet() },
            onConsolidationTrigger = { memoryAgent.launchConsolidationIfDue() },
        )
    }

    private val relayLiveLazy: Lazy<io.github.sadami3066.sora.data.relay.RelayLive> = lazy {
        io.github.sadami3066.sora.data.relay.RelayLive(
            scope = scope,
            accounts = dataGraph.relayStore,
            host = host,
            appVersion = BuildConfig.VERSION_NAME,
            osTag = "android",
            questionCenter = dataGraph.questionCenter,
            avatarStorageDir = File(appContext.filesDir, "bot-avatars"),
            providerCatalog = { dataGraph.providerCatalog },
            configuredProviderIds = ::configuredProviderIds,
            agentDocStore = { dataGraph.agentDocStore },
            workspaceToolPolicies = { dataGraph.workspaceToolPolicies },
            installedCapabilities = { _ ->
                val installedSkills = dataGraph.skillRepository.list().getOrNull().orEmpty().sortedBy { it.name }
                val skills = installedSkills.map { it.name }
                val skillItems = installedSkills.map {
                    io.github.sadami3066.sora.data.relay.RemoteSkillSummary(
                        name = it.name,
                        description = it.description,
                    )
                }
                val plugins = pluginManager.state.value.plugins
                    .filter { it.enabled }
                    .map {
                        io.github.sadami3066.sora.data.relay.RemoteCapabilityPluginInfo(
                            id = it.id,
                            name = it.name.ifBlank { it.id },
                        )
                    }
                val mcpServers = runCatching { dataGraph.mcpConfigStore.load().servers.keys.sorted() }
                    .getOrDefault(emptyList())
                val screenReady = hostAccess.state.value.effective.let { it == HostAccess.ADB || it == HostAccess.ROOT }
                val currentHostEnv = platformGraph.hostEnvironmentProvider.current()
                io.github.sadami3066.sora.data.relay.RemoteCapabilitiesInventory(
                    skills = skills,
                    skillItems = skillItems,
                    plugins = plugins,
                    mcpServers = mcpServers,
                    screenToolsSupported = true,
                    screenToolsReady = screenReady,
                    miniappToolsSupported = true,
                    browserToolsSupported = false,
                    browserToolsReady = false,
                    availableBaseTools = io.github.sadami3066.sora.runtime.BaseToolCatalog.availableFor(
                        platform = io.github.sadami3066.sora.runtime.BaseToolPlatform.ANDROID,
                    ),
                    systemShell = currentHostEnv.systemShellTier(),
                )
            },
            slashCommands = { cwd ->
                val resolvedCwd = cwd.ifBlank { dataGraph.homeDir.absolutePath }
                val enabledSkills = enabledSkillNamesForCwd(resolvedCwd)
                val skills = runCatching { dataGraph.skillCatalog.list(resolvedCwd) }
                    .getOrDefault(emptyList())
                    .filter { it.name in enabledSkills }
                buildList {
                    add(io.github.sadami3066.sora.data.relay.RemoteCommandSpec("compact", "Compact conversation", "builtin"))
                    for (skill in skills) {
                        add(
                            io.github.sadami3066.sora.data.relay.RemoteCommandSpec(
                                name = "skill:${skill.name}",
                                description = skill.description,
                                source = "skill",
                            ),
                        )
                    }
                }
            },
            expandSkillPrompt = ::expandRemotePromptSkills,
            onRemoteMemoryChanged = { version -> relayMemorySync.onRemoteVersionHint(version) },
            timerService = { serviceGraph.timerService },
            resolveWorkingDir = { ws ->
                groupCoordinator.resolveWorkingDirForLocalBot(ws.id, ws.defaultWorkingDir())
            },
            resolveGroupWorkingDir = { groupId ->
                groupCoordinator.resolveWorkingDirForGroup(groupId)
            },
            onGroupTurnDispatched = { sessionId, botId, groupId, groupMessageId, queued ->
                groupCoordinator.onGroupTurnDispatched(
                    sessionId = sessionId,
                    botId = botId,
                    groupId = groupId,
                    groupMessageId = groupMessageId,
                    queued = queued,
                )
            },
            onGroupRemotePrompt = { botId, groupId, groupMessageId, text, images, attempt, mode ->
                groupCoordinator.handleIncomingRemoteGroupTurn(
                    botId = botId,
                    groupId = groupId,
                    groupMessageId = groupMessageId,
                    text = text,
                    images = images,
                    attempt = attempt,
                    mode = mode,
                )
            },
            onGroupRemoteStop = { groupId, botId, messageId, cancelQueued ->
                groupCoordinator.handleIncomingRemoteGroupStop(
                    groupId = groupId,
                    botId = botId,
                    messageId = messageId,
                    cancelQueued = cancelQueued,
                )
            },
            onGroupRemoteQueueCancel = { groupId, groupMessageId, botId, attempt ->
                groupCoordinator.handleIncomingRemoteGroupQueueCancel(
                    groupId = groupId,
                    groupMessageId = groupMessageId,
                    botId = botId,
                    attempt = attempt,
                )
            },
            onGroupRemoteQueuePromote = { groupId, groupMessageId, botId, attempt ->
                groupCoordinator.handleIncomingRemoteGroupQueuePromote(
                    groupId = groupId,
                    groupMessageId = groupMessageId,
                    botId = botId,
                    attempt = attempt,
                )
            },
            deviceFileHandler = localDeviceFileSystem,
            artifactFileAccessor = object : io.github.sadami3066.sora.data.relay.ArtifactFileAccessor {
                override fun canonicalPath(file: File): String? =
                    dataGraph.hostFiles.canonical(file)?.path ?: runCatching { file.canonicalFile.path }.getOrNull()

                override fun stat(file: File): io.github.sadami3066.sora.data.relay.ArtifactFileStat? {
                    val meta = dataGraph.hostFiles.metadata(file) ?: return null
                    if (!meta.isRegularFile) return null
                    return io.github.sadami3066.sora.data.relay.ArtifactFileStat(
                        isRegularFile = true,
                        size = meta.size ?: 0L,
                        lastModified = meta.lastModifiedAtMillis ?: file.lastModified(),
                    )
                }

                    override fun readRange(file: File, offset: Long, length: Int): ByteArray? =
                    dataGraph.hostFiles.readRange(file, offset, length)
            },
            allowedPresentedRoots = {
                if (groupCoordinatorLazy.isInitialized()) {
                    val selfId = currentSelfDeviceId()
                    groupCoordinator.groups.value.mapNotNull { g ->
                        g.workingDir?.takeIf {
                            it.deviceId == selfId || it.deviceId == SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
                        }?.path
                    }
                } else {
                    emptyList()
                }
            },
            onBotDeleted = { botId, _ ->
                val selfId = currentSelfDeviceId()
                val canonicalRef = SuperRuntime.canonicalBotRef(selfId, botId)
                if (runtimeGraph.isBotDispatchTrackerInitialized) {
                    runCatching { runtimeGraph.botDispatchTracker.setBotEnabled(canonicalRef, false, selfId) }
                }
                runCatching { groupCoordinator.removeBotReferences(canonicalRef) }
                if (unifiedSuperRuntimeLazy.isInitialized() || runtimeGraph.isSuperRuntimeInitialized) {
                    runCatching { superRuntime.refreshBlueprints() }
                }
            },
        ).also { live ->
            scope.launch {
                live.remoteBots.collect { bots ->
                    remoteBots.value = bots
                    runCatching { superRuntime.refreshBlueprints() }
                }
            }
            scope.launch {
                var seededProfileAccountId: String? = null
                live.state.collect { st ->
                    if (st == io.github.sadami3066.sora.data.relay.RelayLiveState.Online) {
                        val accId = live.currentAccount()?.accountId
                        if (accId != null && accId != seededProfileAccountId && live.userProfile.value == null) {
                            seededProfileAccountId = accId
                            val local = runCatching { dataGraph.personalizationStore.read() }.getOrNull()
                            val avatarDataUrl = runCatching { profileAvatarStore.toDataUrl() }.getOrNull()
                            val nickname = local?.nickname?.trim().orEmpty()
                            if (nickname.isNotEmpty() || avatarDataUrl != null) {
                                val ts = local?.profileUpdatedAt?.takeIf { it > 0L } ?: System.currentTimeMillis()
                                if (local?.profileUpdatedAt == 0L) {
                                    runCatching { dataGraph.personalizationStore.touchProfileUpdatedAt(ts) }
                                }
                                runCatching {
                                    live.updateUserProfile(
                                        nickname = nickname,
                                        avatarDataUrl = avatarDataUrl,
                                        clearAvatar = false,
                                        updatedAt = ts,
                                    )
                                }
                            }
                        }
                    } else if (st == io.github.sadami3066.sora.data.relay.RelayLiveState.Disabled) {
                        seededProfileAccountId = null
                    }
                }
            }
            scope.launch {
                live.userProfile.collect { profile ->
                    if (profile == null) return@collect
                    val localUpdatedAt = runCatching { dataGraph.personalizationStore.readProfileUpdatedAt() }
                        .getOrDefault(0L)
                    if (profile.updatedAt > localUpdatedAt) {
                        runCatching {
                            dataGraph.personalizationStore.saveProfileSync(profile.nickname, profile.updatedAt)
                        }
                        runCatching {
                            withContext(Dispatchers.IO) { profileAvatarStore.saveFromDataUrl(profile.avatarDataUrl) }
                        }
                    }
                }
            }
            scope.launch {
                live.removedDevices.collect { deviceId ->
                    runCatching { host.closeRemoteDeviceSessions(deviceId) }
                    runCatching { io.github.sadami3066.sora.data.relay.RemoteWorkspaces.pruneRemoteMirrorDir(remoteWorkspaceRoot, deviceId) }
                    if (groupCoordinatorLazy.isInitialized()) {
                        runCatching { groupCoordinator.onDeviceRemoved(deviceId) }
                    }
                    if (unifiedSuperRuntimeLazy.isInitialized()) {
                        runCatching { unifiedSuperRuntime.pruneRemovedDevice(deviceId) }
                    } else if (runtimeGraph.isBotDispatchTrackerInitialized) {
                        runCatching { runtimeGraph.botDispatchTracker.pruneRemovedDevice(deviceId) }
                    }
                }
            }
            scope.launch {
                live.signedOutEvents.collect {
                    runCatching { host.closeRemoteDeviceSessions(null) }
                    runCatching { io.github.sadami3066.sora.data.relay.RemoteWorkspaces.pruneRemoteMirrorDir(remoteWorkspaceRoot, null) }
                    if (groupCoordinatorLazy.isInitialized()) {
                        runCatching { groupCoordinator.onRelaySignedOut() }
                    }
                }
            }
        }
    }

    override val relayLive: io.github.sadami3066.sora.data.relay.RelayLive by relayLiveLazy

    private val remoteWorkspaceRoot: File
        get() = io.github.sadami3066.sora.data.relay.RemoteWorkspaces.remoteRoot(appContext.filesDir)

    private suspend fun enabledSkillNamesForCwd(cwd: String): Set<String> {
        val homePath = runCatching { dataGraph.homeDir.canonicalPath }.getOrElse { dataGraph.homeDir.absolutePath }
        val homeBotDir = File(dataGraph.botsDir, "${io.github.sadami3066.sora.runtime.AgentRuntimeHost.HOME_ID}/workspace")
        val homeBotPath = runCatching { homeBotDir.canonicalPath }.getOrElse { homeBotDir.absolutePath }
        val targetPath = runCatching { File(cwd).canonicalPath }.getOrElse { File(cwd).absolutePath }
        val stored = dataGraph.workspaceToolPolicies.policyForCwd(cwd)
        val policy = if (targetPath == homePath || targetPath == homeBotPath) stored.copy(allCapabilities = true) else stored
        val installedPlugins = pluginManager.state.value.plugins.filter { it.enabled }.mapTo(mutableSetOf()) { it.id }
        val excludedPlugins = installedPlugins - policy.enabledPlugins(installedPlugins)
        val skills = dataGraph.skillRepository.list().getOrNull().orEmpty()
        val allSkillNames = skills.mapTo(mutableSetOf()) { it.name }
        val nameById = skills.associate { it.id to it.name }
        val excludedPluginSkills = excludedPlugins.flatMapTo(mutableSetOf()) { pluginId ->
            pluginManager.skillIds(pluginId).mapTo(mutableSetOf()) { id -> nameById[id] ?: id }
        }
        val screenReady = policy.screenTools && hostEnvironmentProvider.current().capabilities.hasScreenControl
        val excludedScreenSkill = if (screenReady) emptySet() else setOf(BundledSkills.SCREEN_OPS_SKILL)
        val excludedMiniappSkill = if (policy.miniappTools) emptySet() else setOf(BundledSkills.MINIAPP_SKILL)
        return policy.enabledSkills(allSkillNames) - excludedPluginSkills - excludedScreenSkill - excludedMiniappSkill
    }

    private suspend fun expandRemotePromptSkills(cwd: String, rawText: String): String {
        if (!rawText.contains("/skill:") || rawText.contains("<skill ")) return rawText
        val resolvedCwd = cwd.ifBlank { dataGraph.homeDir.absolutePath }
        val attachmentTagIndex = rawText.indexOf("\n<attachments>\n")
        val mainPart = if (attachmentTagIndex >= 0) rawText.substring(0, attachmentTagIndex).trimEnd() else rawText
        val attachmentSuffix = if (attachmentTagIndex >= 0) "\n\n" + rawText.substring(attachmentTagIndex + 1) else ""
        val lines = mainPart.lines()
        val quoteLines = lines.takeWhile { it.startsWith(">") }
        val quotePrefix = if (quoteLines.isNotEmpty()) quoteLines.joinToString("\n") + "\n\n" else ""
        val body = if (quoteLines.isNotEmpty()) {
            lines.drop(quoteLines.size).joinToString("\n").trimStart()
        } else {
            mainPart.trim()
        }
        val enabled = enabledSkillNamesForCwd(resolvedCwd)
        when (val parsed = io.github.sadami3066.sora.ui.common.chat.parseChatCommand(body)) {
            is io.github.sadami3066.sora.ui.common.chat.ParsedCommand.Skill -> {
                if (parsed.name !in enabled) {
                    throw IllegalArgumentException("Skill not found: ${parsed.name}")
                }
                val expansion = dataGraph.skillCatalog.expand(resolvedCwd, parsed.name, parsed.args)
                    ?: throw IllegalArgumentException("Skill not found: ${parsed.name}")
                return quotePrefix + expansion.prompt + attachmentSuffix
            }
            else -> Unit
        }
        val mentions = io.github.sadami3066.sora.ui.common.chat.extractSkillMentions(body) ?: return rawText
        val expansions = mentions.names.map { name ->
            if (name !in enabled) {
                throw IllegalArgumentException("Skill not found: $name")
            }
            dataGraph.skillCatalog.expand(resolvedCwd, name, "")
                ?: throw IllegalArgumentException("Skill not found: $name")
        }
        val expandedBody = buildString {
            expansions.forEachIndexed { index, expansion ->
                if (index > 0) append("\n\n")
                append(expansion.prompt)
            }
            val remainder = mentions.text.trim()
            if (remainder.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append(remainder)
            }
        }
        return quotePrefix + expandedBody + attachmentSuffix
    }

    private fun remoteTargetFor(cwd: String): io.github.sadami3066.sora.remote.RemoteSessionTarget? {
        val bot = remoteBots.value.firstOrNull { candidate ->
            io.github.sadami3066.sora.data.relay.RemoteWorkspaces.directory(remoteWorkspaceRoot, candidate).absolutePath == cwd
        } ?: return null
        return io.github.sadami3066.sora.remote.RemoteSessionTarget(
            deviceId = bot.deviceId,
            deviceName = bot.deviceName,
            botId = bot.botId,
            botName = bot.botName,
            isOnline = {
                remoteBots.value.any { current ->
                    current.deviceId == bot.deviceId && current.botId == bot.botId && current.online
                }
            },
        )
    }

    private val relayTransport: io.github.sadami3066.sora.remote.RemoteAgentTransport by lazy {
        io.github.sadami3066.sora.data.relay.RelayAgentTransport(relayLive, scope)
    }

    override val remoteTransport: io.github.sadami3066.sora.remote.RemoteAgentTransport =
        object : io.github.sadami3066.sora.remote.RemoteAgentTransport {
            override val remoteEvents
                get() = relayTransport.remoteEvents

            override val streamClosures
                get() = relayTransport.streamClosures

            override val onlineDevices
                get() = relayTransport.onlineDevices

            override val syncEvents
                get() = relayTransport.syncEvents

            override val devices
                get() = relayTransport.devices

            override val isRelayOnline
                get() = relayTransport.isRelayOnline

            override fun lastCallError() = relayTransport.lastCallError()

            override fun supportsPeerCapability(deviceId: String, capability: String): Boolean =
                relayTransport.supportsPeerCapability(deviceId, capability)

            override fun emitSyncEvent(
                kind: String,
                botId: String,
                sessionId: String?,
                busy: Boolean?,
                pendingApprovals: Int?,
                provider: String?,
                modelId: String?,
                thinkingLevel: String?,
            ) = relayTransport.emitSyncEvent(
                kind = kind,
                botId = botId,
                sessionId = sessionId,
                busy = busy,
                pendingApprovals = pendingApprovals,
                provider = provider,
                modelId = modelId,
                thinkingLevel = thinkingLevel,
            )

            override suspend fun call(
                to: String,
                method: String,
                params: kotlinx.serialization.json.JsonObject,
                timeoutMillis: Long,
                onRouteId: (String) -> Unit,
            ): kotlinx.serialization.json.JsonObject? =
                relayTransport.call(to, method, params, timeoutMillis, onRouteId)

            override suspend fun callWithOutcome(
                to: String,
                method: String,
                params: kotlinx.serialization.json.JsonObject,
                timeoutMillis: Long,
                onRouteId: (String) -> Unit,
            ) = relayTransport.callWithOutcome(to, method, params, timeoutMillis, onRouteId)
        }

    override val remoteBotAdminClient: io.github.sadami3066.sora.remote.RemoteBotAdminClient by lazy {
        io.github.sadami3066.sora.remote.RemoteBotAdminClient(remoteTransport)
    }

    override val remoteBotControlClient: io.github.sadami3066.sora.remote.RemoteBotControlClient by lazy {
        io.github.sadami3066.sora.remote.RemoteBotControlClient(remoteTransport)
    }

    override val remoteBotTimerClient: io.github.sadami3066.sora.remote.RemoteBotTimerClient by lazy {
        io.github.sadami3066.sora.remote.RemoteBotTimerClient(remoteTransport)
    }

    override val federatedTimerGateway: io.github.sadami3066.sora.remote.RelayFederatedTimerGateway by lazy {
        io.github.sadami3066.sora.remote.RelayFederatedTimerGateway(
            timerService = { serviceGraph.timerService },
            superRuntime = { superRuntime },
            remoteBotTimerClient = { remoteBotTimerClient },
            devicesProvider = { relayLive.devices.value },
            remoteBotsProvider = { remoteBots.value },
            localBotExists = { botId ->
                host.workspaces().any { it.remote == null && it.id == botId }
            },
            localDeviceIdProvider = {
                relayLive.currentAccount()?.deviceId?.takeIf { it.isNotBlank() }
                    ?: cachedRelayDeviceId.get()?.takeIf { it.isNotBlank() }
                    ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
            },
            localDeviceNameProvider = ::localDeviceDisplayName,
            groupExists = { gid ->
                groupCoordinatorLazy.isInitialized() && groupCoordinator.groups.value.any { it.id == gid }
            },
        )
    }

    override val localDeviceFileSystem: io.github.sadami3066.sora.data.relay.DeviceFileSystemHandler by lazy {
        io.github.sadami3066.sora.data.AndroidDeviceFileSystemHandler(
            privateHomeDir = dataGraph.homeDir,
            hostFiles = dataGraph.hostFiles,
            storageMounts = dataGraph.storageMountStore,
            stagingDir = File(appContext.cacheDir, "device-fs-staging"),
        )
    }

    override val remoteFileClient: io.github.sadami3066.sora.remote.RemoteFileClient by lazy {
        io.github.sadami3066.sora.remote.RemoteFileClient(remoteTransport)
    }

    override val remoteArtifactClient: io.github.sadami3066.sora.remote.RemoteArtifactClient by lazy {
        io.github.sadami3066.sora.remote.RemoteArtifactClient(
            transport = remoteTransport,
            cacheRootForEviction = remoteWorkspaceRoot,
        )
    }

    private val remoteBotDispatchClient: io.github.sadami3066.sora.remote.RemoteBotDispatchClient by lazy {
        io.github.sadami3066.sora.remote.RemoteBotDispatchClient(
            transport = remoteTransport,
            remoteFileClient = remoteFileClient,
            remoteArtifactClient = remoteArtifactClient,
            artifactCacheDir = File(agentDir, "super/remote-cache"),
            scope = scope,
        )
    }

    private val unifiedSuperRuntimeLazy: Lazy<io.github.sadami3066.sora.remote.UnifiedSuperRuntime> = lazy {
        io.github.sadami3066.sora.remote.UnifiedSuperRuntime(
            localOrchestrator = runtimeGraph.superRuntime,
            relayLive = relayLive,
            relayAccounts = dataGraph.relayStore,
            superHostApi = dataGraph.relayClient,
            transport = remoteTransport,
            superDir = File(agentDir, "super"),
            localPlatform = "android",
            localDeviceNameProvider = ::localDeviceDisplayName,
            scope = scope,
        ).also { unified ->
            dataGraph.relayController.beforeSignOut = { unified.prepareForSignOut() }
        }
    }

    private val unifiedSuperRuntime: io.github.sadami3066.sora.remote.UnifiedSuperRuntime by unifiedSuperRuntimeLazy

    override val superRuntime: SuperRuntime get() = unifiedSuperRuntime

    override val superHostCandidates: kotlinx.coroutines.flow.StateFlow<List<io.github.sadami3066.sora.runtime.SuperHostCandidate>>
        get() = unifiedSuperRuntime.candidateDevices

    override suspend fun switchSuperHost(
        targetDeviceId: String,
        abortIfBusy: Boolean,
    ): io.github.sadami3066.sora.runtime.SuperSwitchHostResult =
        unifiedSuperRuntime.switchSuperHost(targetDeviceId, abortIfBusy)

    override suspend fun syncRemoteBotHistoryIfNeeded(
        bot: io.github.sadami3066.sora.runtime.RuntimeWorkspace,
    ): Boolean {
        val remote = bot.remote ?: return false
        val isOnline = remoteBots.value.any {
            it.deviceId == remote.deviceId && it.botId == remote.botId && it.online
        }
        if (!isOnline) return false
        val currentSessionId = host.botSessionId(bot.id)
        if (currentSessionId != null &&
            (currentSessionId in host.busySessionIds.value ||
                io.github.sadami3066.sora.remote.RemoteSessionRegistry.isPassiveStreaming(currentSessionId))
        ) {
            return true
        }
        val lock = remoteHydrateLocks.computeIfAbsent(bot.id) { Mutex() }
        return lock.withLock {
            val activeId = host.botSessionId(bot.id)
            if (activeId != null &&
                (activeId in host.busySessionIds.value ||
                    io.github.sadami3066.sora.remote.RemoteSessionRegistry.isPassiveStreaming(activeId))
            ) {
                return@withLock true
            }
            val outcome = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                relayLive.getRemoteHistory(remote.deviceId, remote.botId)
            } ?: return@withLock false
            when (outcome) {
                is io.github.sadami3066.sora.data.relay.RemoteHistoryOutcome.Ok -> {
                    val opened = host.openBotSession(bot.id)
                    val existingSummary = io.github.sadami3066.sora.runtime.ConversationSummary(
                        id = opened.sessionId,
                        title = outcome.history.title.orEmpty(),
                        updatedAt = System.currentTimeMillis(),
                        filePath = opened.filePath.orEmpty(),
                        cwd = opened.cwd,
                    )
                    val materialized = withContext(Dispatchers.IO) {
                        io.github.sadami3066.sora.remote.RemoteSessionBrowser.materializeHistoryInPlaceDetailed(
                            runtime = host,
                            agentDir = agentDir,
                            workspace = bot,
                            history = outcome.history,
                            existingSummary = existingSummary,
                        )
                    }
                    val activeOpened = if (materialized.updated) host.openBotSession(bot.id) else opened
                    io.github.sadami3066.sora.remote.RemoteSessionRegistry.updateUsage(
                        activeOpened.sessionId,
                        outcome.history.usage,
                    )
                    val parsedThinking = outcome.history.thinkingLevel?.let { raw ->
                        val clean = raw.trim()
                        if (clean.equals("minimal", ignoreCase = true)) {
                            io.github.sadami3066.sora.runtime.ThinkingLevel.LOW
                        } else {
                            io.github.sadami3066.sora.runtime.ThinkingLevel.entries.firstOrNull {
                                it.name.equals(clean, ignoreCase = true)
                            }
                        }
                    }
                    io.github.sadami3066.sora.remote.RemoteSessionRegistry.updateRemoteModel(
                        sessionId = activeOpened.sessionId,
                        providerId = outcome.history.providerId,
                        modelId = outcome.history.modelId,
                        thinkingLevel = parsedThinking,
                        peerSessionId = outcome.history.sessionId,
                    )
                    true
                }
                else -> false
            }
        }
    }

    private val updateInstaller: AndroidUpdateInstaller by lazy { AndroidUpdateInstaller(appContext) }

    override val updateManager: UpdateManager by lazy {
        UpdateManager(
            transport = dataGraph.httpTransport,
            store = DataStoreUpdateStore(appContext),
            installer = updateInstaller,
            updatesDir = File(appContext.filesDir, "updates"),
            scope = scope,
            currentVersionName = BuildConfig.VERSION_NAME,
            onFailure = { message, error -> Diagnostics.log(appContext, message, error) },
            routeSelector = dataGraph.downloadRouteSelector,
        )
    }

    override val hostAccess: AndroidHostAccessController get() = platformGraph.hostAccess
    override val hostEnvironmentProvider: HostEnvironmentProvider get() = platformGraph.hostEnvironmentProvider
    override val rootfsBootstrap: RootfsBootstrap get() = platformGraph.rootfsBootstrap
    val adbBridge get() = platformGraph.adbBridge
    override val linuxEnvironment: LinuxEnvironment get() = platformGraph.linuxEnvironment

    override val host: AgentRuntimeHost get() = runtimeGraph.host
    override val conversationStore: ConversationStore get() = runtimeGraph.conversationStore
    override val memory: MemoryStore get() = runtimeGraph.memory
    override val memoryAgent: MemoryAgentService get() = runtimeGraph.memoryAgent
    override val memoryPreferences: MemoryPreferencesStore get() = runtimeGraph.memoryPreferences
    override val memoryModelRouter: io.github.sadami3066.sora.runtime.memory.MemoryModelRouter
        get() = runtimeGraph.memoryRouter
    override val miniappAgentService: MiniappAgentService get() = runtimeGraph.miniappAgentService

    val notificationCenter: NotificationCenter get() = serviceGraph.notificationCenter
    override val timerService: TimerService get() = serviceGraph.timerService
    override val jobRegistry: JobRegistry get() = serviceGraph.jobRegistry
    override val devPackageManager: DevPackageManager get() = serviceGraph.devPackageManager
    override val processRuntime: ProcessRuntime get() = serviceGraph.processRuntime

    private val pluginGraph: PluginGraph by lazy { PluginGraph(pluginGraphDeps()) }

    override val pluginManager: PluginHostManager get() = pluginGraph.manager

    private val themeCatalog by lazy { ThemeCatalog() }

    override val themeController: ThemeController by lazy {
        ThemeController(
            context = uiContext,
            preferences = themePreferences,
            catalog = themeCatalog,
            pluginSources = { pluginManager.installedThemes() },
            language = {
                val preference = LanguagePreferences(appContext).read()
                if (preference == AppLanguage.SYSTEM) {
                    appContext.resources.configuration.locales[0].language
                } else {
                    preference.tag
                }
            },
        )
    }

    override val marketRepository: MarketRepository by lazy {
        MarketRepositoryImpl(
            context = appContext,
            scope = scope,
            skillRepository = skillRepository,
            pluginManager = pluginManager,
            mcpConfigStore = mcpConfigStore,
            routeSelector = dataGraph.downloadRouteSelector,
        )
    }

    init {
        scope.launch {
            var lastDeviceIdForReconcile: String? = null
            var reconciledNonNull = false
            dataGraph.relayStore.account.collect { account ->
                val newDevId = account?.deviceId
                cachedRelayDeviceId.set(newDevId)
                if (account != null && (!reconciledNonNull || lastDeviceIdForReconcile != newDevId)) {
                    reconciledNonNull = true
                    lastDeviceIdForReconcile = newDevId
                    runCatching { groupCoordinator.reconcileStaleRepliesOnStartup() }
                } else if (!reconciledNonNull && account == null) {
                    // Also reconcile local bots while signed out on cold start
                    runCatching { groupCoordinator.reconcileStaleRepliesOnStartup() }
                }
            }
        }
        scope.launch {
            groupCoordinator.events.collect { evt ->
                if (evt is io.github.sadami3066.sora.runtime.GroupRuntimeEvent.GroupsChanged) {
                    if (unifiedSuperRuntimeLazy.isInitialized() || runtimeGraph.isSuperRuntimeInitialized) {
                        runCatching { superRuntime.refreshBlueprints() }
                    }
                }
            }
        }
        scope.launch {
            dataGraph.credentials.authKinds.collect {
                if (dataGraph.credentials.preloaded.value) {
                    runCatching { reconcileModelSelection() }
                }
            }
        }
        scope.launch {
            var seenInitial = false
            var previousLocalBots: Map<String, io.github.sadami3066.sora.runtime.RuntimeWorkspace> = emptyMap()
            dataGraph.workspaceStore.workspaces.collect { workspaces ->
                val localBots = workspaces.filter { it.remote == null }
                cachedLocalBots = localBots
                val currentById = localBots.associateBy { it.id }
                if (!seenInitial) {
                    seenInitial = true
                    previousLocalBots = currentById
                    return@collect
                }
                val removed = previousLocalBots.values.filter { !it.isHome && it.id !in currentById }
                previousLocalBots = currentById
                for (ws in removed) {
                    runCatching {
                        dataGraph.workspaceToolPolicies.update(
                            ws.cwd,
                            io.github.sadami3066.sora.data.WorkspaceToolPolicy(),
                            emitCwdChange = false,
                        )
                    }
                    runCatching { serviceGraph.timerService.deleteByTarget(ws.id) }
                    val selfId = currentSelfDeviceId()
                    val canonicalRef = SuperRuntime.canonicalBotRef(selfId, ws.id)
                    if (runtimeGraph.isBotDispatchTrackerInitialized) {
                        runCatching { runtimeGraph.botDispatchTracker.setBotEnabled(canonicalRef, false, selfId) }
                    }
                    runCatching { groupCoordinator.removeBotReferences(canonicalRef) }
                }
                if (relayLiveLazy.isInitialized()) {
                    relayLive.refreshBots()
                }
                if (unifiedSuperRuntimeLazy.isInitialized() || runtimeGraph.isSuperRuntimeInitialized) {
                    runCatching { superRuntime.refreshBlueprints() }
                }
            }
        }
        scope.launch {
            dataGraph.workspaceToolPolicies.cwdChanges.collect { changedCwd ->
                val normChanged = runCatching { File(changedCwd).canonicalPath }.getOrDefault(File(changedCwd).absolutePath)
                val workspaces = runCatching { host.workspaces() }.getOrDefault(emptyList())
                val bot = workspaces.firstOrNull { ws ->
                    ws.remote == null &&
                        runCatching { File(ws.cwd).canonicalPath }.getOrDefault(File(ws.cwd).absolutePath) == normChanged
                }
                val policy = dataGraph.workspaceToolPolicies.policyForCwd(changedCwd)
                if (!policy.isBaseToolEnabled("goal")) {
                    runCatching {
                        val sessionId = bot?.let { host.botSessionId(it.id) }
                        if (sessionId != null) {
                            dataGraph.goalService.pauseSessions(listOf(sessionId))
                        }
                    }
                }
                runCatching {
                    if (bot != null) host.reconfigureBot(bot.id) else host.reconfigure()
                }
                if (unifiedSuperRuntimeLazy.isInitialized() || runtimeGraph.isSuperRuntimeInitialized) {
                    runCatching { superRuntime.refreshBlueprints() }
                }
                if (relayLiveLazy.isInitialized()) {
                    relayLive.refreshBots()
                    if (bot != null) {
                        relayLive.emitSyncEvent(
                            io.github.sadami3066.sora.data.relay.RelaySyncEvent(
                                kind = "capabilities_changed",
                                botId = bot.id,
                            ),
                        )
                    }
                }
            }
        }
        @OptIn(kotlinx.coroutines.FlowPreview::class)
        scope.launch {
            dataGraph.mcpConfigStore.changes.drop(1).debounce(300).collect {
                runCatching { host.reloadMcp() }
                if (unifiedSuperRuntimeLazy.isInitialized() || runtimeGraph.isSuperRuntimeInitialized) {
                    runCatching { superRuntime.refreshBlueprints() }
                }
                if (relayLiveLazy.isInitialized()) {
                    relayLive.refreshBots()
                    runCatching { host.workspaces() }.getOrDefault(emptyList())
                        .filter { it.remote == null }
                        .forEach { ws ->
                            relayLive.emitSyncEvent(
                                io.github.sadami3066.sora.data.relay.RelaySyncEvent(
                                    kind = "capabilities_changed",
                                    botId = ws.id,
                                ),
                            )
                        }
                }
            }
        }
        @OptIn(kotlinx.coroutines.FlowPreview::class)
        scope.launch {
            merge(
                dataGraph.skillRepository.changes.drop(1).map { Unit },
                pluginManager.state
                    .map { state -> state.plugins.filter { it.enabled }.map { it.id to it.name } }
                    .distinctUntilChanged()
                    .drop(1)
                    .map { Unit },
                hostAccess.state
                    .map { it.effective }
                    .distinctUntilChanged()
                    .drop(1)
                    .map { Unit },
            ).debounce(350).collect {
                runCatching { host.reconfigure() }
                if (unifiedSuperRuntimeLazy.isInitialized() || runtimeGraph.isSuperRuntimeInitialized) {
                    runCatching { superRuntime.refreshBlueprints() }
                }
                if (relayLiveLazy.isInitialized()) {
                    relayLive.refreshBots()
                    runCatching { host.workspaces() }.getOrDefault(emptyList())
                        .filter { it.remote == null }
                        .forEach { ws ->
                            relayLive.emitSyncEvent(
                                io.github.sadami3066.sora.data.relay.RelaySyncEvent(
                                    kind = "capabilities_changed",
                                    botId = ws.id,
                                ),
                            )
                        }
                }
            }
        }
        scope.launch {
            val environment = linuxEnvironment
            if (!shouldAutoInstallLinux(environment.isSupported, environment.state.value)) return@launch
            runCatching { environment.install() }.onFailure {
                Diagnostics.log(appContext, "app: linux environment preparation failed", it)
            }
        }
        scope.launch {
            combine(processRuntime.state, pluginManager.state) { process, _ -> process }.collect { state ->
                if (state == ProcessState.STARTED) {
                    runCatching { themeController.refresh() }.onFailure {
                        Diagnostics.log(appContext, "app: theme refresh failed", it)
                    }
                }
            }
        }
        scope.launch {
            runCatching { marketRepository.refresh() }.onFailure {
                Diagnostics.log(appContext, "app: market refresh failed", it)
            }
        }
        scope.launch {
            runCatching { hostAccess.refresh() }.onFailure {
                Diagnostics.log(appContext, "app: host access refresh failed", it)
            }
        }
        OAuthRuntime.callbackServerFactory = SoraOAuthCallbackServerFactory()
        scope.launch {
            host.sdkEvents.collect { event ->
                pluginManager.onSessionSdkEvent(event.sessionId, event.event)
            }
        }
        scope.launch {
            host.events.collect { event ->
                pluginManager.onRuntimeEvent(event)
                when (event.event) {
                    is RuntimeEvent.RunFinished, is RuntimeEvent.RunFailed -> {
                        runCatching { skillRepository.syncIfChanged() }.onFailure {
                            Diagnostics.log(appContext, "app: skill sync failed", it)
                        }
                        runCatching { pluginManager.refreshIfStale(ProcessRuntime.PLUGIN_REFRESH_MIN_INTERVAL_MS) }.onFailure {
                            Diagnostics.log(appContext, "app: plugin refresh failed", it)
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    private fun platformGraphDeps(): PlatformGraphDeps = PlatformGraphDeps(
        appContext = appContext,
        uiContext = uiContext,
        scope = scope,
        homeDir = homeDir,
        sharedStorage = dataGraph.sharedStorage,
        linuxSettings = dataGraph.linuxSettings,
        storageMountStore = dataGraph.storageMountStore,
        httpTransport = dataGraph.httpTransport,
        mcpTokenStore = dataGraph.mcpTokenStore,
        pluginManager = { pluginManager },
        host = { host },
        syncBundledSkills = { syncBundledSkills() },
    )

    private fun runtimeGraphDeps(): RuntimeGraphDeps = RuntimeGraphDeps(
        appContext = appContext,
        scope = scope,
        homeDir = homeDir,
        botsDir = botsDir,
        agentDir = agentDir,
        modelConfigStore = dataGraph.modelConfigStore,
        workspaceStore = dataGraph.workspaceStore,
        providerCatalog = dataGraph.providerCatalog,
        credentials = dataGraph.credentials,
        configuredProviderIds = ::configuredProviderIds,
        httpTransport = dataGraph.httpTransport,
        personalizationStore = dataGraph.personalizationStore,
        linuxSettings = dataGraph.linuxSettings,
        storageMountStore = dataGraph.storageMountStore,
        workspaceToolPolicies = dataGraph.workspaceToolPolicies,
        skillRepository = dataGraph.skillRepository,
        mcpConfigStore = dataGraph.mcpConfigStore,
        questionCenter = dataGraph.questionCenter,
        goalService = dataGraph.goalService,
        miniappStore = dataGraph.miniappStore,
        pluginManager = { pluginManager },
        hostAccess = hostAccess,
        hostEnvironment = hostEnvironmentProvider,
        decorateInterrupted = ::decorateInterrupted,
        timerService = { serviceGraph.timerService },
        jobRegistry = { serviceGraph.jobRegistry },
        appPreferences = dataGraph.appPreferences,
        remoteWorkspaces = {
            io.github.sadami3066.sora.data.relay.RemoteWorkspaces.workspaces(
                root = remoteWorkspaceRoot,
                bots = remoteBots.value,
            )
        },
        remoteTarget = ::remoteTargetFor,
        remoteTransport = remoteTransport,
        remoteRoot = remoteWorkspaceRoot,
        apiKeyProvider = {
            dataGraph.credentials.cachedApiKey(ProviderCatalog.DEFAULT_PROVIDER_ID) ?: run {
                dataGraph.credentials.preload(ProviderCatalog.DEFAULT_PROVIDER_ID)
                dataGraph.credentials.cachedApiKey(ProviderCatalog.DEFAULT_PROVIDER_ID)
            }
        },
        webSearchKeyProvider = { providerId -> dataGraph.webSearchSettings.key(providerId) },
        postCustomMessage = { sessionId, customType, payload, text ->
            host.postPluginMessage(sessionId, customType, payload, text)
        },
        screenTools = { platformGraph.screenToolset.tools() },
        virtualScreenTools = { platformGraph.virtualScreenFeature.tools() },
        remoteDispatchGateway = { remoteBotDispatchClient },
        remoteBotsProvider = ::remoteBotBlueprints,
        localDeviceNameProvider = ::localDeviceDisplayName,
        selfDeviceIdProvider = ::currentSelfDeviceId,
        memoryDeviceIdProvider = { cachedRelayDeviceId.get() },
        multiDeviceSuperModeProvider = {
            unifiedSuperRuntimeLazy.isInitialized() && unifiedSuperRuntime.isMultiDeviceMode()
        },
        activeSuperHostNameProvider = {
            if (unifiedSuperRuntimeLazy.isInitialized()) unifiedSuperRuntime.activeHostDeviceName()
            else localDeviceDisplayName()
        },
        memoryConsolidationCoordinator = { relayMemorySync },
        federatedTimerGateway = { federatedTimerGateway },
        resolveWorkingDir = { botId, defaultCwd ->
            groupCoordinator.resolveWorkingDirForLocalBot(botId, defaultCwd)
        },
        groupPromptSections = { botId, sandboxDir ->
            groupCoordinator.buildGroupPromptSections(botId, sandboxDir)
        },
        groupExtraTools = { botId, localCwd ->
            groupCoordinator.buildGroupToolsForLocalBot(botId, localCwd)
        },
        groupInfoForBotRef = { botRef ->
            if (groupCoordinatorLazy.isInitialized()) {
                groupCoordinator.groups.value.firstOrNull { botRef in it.memberBotRefs }
            } else {
                null
            }
        },
        drainPendingGroupNotices = { botId ->
            groupStore.drainLifecycleNotices(botId)
        },
        peekPendingGroupNotices = { botId ->
            groupStore.peekLifecycleNotices(botId)
        },
        ackPendingGroupNotices = { botId, count ->
            groupStore.ackLifecycleNotices(botId, count)
        },
        groupSuperGateway = { groupSuperGateway },
        groupReminderDelivery = { groupId, targetMemberBotRefs, text, _ ->
            groupCoordinator.deliverScheduledReminder(groupId, targetMemberBotRefs, text)
        },
    )

    private fun localDeviceDisplayName(): String =
        relayLive.currentAccount()?.deviceName?.takeIf { it.isNotBlank() }
            ?: android.os.Build.MODEL?.takeIf { it.isNotBlank() }
            ?: "This phone"

    private fun remoteBotBlueprints(): List<BotBlueprint> = remoteBots.value.map { bot ->
        val caps = bot.botCapabilities?.let { c ->
            BotCapabilitiesSummary(
                skills = c.skills,
                plugins = c.plugins,
                mcpServers = c.mcpServers,
                screenTools = c.screenTools,
                miniappTools = c.miniappTools,
                browserTools = c.browserTools,
                memoryDispatch = c.memoryDispatch ?: false,
                memoryScope = MemoryAccessScope.fromWire(c.memoryScope),
                disabledBaseTools = c.disabledBaseTools,
                systemShell = c.systemShell,
            )
        } ?: BotCapabilitiesSummary()
        val ref = SuperRuntime.canonicalBotRef(bot.deviceId, bot.botId)
        val group = if (groupCoordinatorLazy.isInitialized()) {
            groupCoordinator.groups.value.firstOrNull { ref in it.memberBotRefs }
        } else {
            null
        }
        BotBlueprint(
            ref = ref,
            botId = bot.botId,
            name = bot.botName,
            avatar = io.github.sadami3066.sora.data.relay.AvatarCodec.normalizeToDataUrl(bot.avatar),
            intro = bot.intro,
            deviceId = bot.deviceId,
            deviceName = bot.deviceName,
            online = bot.online,
            capabilities = caps,
            enabledInSuper = bot.enabledInSuper ?: true,
            defaultModel = null,
            groupId = group?.id,
            groupName = group?.name,
            groupWorkingDir = group?.workingDir?.takeIf { it.deviceId == bot.deviceId }?.path,
        )
    }

    private fun serviceGraphDeps(): ServiceGraphDeps = ServiceGraphDeps(
        appContext = appContext,
        uiContext = uiContext,
        scope = scope,
        host = { host },
        conversationStore = { conversationStore },
        superRuntime = { superRuntime },
        questionCenter = dataGraph.questionCenter,
        goalTerminalEvents = dataGraph.goalService.terminalEvents,
        timerStore = dataGraph.timerStore,
        pluginManager = { pluginManager },
        skillRepository = dataGraph.skillRepository,
        installBundledSkills = { syncBundledSkills() },
        prepare = ::prepare,
        jobWake = dataGraph.jobWake,
        hostEnvironment = platformGraph.hostEnvironmentProvider,
        devPackagesCwd = { homeDir.absolutePath },
        devPackagesReady = {
            platformGraph.hostEnvironmentProvider.current().capabilities.bashAvailable
        },
        downloadRouteSelector = dataGraph.downloadRouteSelector,
    )

    private fun pluginGraphDeps(): PluginGraphDeps = PluginGraphDeps(
        appContext = appContext,
        uiContext = uiContext,
        scope = scope,
        agentDir = agentDir,
        homeDir = homeDir,
        pluginStrings = dataGraph.pluginStrings,
        host = host,
        installationId = dataGraph.installationId,
        linuxEnvironment = platformGraph.linuxEnvironment,
        hostEnvironment = platformGraph.hostEnvironmentProvider,
        secretStore = dataGraph.secretStore,
        httpTransport = dataGraph.httpTransport,
        activeSessionId = activeSessionId,
        pluginBus = dataGraph.pluginBus,
        mcpConfigStore = dataGraph.mcpConfigStore,
        mcpServerProbe = dataGraph.mcpServerProbe,
        miniappStore = dataGraph.miniappStore,
        miniappAgentService = { runtimeGraph.miniappAgentService },
        jobRegistry = { serviceGraph.jobRegistry },
        timerService = { serviceGraph.timerService },
        goalService = { dataGraph.goalService },
        virtualScreenFeature = { platformGraph.virtualScreenFeature },
        pluginScreenController = { platformGraph.pluginScreenController },
        pluginMainScreenController = { platformGraph.pluginMainScreenController },
        mcpPluginBridge = { platformGraph.mcpPluginBridge },
        hostFiles = dataGraph.hostFiles,
        arrangeCalendar = runtimeGraph.pluginArrangeCalendar,
        webProvider = runtimeGraph.pluginWebProvider,
        credentials = dataGraph.credentials,
        customProviderStore = dataGraph.customProviderStore,
        providerCatalog = dataGraph.providerCatalog,
        mcpTokenStore = dataGraph.mcpTokenStore,
        rootShell = platformGraph.rootShell,
        adbBridge = platformGraph.adbBridge,
        hostAccess = platformGraph.hostAccess,
        updateInstaller = updateInstaller,
    )

    override suspend fun prepare() {
        prepareMutex.withLock {
            if (!questionRecoveryLoaded) {
                withContext(Dispatchers.IO) {
                    runCatching { linuxEnvironment.reapOrphanProcesses() }
                    questionCenter.loadPersisted()
                }
                host.start()
                notificationCenter.notifyInterruptedWork(questionCenter.interrupted.value, host.interruptedRuns.value)
                questionRecoveryLoaded = true
            }
        }
        withContext(Dispatchers.IO) {
            importDebugKey()
        }
        credentials.preloadAll()
        reconcileModelSelection()
    }

    private suspend fun reconcileModelSelection() {
        if (!dataGraph.credentials.preloaded.value) return
        dataGraph.modelSelection.ensure(configuredProviderIds())
    }

    private suspend fun syncBundledSkills() {
        runCatching {
            dataGraph.bundledSkills.sync()
        }.onFailure {
            Diagnostics.log(appContext, "app: bundled skill sync failed", it)
        }
    }

    private suspend fun decorateInterrupted(state: ConversationState, sessionId: String): ConversationState {
        var next = state
        val questions = questionCenter.interrupted.value.count { it.sessionId == sessionId }
        if (questions > 0 && next.messages.none { it.notice is TurnNotice.InterruptedQuestions }) {
            next = next.copy(
                messages = next.messages + noticeMessage(next.messages, TurnNotice.InterruptedQuestions(questions)),
            )
        }
        val runs = host.interruptedRuns.value.count { it.sessionId == sessionId }
        if (runs > 0 && next.messages.none { it.notice is TurnNotice.InterruptedRun }) {
            next = next.copy(
                messages = next.messages + noticeMessage(next.messages, TurnNotice.InterruptedRun(runs)),
            )
        }
        return next
    }

    private fun noticeMessage(messages: List<AssistantMessage>, notice: TurnNotice): AssistantMessage {
        val now = System.currentTimeMillis()
        return AssistantMessage(
            id = nextMessageId(messages),
            role = AssistantRole.ASSISTANT,
            text = "",
            status = MessageStatus.DONE,
            startedAt = now,
            finishedAt = now,
            notice = notice,
        )
    }

    private suspend fun importDebugKey() {
        if (!BuildConfig.DEBUG) return
        val directory = File(appContext.filesDir, "import")
        val keyFile = File(directory, "deepseek.key")
        if (!keyFile.isFile) return
        val key = keyFile.readText().trim()
        if (key.isNotEmpty()) {
            credentials.writeApiKey(ProviderCatalog.DEFAULT_PROVIDER_ID, key, null)
        }
        keyFile.delete()
        directory.delete()
    }
}
