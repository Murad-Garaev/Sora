package io.github.sadami3066.sora.graph

import io.github.sadami3066.sora.BuildConfig
import io.github.sadami3066.sora.sdk.ai.http.defaultClient
import io.github.sadami3066.sora.sdk.ai.http.okHttpTransport
import io.github.sadami3066.sora.sdk.mcp.oauth.FileMcpTokenStore
import io.github.sadami3066.sora.sdk.mcp.oauth.defaultMcpAuthFile
import io.github.sadami3066.sora.core.ModelSelection
import io.github.sadami3066.sora.data.AgentDocStore
import io.github.sadami3066.sora.data.AppPreferences
import io.github.sadami3066.sora.data.appHomeDirectory
import io.github.sadami3066.sora.data.BundledSkills
import io.github.sadami3066.sora.data.CustomProviderStore
import io.github.sadami3066.sora.data.DownloadRouteSelector
import io.github.sadami3066.sora.data.toProviderConfig
import io.github.sadami3066.sora.data.FileAttachmentStore
import io.github.sadami3066.sora.data.HostFiles
import io.github.sadami3066.sora.data.FontPreferences
import io.github.sadami3066.sora.data.LinuxSettingsStore
import io.github.sadami3066.sora.data.StorageMountStore
import io.github.sadami3066.sora.data.WorkspaceToolPolicyStore
import io.github.sadami3066.sora.data.OverlayEntryPreferences
import io.github.sadami3066.sora.data.PersonalizationStore
import io.github.sadami3066.sora.data.ShareStaging
import io.github.sadami3066.sora.data.SkillRepository
import io.github.sadami3066.sora.data.ThemePreferences
import io.github.sadami3066.sora.data.VoicePreferences
import io.github.sadami3066.sora.data.relay.RelayClient
import io.github.sadami3066.sora.data.relay.RelayController
import io.github.sadami3066.sora.data.relay.RelayStore
import io.github.sadami3066.sora.data.WebSearchSettingsStore
import io.github.sadami3066.sora.data.isSharedStorageGranted
import io.github.sadami3066.sora.plugin.AndroidPluginStrings
import io.github.sadami3066.sora.plugin.host.services.PluginBusImpl
import io.github.sadami3066.sora.runtime.ApiKeyStore
import io.github.sadami3066.sora.runtime.EncryptedSecretStore
import io.github.sadami3066.sora.runtime.GoalService
import io.github.sadami3066.sora.runtime.InstallationIdStore
import io.github.sadami3066.sora.runtime.McpConfigStore
import io.github.sadami3066.sora.runtime.McpOAuthService
import io.github.sadami3066.sora.runtime.McpServerProbe
import io.github.sadami3066.sora.runtime.ModelConfigStore
import io.github.sadami3066.sora.runtime.OAuthCredentialStore
import io.github.sadami3066.sora.runtime.ProviderCatalog
import io.github.sadami3066.sora.runtime.ProviderOAuthService
import io.github.sadami3066.sora.runtime.QuestionCenter
import io.github.sadami3066.sora.runtime.QuestionPersistence
import io.github.sadami3066.sora.runtime.SdkCredentialStore
import io.github.sadami3066.sora.runtime.SkillCatalog
import io.github.sadami3066.sora.runtime.TimerStore
import io.github.sadami3066.sora.runtime.MiniappStore
import io.github.sadami3066.sora.runtime.WorkspaceStore
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath

internal class DataGraph(private val deps: DataGraphDeps) {
    val homeDir: File = appHomeDirectory(deps.appContext).apply { mkdirs() }
    val botsDir: File = File(deps.appContext.filesDir, "bots").apply { mkdirs() }
    val workspacesDir: File get() = botsDir
    val agentDir: File = File(deps.appContext.filesDir, "agent").apply { mkdirs() }

    val jobWake = MutableStateFlow(true)
    val sharedStorage = MutableStateFlow(false)

    val secretStore = EncryptedSecretStore(deps.appContext)
    val apiKeyStore = ApiKeyStore(secretStore)
    val oauthCredentialStore = OAuthCredentialStore(secretStore)
    val modelConfigStore = ModelConfigStore(deps.appContext)
    val hostFiles = HostFiles(deps.hostEnvironmentProvider, deps.stagingRoot)
    val attachmentStore = FileAttachmentStore(deps.appContext, homeDir, hostFiles) { sharedStorage.value }
    val linuxSettings = LinuxSettingsStore(deps.appContext)
    val storageMountStore = StorageMountStore(File(deps.appContext.filesDir, "storage-mounts.json"))
    val workspaceToolPolicies = WorkspaceToolPolicyStore(File(deps.appContext.filesDir, "workspace-tool-policies.json"))
    val relayStore = RelayStore(deps.appContext)
    val relayClient = RelayClient(platform = "android", appVersion = BuildConfig.VERSION_NAME)
    val relayController = RelayController(
        store = relayStore,
        enroller = relayClient,
        scope = deps.scope,
    )
    val themePreferences = ThemePreferences(deps.appContext)
    val appPreferences = AppPreferences(deps.appContext)
    val voicePreferences = VoicePreferences(deps.appContext)
    val overlayEntryPreferences = OverlayEntryPreferences(deps.appContext)
    val shareStaging = ShareStaging(deps.uiContext)
    val personalizationStore = PersonalizationStore(deps.appContext)
    val fontPreferences = FontPreferences(deps.appContext)

    val httpTransport = okHttpTransport(
        defaultClient().newBuilder()
            .readTimeout(90, TimeUnit.SECONDS)
            .build(),
    )
    val downloadRouteSelector = DownloadRouteSelector.shared()
    val credentials = SdkCredentialStore(apiKeyStore, oauthCredentialStore, deps.scope)
    val customProviderStore = CustomProviderStore(File(agentDir, "models.json"))
    val providerCatalog = ProviderCatalog(
        httpTransport,
        credentials,
        customProviderStore.entries.value.map { entry -> entry.toProviderConfig() },
    )
    val modelSelection = ModelSelection(providerCatalog, modelConfigStore)
    val installationId = InstallationIdStore(agentDir)
    val providerOAuthService = ProviderOAuthService(
        credentials = credentials,
        transport = httpTransport,
        deviceId = { installationId.get() },
    )
    val mcpConfigStore = McpConfigStore(agentDir)
    val mcpTokenStore = FileMcpTokenStore(defaultMcpAuthFile(agentDir.absolutePath.toPath()))
    val mcpServerProbe = McpServerProbe(httpTransport, mcpTokenStore)
    val mcpOAuthService = McpOAuthService(httpTransport, mcpTokenStore)

    val workspaceStore = WorkspaceStore(deps.appContext)
    val skillRepository = SkillRepository(
        repoDir = File(deps.appContext.filesDir, "skills"),
        agentDir = agentDir,
        homeDir = homeDir,
        workspacesDir = botsDir,
    )
    val agentDocStore = AgentDocStore()
    val webSearchSettings = WebSearchSettingsStore(secretStore)
    val bundledSkills = BundledSkills.fromAssets(
        assets = deps.appContext.assets,
        repoDir = File(deps.appContext.filesDir, "skills"),
        activeDir = File(agentDir, "skills"),
    )
    val timerStore = TimerStore(TimerStore.prepareDataDirectory(deps.appContext.filesDir))
    val miniappStore = MiniappStore(File(deps.appContext.filesDir, "miniapp"))
    val skillCatalog = SkillCatalog(agentDir)
    val pluginStrings = AndroidPluginStrings(deps.uiContext)
    val pluginBus = PluginBusImpl()
    val goalService: GoalService by lazy {
        GoalService(directory = File(deps.appContext.filesDir, "state"))
    }
    val questionCenter = QuestionCenter(
        persistence = QuestionPersistence(File(deps.appContext.filesDir, "questions")),
    )

    suspend fun reloadCustomProviders() {
        providerCatalog.updateCustomProviders(customProviderStore.entries.value.map { entry -> entry.toProviderConfig() })
    }


    init {
        deps.scope.launch {
            appPreferences.preferences.collect { preferences -> jobWake.value = preferences.backgroundJobWake }
        }
        deps.scope.launch {
            linuxSettings.sharedStorageEnabled.collect { enabled ->
                sharedStorage.value = enabled && isSharedStorageGranted()
            }
        }
    }
}
