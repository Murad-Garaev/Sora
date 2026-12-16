package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.agent.AgentContext
import io.github.sadami3066.sora.sdk.agent.AgentEvent
import io.github.sadami3066.sora.sdk.agent.AgentLoopTurnUpdate
import io.github.sadami3066.sora.sdk.agent.AgentMessage
import io.github.sadami3066.sora.sdk.ai.Model
import io.github.sadami3066.sora.sdk.ai.PlainTextContent
import io.github.sadami3066.sora.sdk.ai.Provider
import io.github.sadami3066.sora.sdk.ai.auth.CredentialStore
import io.github.sadami3066.sora.sdk.ai.http.HttpTransport
import io.github.sadami3066.sora.sdk.coding.compaction.buildSessionProjection
import io.github.sadami3066.sora.sdk.coding.compaction.estimateProjectedContextTokens
import io.github.sadami3066.sora.sdk.coding.AgentSessionOptions
import io.github.sadami3066.sora.sdk.coding.createAgentSession
import io.github.sadami3066.sora.sdk.coding.mcp.McpConfigLoader
import io.github.sadami3066.sora.sdk.coding.mcp.McpOptions
import io.github.sadami3066.sora.sdk.coding.paths.AgentPaths
import io.github.sadami3066.sora.sdk.coding.prompt.loadPromptResources
import io.github.sadami3066.sora.sdk.coding.settings.CompactionSettings
import io.github.sadami3066.sora.sdk.coding.settings.SettingsManager
import io.github.sadami3066.sora.sdk.mcp.config.McpServerConfig
import io.github.sadami3066.sora.sdk.coding.session.AgentSession
import io.github.sadami3066.sora.sdk.coding.session.CodingHooks
import io.github.sadami3066.sora.sdk.coding.session.CustomEntry
import io.github.sadami3066.sora.sdk.coding.session.QueueBehavior
import io.github.sadami3066.sora.sdk.coding.session.SessionEntry
import io.github.sadami3066.sora.sdk.coding.session.SessionEvent
import io.github.sadami3066.sora.sdk.coding.session.SessionInfo
import io.github.sadami3066.sora.sdk.coding.session.SessionManager
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.FileMutationQueue
import io.github.sadami3066.sora.sdk.coding.tools.ShellExecutor
import io.github.sadami3066.sora.sdk.coding.tools.defaultCodingTools
import io.github.sadami3066.sora.runtime.memory.MemoryStore
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.time.OffsetDateTime
import io.github.sadami3066.sora.runtime.host.DynamicFileSystem
import io.github.sadami3066.sora.runtime.host.DynamicShellExecutor
import io.github.sadami3066.sora.runtime.host.HostAccess
import io.github.sadami3066.sora.runtime.host.HostAccessUnavailableException
import io.github.sadami3066.sora.runtime.host.HostEnvironmentProvider
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import kotlinx.serialization.json.JsonObject

class PiSessionEngine(
    workspace: File,
    agentDir: File,
    private val credentials: CredentialStore,
    private val transport: HttpTransport,
    private val shellExecutor: ShellExecutor? = null,
    private val hostEnvironment: HostEnvironmentProvider? = null,
    private val providers: ProviderCatalog,
    private val personalization: suspend () -> Personalization = { Personalization() },
    private val sharedStorage: suspend () -> Boolean = { false },
    private val storageMounts: suspend () -> List<StorageMountInfo> = { emptyList() },
    private val pluginPromptBody: suspend () -> String? = { null },
    private val pluginPromptOverrides: suspend () -> PluginPromptOverrides = { PluginPromptOverrides.None },
    private val excludedSkills: Set<String> = emptySet(),
    private val excludedMcpServers: Set<String> = emptySet(),
    private val toolContext: AppToolContext? = null,
    private val toolFs: FileSystem = FileSystem.SYSTEM,
    private val fs: FileSystem = toolFs,
    private val supportsChatDelivery: Boolean = true,
    private val memory: MemoryStore? = null,
    internal val hooks: RuntimeHooks = RuntimeHooks.None,
    private val promptAppDataDir: File? = null,
    private val compactionSettingsProvider: (() -> CompactionSettings)? = null,
    private val promptResourceCwd: Path? = null,
    private val extraSystemPromptSectionsProvider: (suspend () -> Map<String, String>)? = null,
    private val defaultShellEnabled: Boolean = true,
    private val defaultMcpEnabled: Boolean = true,
    private val defaultToolsFilter: ((CodingTool) -> Boolean)? = null,
    private val captureMemoryOnClose: Boolean = true,
    private val includePromptResources: Boolean = true,
    private val readOnlyPathsPrompt: Boolean = false,
    private val environmentLinesOverride: (suspend () -> List<String>)? = null,
    private val enableReadOnlyQueryTools: Boolean = false,
    private val memoryScope: () -> MemoryAccessScope = { MemoryAccessScope.PERSONAL },
    private val awaitMemoryReady: (suspend () -> Unit)? = null,
    private val memoryColdRefreshIdleMs: Long = DEFAULT_MEMORY_COLD_REFRESH_IDLE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val extraSkillDirs: List<SkillSourceDir> = emptyList(),
    private val toolInterceptor: ((CodingTool, SessionBinding) -> CodingTool)? = null,
    private val excludedSkillsProvider: (suspend () -> Set<String>)? = null,
    private val excludedMcpServersProvider: (suspend () -> Set<String>)? = null,
    private val botId: String? = null,
    private val extraToolsProvider: (() -> List<CodingTool>)? = null,
) : SessionEngine {
    private suspend fun currentExcludedSkills(): Set<String> = excludedSkillsProvider?.invoke() ?: excludedSkills

    private suspend fun currentExcludedMcpServers(): Set<String> = excludedMcpServersProvider?.invoke() ?: excludedMcpServers
    val cwd: Path = workspace.absolutePath.toPath()
    val agentDirectory: Path = agentDir.absolutePath.toPath()
    val paths = AgentPaths(cwd, agentDirectory)
    private val sessionBindings = ConcurrentHashMap<String, SessionBinding>()
    private val sessionCleanups = ConcurrentHashMap<String, () -> Unit>()
    private val sessionMemoryRefreshes = ConcurrentHashMap<String, suspend () -> Unit>()
    private val sessionToolRefreshes = ConcurrentHashMap<String, suspend () -> Unit>()

    suspend fun createSession(
        file: Path?,
        config: ModelConfig?,
        shellEnabled: Boolean = true,
        toolsFilter: ((CodingTool) -> Boolean)? = null,
        mcpEnabled: Boolean = true,
        extraSystemPromptSections: Map<String, String> = emptyMap(),
    ): AgentSession {
        runCatching { java.io.File(agentDirectory.toFile(), "SYSTEM.md").delete() }
        if (shellEnabled) {
            hostEnvironment?.let { provider ->
                val environment = provider.current()
                if (environment.access == HostAccess.ROOT && !environment.capabilities.rootLinuxReady) {
                    throw HostAccessUnavailableException("Root Linux is not ready; retry after preparation finishes")
                }
            }
        }
        try {
            memory?.ensure()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            logWarn("Memory", "memory startup failed", error)
        }
        val fallback = providers.resolveConfig(config ?: ModelConfig())
        val restored = if (file == null || !fs.exists(file)) {
            null
        } else {
            runCatching { SessionManager.open(file, fs, cwd).buildSessionContext() }.getOrNull()
        }
        val restoredProviderId = restored?.provider?.takeIf { it.isNotBlank() }
        val restoredModelId = restored?.modelId?.takeIf { it.isNotBlank() }
        val restoredModel = restoredProviderId != null &&
            restoredModelId != null &&
            providers.sdkModel(restoredProviderId, restoredModelId) != null
        val explicitModel = if (restoredModel) null else fallback
        val providerId = if (restoredModel) restoredProviderId else fallback.providerId
        val modelId = if (restoredModel) restoredModelId else fallback.modelId
        val environmentProvider = hostEnvironment
        val activeShell = when {
            !shellEnabled -> null
            environmentProvider != null -> {
                if (!environmentProvider.current().capabilities.bashAvailable) null
                else DynamicShellExecutor { environmentProvider.current().bash(cwd.toString()) }
            }
            else -> shellExecutor
        }
        val binding = SessionBinding(supportsChatDelivery)
        binding.bind(BoundSession(sessionId = "", sessionFile = null, cwd = cwd.toString(), botId = botId))
        var created: AgentSession? = null
        suspend fun rebuildFilteredTools(): List<CodingTool> {
            val deferredPlugins = toolContext?.pluginDeferredTools?.invoke(binding)?.isNotEmpty() == true
            val enabledMcpServers = mcpEnabled && runCatching {
                loadMcpServers().values.any { it.enabled }
            }.getOrDefault(false)
            val rebuilt = buildTools(
                activeShell = activeShell,
                binding = binding,
                includeDeferred = deferredPlugins || enabledMcpServers,
            ) { created }
            return if (toolsFilter == null) rebuilt else rebuilt.filter(toolsFilter)
        }
        val tools = rebuildFilteredTools()
        var currentBaseToolNames = tools.map { it.name }
        val pinnedMemory = AtomicReference<String?>(null)
        val pinnedMemoryScope = AtomicReference<MemoryAccessScope?>(null)
        val memoryLoaded = AtomicBoolean(false)
        val lastSeenCompactionId = AtomicReference<String?>(null)
        val lastNotifiedJobsCompactionId = AtomicReference<String?>(null)
        val lastSeenMemoryChange = AtomicLong(-1L)
        val lastTurnEndedAtMs = AtomicLong(0L)
        fun latestCompactionId(): String? = runCatching {
            created?.sessionManager?.getBranch()?.lastOrNull { it.type == "compaction" }?.id
        }.getOrNull()
        suspend fun loadMemorySection(activeScope: MemoryAccessScope): String? = try {
            if (activeScope == MemoryAccessScope.OFF) {
                null
            } else {
                memory?.section(activeScope)?.takeIf { it.isNotBlank() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            logWarn("Memory", "memory section failed", error)
            null
        }
        suspend fun refreshPinnedMemoryNow() {
            val activeScope = memoryScope()
            val compactionId = latestCompactionId()
            val changeVersion = memory?.contextInvalidations?.value ?: -1L
            val reloaded = loadMemorySection(activeScope)
            pinnedMemory.set(reloaded)
            pinnedMemoryScope.set(activeScope)
            lastSeenCompactionId.set(compactionId)
            lastSeenMemoryChange.set(changeVersion)
            lastTurnEndedAtMs.set(0L)
            memoryLoaded.set(true)
        }
        suspend fun injectRunningJobsAfterCompactionIfNeeded(targetSession: AgentSession): Boolean {
            val compactionId = latestCompactionId() ?: return false
            val prev = lastNotifiedJobsCompactionId.get()
            if (compactionId == prev || !lastNotifiedJobsCompactionId.compareAndSet(prev, compactionId)) return false
            val anchor = toolContext?.jobRegistryProvider?.invoke()?.formatRunningJobsAnchor(targetSession.sessionId)
                ?.takeIf { it.isNotBlank() }
                ?: return false
            targetSession.appendCustomMessage(
                customType = "sora.running_jobs_notice",
                content = PlainTextContent(anchor),
                display = false,
                details = JsonObject(emptyMap()),
            )
            return true
        }
        suspend fun refreshAfterCompactionNow(targetSession: AgentSession) {
            refreshPinnedMemoryNow()
            injectRunningJobsAfterCompactionIfNeeded(targetSession)
        }
        suspend fun pluginContextSection(): Map<String, String> {
            val context = hooks.systemContext?.invoke()?.takeIf { it.isNotBlank() } ?: return emptyMap()
            return mapOf("plugin_context" to formatPluginContextSection(context))
        }
        suspend fun memoryContextSections(): Map<String, String> {
            val activeScope = memoryScope()
            if (activeScope == MemoryAccessScope.OFF) {
                pinnedMemory.set(null)
                pinnedMemoryScope.set(null)
                memoryLoaded.set(false)
                return emptyMap()
            }
            val currentMemoryChange = memory?.contextInvalidations?.value ?: -1L
            if (!memoryLoaded.get()) {
                runCatching { awaitMemoryReady?.invoke() }
                    .onFailure { if (it is CancellationException) throw it }
                val loadedVersion = memory?.contextInvalidations?.value ?: currentMemoryChange
                val loaded = loadMemorySection(activeScope)
                if (memoryLoaded.compareAndSet(false, true)) {
                    lastSeenCompactionId.set(latestCompactionId())
                    lastSeenMemoryChange.set(loadedVersion)
                    pinnedMemory.set(loaded)
                    pinnedMemoryScope.set(activeScope)
                }
            } else {
                val scopeChanged = pinnedMemoryScope.get() != activeScope
                val memoryChanged = currentMemoryChange >= 0L && currentMemoryChange != lastSeenMemoryChange.get()
                val currentCompactionId = latestCompactionId()
                val compactionChanged = currentCompactionId != null && currentCompactionId != lastSeenCompactionId.get()
                val lastEnded = lastTurnEndedAtMs.get()
                val now = clock()
                val coldIdleExpired = lastEnded > 0L &&
                    memoryColdRefreshIdleMs > 0L &&
                    now - lastEnded >= memoryColdRefreshIdleMs
                if (scopeChanged || memoryChanged || compactionChanged || coldIdleExpired) {
                    val reloaded = loadMemorySection(activeScope)
                    pinnedMemory.set(reloaded)
                    pinnedMemoryScope.set(activeScope)
                    lastSeenCompactionId.set(currentCompactionId)
                    lastSeenMemoryChange.set(memory?.contextInvalidations?.value ?: currentMemoryChange)
                    lastTurnEndedAtMs.compareAndSet(lastEnded, 0L)
                }
            }
            val text = pinnedMemory.get() ?: return emptyMap()
            return mapOf("memory" to wrapPromptSection("memory", text))
        }
        val suppressedPromptSections = if (includePromptResources) {
            emptyMap()
        } else {
            mapOf(
                "skills" to "",
                "project_context" to "",
                "addendum" to "",
            )
        }
        val promptResources = if (includePromptResources) {
            PromptResourceSections(
                cwd = promptResourceCwd ?: cwd,
                agentDir = agentDirectory,
                fs = fs,
                excludedSkillsProvider = ::currentExcludedSkills,
                selectedToolsProvider = { created?.activeToolNames ?: currentBaseToolNames },
                extraSkillDirs = extraSkillDirs,
            )
        } else {
            null
        }
        val currentSections: suspend () -> Map<String, String> = {
            val session = created
            val sharedStorageValue = runCatching { sharedStorage() }.getOrDefault(false)
            val mounts = runCatching { storageMounts() }.getOrDefault(emptyList())
            val promptMerge = mergePluginPromptOverrides(
                overrides = runCatching { pluginPromptOverrides() }.getOrDefault(PluginPromptOverrides.None),
                legacyBody = runCatching { pluginPromptBody() }.getOrNull(),
                warn = { message -> logWarn("PluginPrompt", message) },
            )
            val deferredSection = if (session?.activeToolNames?.contains("tool_search") ?: ("tool_search" in currentBaseToolNames)) {
                toolContext?.pluginDeferredTools
                    ?.invoke(binding)
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { list -> buildDeferredToolsSection(list, pluginsEnabled = toolContext.supportsPlugins) }
                    ?.let { mapOf("deferred_tools" to it) }
                    .orEmpty()
            } else {
                emptyMap()
            }
            val activeSessionId = binding.current()?.sessionId
            val dynamicHarnessSections = buildMap {
                if (!activeSessionId.isNullOrBlank()) {
                    toolContext?.goalServiceProvider
                        ?.invoke()
                        ?.formatActiveGoalAnchor(activeSessionId)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { put("active_goal", wrapPromptSection("active_goal", it)) }
                }
            }
            buildSessionSystemPromptSections(
                personalization = runCatching { personalization() }.getOrDefault(Personalization()),
                providerId = session?.model?.provider ?: providerId,
                modelId = session?.model?.id ?: modelId,
                now = OffsetDateTime.now(),
                pluginBody = promptMerge.pluginsBody,
                promptPreamble = promptMerge.preamble,
                promptRules = promptMerge.rules,
                environmentLines = environmentLinesOverride?.invoke() ?: hostEnvironment?.current()?.promptLines,
                extra = mapOf(
                    "paths" to wrapPromptSection(
                        "paths",
                        buildPathsSection(
                            skillsDir = (agentDirectory / "skills").toString(),
                            appDataDir = promptAppDataDir?.absolutePath
                                ?: (agentDirectory.parent?.parent ?: agentDirectory).toString(),
                            sharedStorage = sharedStorageValue,
                            mounts = mounts,
                            readOnly = readOnlyPathsPrompt,
                            sharedStorageRoot = if (sharedStorageValue) PUBLIC_STORAGE_ROOT else null,
                            extraSkillDirs = extraSkillDirs.filter { it.dir.isDirectory }.map { it.sourceLabel },
                        ),
                    ),
                ) + suppressedPromptSections + promptResources?.current().orEmpty() + deferredSection +
                    dynamicHarnessSections + memoryContextSections() + pluginContextSection() +
                    extraSystemPromptSectionsProvider?.invoke().orEmpty() + extraSystemPromptSections,
            )
        }
        val session = createAgentSession(
            AgentSessionOptions(
                cwd = cwd,
                agentDir = agentDirectory,
                transport = transport,
                fs = fs,
                model = explicitModel?.let { providers.modelReference(it.providerId, it.modelId) },
                thinkingLevel = explicitModel?.thinkingLevel?.runtimeValue(),
                sessionFile = file,
                tools = tools,
                shellExecutor = activeShell,
                hooks = CodingHooks(extraSystemPromptSections = { currentSections() })
                    .withPluginHooks(hooks.promptTransform),
                credentials = credentials,
                excludedSkills = currentExcludedSkills(),
                initialSystemPromptSections = currentSections(),
                projectTrusted = true,
                mcp = McpOptions(
                    enabled = mcpEnabled,
                    loadConfig = true,
                    samplingEnabled = false,
                    rootsEnabled = true,
                    autoEnableToolSearch = false,
                    excludedServers = currentExcludedMcpServers(),
                ),
                compactionSettingsProvider = compactionSettingsProvider,
                supportsPlugins = toolContext?.supportsPlugins ?: true,
                enableAutoRetry = false,
            ),
        )
        created = session
        lastNotifiedJobsCompactionId.set(latestCompactionId())
        val basePrepareNextTurn = session.agent.prepareNextTurn
        session.agent.prepareNextTurn = { signal ->
            val update = basePrepareNextTurn?.invoke(signal)
            val injected = injectRunningJobsAfterCompactionIfNeeded(session)
            if (injected) {
                AgentLoopTurnUpdate(
                    context = AgentContext(session.agent.state.messages.toList(), session.agent.state.tools.toList()),
                )
            } else {
                update
            }
        }
        sessionToolRefreshes[session.sessionId] = suspend {
            val refreshed = rebuildFilteredTools()
            currentBaseToolNames = refreshed.map { it.name }
            session.replaceBaseTools(refreshed)
        }
        val repeatGuard = RepeatToolGuard()
        val spillGuard = ToolOutputSpillGuard(File(agentDirectory.toFile(), "cache/tool-outputs"))
        val memoryUnsubscribe = session.agent.subscribe { event, _ ->
            when (event) {
                is AgentEvent.AgentStart -> repeatGuard.reset()
                is AgentEvent.AgentEnd -> lastTurnEndedAtMs.set(clock())
                else -> Unit
            }
        }
        sessionMemoryRefreshes[session.sessionId] = suspend { refreshAfterCompactionNow(session) }
        sessionCleanups.put(session.sessionId) {
            sessionMemoryRefreshes.remove(session.sessionId)
            memoryUnsubscribe()
        }?.invoke()
        val compositeHooks = CompositeToolExecutionHooks(
            listOfNotNull(hooks.toolHooks, spillGuard, repeatGuard),
        )
        session.agent.installToolExecutionHooks(compositeHooks.withPostProcessing())
        binding.attach(session)
        sessionBindings[session.sessionId] = binding
        hooks.onSessionBound?.invoke(binding)
        return session
    }

    internal suspend fun capabilitySnapshot(session: AgentSession): CapabilitySnapshot {
        val binding = sessionBindings[session.sessionId]
        val direct = session.activeToolNames
        val mcpDeferred = runCatching { session.mcp.deferredCatalog().map { it.name } }.getOrDefault(emptyList())
        val pluginDeferred = runCatching {
            if (binding == null) emptyList() else toolContext?.pluginDeferredTools?.invoke(binding).orEmpty().map { it.name }
        }.getOrDefault(emptyList())
        val skills = if (!includePromptResources) {
            emptyList()
        } else {
            runCatching {
                val currentExcluded = currentExcludedSkills()
                val base = loadPromptResources(
                    cwd = promptResourceCwd ?: cwd,
                    agentDir = agentDirectory,
                    fs = fs,
                    projectTrusted = true,
                    excludedSkills = currentExcluded,
                ).skills.map { it.name }
                val extra = if (fs === FileSystem.SYSTEM) {
                    discoverMergedSkills(
                        cwd = (promptResourceCwd ?: cwd).toFile(),
                        agentDir = agentDirectory.toFile(),
                        extraGlobalDirs = extraSkillDirs,
                    ).map { it.skill.name }.filterNot { it in currentExcluded }
                } else {
                    emptyList()
                }
                (base + extra).distinct()
            }.getOrDefault(emptyList())
        }
        return CapabilitySnapshot.of(direct + mcpDeferred + pluginDeferred, skills)
    }

    internal fun capabilityBaseline(session: AgentSession): CapabilitySnapshot? {
        val entries = runCatching { session.sessionManager.getBranch() }.getOrNull() ?: return null
        val baseline = entries.asReversed()
            .filterIsInstance<CustomEntry>()
            .firstOrNull { it.customType == CAPABILITIES_BASELINE_CUSTOM_TYPE }
            ?: return null
        return CapabilityNotices.decodeSnapshot(baseline.data)
    }

    internal suspend fun refreshMemoryAfterCompaction(sessionId: String) {
        sessionMemoryRefreshes[sessionId]?.invoke()
    }

    internal suspend fun refreshToolsForSession(sessionId: String) {
        sessionToolRefreshes[sessionId]?.invoke()
    }

    internal fun releaseSession(sessionId: String) {
        sessionBindings.remove(sessionId)
        sessionToolRefreshes.remove(sessionId)
        sessionCleanups.remove(sessionId)?.invoke()
    }

    internal fun captureMemory(sessionId: String, sessionFile: String?, entries: List<io.github.sadami3066.sora.sdk.coding.session.SessionEntry>?) {
        if (!captureMemoryOnClose) return
        memory?.capture(sessionId, sessionFile, entries)
    }

    internal suspend fun prepareInput(text: String, images: List<ImagePart>): PreparedPrompt {
        val handler = hooks.inputHandler ?: return PreparedPrompt(text, images)
        return when (val decision = handler(InputRequest(text, images))) {
            is InputDecision.Continue -> PreparedPrompt(decision.text, decision.images)
            InputDecision.Handled -> PreparedPrompt.Handled
        }
    }

    override suspend fun create(file: String?, config: ModelConfig): SessionHandle =
        PiSessionHandle(
            this,
            createSession(
                file = file?.toPath(),
                config = config,
                shellEnabled = defaultShellEnabled,
                toolsFilter = defaultToolsFilter,
                mcpEnabled = defaultMcpEnabled,
            ),
        )

    fun availableTools(): List<CodingTool> {
        val environmentProvider = hostEnvironment
        val shell = when {
            !defaultShellEnabled -> null
            environmentProvider != null -> {
                if (!environmentProvider.current().capabilities.bashAvailable) null
                else DynamicShellExecutor { environmentProvider.current().bash(cwd.toString()) }
            }
            else -> shellExecutor
        }
        val binding = SessionBinding(supportsChatDelivery).also { candidate ->
            candidate.bind(BoundSession(sessionId = "", sessionFile = null, cwd = cwd.toString(), botId = botId))
        }
        val hasDeferredPlugins = toolContext?.pluginDeferredTools?.invoke(binding)?.isNotEmpty() == true
        val built = buildTools(shell, binding, includeDeferred = hasDeferredPlugins) { null }
        val filter = defaultToolsFilter
        return if (filter == null) built else built.filter(filter)
    }

    private fun buildTools(
        activeShell: ShellExecutor?,
        binding: SessionBinding,
        includeDeferred: Boolean = true,
        session: () -> AgentSession?,
    ): List<CodingTool> {
        val rawTools = buildList {
            val environmentProvider = hostEnvironment
            val fileSystem = if (environmentProvider != null) {
                DynamicFileSystem { environmentProvider.current().files }
            } else {
                toolFs
            }
            val defaults = defaultCodingTools(
                cwd = cwd,
                fs = fileSystem,
                mutationQueue = FileMutationQueue(),
                shellExecutor = null,
            )
            val supportsRootAccess = environmentProvider?.current()?.capabilities?.isRoot == true
            val spillDir = File(agentDirectory.toFile(), "cache/tool-outputs")
            val readTracker = SessionFileReadTracker()
            val bgStarter: ((String, String, String?) -> JobStart)? = toolContext?.let { ctx ->
                { cmd, lbl, wd ->
                    val reg = ctx.jobRegistryProvider()
                        ?: return@let JobStart(null, "Background jobs are unavailable in this environment.")
                    val sid = binding.current()?.sessionId.orEmpty()
                    reg.start(sid, cmd, lbl, wd ?: binding.current()?.cwd)
                }
            }
            val bgEnabled: () -> Boolean = {
                val ctx = toolContext
                ctx != null && ctx.jobRegistryProvider() != null && ctx.isBaseToolEnabled(binding, "job")
            }
            val fgOrPromote: (suspend (String, String, String?, Long, io.github.sadami3066.sora.sdk.ai.RunSignal?) -> ForegroundOrPromotedResult)? =
                if (environmentProvider != null && toolContext != null) {
                    { cmd, lbl, wd, timeoutMs, signal ->
                        val reg = toolContext.jobRegistryProvider()
                        val sid = binding.current()?.sessionId.orEmpty()
                        if (reg == null || sid.isBlank() || !reg.hasRunner()) {
                            ForegroundOrPromotedResult(promoted = false, startError = "Background jobs unavailable")
                        } else {
                            reg.runForegroundOrPromote(sid, cmd, lbl, wd ?: binding.current()?.cwd, timeoutMs, signal)
                        }
                    }
                } else {
                    null
                }
            val shellForDir: ((String) -> ShellExecutor)? = environmentProvider?.let { env ->
                { dir -> DynamicShellExecutor { env.current().bash(dir) } }
            }
            defaults.forEach { tool ->
                when (tool.name) {
                    "bash" -> activeShell?.let {
                        add(
                            soraBashTool(
                                shellExecutor = it,
                                profile = environmentProvider?.current()?.shellToolProfile,
                                defaultCwd = cwd.toString(),
                                shellExecutorForCwd = shellForDir,
                                backgroundStarter = bgStarter,
                                isBackgroundEnabled = bgEnabled,
                                fs = fileSystem,
                                foregroundOrPromote = fgOrPromote,
                            ),
                        )
                    }
                    "ls" -> if (enableReadOnlyQueryTools) add(soraLsTool(fileSystem, supportsRootAccess, spillDir))
                    "grep" -> if (enableReadOnlyQueryTools) add(soraGrepTool(fileSystem, supportsRootAccess = supportsRootAccess, spillDir = spillDir))
                    "find" -> if (enableReadOnlyQueryTools) add(soraFindTool(fileSystem, supportsRootAccess, spillDir))
                    else -> add(tool.withAbsolutePaths(fileSystem).withReadBeforeEditGuard(fileSystem, readTracker))
                }
            }
            toolContext?.let { context ->
                addAll(appTools(cwd, context, binding, session, includeDeferred))
            }
            extraToolsProvider?.invoke()?.let(::addAll)
        }
        val baseGuarded = toolContext?.let { ctx ->
            rawTools.map { tool ->
                if (!BaseToolCatalog.isConfigurable(tool.name)) {
                    tool
                } else {
                    CodingTool(
                        name = tool.name,
                        description = tool.description,
                        parameters = tool.parameters,
                        label = tool.label,
                        promptSnippet = tool.promptSnippet,
                        promptGuidelines = tool.promptGuidelines,
                        prepareArguments = tool.prepareArguments,
                        executionMode = tool.executionMode,
                        execute = { callId, args, signal, update ->
                            if (!ctx.isBaseToolEnabled(binding, tool.name)) {
                                throw IllegalStateException(
                                    "Tool '${tool.name}' is disabled in this assistant's base tools configuration.",
                                )
                            }
                            tool.execute(callId, args, signal, update)
                        },
                    )
                }
            }
        } ?: rawTools
        val interceptor = toolInterceptor ?: return baseGuarded
        return baseGuarded.map { interceptor(it, binding) }
    }

    private fun formatPluginContextSection(raw: String): String {
        val trimmed = raw.trim()
        val alreadyWrapped = trimmed.startsWith("<plugin_context") && trimmed.endsWith("</plugin_context>")
        if (!alreadyWrapped) {
            val limited = if (trimmed.length <= MAX_PLUGIN_CONTEXT_CHARS) {
                trimmed
            } else {
                val suffix = "\n...(truncated)"
                trimmed.take((MAX_PLUGIN_CONTEXT_CHARS - suffix.length).coerceAtLeast(0)).trimEnd() + suffix
            }
            return wrapPromptSection("plugin_context", limited)
        }
        if (trimmed.length <= MAX_PLUGIN_CONTEXT_CHARS) return trimmed
        val suffix = "\n...(truncated)\n</plugin_context>"
        val cutoff = (MAX_PLUGIN_CONTEXT_CHARS - suffix.length).coerceAtLeast(0)
        return trimmed.take(cutoff).trimEnd() + suffix
    }

    private companion object {
        private const val MAX_PLUGIN_CONTEXT_CHARS = 8_000
        private const val DEFAULT_MEMORY_COLD_REFRESH_IDLE_MS = 45 * 60_000L
    }

    override suspend fun loadMcpServers(): Map<String, McpServerConfig> {
        val settings = SettingsManager.forPaths(paths, fs)
        val loaded = McpConfigLoader(paths, fs, settings).load()
        val excluded = currentExcludedMcpServers()
        return loaded.servers.filter { (name, _) -> name !in excluded }.toMap()
    }

    suspend fun listSessions(): List<ConversationSummary> = SessionManager.list(paths, fs).map { info ->
        info.toSummary()
    }

    fun history(session: AgentSession): List<AssistantMessage> =
        HistoryMapper.mapEntries(session.sessionManager.getBranch(), settleUnfinishedTools = !session.isStreaming)

    suspend fun deleteSessionFile(filePath: String) {
        runCatching { fs.delete(filePath.toPath()) }
    }

    private fun SessionInfo.toSummary(): ConversationSummary = ConversationSummary(
        id = sessionId,
        title = name?.takeIf { it.isNotBlank() } ?: "New chat",
        updatedAt = parseTimestamp(timestamp),
        filePath = sessionFile.toString(),
    )

    private fun parseTimestamp(value: String): Long = runCatching {
        OffsetDateTime.parse(value).toInstant().toEpochMilli()
    }.getOrDefault(0L)
}

fun ThinkingLevel.runtimeValue(): String = when (this) {
    ThinkingLevel.OFF -> "off"
    ThinkingLevel.LOW -> "low"
    ThinkingLevel.MEDIUM -> "medium"
    ThinkingLevel.HIGH -> "high"
    ThinkingLevel.XHIGH -> "xhigh"
    ThinkingLevel.MAX -> "max"
}

internal fun thinkingLevelOf(value: String?): ThinkingLevel = when (value?.trim()?.lowercase()) {
    "minimal", "low" -> ThinkingLevel.LOW
    "medium" -> ThinkingLevel.MEDIUM
    "high" -> ThinkingLevel.HIGH
    "xhigh" -> ThinkingLevel.XHIGH
    "max" -> ThinkingLevel.MAX
    else -> ThinkingLevel.OFF
}

internal sealed interface PreparedPrompt {
    data class Ready(
        val text: String,
        val images: List<ImagePart>,
    ) : PreparedPrompt

    data object Handled : PreparedPrompt

    companion object {
        operator fun invoke(text: String, images: List<ImagePart>): PreparedPrompt = Ready(text, images)
    }
}

internal class PiSessionHandle(
    private val engine: PiSessionEngine,
    private val session: AgentSession,
) : SessionHandle {
    override val sessionId: String get() = session.sessionId

    override val sessionFile: String? get() = session.sessionFile?.toString()

    override val isBusy: Boolean get() = session.isBusy

    override val isStreaming: Boolean get() = session.isStreaming

    override val messages: List<AgentMessage> get() = session.messages

    override val activeToolNames: List<String> get() = session.activeToolNames

    override val model: Model get() = session.model

    override val thinkingLevel: String get() = session.thinkingLevel

    override suspend fun prompt(
        text: String,
        images: List<ImagePart>?,
        behavior: QueueBehavior?,
    ) {
        when (val prepared = engine.prepareInput(text, images.orEmpty())) {
            is PreparedPrompt.Ready -> session.prompt(prepared.text, prepared.images.toImageContents(), behavior)
            PreparedPrompt.Handled -> Unit
        }
    }

    override fun abort() {
        session.abort()
    }

    override suspend fun close() = closeInternal(captureMemory = true)

    override suspend fun closeWithoutMemory() = closeInternal(captureMemory = false)

    private suspend fun closeInternal(captureMemory: Boolean) {
        val sessionId = session.sessionId
        val entries = if (captureMemory) {
            try {
                session.sessionManager.getBranch()
            } catch (error: Exception) {
                null
            }
        } else {
            null
        }
        val sessionFile = session.sessionFile?.toString()
        session.close()
        if (captureMemory) {
            engine.captureMemory(sessionId, sessionFile, entries)
        }
        engine.releaseSession(sessionId)
        engine.hooks.onSessionClosed?.let { it(sessionId) }
    }

    override fun subscribe(listener: suspend (SessionEvent) -> Unit): () -> Unit =
        session.subscribe(listener)

    override fun clearQueues() {
        session.agent.clearAllQueues()
    }

    override fun removeQueuedInput(text: String, behavior: QueueBehavior): Boolean =
        session.removeQueuedInput(text, behavior)

    override fun canRetryLastAssistant(): Boolean = session.canRetryLastAssistant()

    override suspend fun retryLastAssistant() {
        session.retryLastAssistant()
    }

    override fun lastAssistantText(): String? = session.getLastAssistantText()

    override suspend fun setModel(model: Model, thinkingLevel: String?) {
        session.setModel(model, thinkingLevel)
    }

    override suspend fun setThinkingLevel(level: String) {
        session.setThinkingLevel(level)
    }

    override fun registerProvider(provider: Provider) {
        session.modelRuntime.registerProvider(provider)
    }

    override suspend fun compact(): SessionCompaction? = session.compact()?.let { result ->
        engine.refreshMemoryAfterCompaction(session.sessionId)
        SessionCompaction(result.tokensBefore, result.estimatedTokensAfter)
    }

    override fun history(): List<AssistantMessage> = engine.history(session)

    override fun branchEntries(): List<SessionEntry> = runCatching {
        session.sessionManager.getBranch()
    }.getOrDefault(emptyList())

    override fun usage(): SessionUsage? = runCatching {
        val manager = session.sessionManager
        val branch = manager.getBranch()
        val stats = manager.getSessionStats()
        SessionUsage(
            contextTokens = estimateProjectedContextTokens(buildSessionProjection(branch), branch).tokens,
            contextWindow = session.model.contextWindow,
            inputTokens = stats.inputTokens,
            outputTokens = stats.outputTokens,
            cacheReadTokens = stats.cacheReadTokens,
            cacheWriteTokens = stats.cacheWriteTokens,
            cost = stats.totalCost,
        )
    }.getOrNull()

    override fun sessionName(): String? = session.sessionManager.getSessionName()

    override suspend fun appendTitle(title: String) {
        session.sessionManager.appendSessionInfo(title)
    }

    override suspend fun appendCustomMessage(customType: String, payloadJson: String, text: String, display: Boolean) {
        val details = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(payloadJson) }.getOrNull()
        session.appendCustomMessage(customType, io.github.sadami3066.sora.sdk.ai.PlainTextContent(text), display, details)
    }

    override suspend fun appendCustomEntry(customType: String, dataJson: String) {
        val data = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(dataJson) }.getOrNull()
        session.sessionManager.appendCustomEntry(customType, data)
    }

    override suspend fun capabilitySnapshot(): CapabilitySnapshot = engine.capabilitySnapshot(session)

    override fun capabilityBaseline(): CapabilitySnapshot? = engine.capabilityBaseline(session)

    override suspend fun reloadMcp(servers: Map<String, McpServerConfig>) {
        session.mcp.reload(servers)
    }

    override suspend fun refreshTools() {
        engine.refreshToolsForSession(session.sessionId)
    }

    override suspend fun reconnectMcp(server: String) {
        session.mcp.reconnect(server)
    }

    override fun mcpServers(): List<SessionMcpServerStatus> = session.mcp.servers.map { status ->
        SessionMcpServerStatus(
            name = status.name,
            state = status.state.name,
            toolCount = status.toolCount,
            lastError = status.lastError,
        )
    }

    override fun deferredMcpToolCount(): Int = session.mcp.deferredCatalog().size
}
