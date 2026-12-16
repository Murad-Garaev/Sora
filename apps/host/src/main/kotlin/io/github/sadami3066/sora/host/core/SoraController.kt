package io.github.sadami3066.sora.host.core

import io.github.sadami3066.sora.data.CustomProviderStore
import io.github.sadami3066.sora.data.SkillRepository
import io.github.sadami3066.sora.data.WebSearchSettingsStore
import io.github.sadami3066.sora.data.WorkspaceToolPolicy
import io.github.sadami3066.sora.data.relay.AvatarCodec
import io.github.sadami3066.sora.data.relay.RelayAgentTransport
import io.github.sadami3066.sora.data.relay.RelayClient
import io.github.sadami3066.sora.data.relay.RelayController
import io.github.sadami3066.sora.data.relay.RelayLive
import io.github.sadami3066.sora.data.relay.RelayMemoryClient
import io.github.sadami3066.sora.data.relay.RelayMemorySync
import io.github.sadami3066.sora.data.relay.RelayStore
import io.github.sadami3066.sora.data.relay.RemoteBot
import io.github.sadami3066.sora.data.relay.RemoteCapabilitiesInventory
import io.github.sadami3066.sora.data.relay.RemoteCommandSpec
import io.github.sadami3066.sora.data.relay.RemoteTerminalBackend
import io.github.sadami3066.sora.data.relay.RemoteTerminalOutput
import io.github.sadami3066.sora.data.relay.RemoteTerminalSnapshot
import io.github.sadami3066.sora.data.relay.RemoteWorkspaces
import io.github.sadami3066.sora.data.toProviderConfig
import io.github.sadami3066.sora.remote.GroupBotTarget
import io.github.sadami3066.sora.remote.GroupCoordinator
import io.github.sadami3066.sora.remote.RelayFederatedTimerGateway
import io.github.sadami3066.sora.remote.RemoteAgentTransport
import io.github.sadami3066.sora.remote.RemoteArtifactClient
import io.github.sadami3066.sora.remote.RemoteBotAdminClient
import io.github.sadami3066.sora.remote.RemoteBotControlClient
import io.github.sadami3066.sora.remote.RemoteBotDispatchClient
import io.github.sadami3066.sora.remote.RemoteBotTimerClient
import io.github.sadami3066.sora.remote.RemoteFileClient
import io.github.sadami3066.sora.remote.RemoteSessionEngine
import io.github.sadami3066.sora.remote.RemoteSessionTarget
import io.github.sadami3066.sora.remote.RemoteTerminalClient
import io.github.sadami3066.sora.host.brand.AppBrand
import io.github.sadami3066.sora.host.config.BotRegistry
import io.github.sadami3066.sora.host.config.HostSettingsStore
import io.github.sadami3066.sora.host.extensions.ExtensionRegistry
import io.github.sadami3066.sora.host.market.HostMarketService
import io.github.sadami3066.sora.host.platform.HostPlatform
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.host.platform.HostSecretEnv
import io.github.sadami3066.sora.host.platform.PathLayout
import io.github.sadami3066.sora.runtime.AgentRuntimeHost
import io.github.sadami3066.sora.runtime.AnswerCardPayload
import io.github.sadami3066.sora.runtime.ApiKeyStore
import io.github.sadami3066.sora.runtime.AppToolContext
import io.github.sadami3066.sora.runtime.ConversationSummary
import io.github.sadami3066.sora.runtime.EncryptedFileSecretStore
import io.github.sadami3066.sora.runtime.GoalPhase
import io.github.sadami3066.sora.runtime.GoalService
import io.github.sadami3066.sora.runtime.GroupStore
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.InstallationIdStore
import io.github.sadami3066.sora.runtime.JobRegistry
import io.github.sadami3066.sora.runtime.JobStatus
import io.github.sadami3066.sora.runtime.JsonFileKeyValueStore
import io.github.sadami3066.sora.runtime.McpConfigStore
import io.github.sadami3066.sora.runtime.McpOAuthService
import io.github.sadami3066.sora.runtime.McpServerProbe
import io.github.sadami3066.sora.runtime.MemoryAccessScope
import io.github.sadami3066.sora.runtime.MemoryModelMode
import io.github.sadami3066.sora.runtime.MiniappStore
import io.github.sadami3066.sora.runtime.OAuthCredentialStore
import io.github.sadami3066.sora.runtime.Personalization
import io.github.sadami3066.sora.runtime.PiSessionEngine
import io.github.sadami3066.sora.runtime.ProviderCatalog
import io.github.sadami3066.sora.runtime.ProviderOAuthService
import io.github.sadami3066.sora.runtime.QuestionCenter
import io.github.sadami3066.sora.runtime.QuestionPersistence
import io.github.sadami3066.sora.runtime.RunLedger
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.RuntimeHooks
import io.github.sadami3066.sora.runtime.SdkCredentialStore
import io.github.sadami3066.sora.runtime.SessionBinding
import io.github.sadami3066.sora.runtime.SessionCloseReason
import io.github.sadami3066.sora.runtime.logWarn
import io.github.sadami3066.sora.runtime.SkillCatalog
import io.github.sadami3066.sora.runtime.SkillSourceDir
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.superagent.SuperPlatformProfile
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.resolveThinkingLevel
import io.github.sadami3066.sora.runtime.TimerService
import io.github.sadami3066.sora.runtime.TimerStore
import io.github.sadami3066.sora.runtime.TimerToolScope
import io.github.sadami3066.sora.runtime.TurnSource
import io.github.sadami3066.sora.runtime.defaultExternalSkillDirs
import io.github.sadami3066.sora.runtime.goalTools
import io.github.sadami3066.sora.runtime.host.HostEnvironment
import io.github.sadami3066.sora.runtime.host.HostEnvironmentProvider
import io.github.sadami3066.sora.runtime.jobTools
import io.github.sadami3066.sora.runtime.memory.CatalogMemoryAgentGateway
import io.github.sadami3066.sora.runtime.memory.ConsolidationLeaseResult
import io.github.sadami3066.sora.runtime.memory.MemoryAgentService
import io.github.sadami3066.sora.runtime.memory.MemoryConsolidationCoordinator
import io.github.sadami3066.sora.runtime.memory.MemoryModelRouter
import io.github.sadami3066.sora.runtime.memory.MemoryPreferencesStore
import io.github.sadami3066.sora.runtime.memory.MemoryStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import io.github.sadami3066.sora.runtime.memory.memoryTools
import io.github.sadami3066.sora.runtime.miniappLookup
import io.github.sadami3066.sora.runtime.presentTool
import io.github.sadami3066.sora.runtime.superagent.BotDispatchTracker
import io.github.sadami3066.sora.runtime.superagent.SuperOrchestrator
import io.github.sadami3066.sora.runtime.superagent.SuperThreadEngine
import io.github.sadami3066.sora.runtime.timerTools
import io.github.sadami3066.sora.runtime.todoWriteTool
import io.github.sadami3066.sora.sdk.ai.http.defaultClient
import io.github.sadami3066.sora.sdk.ai.http.okHttpTransport
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.session.SessionEvent
import io.github.sadami3066.sora.sdk.coding.settings.CompactionSettings
import io.github.sadami3066.sora.sdk.mcp.oauth.FileMcpTokenStore
import io.github.sadami3066.sora.web.DeepSeekWebProvider
import io.github.sadami3066.sora.web.RoutingWebProvider
import io.github.sadami3066.sora.web.braveBackend
import io.github.sadami3066.sora.web.exaBackend
import io.github.sadami3066.sora.web.serperBackend
import io.github.sadami3066.sora.web.tavilyBackend
import io.github.sadami3066.sora.web.webTools
import java.io.File
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okio.Path.Companion.toPath

/**
 * Single business kernel shared by CLI modes (REPL, -p, json, rpc), `sora serve`,
 * and Stage 2/3 local HTTP/Web UI planes.
 */
class SoraController(
    val platform: HostPlatform,
) {
    val paths: PathLayout = platform.paths
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val hostEnv: HostEnvironment = platform.createHostEnvironment()
    val hostEnvironmentProvider: HostEnvironmentProvider = object : HostEnvironmentProvider {
        override fun current(): HostEnvironment = hostEnv
    }

    val settingsStore: HostSettingsStore = HostSettingsStore(paths.settingsFile)
    val secretStore = platform.createSecretStore()
    val apiKeyStore = ApiKeyStore(secretStore)
    val oauthCredentialStore = OAuthCredentialStore(secretStore)
    val credentials = SdkCredentialStore(apiKeyStore, oauthCredentialStore, scope)
    private val httpClient: OkHttpClient = defaultClient()
        .newBuilder()
        .readTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
        .build()
    internal val sharedHttpClient: OkHttpClient get() = httpClient
    val httpTransport = okHttpTransport(httpClient)
    private val cardJson = Json { ignoreUnknownKeys = true }

    val customProviderStore = CustomProviderStore(paths.customProvidersFile)
    val providerCatalog: ProviderCatalog = ProviderCatalog(
        httpTransport,
        credentials,
        customProviderStore.entries.value.map { it.toProviderConfig() },
    )
    val installationId = InstallationIdStore(paths.installationIdDir)
    val providerOAuthService = ProviderOAuthService(
        credentials = credentials,
        transport = httpTransport,
        deviceId = { installationId.get() },
    )

    val webSearchSettings = WebSearchSettingsStore(secretStore)
    private val webProvider by lazy {
        RoutingWebProvider(
            backends = listOf(
                exaBackend { webSearchSettings.key(WebSearchSettingsStore.EXA) },
                tavilyBackend { webSearchSettings.key(WebSearchSettingsStore.TAVILY) },
                braveBackend { webSearchSettings.key(WebSearchSettingsStore.BRAVE) },
                serperBackend { webSearchSettings.key(WebSearchSettingsStore.SERPER) },
            ),
            fallback = DeepSeekWebProvider(
                apiKeyProvider = { credentials.readApiKey("deepseek") },
            ),
        )
    }

    private val botsKvStore = JsonFileKeyValueStore(paths.botsFile)
    val botRegistry = BotRegistry(
        paths = paths,
        botsKvStore = botsKvStore,
        settingsStore = settingsStore,
    )

    val mcpConfigStore = McpConfigStore(paths.homeDir)
    val mcpTokenStore = FileMcpTokenStore(paths.mcpAuthFile.absolutePath.toPath())
    val mcpServerProbe = McpServerProbe(httpTransport, mcpTokenStore)
    val mcpOAuthService = McpOAuthService(httpTransport, mcpTokenStore)
    val externalSkillDirs: List<SkillSourceDir> = defaultExternalSkillDirs()
    val skillCatalog = SkillCatalog(paths.homeDir, externalSkillDirs)
    val skillRepository = SkillRepository(
        repoDir = paths.skillsRepoDir,
        agentDir = paths.homeDir,
        homeDir = paths.defaultWorkspaceDir,
        workspacesDir = paths.botsDir,
    )
    val extensionRegistry = ExtensionRegistry(
        paths = paths,
        settingsStore = settingsStore,
        mcpConfigStore = mcpConfigStore,
        mcpServerProbe = mcpServerProbe,
        skillCatalog = skillCatalog,
    )
    val marketService: HostMarketService by lazy {
        HostMarketService(
            marketDir = File(paths.homeDir, "market"),
            http = sharedHttpClient,
            skillRepository = skillRepository,
            mcpConfigStore = mcpConfigStore,
            onInstalled = { reloadAll() },
        )
    }

    private val stateDir: File = File(paths.homeDir, "state")
    val questionCenter = QuestionCenter(QuestionPersistence(paths.homeDir))
    val goalService = GoalService(directory = stateDir)
    val ptySessionManager = PtySessionManager()
    val miniappStore = MiniappStore(File(paths.homeDir, "miniapps"))
    val inboxStore = AutomationInboxStore(File(paths.homeDir, "inbox.json"))

    @Volatile
    private var cachedDeviceId: String? = null
    @Volatile
    private var cachedRelayDeviceId: String? = null

    private val memoryPrefsKvStore = JsonFileKeyValueStore(paths.memoryPreferencesFile)
    val memoryPreferencesStore = MemoryPreferencesStore(
        store = memoryPrefsKvStore,
        onPauseModeChanged = { paused -> memoryAgentService.onPauseModeChanged(paused) },
        onInjectionBudgetChanged = { memoryStore.invalidateContextCache() },
    )
    val memoryStore: MemoryStore = MemoryStore(
        rootDir = paths.memoryDir,
        injectionBudgetProvider = { memoryPreferencesStore.read().injectionBudget() },
        deviceIdProvider = { cachedDeviceId },
    )
    private val memoryModelRouter = MemoryModelRouter(
        providers = providerCatalog,
        modelSettings = settingsStore,
        memorySettings = memoryPreferencesStore,
        configuredProviders = ::configuredProviderIds,
    )
    private val memoryGateway = CatalogMemoryAgentGateway(providerCatalog, memoryModelRouter)
    private val consolidationCoordinator = DeferredCoordinator { relayMemorySync }
    val memoryAgentService: MemoryAgentService = MemoryAgentService(
        store = memoryStore,
        gateway = memoryGateway,
        scope = scope,
        isSessionExcluded = ::isSessionMemoryDisabled,
        isPaused = { memoryPreferencesStore.read().mode == MemoryModelMode.PAUSED },
        settingsProvider = { memoryPreferencesStore.read() },
        userGuidanceProvider = ::readMemoryGuidance,
        consolidationCoordinator = consolidationCoordinator,
    )

    private val relayKvStore = JsonFileKeyValueStore(paths.relayFile)
    val relayStore: RelayStore = RelayStore(
        store = relayKvStore,
        secrets = secretStore,
    )
    val relayClient: RelayClient = RelayClient(
        platform = AppBrand.RELAY_PLATFORM_CLI,
        appVersion = AppBrand.VERSION,
    )
    val relayController: RelayController = RelayController(
        store = relayStore,
        enroller = relayClient,
        scope = scope,
    )

    val remoteWorkspaceRoot: File
        get() = RemoteWorkspaces.remoteRoot(paths.homeDir)

    private val _remoteBots = MutableStateFlow<List<RemoteBot>>(emptyList())
    val remoteBots: StateFlow<List<RemoteBot>> = _remoteBots.asStateFlow()

    private val _superThreadEventsBridge = MutableSharedFlow<RuntimeEvent>(extraBufferCapacity = 256)
    val superThreadEventsFlow: SharedFlow<RuntimeEvent> = _superThreadEventsBridge.asSharedFlow()

    private val _dispatchProgressBridge = MutableSharedFlow<BotDispatchProgressEvent>(extraBufferCapacity = 256)
    val dispatchProgressFlow: SharedFlow<BotDispatchProgressEvent> = _dispatchProgressBridge.asSharedFlow()

    private val _relayDevicesChangedBridge = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val relayDevicesChangedFlow: SharedFlow<String> = _relayDevicesChangedBridge.asSharedFlow()

    private val _relaySyncEventsBridge = MutableSharedFlow<io.github.sadami3066.sora.data.relay.RelaySyncEvent>(extraBufferCapacity = 64)
    val relaySyncEventsFlow: SharedFlow<io.github.sadami3066.sora.data.relay.RelaySyncEvent> = _relaySyncEventsBridge.asSharedFlow()

    fun localPlatformCapabilities(): List<String> {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val tag = when {
            os.contains("mac") || os.contains("darwin") -> "macos"
            os.contains("win") -> "windows"
            else -> "linux"
        }
        return listOf("os:$tag")
    }

    private val _passiveRemoteEventsBridge = MutableSharedFlow<io.github.sadami3066.sora.runtime.SessionRuntimeEvent>(extraBufferCapacity = 256)
    val passiveRemoteEventsFlow: SharedFlow<io.github.sadami3066.sora.runtime.SessionRuntimeEvent> = _passiveRemoteEventsBridge.asSharedFlow()

    suspend fun emitSessionActivity(sessionId: String, runId: String, activity: io.github.sadami3066.sora.runtime.RuntimeActivity?) {
        _passiveRemoteEventsBridge.emit(
            io.github.sadami3066.sora.runtime.SessionRuntimeEvent(
                sessionId = sessionId,
                event = RuntimeEvent.ActivityChanged(runId = runId, activity = activity),
            ),
        )
    }

    val autoRetryController: HostAutoRetryController by lazy {
        HostAutoRetryController(
            scope = scope,
            isEnabled = { settingsStore.current().autoRetry },
            isBusy = { sid -> sid in runtimeHost.busySessionIds.value },
            awaitIdle = { sid -> runtimeHost.busySessionIds.first { sid !in it } },
            emitRetrying = { sid, runId, attempt ->
                emitSessionActivity(sid, runId, io.github.sadami3066.sora.runtime.RuntimeActivity.Retrying(attempt))
            },
            retryTurn = { sid -> runtimeHost.retryLastTurn(sid) },
        )
    }

    private val autoRetryCollectorStarted = AtomicBoolean(false)

    fun ensureAutoRetryStarted() {
        if (!autoRetryCollectorStarted.compareAndSet(false, true)) return
        scope.launch {
            runtimeHost.events.collect { evt ->
                autoRetryController.onRuntimeEvent(evt.sessionId, evt.event)
            }
        }
    }

    suspend fun emitSessionError(sessionId: String, message: String) {
        _passiveRemoteEventsBridge.emit(
            io.github.sadami3066.sora.runtime.SessionRuntimeEvent(
                sessionId = sessionId,
                event = RuntimeEvent.RunFailed(runId = "host-${System.currentTimeMillis()}", message = message),
            ),
        )
    }

    suspend fun ensureConfiguredDefaultModel(preferredProviderId: String? = null) {
        val configured = configuredProviderIds()
        if (configured.isEmpty()) return
        val current = settingsStore.current()
        val currentValid = current.defaultProvider in configured &&
            providerCatalog.models(current.defaultProvider).any { it.id == current.defaultModel }
        if (currentValid) return
        val targetProvider = preferredProviderId
            ?.takeIf { it in configured && providerCatalog.models(it).isNotEmpty() }
            ?: configured.sorted().firstOrNull { providerCatalog.models(it).isNotEmpty() }
            ?: return
        val targetModel = providerCatalog.models(targetProvider).firstOrNull() ?: return
        settingsStore.update { cur ->
            cur.copy(
                defaultProvider = targetProvider,
                defaultModel = targetModel.id,
                defaultThinkingLevel = targetModel.thinkingLevels.resolveThinkingLevel(ThinkingLevel.OFF).name,
            )
        }
    }

    private val _superQuestionChangedBridge = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val superQuestionChangedFlow: SharedFlow<String> = _superQuestionChangedBridge.asSharedFlow()

    private val _superHostChangedBridge = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val superHostChangedFlow: SharedFlow<String> = _superHostChangedBridge.asSharedFlow()

    private val _superStateChangedBridge = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val superStateChangedFlow: SharedFlow<String> = _superStateChangedBridge.asSharedFlow()

    private val _settingsChangedBridge = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val settingsChangedFlow: SharedFlow<String> = _settingsChangedBridge.asSharedFlow()

    private val _botsChangedBridge = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val botsChangedFlow: SharedFlow<String> = _botsChangedBridge.asSharedFlow()

    @Volatile
    var activeSseSubscriberCheck: () -> Boolean = { true }

    @Volatile
    private var localSuperThreadEngine: SuperThreadEngine? = null

    private val _sessionUpdatedBridge = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val sessionUpdatedFlow: SharedFlow<String> = _sessionUpdatedBridge.asSharedFlow()

    private val _sessionListChangedBridge = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val sessionListChangedFlow: SharedFlow<String> = _sessionListChangedBridge.asSharedFlow()

    fun notifySettingsChanged(tag: String = "settings") {
        _settingsChangedBridge.tryEmit(tag)
    }

    fun notifyBotsChanged(tag: String = "bots") {
        _botsChangedBridge.tryEmit(tag)
    }

    suspend fun emitSessionUpdated(sessionId: String) {
        if (sessionId.isNotBlank()) {
            _sessionUpdatedBridge.emit(sessionId)
        }
    }

    suspend fun emitSessionListChanged(sessionId: String = "") {
        _sessionListChangedBridge.emit(sessionId)
    }

    fun pushUserProfileToRelay(
        nickname: String? = null,
        avatarDataUrl: String? = null,
        clearAvatar: Boolean = false,
        updatedAt: Long = System.currentTimeMillis(),
    ) {
        if (!relayLiveLazy.isInitialized()) return
        scope.launch {
            if (relayStore.read() == null) return@launch
            runCatching {
                relayLive.updateUserProfile(
                    nickname = nickname,
                    avatarDataUrl = avatarDataUrl,
                    clearAvatar = clearAvatar,
                    updatedAt = updatedAt,
                )
            }
        }
    }

    internal fun isRemoteCwd(cwd: String): Boolean {
        val normalized = runCatching { paths.normalizePath(cwd) }.getOrDefault(cwd)
        val root = runCatching { paths.normalizePath(remoteWorkspaceRoot.absolutePath) }
            .getOrDefault(remoteWorkspaceRoot.absolutePath)
            .trimEnd(File.separatorChar)
        return normalized == root || normalized.startsWith(root + File.separatorChar)
    }

    internal fun resolveRemoteTargetForCwd(cwd: String) = remoteTargetFor(cwd)

    val remoteTransport: RemoteAgentTransport by lazy {
        RelayAgentTransport(relayLive, scope)
    }
    val remoteBotAdminClient: RemoteBotAdminClient by lazy {
        RemoteBotAdminClient(remoteTransport)
    }
    val remoteBotControlClient: RemoteBotControlClient by lazy {
        RemoteBotControlClient(remoteTransport)
    }
    val remoteBotTimerClient: RemoteBotTimerClient by lazy {
        RemoteBotTimerClient(remoteTransport)
    }
    val federatedTimerGateway: RelayFederatedTimerGateway by lazy {
        RelayFederatedTimerGateway(
            timerService = { timerService },
            superRuntime = { superOrchestrator },
            remoteBotTimerClient = { remoteBotTimerClient },
            devicesProvider = { relayLive.devices.value },
            remoteBotsProvider = { _remoteBots.value },
            localBotExists = { botId -> botRegistry.findBotById(botId) != null },
            localDeviceIdProvider = ::currentSelfDeviceId,
            localDeviceNameProvider = { settingsStore.current().deviceName },
            groupExists = { gid ->
                groupCoordinatorLazy.isInitialized() && groupCoordinator.groups.value.any { it.id == gid }
            },
        )
    }
    val remoteFileClient: RemoteFileClient by lazy {
        RemoteFileClient(remoteTransport)
    }
    val remoteTerminalClient: RemoteTerminalClient by lazy {
        RemoteTerminalClient(transport = remoteTransport, scope = scope)
    }

    suspend fun resolveLocalTerminalDirectory(botId: String?, explicitCwd: String? = null): File {
        val cleanExplicit = explicitCwd?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanExplicit != null) {
            return File(cleanExplicit)
        }
        val cleanBot = botId?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedPath = when {
            cleanBot == null || cleanBot == "super" -> {
                val home = botRegistry.homeBot()
                if (groupCoordinatorLazy.isInitialized()) {
                    groupCoordinator.resolveWorkingDirForLocalBot(home.id, home.defaultWorkingDir())
                } else {
                    home.defaultWorkingDir()
                }
            }
            cleanBot.startsWith("group:") -> {
                val gid = cleanBot.removePrefix("group:").trim()
                if (gid.isNotEmpty() && groupCoordinatorLazy.isInitialized()) {
                    groupCoordinator.resolveWorkingDirForGroup(gid) ?: paths.defaultWorkspaceDir.absolutePath
                } else {
                    paths.defaultWorkspaceDir.absolutePath
                }
            }
            else -> {
                val bot = botRegistry.findBotById(cleanBot)
                if (bot != null && groupCoordinatorLazy.isInitialized()) {
                    groupCoordinator.resolveWorkingDirForLocalBot(bot.id, bot.defaultWorkingDir())
                } else {
                    bot?.defaultWorkingDir() ?: paths.defaultWorkspaceDir.absolutePath
                }
            }
        }
        return File(resolvedPath).also { dir ->
            if (!dir.exists()) runCatching { dir.mkdirs() }
        }
    }
    val deviceFileSystemHandler: io.github.sadami3066.sora.data.relay.JvmDeviceFileSystemHandler by lazy {
        io.github.sadami3066.sora.data.relay.JvmDeviceFileSystemHandler(paths.homeDir)
    }

    fun isLocalDeviceTarget(deviceId: String?): Boolean {
        val clean = deviceId?.trim().orEmpty()
        if (clean.isEmpty() || clean == "local") return true
        return clean == currentSelfDeviceId()
    }
    val remoteArtifactClient: RemoteArtifactClient by lazy {
        RemoteArtifactClient(
            transport = remoteTransport,
            cacheRootForEviction = remoteWorkspaceRoot,
        )
    }
    private val remoteBotDispatchClientLazy = lazy {
        RemoteBotDispatchClient(
            transport = remoteTransport,
            remoteFileClient = remoteFileClient,
            remoteArtifactClient = remoteArtifactClient,
            artifactCacheDir = File(paths.superDir, "remote-cache"),
            scope = scope,
        )
    }
    val remoteBotDispatchClient: RemoteBotDispatchClient by remoteBotDispatchClientLazy

    private val botDispatchTrackerLazy = lazy {
        BotDispatchTracker(paths.superDir)
    }
    val botDispatchTracker: BotDispatchTracker by botDispatchTrackerLazy

    private val runtimeHostLazy: Lazy<AgentRuntimeHost> = lazy {
        AgentRuntimeHost(
            homeDir = paths.homeDir,
            botsDir = paths.botsDir,
            engineFactory = { cwd, botId ->
                val remoteTarget = botId?.let { findRemoteBotByWorkspaceId(it) }?.let(::toRemoteSessionTarget)
                    ?: remoteTargetFor(cwd.absolutePath)
                if (remoteTarget != null) {
                    RemoteSessionEngine(
                        workspace = cwd,
                        agentDir = paths.homeDir,
                        target = remoteTarget,
                        transport = remoteTransport,
                        scope = scope,
                        questionCenter = questionCenter,
                        onPassiveRuntimeEvent = { evt -> _passiveRemoteEventsBridge.emit(evt) },
                    )
                } else if (isRemoteCwd(cwd.absolutePath)) {
                    throw IllegalStateException("Remote bot is currently offline or unavailable.")
                } else {
                    buildLocalEngine(cwd, botId)
                }
            },
            modelConfigStore = settingsStore,
            workspaceStore = botRegistry.workspaceStore,
            providers = providerCatalog,
            backgroundScope = scope,
            goalDriver = goalService,
            sessionCleaner = { sessionId ->
                if (jobRegistryLazy.isInitialized()) jobRegistry.clearSession(sessionId)
                scope.launch { goalService.clearSession(sessionId) }
            },
            sessionArchived = { sessionId ->
                if (jobRegistryLazy.isInitialized()) jobRegistry.clearSession(sessionId)
                scope.launch { goalService.pauseOnStop(sessionId) }
            },
            runLedger = RunLedger(paths.tasksDir),
            keepHandleAlive = { sessionId ->
                val hasTimer = timerServiceLazy.isInitialized() && timerService.timers.value.any { t ->
                    t.enabled &&
                        t.nextRunAt != null &&
                        t.targetBotId != SuperRuntime.SORA_TIMER_TARGET &&
                        runtimeHost.botSessionId(t.targetBotId) == sessionId
                }
                hasTimer ||
                    goalService.goals.value[sessionId]?.goal?.phase == GoalPhase.ACTIVE ||
                    (jobRegistryLazy.isInitialized() && jobRegistry.jobs.value.any { it.sessionId == sessionId && it.status == JobStatus.RUNNING }) ||
                    questionCenter.pending.value.any { it.sessionId == sessionId } ||
                    io.github.sadami3066.sora.remote.RemoteSessionRegistry.isWatching(sessionId)
            },
            remoteWorkspaces = {
                RemoteWorkspaces.workspaces(remoteWorkspaceRoot, _remoteBots.value)
            },
            sessionMemoryExclusionChanged = { sessionId, excluded ->
                scope.launch {
                    val branch = if (!excluded) runtimeHost.sessionBranch(sessionId) else null
                    memoryAgentService.onSessionExclusionChanged(
                        sessionId = sessionId,
                        excluded = excluded,
                        sessionFile = branch?.first,
                        entries = branch?.second,
                    )
                }
            },
            hasRunningWakeableJobs = { sessionId ->
                jobRegistryLazy.isInitialized() && jobRegistry.hasRunningWakeableJobs(sessionId)
            },
            willAutoRetryFailure = { _, message ->
                settingsStore.current().autoRetry &&
                    !message.isNullOrBlank() &&
                    HostAutoRetryController.isTransientFailure(message)
            },
            selfDeviceIdProvider = ::currentSelfDeviceId,
            configuredProviderIds = ::configuredProviderIds,
            resolveWorkingDir = { ws ->
                groupCoordinator.resolveWorkingDirForLocalBot(ws.id, ws.defaultWorkingDir())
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
            groupTurnLabelProvider = { botId ->
                if (groupCoordinatorLazy.isInitialized()) {
                    val selfId = currentSelfDeviceId()
                    val canonical = SuperRuntime.canonicalBotRef(selfId, botId)
                    groupCoordinator.groups.value.firstOrNull { g ->
                        canonical in g.memberBotRefs ||
                            SuperRuntime.canonicalBotRef(SuperRuntime.DEFAULT_LOCAL_DEVICE_ID, botId) in g.memberBotRefs
                    }?.name
                } else {
                    null
                }
            },
        )
    }
    val runtimeHost: AgentRuntimeHost by runtimeHostLazy

    val groupStore: GroupStore by lazy {
        GroupStore(File(paths.homeDir, "groups"))
    }
    private val groupCoordinatorLazy: Lazy<GroupCoordinator> = lazy {
        GroupCoordinator(
            scope = scope,
            groupStore = groupStore,
            runtimeHost = runtimeHost,
            questionCenter = questionCenter,
            botsProvider = {
                val selfId = currentSelfDeviceId()
                val selfName = settingsStore.current().deviceName
                val local = botRegistry.listCachedBots().map { ws ->
                    GroupBotTarget(
                        botRef = SuperRuntime.canonicalBotRef(selfId, ws.id),
                        botId = ws.id,
                        botName = ws.name,
                        botAvatar = AvatarCodec.normalizeToDataUrl(ws.avatar),
                        deviceId = selfId,
                        deviceName = selfName,
                        isLocal = true,
                        isHome = ws.isHome,
                        online = true,
                        cwd = ws.defaultWorkingDir(),
                    )
                }
                val remote = _remoteBots.value.map { rb ->
                    GroupBotTarget(
                        botRef = SuperRuntime.canonicalBotRef(rb.deviceId, rb.botId),
                        botId = rb.botId,
                        botName = rb.botName,
                        botAvatar = AvatarCodec.normalizeToDataUrl(rb.avatar),
                        deviceId = rb.deviceId,
                        deviceName = rb.deviceName,
                        isLocal = false,
                        isHome = rb.botId == "home",
                        online = rb.online,
                        cwd = RemoteWorkspaces.directory(remoteWorkspaceRoot, rb).absolutePath,
                    )
                }
                local + remote
            },
            selfDeviceIdProvider = ::currentSelfDeviceId,
            selfDeviceNameProvider = { settingsStore.current().deviceName },
            relayGateway = relayLive,
            remoteTransport = remoteTransport,
            remoteFileClient = remoteFileClient,
            deviceNameProvider = { devId ->
                if (devId == currentSelfDeviceId()) {
                    settingsStore.current().deviceName.takeIf { it.isNotBlank() }
                } else {
                    _remoteBots.value.firstOrNull { it.deviceId == devId }?.deviceName?.takeIf { it.isNotBlank() }
                        ?: relayLive.devices.value.firstOrNull { it.deviceId == devId }?.name?.takeIf { it.isNotBlank() }
                }
            },
            registerPresentedArtifact = { botId, path, mime, name, cwd ->
                if (relayLiveLazy.isInitialized()) {
                    relayLive.registerPresentedFile(botId, path, mime, name, cwd)
                } else {
                    null
                }
            },
            onDeleteGroupTimers = { groupId ->
                runCatching { timerService.deleteByTarget(SuperRuntime.groupTimerTarget(groupId)) }
            },
            onPruneGroupTimerMembers = { groupId, remainingRefs ->
                runCatching { timerService.pruneGroupMemberRefs(groupId, remainingRefs) }
            },
        )
    }
    val groupCoordinator: GroupCoordinator by groupCoordinatorLazy
    val isGroupCoordinatorInitialized: Boolean get() = groupCoordinatorLazy.isInitialized()

    private val jobRegistryLazy = lazy {
        JobRegistry(
            scope = scope,
            notifier = { sessionId, notice, prompt ->
                scope.launch {
                    runCatching { runtimeHost.deliverBackgroundTurn(sessionId, notice, prompt, TurnSource.JOB) }
                }
            },
            wakeEnabled = { settingsStore.current().backgroundJobWake },
            runnerFactory = { cwd -> PcJobRunner(hostEnvironmentProvider, cwd) },
            maxRunningPerSession = { 6 },
            directory = File(stateDir, "jobs"),
        )
    }
    val jobRegistry: JobRegistry by jobRegistryLazy

    private val timerServiceLazy = lazy {
        TimerService(
            runtime = runtimeHost,
            store = TimerStore(TimerStore.prepareDataDirectory(paths.timersDir)),
            scope = scope,
            intentsFile = File(paths.timersDir, "delivery-intents.json"),
        )
    }
    val timerService: TimerService by timerServiceLazy

    private val appToolContext: AppToolContext by lazy {
        AppToolContext(
            questionCenter = questionCenter,
            extraToolFactories = listOf({ _, binding -> builtInTools(binding) }),
            jobRegistryProvider = { jobRegistry },
            goalServiceProvider = { goalService },
            isBaseToolEnabled = { binding, toolName ->
                resolvePolicyForBindingSync(binding).first.isBaseToolEnabled(toolName)
            },
            supportsPlugins = false,
        )
    }

    private val groupSuperGatewayLazy: Lazy<io.github.sadami3066.sora.remote.GroupCoordinatorSuperGateway> = lazy {
        io.github.sadami3066.sora.remote.GroupCoordinatorSuperGateway(
            coordinatorProvider = { groupCoordinator },
            coordinatorInitialized = { groupCoordinatorLazy.isInitialized() },
            selfDeviceIdProvider = ::currentSelfDeviceId,
            blueprintsProvider = {
                if (superOrchestratorLazy.isInitialized()) superOrchestrator.blueprints.value
                else emptyList()
            },
            attachmentRootProvider = { File(paths.homeDir, "group-artifacts") },
            artifactResolver = { ref ->
                if (localSuperOrchestratorLazy.isInitialized()) localSuperOrchestratorLazy.value.resolveArtifactFile(ref)
                else null
            },
            imageNormalizer = { file ->
                val part = normalizeImageFile(file) ?: return@GroupCoordinatorSuperGateway null
                io.github.sadami3066.sora.runtime.GroupMessageImage(
                    data = part.data,
                    mimeType = part.mimeType,
                    name = file.name,
                )
            },
        )
    }

    private val localSuperOrchestratorLazy: Lazy<SuperOrchestrator> = lazy {
        val resolvedGroupGateway = groupSuperGatewayLazy.value
        SuperOrchestrator(
            dispatchTracker = botDispatchTracker,
            runtimeHost = runtimeHost,
            localQuestionCenter = questionCenter,
            localBotWorkspaceDirProvider = { botId ->
                runCatching { File(File(paths.botsDir, botId), "workspace") }.getOrNull()
                    ?: paths.defaultWorkspaceDir
            },
            remoteDispatchGateway = remoteBotDispatchClient,
            localBotsProvider = ::buildLocalBlueprints,
            remoteBotsProvider = ::buildRemoteBlueprints,
            timerService = { timerService },
            imageNormalizer = ::normalizeImageFile,
            scope = scope,
            settingsProvider = { settingsStore.current().superMode.toRuntime() },
            settingsUpdater = { next ->
                val normalized = next.normalized()
                val updated = settingsStore.update { cur ->
                    cur.copy(
                        superMode = cur.superMode.copy(
                            stallTimeoutMinutes = (normalized.stallTimeoutMs / 60_000L).toInt(),
                            questionTimeoutMinutes = (normalized.questionTimeoutMs / 60_000L).toInt(),
                            coalesceWindowMs = normalized.coalesceWindowMs,
                            receiptMaxChars = normalized.receiptMaxChars,
                        ),
                    )
                }
                updated.superMode.toRuntime()
            },
            providerDirectory = providerCatalog,
            configuredProviderIdsProvider = ::configuredProviderIds,
            selfDeviceIdProvider = ::currentSelfDeviceId,
            groupReminderDelivery = { groupId, targetMemberBotRefs, text, _ ->
                groupCoordinator.deliverScheduledReminder(groupId, targetMemberBotRefs, text)
            },
            groupGateway = resolvedGroupGateway,
            threadEngineFactory = { gateway, cardExists, artifactResolver ->
                SuperThreadEngine(
                    superDir = paths.superDir,
                    providers = providerCatalog,
                    initialModelConfig = { settingsStore.read() },
                    sessionFactory = SuperThreadEngine.defaultFactory(
                        agentDir = paths.homeDir,
                        credentials = credentials,
                        transport = httpTransport,
                        providers = providerCatalog,
                        personalization = { currentPersonalization() },
                        memoryStore = memoryStore,
                        timerService = { timerService },
                        miniappStore = miniappStore,
                        extraTools = {
                            val disabled = settingsStore.current().disabledExtensions.toSet()
                            if ("builtin:web" in disabled) emptyList() else webTools(webProvider)
                        },
                        botGateway = gateway,
                        botTargetValidator = { targetBotId ->
                            val gid = SuperRuntime.groupIdFromTimerTarget(targetBotId)
                            if (gid != null) {
                                groupCoordinatorLazy.isInitialized() && groupCoordinator.groups.value.any { it.id == gid }
                            } else {
                                botRegistry.findBotById(targetBotId) != null
                            }
                        },
                        cardExists = cardExists,
                        artifactResolver = artifactResolver,
                        compactionSettingsProvider = {
                            CompactionSettings(
                                enabled = true,
                                triggerRatio = settingsStore.current().compactionTriggerPercent / 100.0,
                            )
                        },
                        hostEnvironment = hostEnvironmentProvider,
                        sharedStorage = { false },
                        timerFactory = { service, binding ->
                            val disabled = settingsStore.current().disabledExtensions.toSet()
                            if ("builtin:planning" in disabled) {
                                emptyList()
                            } else {
                                timerTools(
                                    service = service,
                                    binding = binding,
                                    scope = TimerToolScope.SORA_AND_BOTS,
                                    botTargetValidator = { targetBotId ->
                                        val gid = SuperRuntime.groupIdFromTimerTarget(targetBotId)
                                        if (gid != null) {
                                            groupCoordinatorLazy.isInitialized() && groupCoordinator.groups.value.any { it.id == gid }
                                        } else {
                                            botRegistry.findBotById(targetBotId) != null
                                        }
                                    },
                                    hasCalendarTool = false,
                                    federatedGateway = federatedTimerGateway,
                                )
                            }
                        },
                        memoryAgent = memoryAgentService,
                        hostPlatformLabel = "${platform.profile.osName} Host",
                        platformProfile = DESKTOP_SUPER_PLATFORM_PROFILE,
                        promptAppDataDir = paths.homeDir,
                        groupGateway = resolvedGroupGateway,
                        blueprintsProvider = {
                            if (superOrchestratorLazy.isInitialized()) superOrchestrator.blueprints.value
                            else emptyList()
                        },
                        selfDeviceIdProvider = ::currentSelfDeviceId,
                    ),
                    memoryStore = memoryStore,
                    memoryAgent = memoryAgentService,
                    scope = scope,
                    idleDebounceMsProvider = {
                        memoryPreferencesStore.read().hotIdleDebounceSeconds.coerceIn(15, 600) * 1_000L
                    },
                    localDeviceLabel = settingsStore.current().deviceName,
                    platformProfile = DESKTOP_SUPER_PLATFORM_PROFILE,
                    multiDeviceModeProvider = {
                        superOrchestratorLazy.isInitialized() && superOrchestrator.isMultiDeviceMode()
                    },
                    hostDeviceNameProvider = {
                        if (superOrchestratorLazy.isInitialized()) superOrchestrator.activeHostDeviceName()
                        else settingsStore.current().deviceName
                    },
                    selfDeviceIdProvider = ::currentSelfDeviceId,
                    configuredProviderIds = ::configuredProviderIds,
                    groupGateway = resolvedGroupGateway,
                ).also { localSuperThreadEngine = it }
            },
        )
    }

    private val superOrchestratorLazy: Lazy<io.github.sadami3066.sora.remote.UnifiedSuperRuntime> = lazy {
        io.github.sadami3066.sora.remote.UnifiedSuperRuntime(
            localOrchestrator = localSuperOrchestratorLazy.value,
            relayLive = relayLive,
            relayAccounts = relayStore,
            superHostApi = relayClient,
            transport = remoteTransport,
            superDir = paths.superDir,
            localPlatform = AppBrand.RELAY_PLATFORM_CLI,
            localDeviceNameProvider = { settingsStore.current().deviceName },
            scope = scope,
        ).also { sora ->
            relayController.beforeSignOut = { sora.prepareForSignOut() }
            scope.launch {
                sora.superThreadEvents.collect { evt -> _superThreadEventsBridge.emit(evt) }
            }
            scope.launch {
                sora.hostStatus.collect { st ->
                    _superHostChangedBridge.tryEmit(
                        "${st.mode.name}:${st.hostDeviceId.orEmpty()}:${st.epoch}:${st.hostOnline}:${st.noticeKind?.name.orEmpty()}:${st.error.orEmpty()}",
                    )
                }
            }
            scope.launch {
                sora.threadState.collect { st ->
                    _superStateChangedBridge.tryEmit(
                        "${st.busy}:${st.messages.size}:${st.streamingText.length}:${st.streamingReasoning.length}:${st.streamingSteps.size}:${st.activeToolText.orEmpty()}:${st.pendingQuestion?.requestId.orEmpty()}:${st.providerId}:${st.modelId}:${st.thinkingLevel.name}:${st.error.orEmpty()}:${st.archivedCount}",
                    )
                }
            }
            scope.launch {
                sora.activeDispatches.collect { list ->
                    _superStateChangedBridge.tryEmit("dispatches:${list.size}:${list.maxOfOrNull { it.updatedAt } ?: 0L}")
                }
            }
            scope.launch {
                sora.blueprints.collect { list ->
                    _superStateChangedBridge.tryEmit("bots:${list.size}:${list.count { it.enabledInSuper }}")
                }
            }
            scope.launch {
                sora.pendingBotQuestions.collect { list ->
                    _superQuestionChangedBridge.emit("bots:${list.size}")
                }
            }
            scope.launch {
                sora.dispatchProgress.collect { evt ->
                    _dispatchProgressBridge.emit(evt)
                }
            }
            scope.launch {
                runtimeHost.dispatchResults.collect { res ->
                    val botName = botRegistry.findBotById(res.botId)?.name ?: res.botId
                    inboxStore.record(
                        source = "dispatch",
                        title = botName,
                        summary = res.errorMessage?.takeIf { it.isNotBlank() }
                            ?: res.summaryText.takeIf { it.isNotBlank() }
                            ?: res.status.name.lowercase(),
                        botId = res.botId,
                        sessionId = res.sessionId,
                        dispatchId = res.dispatchId,
                    )
                }
            }
            scope.launch {
                var lastQid: String? = sora.threadState.value.pendingQuestion?.requestId
                sora.threadState.collect { st ->
                    val nextQid = st.pendingQuestion?.requestId
                    if (nextQid != lastQid) {
                        lastQid = nextQid
                        _superQuestionChangedBridge.emit(nextQid ?: "cleared")
                    }
                }
            }
        }
    }
    val superOrchestrator: io.github.sadami3066.sora.remote.UnifiedSuperRuntime by superOrchestratorLazy
    val isSuperOrchestratorInitialized: Boolean get() = superOrchestratorLazy.isInitialized()
    val isBotDispatchTrackerInitialized: Boolean get() = botDispatchTrackerLazy.isInitialized()

    private val relayMemorySyncLazy = lazy {
        val client = RelayMemoryClient(tokenProvider = relayStore::token)
        RelayMemorySync(
            scope = scope,
            accounts = relayStore,
            memory = memoryStore,
            client = client,
            relayCapabilities = {
                if (relayLiveLazy.isInitialized()) relayLive.relayCapabilities.value.toSet() else emptySet()
            },
            onConsolidationTrigger = { memoryAgentService.launchConsolidationIfDue() },
        )
    }
    val relayMemorySync: RelayMemorySync by relayMemorySyncLazy

    private val relayLiveLazy = lazy {
        RelayLive(
            scope = scope,
            accounts = relayStore,
            host = runtimeHost,
            appVersion = AppBrand.VERSION,
            questionCenter = questionCenter,
            avatarStorageDir = paths.botAvatarsDir,
            providerCatalog = { providerCatalog },
            configuredProviderIds = ::configuredProviderIds,
            agentDocStore = { botRegistry.agentDocStore },
            workspaceToolPolicies = { botRegistry.policyStore },
            installedCapabilities = { cwd ->
                val disabled = settingsStore.current().disabledExtensions.toSet()
                val ext = extensionRegistry.snapshot(cwd)
                val enabledSkills = ext.skills.filterNot { "skill:${it.name}" in disabled }
                val skills = enabledSkills.map { it.name }.sorted()
                val skillItems = enabledSkills
                    .sortedBy { it.name }
                    .map { io.github.sadami3066.sora.data.relay.RemoteSkillSummary(it.name, it.description) }
                val mcpServers = ext.mcp.servers
                    .filterValues { it.enabled }
                    .keys
                    .filterNot { "mcp:$it" in disabled }
                    .sorted()
                RemoteCapabilitiesInventory(
                    skills = skills,
                    skillItems = skillItems,
                    plugins = emptyList(),
                    mcpServers = mcpServers,
                    screenToolsSupported = false,
                    screenToolsReady = false,
                    miniappToolsSupported = false,
                    browserToolsSupported = true,
                    browserToolsReady = desktopBrowserBridge.isAvailable(),
                    availableBaseTools = io.github.sadami3066.sora.runtime.BaseToolCatalog.availableFor(
                        platform = io.github.sadami3066.sora.runtime.BaseToolPlatform.DESKTOP,
                    ),
                )
            },
            slashCommands = { cwd ->
                val resolvedCwd = resolveOwnerCwd(cwd) ?: paths.defaultWorkspaceDir.absolutePath
                val disabled = settingsStore.current().disabledExtensions.toSet()
                val (policy, _) = resolvePolicyForCwdSync(resolvedCwd)
                val ext = extensionRegistry.snapshot(resolvedCwd)
                val enabledSkills = policy.enabledSkills(ext.skills.map { it.name }.toSet())
                buildList {
                    add(RemoteCommandSpec("compact", "Compact conversation", "builtin"))
                    ext.skills
                        .filter { it.name in enabledSkills && "skill:${it.name}" !in disabled }
                        .forEach { skill ->
                            add(RemoteCommandSpec("skill:${skill.name}", skill.description, "skill"))
                        }
                    ext.prompts.filterNot { "prompt:${it.name}" in disabled }.forEach { prompt ->
                        add(RemoteCommandSpec(prompt.name, prompt.description, "prompt"))
                    }
                }
            },
            expandSkillPrompt = ::expandPromptCommand,
            onRemoteMemoryChanged = { version -> relayMemorySync.onRemoteVersionHint(version) },
            platform = AppBrand.RELAY_PLATFORM_CLI,
            osTag = platform.profile.os.id,
            timerService = { timerService },
            resolveWorkingDir = { ws ->
                groupCoordinator.resolveWorkingDirForLocalBot(ws.id, ws.defaultWorkingDir())
            },
            resolveGroupWorkingDir = { groupId ->
                groupCoordinator.resolveWorkingDirForGroup(groupId)
            },
            onGroupTurnDispatched = { sid, botId, gid, msgId, queued ->
                groupCoordinator.onGroupTurnDispatched(sid, botId, gid, msgId, queued)
            },
            onGroupRemotePrompt = { botId, gid, msgId, text, images, attempt, mode ->
                groupCoordinator.handleIncomingRemoteGroupTurn(botId, gid, msgId, text, images, attempt, mode)
            },
            onGroupRemoteStop = { gid, botId, msgId, cancelQueued ->
                groupCoordinator.handleIncomingRemoteGroupStop(gid, botId, msgId, cancelQueued)
            },
            onGroupRemoteQueueCancel = { gid, msgId, botId, attempt ->
                groupCoordinator.handleIncomingRemoteGroupQueueCancel(gid, msgId, botId, attempt)
            },
            onGroupRemoteQueuePromote = { gid, msgId, botId, attempt ->
                groupCoordinator.handleIncomingRemoteGroupQueuePromote(gid, msgId, botId, attempt)
            },
            deviceFileHandler = deviceFileSystemHandler,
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
            onBotDeleted = { botId, sessionIds ->
                sessionIds.forEach { sid -> autoRetryController.cancel(sid) }
                runCatching { ptySessionManager.killForBot(botId) }
                val selfId = currentSelfDeviceId()
                val canonicalRef = SuperRuntime.canonicalBotRef(selfId, botId)
                runCatching { groupCoordinator.removeBotReferences(canonicalRef) }
                runCatching {
                    botDispatchTracker.ensure()
                    botDispatchTracker.setBotEnabled(canonicalRef, false, selfId)
                }
                if (superOrchestratorLazy.isInitialized()) {
                    runCatching { superOrchestrator.refreshBlueprints() }
                }
                notifyBotsChanged("remote-deleted:$botId")
            },
            terminalBackend = object : RemoteTerminalBackend {
                override fun list(botId: String?, cwd: String?): List<RemoteTerminalSnapshot> =
                    ptySessionManager.listAll(cwdFilter = cwd, botIdFilter = botId).map { it.toRemoteSnapshot() }

                override suspend fun open(
                    botId: String?,
                    cwd: String?,
                    fresh: Boolean,
                    cols: Int?,
                    rows: Int?,
                ): RemoteTerminalSnapshot {
                    val dir = resolveLocalTerminalDirectory(botId, cwd)
                    return withContext(Dispatchers.IO) {
                        ptySessionManager.createOrReuse(
                            cwd = dir,
                            fresh = fresh,
                            botId = botId.orEmpty(),
                            cols = cols,
                            rows = rows,
                        ).toRemoteSnapshot()
                    }
                }

                override fun snapshot(terminalId: String): RemoteTerminalSnapshot? =
                    ptySessionManager.getInfo(terminalId)?.toRemoteSnapshot()

                override fun events(terminalId: String): kotlinx.coroutines.flow.Flow<RemoteTerminalOutput>? =
                    ptySessionManager.eventsFlow(terminalId)?.let { flow ->
                        kotlinx.coroutines.flow.flow {
                            flow.collect { ev ->
                                emit(RemoteTerminalOutput(kind = ev.type, data = ev.data, exitCode = ev.exitCode))
                            }
                        }
                    }

                override fun attachSubscriber(terminalId: String) = ptySessionManager.attachSubscriber(terminalId)

                override fun detachSubscriber(terminalId: String) = ptySessionManager.detachSubscriber(terminalId)

                override fun writeInput(terminalId: String, data: String): Boolean =
                    ptySessionManager.writeInput(terminalId, data)

                override fun resize(terminalId: String, cols: Int, rows: Int): Boolean =
                    ptySessionManager.resize(terminalId, cols, rows)

                override fun close(terminalId: String): Boolean =
                    ptySessionManager.kill(terminalId)
            },
        ).also { live ->
            scope.launch {
                live.remoteBots.collect { bots ->
                    _remoteBots.value = bots
                    _relayDevicesChangedBridge.tryEmit("bots")
                    if (superOrchestratorLazy.isInitialized()) {
                        runCatching { superOrchestrator.refreshBlueprints() }
                    }
                }
            }
            scope.launch {
                live.devices.collect {
                    _relayDevicesChangedBridge.tryEmit("devices")
                }
            }
            scope.launch {
                var seededProfileAccountId: String? = null
                live.state.collect { state ->
                    _relayDevicesChangedBridge.tryEmit("state:${state.name.lowercase()}")
                    if (state == io.github.sadami3066.sora.data.relay.RelayLiveState.Online) {
                        val accId = live.currentAccount()?.accountId
                        if (accId != null && accId != seededProfileAccountId && live.userProfile.value == null) {
                            val cur = settingsStore.current()
                            if (cur.userNickname.isNotBlank() || cur.userAvatar.isNotBlank()) {
                                seededProfileAccountId = accId
                                val normalized = cur.userAvatar.takeIf { it.isNotBlank() }
                                    ?.let { io.github.sadami3066.sora.data.relay.AvatarCodec.normalizeToDataUrl(it) }
                                val ts = cur.userProfileUpdatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                                if (cur.userProfileUpdatedAt == 0L) {
                                    runCatching { settingsStore.update { it.copy(userProfileUpdatedAt = ts) } }
                                }
                                scope.launch {
                                    runCatching {
                                        live.updateUserProfile(
                                            nickname = cur.userNickname,
                                            avatarDataUrl = normalized,
                                            clearAvatar = false,
                                            updatedAt = ts,
                                        )
                                    }
                                }
                            }
                        }
                    } else if (state == io.github.sadami3066.sora.data.relay.RelayLiveState.Disabled) {
                        seededProfileAccountId = null
                    }
                }
            }
            scope.launch {
                live.userProfile.collect { profile ->
                    if (profile == null) return@collect
                    val current = settingsStore.current()
                    val incomingAvatar = profile.avatarDataUrl.orEmpty()
                    if (profile.updatedAt > current.userProfileUpdatedAt &&
                        (profile.nickname != current.userNickname || incomingAvatar != current.userAvatar)
                    ) {
                        runCatching {
                            settingsStore.update { cur ->
                                if (profile.updatedAt > cur.userProfileUpdatedAt) {
                                    cur.copy(
                                        userNickname = profile.nickname,
                                        userAvatar = incomingAvatar,
                                        userProfileUpdatedAt = profile.updatedAt,
                                    )
                                } else {
                                    cur
                                }
                            }
                        }
                        _settingsChangedBridge.tryEmit("profile:${profile.updatedAt}")
                    }
                }
            }
            scope.launch {
                live.syncEvents.collect { evt ->
                    if (evt.kind == "model_changed") {
                        val wsId = "remote:${evt.deviceId}:${evt.botId}"
                        val sid = if (runtimeHostLazy.isInitialized()) runtimeHost.botSessionId(wsId) else null
                        if (sid != null) {
                            val parsedThinking = evt.thinkingLevel?.let { raw ->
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
                                sessionId = sid,
                                providerId = evt.provider,
                                modelId = evt.modelId,
                                thinkingLevel = parsedThinking,
                                peerSessionId = evt.sessionId,
                            )
                        }
                    }
                    _relaySyncEventsBridge.tryEmit(evt)
                    _relayDevicesChangedBridge.tryEmit("sync:${evt.kind}:${evt.botId}:${evt.sessionId.orEmpty()}")
                    if (evt.lastMessagePreview != null || evt.lastMessageAt != null) {
                        notifyBotsChanged("remote-preview")
                    }
                }
            }
            scope.launch {
                live.removedDevices.collect { deviceId ->
                    if (runtimeHostLazy.isInitialized()) {
                        runCatching { runtimeHost.closeRemoteDeviceSessions(deviceId) }
                    }
                    runCatching { RemoteWorkspaces.pruneRemoteMirrorDir(remoteWorkspaceRoot, deviceId) }
                    if (groupCoordinatorLazy.isInitialized()) {
                        runCatching { groupCoordinator.onDeviceRemoved(deviceId) }
                    }
                    if (superOrchestratorLazy.isInitialized()) {
                        runCatching { superOrchestrator.pruneRemovedDevice(deviceId) }
                    } else if (botDispatchTrackerLazy.isInitialized()) {
                        runCatching { botDispatchTracker.pruneRemovedDevice(deviceId) }
                    }
                    _relayDevicesChangedBridge.tryEmit("removed:$deviceId")
                    notifyBotsChanged("device-removed")
                }
            }
            scope.launch {
                live.signedOutEvents.collect {
                    if (runtimeHostLazy.isInitialized()) {
                        runCatching { runtimeHost.closeRemoteDeviceSessions(null) }
                    }
                    runCatching { RemoteWorkspaces.pruneRemoteMirrorDir(remoteWorkspaceRoot, null) }
                    if (groupCoordinatorLazy.isInitialized()) {
                        runCatching { groupCoordinator.onRelaySignedOut() }
                    }
                    _relayDevicesChangedBridge.tryEmit("signed-out")
                    notifyBotsChanged("relay-signed-out")
                }
            }
        }
    }
    val relayLive: RelayLive by relayLiveLazy
    val isRelayLiveInitialized: Boolean get() = relayLiveLazy.isInitialized()
    val isRelayMemorySyncInitialized: Boolean get() = relayMemorySyncLazy.isInitialized()

    private val bootstrapped = AtomicBoolean(false)
    private val daemonStarted = AtomicBoolean(false)
    private val shutdownStarted = AtomicBoolean(false)
    private val idleDebounceJobs = ConcurrentHashMap<String, Job>()
    private var memoryEventJob: Job? = null
    private var consolidationTickerJob: Job? = null

    suspend fun bootstrap() {
        if (!bootstrapped.compareAndSet(false, true)) return
        paths.ensureDirectories()
        settingsStore.ensureInitialized()
        botRegistry.ensureDefaultHomeBot()
        var previousLocalBots = botRegistry.listAllBots().associateBy { it.id }
        scope.launch {
            botsKvStore.entries.drop(1).collect {
                val currentBots = botRegistry.listAllBots()
                val currentIds = currentBots.mapTo(mutableSetOf()) { it.id }
                val removed = previousLocalBots.values.filter { !it.isHome && it.id !in currentIds }
                previousLocalBots = currentBots.associateBy { it.id }
                for (ws in removed) {
                    runCatching { botRegistry.policyStore.update(ws.cwd, WorkspaceToolPolicy(), emitCwdChange = false) }
                    if (superOrchestratorLazy.isInitialized()) {
                        runCatching {
                            superOrchestrator.setBotEnabledInSuper(
                                SuperRuntime.canonicalBotRef(currentSelfDeviceId(), ws.id),
                                false,
                            )
                        }
                    }
                }
                _relayDevicesChangedBridge.tryEmit("local_bots")
                notifyBotsChanged("local_bots")
                if (superOrchestratorLazy.isInitialized()) {
                    runCatching { superOrchestrator.refreshBlueprints() }
                }
                if (relayLiveLazy.isInitialized()) {
                    relayLive.refreshBots()
                }
            }
        }
        credentials.preloadAll()
        ensureConfiguredDefaultModel()
        val initialRelayAccount = relayStore.read()
        cachedRelayDeviceId = initialRelayAccount?.deviceId
        cachedDeviceId = initialRelayAccount?.deviceId ?: installationId.get()
        runCatching { groupCoordinator.listGroups() }
        runCatching { groupCoordinator.reconcileStaleRepliesOnStartup() }
        scope.launch {
            groupCoordinator.events.collect { evt ->
                if (evt is io.github.sadami3066.sora.runtime.GroupRuntimeEvent.GroupsChanged) {
                    if (superOrchestratorLazy.isInitialized()) {
                        runCatching { superOrchestrator.refreshBlueprints() }
                    }
                    notifyBotsChanged("groups")
                }
            }
        }
        scope.launch {
            runtimeHost.botPreviews.drop(1).collect {
                notifyBotsChanged("preview")
            }
        }
        scope.launch {
            relayStore.account.collect { acc ->
                cachedRelayDeviceId = acc?.deviceId
                cachedDeviceId = acc?.deviceId ?: installationId.get()
                val remoteName = acc?.deviceName?.trim()?.takeIf { it.isNotEmpty() }
                if (remoteName != null && remoteName != settingsStore.current().deviceName) {
                    runCatching { settingsStore.update { it.copy(deviceName = remoteName) } }
                }
            }
        }
        memoryStore.ensure()
        runtimeHost.ensureStarted()
        extensionRegistry.refreshStaticCatalogs()
        startMemoryObservers()
    }

    suspend fun startDaemonServices() {
        bootstrap()
        if (!daemonStarted.compareAndSet(false, true)) return
        if (!relayKvStore.readAll().containsKey("allowRemote")) {
            relayStore.setAllowRemote(true)
        }
        superOrchestrator.bindTimerHandler()
        timerService.start()
        scope.launch {
            val seenDelivered = ConcurrentHashMap<String, Long>()
            timerService.timers.value.forEach { t ->
                t.lastDeliveredAt?.let { seenDelivered[t.id] = it }
            }
            timerService.timers.collect { list ->
                for (t in list) {
                    val delivered = t.lastDeliveredAt ?: continue
                    val prev = seenDelivered.put(t.id, delivered)
                    if (prev != null && delivered > prev || (prev == null && delivered > System.currentTimeMillis() - 30_000L)) {
                        val sessionIdForInbox = if (SuperRuntime.isSuperManagedTimerTarget(t.targetBotId)) {
                            t.targetBotId
                        } else {
                            runtimeHost.botSessionId(t.targetBotId)
                        }
                        inboxStore.record(
                            source = "timer",
                            title = t.name,
                            summary = t.prompt.take(240),
                            botId = t.targetBotId,
                            sessionId = sessionIdForInbox,
                        )
                    }
                }
            }
        }
        scope.launch {
            goalService.terminalEvents.collect { evt ->
                val summary = when {
                    evt.completed -> "目标已完成：${evt.objective}"
                    evt.blockedReason == GoalService.ROUND_LIMIT_REASON -> "目标已达轮次上限：${evt.objective}"
                    !evt.blockedReason.isNullOrBlank() -> "目标等待处理（${evt.blockedReason}）：${evt.objective}"
                    else -> evt.objective
                }
                inboxStore.record(
                    source = "goal",
                    title = if (evt.completed) "目标已完成" else "目标已暂停",
                    summary = summary.take(240),
                    sessionId = evt.sessionId,
                )
            }
        }
        relayLive.start()
        relayMemorySync.start()
        scope.launch {
            runCatching {
                botDispatchTracker.ensure()
                if (botDispatchTracker.activeDispatches.value.isNotEmpty()) {
                    superOrchestrator.ensureStarted()
                }
            }
        }
        consolidationTickerJob = scope.launch {
            while (isActive) {
                val hours = memoryPreferencesStore.read().coldConsolidationHours.coerceIn(0, 168)
                if (hours > 0) {
                    memoryAgentService.runConsolidationFromWorker()
                }
                ptySessionManager.pruneIdleAndDead()
                delay(5 * 60_000L)
            }
        }
    }

    suspend fun onSystemWake() {
        if (relayLiveLazy.isInitialized()) {
            runCatching { relayLive.reconnectNow(forceCycle = true) }
        }
        if (timerServiceLazy.isInitialized()) {
            runCatching { timerService.onSystemWake() }
        }
        if (superOrchestratorLazy.isInitialized()) {
            runCatching { superOrchestrator.refreshBlueprints() }
        }
    }

    suspend fun reloadAll(preferredProviderId: String? = null) {
        settingsStore.reload()
        botRegistry.reload()
        relayKvStore.reload()
        memoryPrefsKvStore.reload()
        (secretStore as? EncryptedFileSecretStore)?.reload()
        customProviderStore.reload()
        extensionRegistry.reload()
        providerCatalog.updateCustomProviders(customProviderStore.entries.value.map { it.toProviderConfig() })
        val customProviders = providerCatalog.customSdkProviders()
        credentials.preloadAll()
        ensureConfiguredDefaultModel(preferredProviderId = preferredProviderId)
        val relId = relayStore.read()?.deviceId
        cachedRelayDeviceId = relId
        cachedDeviceId = relId ?: installationId.get()
        if (runtimeHostLazy.isInitialized()) {
            runtimeHost.syncCustomProviders(customProviders)
            runtimeHost.reconfigure()
            if (relayLiveLazy.isInitialized()) {
                val configured = configuredProviderIds()
                if (configured.isNotEmpty()) {
                    runCatching {
                        for (ws in runtimeHost.workspaces()) {
                            if (ws.remote != null) continue
                            val sid = runtimeHost.botSessionId(ws.id) ?: continue
                            val model = runtimeHost.sessionModel(sid) ?: continue
                            if (model.providerId in configured) {
                                relayLive.emitSyncEvent(
                                    io.github.sadami3066.sora.data.relay.RelaySyncEvent(
                                        kind = "model_changed",
                                        botId = ws.id,
                                        sessionId = sid,
                                        provider = model.providerId,
                                        modelId = model.modelId,
                                        thinkingLevel = model.thinkingLevel.name.lowercase(),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        localSuperThreadEngine?.let { engine ->
            engine.syncCustomProviders(customProviders)
            engine.reconfigure()
        }
        if (relayLiveLazy.isInitialized()) {
            relayLive.refreshBots()
        }
        if (superOrchestratorLazy.isInitialized()) {
            runCatching { superOrchestrator.refreshBlueprints() }
            runCatching { superOrchestrator.syncDefaultModel(settingsStore.read()) }
        }
        notifySettingsChanged("reload")
        notifyBotsChanged("reload")
    }

    fun registerCreatedRemoteBot(bot: RemoteBot) {
        val current = _remoteBots.value
        if (current.any { it.deviceId == bot.deviceId && it.botId == bot.botId }) return
        _remoteBots.value = current + bot
    }

    fun configuredProviderIds(): Set<String> {
        val stored = credentials.authKinds.value.keys
        val envSummaryDetected = providerCatalog.summaries.mapNotNull { summary ->
            val fallback = HostSecretEnv.envSecretFallback("api_key_", summary.id)
            summary.id.takeIf { !fallback.isNullOrBlank() }
        }.toSet()
        val envDynamicDetected = HostSecretEnv.envSecretEntries("api_key_").keys
        val custom = customProviderStore.entries.value.map { it.id }.toSet()
        return stored + envSummaryDetected + envDynamicDetected + custom
    }

    suspend fun expandPromptCommand(cwd: String, rawText: String): String {
        val text = rawText.trim()
        if (!text.startsWith("/")) return rawText
        val body = text.removePrefix("/").trim()
        val space = body.indexOf(' ')
        val commandName = if (space < 0) body else body.substring(0, space)
        val args = if (space < 0) "" else body.substring(space + 1).trim()
        val effectiveCwd = resolveOwnerCwd(cwd)?.takeIf { it.isNotBlank() }
            ?: paths.defaultWorkspaceDir.absolutePath
        val disabled = settingsStore.current().disabledExtensions.toSet()
        if (commandName.startsWith("skill:")) {
            val skillName = commandName.removePrefix("skill:")
            if ("skill:$skillName" in disabled) return rawText
            val (policy, _) = resolvePolicyForCwdSync(effectiveCwd)
            if (skillName !in policy.enabledSkills(setOf(skillName))) return rawText
            val expansion = skillCatalog.expand(effectiveCwd, skillName, args)
            if (expansion != null) return expansion.prompt
        }
        if ("prompt:$commandName" in disabled) return rawText
        extensionRegistry.findPromptTemplate(commandName)?.let { template ->
            return template.render(args)
        }
        return rawText
    }

    suspend fun shutdown() {
        if (!shutdownStarted.compareAndSet(false, true)) return
        runCatching { consolidationTickerJob?.cancel() }
        runCatching { memoryEventJob?.cancel() }
        idleDebounceJobs.values.forEach { runCatching { it.cancel() } }
        idleDebounceJobs.clear()
        if (relayMemorySyncLazy.isInitialized()) runCatching { relayMemorySync.stop() }
        if (relayLiveLazy.isInitialized()) runCatching { relayLive.stop() }
        if (timerServiceLazy.isInitialized()) runCatching { timerService.stop() }
        if (jobRegistryLazy.isInitialized()) {
            runCatching { jobRegistry.stopAllRunning() }
        }
        if (superOrchestratorLazy.isInitialized()) {
            runCatching { superOrchestrator.abortSuper() }
        }
        if (runtimeHostLazy.isInitialized()) {
            runCatching {
                runtimeHost.busySessionIds.value.forEach { sid -> runtimeHost.stop(sid) }
            }
            runCatching { runtimeHost.closeAllSessions() }
        }
        runCatching { ptySessionManager.shutdownAll() }
        platform.cleanupAllChildProcesses()
        scope.cancel()
        runCatching { memoryStore.close() }
        runCatching {
            httpClient.dispatcher.executorService.shutdownNow()
            httpClient.connectionPool.evictAll()
        }
    }

    fun currentSelfDeviceId(): String =
        (if (relayLiveLazy.isInitialized()) relayLive.currentAccount()?.deviceId else null)
            ?.takeIf { it.isNotBlank() }
            ?: cachedRelayDeviceId?.takeIf { it.isNotBlank() }
            ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID

    private fun currentPersonalization(): Personalization {
        val s = settingsStore.current()
        return Personalization(
            nickname = s.userNickname,
            instruction = s.customSystemInstruction,
        )
    }

    fun superRouterWorkspaceDir(): File = File(paths.superDir, "router/workspace")

    private suspend fun buildLocalEngine(cwd: File, botId: String? = null): PiSessionEngine {
        val explicitBot = botId?.let { botRegistry.findBotById(it) }
        val ownerCwd = explicitBot?.cwd ?: (resolveOwnerCwd(cwd.absolutePath) ?: cwd.absolutePath)
        val resolved = botRegistry.resolveForCwd(File(ownerCwd))
        val disabledExt = settingsStore.current().disabledExtensions.toSet()
        val exclusions = exclusionsForCwd(ownerCwd, resolved.policy, disabledExt)
        return PiSessionEngine(
            workspace = cwd,
            agentDir = paths.homeDir,
            credentials = credentials,
            transport = httpTransport,
            hostEnvironment = hostEnvironmentProvider,
            providers = providerCatalog,
            personalization = { currentPersonalization() },
            sharedStorage = { false },
            excludedSkills = exclusions.skills,
            excludedMcpServers = exclusions.mcpServers,
            excludedSkillsProvider = {
                val latestPolicy = resolvePolicyForCwdSync(ownerCwd).first
                exclusionsForCwd(
                    ownerCwd,
                    latestPolicy,
                    settingsStore.current().disabledExtensions.toSet(),
                ).skills
            },
            excludedMcpServersProvider = {
                val latestPolicy = resolvePolicyForCwdSync(ownerCwd).first
                exclusionsForCwd(
                    ownerCwd,
                    latestPolicy,
                    settingsStore.current().disabledExtensions.toSet(),
                ).mcpServers
            },
            toolContext = appToolContext,
            memory = memoryStore,
            memoryScope = { resolvePolicyForCwdSync(ownerCwd).first.effectiveMemoryScope() },
            awaitMemoryReady = { memoryAgentService.awaitHighPriority(1_500L) },
            enableReadOnlyQueryTools = true,
            hooks = RuntimeHooks(
                onSessionBound = {
                    memoryAgentService.launchConsolidationIfDue()
                    memoryAgentService.launchRetryPending()
                },
            ),
            compactionSettingsProvider = {
                CompactionSettings(enabled = true, triggerRatio = settingsStore.current().compactionTriggerPercent / 100.0)
            },
            promptAppDataDir = paths.homeDir,
            promptResourceCwd = cwd.absolutePath.toPath(),
            extraSkillDirs = externalSkillDirs,
            extraSystemPromptSectionsProvider = {
                botId?.let { groupCoordinator.buildGroupPromptSections(it, ownerCwd) }.orEmpty()
            },
            extraToolsProvider = {
                botId?.let { groupCoordinator.buildGroupToolsForLocalBot(it, cwd.absolutePath) }.orEmpty()
            },
        )
    }

    private val desktopBrowserBridge = DesktopBrowserBridgeClient(paths.homeDir)

    fun isDesktopBrowserReady(): Boolean = desktopBrowserBridge.isAvailable()

    private fun isBrowserToolAllowedForCwd(cwd: String?): Boolean {
        val (policy, _) = resolvePolicyForCwdSync(cwd)
        return policy.effectiveBrowserTools(defaultEnabled = true)
    }

    private fun policyCwdForBinding(binding: SessionBinding): String? =
        binding.current()?.botId?.let { botRegistry.findCachedBotById(it)?.cwd } ?: binding.current()?.cwd

    private fun resolvePolicyForBindingSync(binding: SessionBinding): Pair<WorkspaceToolPolicy, Boolean> =
        resolvePolicyForCwdSync(policyCwdForBinding(binding))

    fun resolveOwnerCwd(cwd: String?): String? =
        cwd?.takeIf { it.isNotBlank() }?.let { paths.normalizePath(it) }

    fun resolvePolicyForCwdSync(cwd: String?): Pair<WorkspaceToolPolicy, Boolean> =
        botRegistry.resolvePolicySync(resolveOwnerCwd(cwd))

    private fun builtInTools(binding: SessionBinding): List<CodingTool> = buildList {
        val (policy, _) = resolvePolicyForBindingSync(binding)
        if (policy.isBaseToolEnabled("present")) {
            add(
                presentTool(
                    miniappLookup = miniappLookup(miniappStore),
                    miniappsEnabled = false,
                    session = { binding.current() },
                    cardExists = { cardId -> binding.hasCardToolResult(cardId) },
                ),
            )
        }
        if (policy.isBaseToolEnabled("todo_write")) {
            add(
                todoWriteTool(
                    sessionId = { binding.current()?.sessionId },
                    post = { sid, type, payload, text ->
                        runtimeHost.postPluginMessage(sid, type, payload, text, display = true)
                    },
                ),
            )
        }
        val disabled = settingsStore.current().disabledExtensions.toSet()
        if ("builtin:web" !in disabled) {
            addAll(webTools(webProvider).filter { policy.isBaseToolEnabled(it.name) })
            addAll(
                desktopBrowserTools(
                    bridge = desktopBrowserBridge,
                    binding = binding,
                    isAllowed = { isBrowserToolAllowedForCwd(policyCwdForBinding(binding)) },
                ),
            )
        }
        if ("builtin:planning" !in disabled) {
            if (policy.isBaseToolEnabled("goal")) {
                addAll(
                    goalTools(
                        binding = binding,
                        service = goalService,
                        runningJobsCount = { sid ->
                            if (jobRegistryLazy.isInitialized()) jobRegistry.runningSnapshots(sid).size else 0
                        },
                    ),
                )
            }
            if (policy.isBaseToolEnabled("job")) {
                addAll(jobTools(binding, jobRegistry))
            }
            if (policy.isBaseToolEnabled("timer")) {
                addAll(timerTools(timerService, binding, hasCalendarTool = false))
            }
        }
        if ("builtin:memory" !in disabled) {
            addAll(
                memoryTools(
                    store = memoryStore,
                    agentService = memoryAgentService,
                    scope = {
                        resolvePolicyForBindingSync(binding).first.effectiveMemoryScope()
                    },
                    allowDispatch = {
                        val (p, isHome) = resolvePolicyForBindingSync(binding)
                        p.effectiveMemoryDispatch(isHome)
                    },
                    sessionId = { binding.current()?.sessionId },
                    isSessionExcluded = ::isSessionMemoryDisabled,
                ),
            )
        }
    }

    fun findRemoteBotByWorkspaceId(workspaceId: String): RemoteBot? =
        _remoteBots.value.firstOrNull { RemoteWorkspaces.workspaceId(it) == workspaceId }

    suspend fun listMergedBots(): List<io.github.sadami3066.sora.runtime.RuntimeWorkspace> =
        botRegistry.listAllBots() + RemoteWorkspaces.workspaces(remoteWorkspaceRoot, _remoteBots.value)

    private val remoteHydrateLocks = ConcurrentHashMap<String, Mutex>()

    suspend fun syncRemoteBotHistoryIfNeeded(bot: io.github.sadami3066.sora.runtime.RuntimeWorkspace): Boolean {
        val remote = bot.remote ?: return false
        val isOnline = _remoteBots.value.any {
            it.deviceId == remote.deviceId && it.botId == remote.botId && it.online
        }
        if (!isOnline) return false
        val currentSessionId = runtimeHost.botSessionId(bot.id)
        if (currentSessionId != null &&
            (currentSessionId in runtimeHost.busySessionIds.value ||
                io.github.sadami3066.sora.remote.RemoteSessionRegistry.isPassiveStreaming(currentSessionId))
        ) {
            return true
        }
        val lock = remoteHydrateLocks.computeIfAbsent(bot.id) { Mutex() }
        return lock.withLock {
            val activeId = runtimeHost.botSessionId(bot.id)
            if (activeId != null &&
                (activeId in runtimeHost.busySessionIds.value ||
                    io.github.sadami3066.sora.remote.RemoteSessionRegistry.isPassiveStreaming(activeId))
            ) {
                return@withLock true
            }
            val outcome = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                relayLive.getRemoteHistory(remote.deviceId, remote.botId)
            } ?: return@withLock false
            when (outcome) {
                is io.github.sadami3066.sora.data.relay.RemoteHistoryOutcome.Ok -> {
                    val opened = runtimeHost.openBotSession(bot.id)
                    val existingSummary = ConversationSummary(
                        id = opened.sessionId,
                        title = outcome.history.title.orEmpty(),
                        updatedAt = System.currentTimeMillis(),
                        filePath = opened.filePath.orEmpty(),
                        cwd = opened.cwd,
                    )
                    val materialized = withContext(Dispatchers.IO) {
                        io.github.sadami3066.sora.remote.RemoteSessionBrowser.materializeHistoryInPlaceDetailed(
                            runtime = runtimeHost,
                            agentDir = paths.homeDir,
                            workspace = bot,
                            history = outcome.history,
                            existingSummary = existingSummary,
                        )
                    }
                    val activeOpened = if (materialized.updated) runtimeHost.openBotSession(bot.id) else opened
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

    private fun toRemoteSessionTarget(bot: RemoteBot): RemoteSessionTarget = RemoteSessionTarget(
        deviceId = bot.deviceId,
        deviceName = bot.deviceName,
        botId = bot.botId,
        botName = bot.botName,
        isOnline = {
            _remoteBots.value.any { cur ->
                cur.deviceId == bot.deviceId && cur.botId == bot.botId && cur.online
            }
        },
    )

    private fun remoteTargetFor(cwd: String): RemoteSessionTarget? {
        val normCwd = paths.normalizePath(cwd)
        val bot = _remoteBots.value.firstOrNull { candidate ->
            paths.normalizePath(RemoteWorkspaces.directory(remoteWorkspaceRoot, candidate).absolutePath) == normCwd
        } ?: return null
        return toRemoteSessionTarget(bot)
    }

    private suspend fun normalizeImageFile(file: File): ImagePart? = withContext(Dispatchers.IO) {
        if (!file.isFile || file.length() <= 0L || file.length() > 10L * 1024L * 1024L) return@withContext null
        val mime = when (file.extension.lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> return@withContext null
        }
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@withContext null
        ImagePart(
            data = Base64.getEncoder().encodeToString(bytes),
            mimeType = mime,
            path = file.absolutePath,
        )
    }

    private suspend fun buildRemoteBlueprints(): List<io.github.sadami3066.sora.runtime.BotBlueprint> {
        botDispatchTracker.ensure()
        val selfId = currentSelfDeviceId()
        val groupsByBotRef = groupCoordinator.groups.value
            .flatMap { g -> g.memberBotRefs.map { ref -> ref to g } }
            .toMap()
        return _remoteBots.value.map { rb ->
            val caps = rb.botCapabilities
            val canonicalRef = SuperRuntime.canonicalBotRef(rb.deviceId, rb.botId)
            val group = groupsByBotRef[canonicalRef]
            val enabled = (rb.enabledInSuper ?: true) && botDispatchTracker.isBotEnabled(canonicalRef, selfId)
            val busy = botDispatchTracker.activeDispatchForBot(canonicalRef) != null
            io.github.sadami3066.sora.runtime.BotBlueprint(
                ref = canonicalRef,
                botId = rb.botId,
                name = rb.botName,
                avatar = AvatarCodec.normalizeToDataUrl(rb.avatar),
                intro = rb.intro,
                deviceId = rb.deviceId,
                deviceName = rb.deviceName,
                online = rb.online,
                capabilities = io.github.sadami3066.sora.runtime.BotCapabilitiesSummary(
                    skills = caps?.skills.orEmpty(),
                    plugins = caps?.plugins.orEmpty(),
                    mcpServers = caps?.mcpServers.orEmpty(),
                    screenTools = caps?.screenTools ?: false,
                    miniappTools = caps?.miniappTools ?: false,
                    browserTools = caps?.browserTools ?: false,
                    memoryDispatch = caps?.memoryDispatch ?: false,
                    memoryScope = caps?.memoryScope?.let { MemoryAccessScope.fromWire(it) }
                        ?: MemoryAccessScope.PERSONAL,
                    disabledBaseTools = caps?.disabledBaseTools.orEmpty(),
                    systemShell = caps?.systemShell,
                ),
                enabledInSuper = enabled,
                busy = busy,
                groupId = group?.id,
                groupName = group?.name,
                groupWorkingDir = group?.workingDir?.takeIf { it.deviceId == rb.deviceId }?.path,
            )
        }
    }

    private suspend fun buildLocalBlueprints(): List<io.github.sadami3066.sora.runtime.BotBlueprint> {
        botDispatchTracker.ensure()
        val selfId = currentSelfDeviceId()
        val bots = botRegistry.listAllBots()
        val deviceName = settingsStore.current().deviceName
        val disabledExt = settingsStore.current().disabledExtensions.toSet()
        val groupsByBotRef = groupCoordinator.groups.value
            .flatMap { g -> g.memberBotRefs.map { ref -> ref to g } }
            .toMap()
        return bots.map { ws ->
            val resolved = botRegistry.resolveForCwd(File(ws.cwd))
            val ext = extensionRegistry.snapshot(ws.cwd)
            val allSkills = ext.skills.map { it.name }.sorted()
            val allMcp = ext.mcp.servers.filterValues { it.enabled }.keys.sorted()
            val exclusions = exclusionsForCwd(ws.cwd, resolved.policy, disabledExt)
            val canonicalRef = SuperRuntime.canonicalBotRef(selfId, ws.id)
            val group = groupsByBotRef[canonicalRef]
            val enabled = ws.enabledInSuper && botDispatchTracker.isBotEnabled(canonicalRef, selfId)
            val activeSessionId = if (runtimeHostLazy.isInitialized()) runtimeHost.botSessionId(ws.id) else null
            val busy = (activeSessionId != null && activeSessionId in runtimeHost.busySessionIds.value) ||
                botDispatchTracker.activeDispatchForBot(canonicalRef) != null
            io.github.sadami3066.sora.runtime.BotBlueprint(
                ref = canonicalRef,
                botId = ws.id,
                name = ws.name,
                avatar = AvatarCodec.normalizeToDataUrl(ws.avatar),
                intro = ws.intro.orEmpty(),
                deviceId = selfId,
                deviceName = deviceName,
                online = true,
                capabilities = io.github.sadami3066.sora.runtime.BotCapabilitiesSummary(
                    skills = allSkills.filterNot { it in exclusions.skills },
                    plugins = emptyList(),
                    mcpServers = allMcp.filterNot { it in exclusions.mcpServers },
                    screenTools = false,
                    miniappTools = false,
                    browserTools = desktopBrowserBridge.isAvailable() &&
                        resolved.policy.effectiveBrowserTools(defaultEnabled = true),
                    memoryDispatch = resolved.policy.effectiveMemoryDispatch(ws.isHome),
                    memoryScope = resolved.policy.effectiveMemoryScope(),
                    disabledBaseTools = resolved.policy.disabledBaseTools.sorted(),
                ),
                enabledInSuper = enabled,
                defaultModel = ws.defaultModel ?: settingsStore.read(),
                busy = busy,
                groupId = group?.id,
                groupName = group?.name,
                groupWorkingDir = group?.workingDir?.takeIf { it.deviceId == selfId }?.path,
            )
        }
    }

    private data class ResolvedExclusions(
        val skills: Set<String>,
        val mcpServers: Set<String>,
    )

    private suspend fun exclusionsForCwd(
        cwd: String,
        policy: io.github.sadami3066.sora.data.WorkspaceToolPolicy,
        disabledExtensions: Set<String>,
    ): ResolvedExclusions {
        val skills = runCatching { skillCatalog.list(cwd).map { it.name }.toSet() }.getOrDefault(emptySet())
        val enabledSkills = policy.enabledSkills(skills).filterNot { "skill:$it" in disabledExtensions }.toSet()
        val mcpServers = runCatching { mcpConfigStore.load().servers.keys }.getOrDefault(emptySet())
        val enabledMcp = policy.enabledMcpServers(mcpServers).filterNot { "mcp:$it" in disabledExtensions }.toSet()
        return ResolvedExclusions(
            skills = skills - enabledSkills,
            mcpServers = mcpServers - enabledMcp,
        )
    }

    private suspend fun isSessionMemoryDisabled(sessionId: String): Boolean {
        if (sessionId == SuperRuntime.SUPER_THREAD_SESSION_ID || sessionId == "super-main" || sessionId == "__super__") {
            return false
        }
        if (runtimeHost.isSessionMemoryExcluded(sessionId)) return true
        val botSandbox = runtimeHost.botIdForSession(sessionId)?.let { botRegistry.findBotById(it)?.cwd }
        val cwd = botSandbox ?: runtimeHost.sessionCwd(sessionId) ?: return false
        val ownerCwd = resolveOwnerCwd(cwd) ?: cwd
        return botRegistry.policyForCwd(ownerCwd).effectiveMemoryScope() == MemoryAccessScope.OFF
    }

    suspend fun applyPolicyChangeForCwd(changedCwd: String, emitRelaySync: Boolean = true) {
        val normChanged = runCatching { paths.normalizePath(changedCwd) }.getOrDefault(changedCwd)
        val bot = botRegistry.listAllBots().firstOrNull {
            runCatching { paths.normalizePath(it.cwd) }.getOrDefault(it.cwd) == normChanged
        }
        val policy = resolvePolicyForCwdSync(changedCwd).first
        if (!policy.isBaseToolEnabled("goal") && bot != null && runtimeHostLazy.isInitialized()) {
            runCatching {
                runtimeHost.botSessionId(bot.id)?.let { sid ->
                    goalService.pauseSessions(listOf(sid))
                }
            }
        }
        if (runtimeHostLazy.isInitialized() && bot != null) {
            runCatching { runtimeHost.reconfigureBot(bot.id) }
        }
        if (superOrchestratorLazy.isInitialized()) {
            runCatching { superOrchestrator.refreshBlueprints() }
        }
        if (relayLiveLazy.isInitialized()) {
            relayLive.refreshBots()
            if (emitRelaySync && bot != null) {
                relayLive.emitSyncEvent(
                    io.github.sadami3066.sora.data.relay.RelaySyncEvent(
                        kind = "capabilities_changed",
                        botId = bot.id,
                    ),
                )
            }
        }
        notifyBotsChanged("policy:${bot?.id ?: "cwd"}")
    }

    private suspend fun readMemoryGuidance(): String? = withContext(Dispatchers.IO) {
        val docFile = listOf("AGENTS.override.md", "AGENTS.md")
            .map { File(paths.memoryDir, it) }
            .firstOrNull { it.isFile && it.canRead() }
            ?: return@withContext null
        runCatching { docFile.readText(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() } }.getOrNull()
    }

    private fun startMemoryObservers() {
        scope.launch {
            botRegistry.policyStore.cwdChanges.collect { changedCwd ->
                runCatching { applyPolicyChangeForCwd(changedCwd, emitRelaySync = false) }
            }
        }
        memoryEventJob = scope.launch {
            runtimeHost.events.collect { sessionEvent ->
                when (val event = sessionEvent.event) {
                    is RuntimeEvent.PluginCustomMessage -> {
                        val card = runCatching {
                            cardJson.decodeFromString(AnswerCardPayload.serializer(), event.payload)
                        }.getOrNull()
                        if (card != null) {
                            extensionRegistry.emitAnswerCard(card)
                        }
                    }
                    is RuntimeEvent.RunStarted -> idleDebounceJobs.remove(sessionEvent.sessionId)?.cancel()
                    is RuntimeEvent.RunFinished -> {
                        val sid = sessionEvent.sessionId
                        idleDebounceJobs.remove(sid)?.cancel()
                        idleDebounceJobs[sid] = scope.launch {
                            val currentJob = kotlin.coroutines.coroutineContext[Job]
                            try {
                                val debounceMs = memoryPreferencesStore.read()
                                    .hotIdleDebounceSeconds
                                    .coerceIn(15, 600) * 1_000L
                                delay(debounceMs)
                                val branch = runtimeHost.sessionBranch(sid)
                                memoryAgentService.launchIdleSession(
                                    sessionId = sid,
                                    sessionFile = branch?.first,
                                    entries = branch?.second,
                                )
                            } finally {
                                if (currentJob != null) {
                                    idleDebounceJobs.remove(sid, currentJob)
                                }
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
        scope.launch {
            runtimeHost.sdkEvents.collect { event ->
                if (event.event is SessionEvent.CompactionStarted) {
                    try {
                        val branch = runtimeHost.sessionBranch(event.sessionId)
                        if (branch != null) {
                            memoryAgentService.launchCompactionSession(event.sessionId, branch.first, branch.second)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        logWarn("SoraController", "compaction snapshot refresh failed: ${error.message}")
                    }
                }
            }
        }
        scope.launch {
            runtimeHost.sessionClosures.collect { closure ->
                idleDebounceJobs.remove(closure.sessionId)?.cancel()
                if (closure.reason == SessionCloseReason.Idle || closure.reason == SessionCloseReason.Closed) {
                    memoryAgentService.launchSessionClose(closure.sessionId)
                } else {
                    memoryAgentService.discardCaptured(closure.sessionId)
                }
            }
        }
    }

    private class DeferredCoordinator(
        private val delegate: () -> MemoryConsolidationCoordinator,
    ) : MemoryConsolidationCoordinator {
        override suspend fun prepareForConsolidation(
            forceManual: Boolean,
            minIntervalMs: Long,
        ): ConsolidationLeaseResult = delegate().prepareForConsolidation(forceManual, minIntervalMs)

        override suspend fun onConsolidationCompleted(leaseId: String?, finishedAt: Long) {
            delegate().onConsolidationCompleted(leaseId, finishedAt)
        }

        override suspend fun onConsolidationFinished(leaseId: String?) {
            delegate().onConsolidationFinished(leaseId)
        }
    }

    private companion object {
        val DESKTOP_SUPER_PLATFORM_PROFILE = SuperPlatformProfile(
            deviceNoun = "this computer",
            hasCalendar = false,
            hasScreenAutomation = false,
            hasMiniapps = false,
            hasPlugins = false,
            isDesktop = true,
        )
    }
}

private fun TerminalInfo.toRemoteSnapshot(): RemoteTerminalSnapshot = RemoteTerminalSnapshot(
    id = id,
    botId = botId,
    cwd = cwd,
    shell = shell,
    alive = alive,
    exitCode = exitCode,
    createdAt = createdAt,
    history = history,
)
