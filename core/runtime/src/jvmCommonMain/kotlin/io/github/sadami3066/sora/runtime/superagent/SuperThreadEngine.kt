package io.github.sadami3066.sora.runtime.superagent

import io.github.sadami3066.sora.runtime.AppToolContext
import io.github.sadami3066.sora.runtime.AssistantMessage
import io.github.sadami3066.sora.runtime.AssistantRole
import io.github.sadami3066.sora.runtime.AssistantStep
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BoundSession
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.MemoryAccessScope
import io.github.sadami3066.sora.runtime.MessageStatus
import io.github.sadami3066.sora.runtime.MiniappStore
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.Personalization
import io.github.sadami3066.sora.runtime.PiSessionEngine
import io.github.sadami3066.sora.runtime.ProviderCatalog
import io.github.sadami3066.sora.runtime.ProviderDirectory
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.QuestionCenter
import io.github.sadami3066.sora.runtime.RunStatus
import io.github.sadami3066.sora.runtime.RuntimeActivity
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SessionBinding
import io.github.sadami3066.sora.runtime.SessionHandle
import io.github.sadami3066.sora.runtime.SessionUsage
import io.github.sadami3066.sora.runtime.StorageMountInfo
import io.github.sadami3066.sora.runtime.SuperCallerContext
import io.github.sadami3066.sora.runtime.SuperRouterExport
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperThreadState
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.TimerService
import io.github.sadami3066.sora.runtime.TimerToolScope
import io.github.sadami3066.sora.runtime.ToolActivityStatus
import io.github.sadami3066.sora.runtime.ToolTrace
import io.github.sadami3066.sora.runtime.host.HostEnvironmentProvider
import io.github.sadami3066.sora.runtime.logWarn
import io.github.sadami3066.sora.runtime.memory.MemoryAgentService
import io.github.sadami3066.sora.runtime.memory.MemoryStore
import io.github.sadami3066.sora.runtime.memory.memoryTools
import io.github.sadami3066.sora.runtime.miniappLookup
import io.github.sadami3066.sora.runtime.presentTool
import io.github.sadami3066.sora.runtime.resolveThinkingLevel
import io.github.sadami3066.sora.runtime.runtimeValue
import io.github.sadami3066.sora.runtime.text
import io.github.sadami3066.sora.runtime.thinkingLevelOf
import io.github.sadami3066.sora.runtime.timerTools
import io.github.sadami3066.sora.runtime.toDisplayArguments
import io.github.sadami3066.sora.runtime.toToolResultPayload
import io.github.sadami3066.sora.runtime.wrapPromptSection
import io.github.sadami3066.sora.sdk.agent.AgentEvent
import io.github.sadami3066.sora.sdk.agent.asLlmMessage
import io.github.sadami3066.sora.sdk.ai.TextDeltaEvent
import io.github.sadami3066.sora.sdk.ai.ThinkingDeltaEvent
import io.github.sadami3066.sora.sdk.ai.ToolCallStartEvent
import io.github.sadami3066.sora.sdk.ai.UserMessage
import io.github.sadami3066.sora.sdk.ai.auth.CredentialStore
import io.github.sadami3066.sora.sdk.ai.http.HttpTransport
import io.github.sadami3066.sora.sdk.coding.session.QueueBehavior
import io.github.sadami3066.sora.sdk.coding.session.SessionEvent
import io.github.sadami3066.sora.sdk.coding.settings.CompactionSettings
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

fun interface SuperEngineFactory {
    suspend fun open(
        workspaceDir: File,
        sessionFile: File,
        config: ModelConfig,
        questionCenter: QuestionCenter,
        extraSectionsProvider: suspend () -> Map<String, String>,
    ): SessionHandle
}

data class SuperPlatformProfile(
    val deviceNoun: String = "this phone",
    val hasCalendar: Boolean = true,
    val hasScreenAutomation: Boolean = true,
    val hasMiniapps: Boolean = true,
    val hasPlugins: Boolean = true,
    val isDesktop: Boolean = false,
)

class SuperThreadEngine(
    private val superDir: File,
    private val providers: ProviderDirectory,
    private val initialModelConfig: suspend () -> ModelConfig,
    private val sessionFactory: SuperEngineFactory,
    private val memoryStore: MemoryStore? = null,
    private val memoryAgent: MemoryAgentService? = null,
    private val scope: CoroutineScope,
    private val idleDebounceMs: Long = DEFAULT_IDLE_DEBOUNCE_MS,
    private val idleDebounceMsProvider: (suspend () -> Long)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val localDeviceLabel: String = "This phone",
    private val platformProfile: SuperPlatformProfile = SuperPlatformProfile(),
    private val multiDeviceModeProvider: () -> Boolean = { false },
    private val hostDeviceNameProvider: () -> String = { localDeviceLabel },
    private val selfDeviceIdProvider: () -> String = { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID },
    private val configuredProviderIds: (() -> Set<String>)? = null,
    private val groupGateway: GroupSuperGateway? = null,
) {
    val questionCenter = QuestionCenter()
    val routerDir: File = File(superDir, "router")
    val sessionFile: File = File(routerDir, "session.jsonl")
    val workspaceDir: File = File(routerDir, "workspace")
    val archiveDir: File = File(routerDir, "archive")
    private val modelOverrideFile: File = File(routerDir, "model.json")

    private val _state = MutableStateFlow(SuperThreadState())
    val state: StateFlow<SuperThreadState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RuntimeEvent>(extraBufferCapacity = EVENT_BUFFER_CAPACITY)
    val events: SharedFlow<RuntimeEvent> = _events.asSharedFlow()

    private val _dirty = MutableSharedFlow<Unit>(extraBufferCapacity = 32)
    val dirty: SharedFlow<Unit> = _dirty.asSharedFlow()

    private val mutex = Mutex()
    private val loadMutex = Mutex()
    private val nextId = AtomicLong(100_000L)

    @Volatile
    private var handle: SessionHandle? = null
    private var unsubscribe: (() -> Unit)? = null
    private var activeTurnJob: Job? = null
    private var activePromptGate: CompletableDeferred<Unit>? = null
    private var idleDebounceJob: Job? = null
    private var turnLaunching = false
    private val abortedTurn = AtomicBoolean(false)
    private var pendingReconfigure = false
    @Volatile
    private var lastCustomProviderIds: Set<String> = emptySet()
    private var activeRunId: String? = null
    private var committedMessages: List<AssistantMessage> = emptyList()
    private var liveMessages: MutableList<AssistantMessage> = mutableListOf()
    private var streamingAssistant: AssistantMessage? = null

    @Volatile
    private var currentBlueprints: List<BotBlueprint> = emptyList()

    @Volatile
    private var lastHadEnabledGroups: Boolean? = null

    init {
        scope.launch {
            questionCenter.pending.collect { pending ->
                _state.update { it.copy(pendingQuestion = pending.firstOrNull()) }
            }
        }
    }

    fun updateBlueprints(blueprints: List<BotBlueprint>) {
        currentBlueprints = blueprints
        val hasEnabledGroupsNow = groupGateway?.currentGroups()?.any { it.enabledInSuper } == true
        val previous = lastHadEnabledGroups
        if (previous != null && previous != hasEnabledGroupsNow) {
            scope.launch { runCatching { reconfigure() } }
        }
    }

    private fun standaloneBlueprintsForPrompt(): List<BotBlueprint> {
        val allGroups = groupGateway?.currentGroups().orEmpty()
        if (allGroups.isEmpty()) return currentBlueprints
        val selfDeviceId = selfDeviceIdProvider().trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
        val groupedBotKeys = buildGroupedBotKeys(allGroups, selfDeviceId)
        return currentBlueprints.filterNot { bp -> isBotInGroupedSet(bp, groupedBotKeys, selfDeviceId) }
    }

    private fun buildTurnPrompt(cleanText: String, caller: SuperCallerContext?): String =
        formatCallerPrompt(cleanText, caller, formatBotsStatusSummary(standaloneBlueprintsForPrompt()))

    suspend fun reconfigure() {
        val toClose: SessionHandle? = mutex.withLock {
            if (activeTurnJob?.isActive == true) {
                pendingReconfigure = true
                return@withLock null
            }
            pendingReconfigure = false
            val current = handle ?: return@withLock null
            unsubscribe?.invoke()
            unsubscribe = null
            handle = null
            current
        }
        if (toClose != null) {
            runCatching { toClose.close() }
        }
    }

    suspend fun syncCustomProviders(providers: List<io.github.sadami3066.sora.sdk.ai.Provider>) {
        val nextIds = providers.mapTo(mutableSetOf()) { it.id }
        val removed = lastCustomProviderIds - nextIds
        lastCustomProviderIds = nextIds
        if (providers.isNotEmpty()) {
            val current = handle
            if (current != null) {
                for (provider in providers) {
                    runCatching { current.registerProvider(provider) }
                }
            }
        }
        if (removed.isNotEmpty()) {
            reconfigure()
        }
    }

    fun currentSdkSessionId(): String? = handle?.sessionId

    fun ownsSessionId(sessionId: String): Boolean =
        sessionId == SuperRuntime.SUPER_THREAD_SESSION_ID ||
            (handle?.sessionId != null && handle?.sessionId == sessionId)

    suspend fun ensureLoaded() {
        if (handle != null && _state.value.ready) return
        loadMutex.withLock {
            if (handle != null && _state.value.ready) return
            try {
                openFreshOrExistingHandle()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        ready = false,
                        busy = false,
                        error = error.message ?: "Failed to load Super session",
                    )
                }
                throw error
            }
        }
    }

    private sealed interface DispatchAction {
        data object Launch : DispatchAction
        data class Wait(val gate: CompletableDeferred<Unit>?, val job: Job?) : DispatchAction
    }

    suspend fun send(
        text: String,
        images: List<ImagePart> = emptyList(),
        caller: SuperCallerContext? = null,
    ) {
        val cleanText = text.trim()
        require(cleanText.isNotEmpty() || images.isNotEmpty()) { "Prompt must not be empty" }
        ensureLoaded()
        while (true) {
            val currentHandle = mutex.withLock { handle } ?: error("Super session is unavailable")
            ensureConfiguredHandleModel(currentHandle)
            val launched = tryLaunchOrPrepareWait(
                currentHandle = currentHandle,
                promptText = buildTurnPrompt(cleanText, caller),
                displayUserText = cleanText,
                reminderTitle = null,
                images = images,
            )
            when (launched) {
                DispatchAction.Launch -> return
                is DispatchAction.Wait -> {
                    launched.gate?.await()
                    if (currentHandle.isBusy) {
                        steerLocked(currentHandle, cleanText, images, caller)
                        return
                    }
                    if (launched.job?.isActive == true) {
                        launched.job.join()
                    }
                }
            }
        }
    }

    suspend fun steer(
        text: String,
        images: List<ImagePart> = emptyList(),
        caller: SuperCallerContext? = null,
    ) {
        val cleanText = text.trim()
        require(cleanText.isNotEmpty() || images.isNotEmpty()) { "Message must not be empty" }
        ensureLoaded()
        while (true) {
            val currentHandle = mutex.withLock { handle } ?: error("Super session is unavailable")
            val action = tryLaunchOrPrepareWait(
                currentHandle = currentHandle,
                promptText = buildTurnPrompt(cleanText, caller),
                displayUserText = cleanText,
                reminderTitle = null,
                images = images,
            )
            when (action) {
                DispatchAction.Launch -> return
                is DispatchAction.Wait -> {
                    action.gate?.await()
                    if (currentHandle.isBusy) {
                        steerLocked(currentHandle, cleanText, images, caller)
                        return
                    }
                    if (action.job?.isActive == true) {
                        action.job.join()
                    }
                }
            }
        }
    }

    private suspend fun steerLocked(
        currentHandle: SessionHandle,
        cleanText: String,
        images: List<ImagePart>,
        caller: SuperCallerContext?,
    ) {
        mutex.withLock {
            val existingStreaming = streamingAssistant
            if (existingStreaming != null &&
                (existingStreaming.text.isNotBlank() || existingStreaming.steps.isNotEmpty())
            ) {
                liveMessages += existingStreaming.copy(
                    streaming = false,
                    status = MessageStatus.DONE,
                    finishedAt = clock(),
                )
                streamingAssistant = null
            }
            appendLiveUserMessage(cleanText, reminderTitle = null)
        }
        publishMessagesState()
        val wirePrompt = buildTurnPrompt(cleanText, caller)
        withContext(ioDispatcher) {
            currentHandle.prompt(wirePrompt, images.takeIf { it.isNotEmpty() }, QueueBehavior.Steer)
        }
    }

    suspend fun followUp(text: String) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return
        ensureLoaded()
        while (true) {
            val currentHandle = mutex.withLock { handle } ?: error("Super session is unavailable")
            ensureConfiguredHandleModel(currentHandle)
            val action = tryLaunchOrPrepareWait(
                currentHandle = currentHandle,
                promptText = cleanText,
                displayUserText = null,
                reminderTitle = null,
                images = emptyList(),
            )
            when (action) {
                DispatchAction.Launch -> return
                is DispatchAction.Wait -> {
                    action.gate?.await()
                    if (currentHandle.isBusy) {
                        withContext(ioDispatcher) {
                            currentHandle.prompt(cleanText, null, QueueBehavior.FollowUp)
                        }
                        return
                    }
                    if (action.job?.isActive == true) {
                        action.job.join()
                    }
                }
            }
        }
    }

    suspend fun deliverReminder(prompt: String, reminderName: String? = null) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) return
        ensureLoaded()
        val wireText = when {
            cleanPrompt.startsWith("[Reminder]") -> cleanPrompt
            reminderName.isNullOrBlank() -> "[Reminder] $cleanPrompt"
            else -> "[Reminder] $reminderName: $cleanPrompt"
        }
        val title = reminderName?.takeIf { it.isNotBlank() } ?: "Reminder"
        val bodyPrefix = "[Reminder] $title\nThis is a reminder you set; it is due now.\n\n"
        val displayBody = cleanPrompt.removePrefix(bodyPrefix).trim().ifEmpty { cleanPrompt }
        while (true) {
            val currentHandle = mutex.withLock { handle } ?: error("Super session is unavailable")
            ensureConfiguredHandleModel(currentHandle)
            val action = tryLaunchOrPrepareWait(
                currentHandle = currentHandle,
                promptText = wireText,
                displayUserText = displayBody,
                reminderTitle = title,
                images = emptyList(),
            )
            when (action) {
                DispatchAction.Launch -> return
                is DispatchAction.Wait -> {
                    action.gate?.await()
                    if (currentHandle.isBusy) {
                        mutex.withLock {
                            appendLiveUserMessage(displayBody, reminderTitle = title)
                        }
                        publishMessagesState()
                        withContext(ioDispatcher) {
                            currentHandle.prompt(wireText, null, QueueBehavior.FollowUp)
                        }
                        return
                    }
                    if (action.job?.isActive == true) {
                        action.job.join()
                    }
                }
            }
        }
    }

    suspend fun compact() {
        ensureLoaded()
        val currentHandle = mutex.withLock {
            val h = handle ?: error("Super session is unavailable")
            if (turnLaunching || activeTurnJob?.isActive == true || h.isBusy || _state.value.busy) return
            h
        }
        val compacted = withContext(ioDispatcher) {
            currentHandle.compact()
        }
        val fallbackCommitted = mutex.withLock { committedMessages }
        val committed = runCatching { sanitizeHistory(currentHandle.history()) }.getOrElse { fallbackCommitted }
        val updatedUsage = runCatching { currentHandle.usage() }.getOrNull()
        mutex.withLock {
            committedMessages = committed
            if (compacted != null) {
                liveMessages.clear()
            }
        }
        _state.update {
            it.copy(
                messages = committed,
                usage = updatedUsage ?: it.usage,
                error = null,
            )
        }
        _dirty.tryEmit(Unit)
    }

    fun abort() {
        abortedTurn.set(true)
        val activeHandle = handle
        questionCenter.pending.value.forEach { q ->
            questionCenter.cancel(q.requestId)
        }
        activeHandle?.abort()
    }

    suspend fun archiveAndReset() {
        val jobToWait: Job?
        val currentHandle: SessionHandle?
        mutex.withLock {
            idleDebounceJob?.cancel()
            idleDebounceJob = null
            abortedTurn.set(true)
            jobToWait = activeTurnJob
            currentHandle = handle
        }
        currentHandle?.abort()
        runCatching { jobToWait?.join() }

        val closedHandle: SessionHandle? = mutex.withLock {
            unsubscribe?.invoke()
            unsubscribe = null
            val prev = handle
            handle = null
            prev
        }
        if (closedHandle != null) {
            val entries = runCatching { closedHandle.branchEntries() }.getOrNull()
            memoryAgent?.stageArchivedSessionDelta(
                sourceSessionId = SuperRuntime.SUPER_THREAD_SESSION_ID,
                archivedSessionId = "${SuperRuntime.SUPER_THREAD_SESSION_ID}:archived:${clock()}",
                sessionFile = sessionFile.absolutePath,
                entries = entries,
            )
            runCatching { closedHandle.close() }
        }

        withContext(ioDispatcher) {
            if (sessionFile.isFile && sessionFile.length() > 0L) {
                archiveDir.mkdirs()
                val stamp = ARCHIVE_FORMAT.format(LocalDateTime.now())
                var target = File(archiveDir, "session-$stamp.jsonl")
                var suffix = 1
                while (target.exists()) {
                    target = File(archiveDir, "session-$stamp-${suffix++}.jsonl")
                }
                if (!sessionFile.renameTo(target)) {
                    sessionFile.copyTo(target, overwrite = true)
                    sessionFile.delete()
                }
            } else {
                sessionFile.delete()
            }
        }

        mutex.withLock {
            committedMessages = emptyList()
            liveMessages.clear()
            streamingAssistant = null
            activeRunId = null
            turnLaunching = false
            activeTurnJob = null
            activePromptGate = null
            abortedTurn.set(false)
        }
        openFreshOrExistingHandle()
        _dirty.tryEmit(Unit)
    }

    suspend fun readInstructions(): String = withContext(ioDispatcher) {
        readSuperInstructions().orEmpty()
    }

    suspend fun writeInstructions(content: String) {
        withContext(ioDispatcher) {
            workspaceDir.mkdirs()
            val overrideFile = File(workspaceDir, "AGENTS.override.md")
            val defaultFile = File(workspaceDir, "AGENTS.md")
            val target = if (overrideFile.isFile) overrideFile else defaultFile
            val clean = content.trimEnd()
            if (clean.isBlank()) {
                if (overrideFile.exists()) overrideFile.delete()
                if (defaultFile.exists()) defaultFile.delete()
            } else {
                val tmp = File(workspaceDir, "${target.name}.tmp")
                tmp.writeText(content)
                if (!tmp.renameTo(target)) {
                    target.writeText(content)
                    tmp.delete()
                }
            }
        }
        _dirty.tryEmit(Unit)
    }

    suspend fun exportSnapshot(): SuperRouterExport = withContext(ioDispatcher) {
        val jsonl = if (sessionFile.isFile) runCatching { sessionFile.readText(Charsets.UTF_8) }.getOrDefault("") else ""
        val overrideFile = File(workspaceDir, "AGENTS.override.md")
        val defaultFile = File(workspaceDir, "AGENTS.md")
        val (instName, instContent) = when {
            overrideFile.isFile -> "AGENTS.override.md" to runCatching { overrideFile.readText(Charsets.UTF_8) }.getOrNull()
            defaultFile.isFile -> "AGENTS.md" to runCatching { defaultFile.readText(Charsets.UTF_8) }.getOrNull()
            else -> "AGENTS.md" to null
        }
        SuperRouterExport(
            sessionJsonl = jsonl,
            instructionsFileName = instName,
            instructionsContent = instContent,
            modelPreference = readModelOverride(),
        )
    }

    suspend fun pauseAndExport(abortIfBusy: Boolean): SuperRouterExport {
        val isBusyNow = mutex.withLock { activeTurnJob?.isActive == true || handle?.isBusy == true }
        if (isBusyNow && !abortIfBusy) {
            throw IllegalStateException("super_busy")
        }
        val (jobToWait, currentHandle) = mutex.withLock {
            idleDebounceJob?.cancel()
            idleDebounceJob = null
            abortedTurn.set(true)
            activeTurnJob to handle
        }
        currentHandle?.abort()
        runCatching { jobToWait?.join() }
        val closedHandle = mutex.withLock {
            unsubscribe?.invoke()
            unsubscribe = null
            val prev = handle
            handle = null
            prev
        }
        if (closedHandle != null) {
            runCatching { closedHandle.close() }
        }
        _state.update { it.copy(busy = false, ready = false, activeToolText = null) }
        return exportSnapshot()
    }

    suspend fun importSnapshot(
        export: SuperRouterExport,
        archiveExistingLocal: Boolean,
        configuredProviderIds: Set<String>? = null,
    ): String? {
        return loadMutex.withLock {
            val (jobToWait, currentHandle) = mutex.withLock {
                idleDebounceJob?.cancel()
                idleDebounceJob = null
                abortedTurn.set(true)
                activeTurnJob to handle
            }
            currentHandle?.abort()
            runCatching { jobToWait?.join() }
            val closedHandle = mutex.withLock {
                unsubscribe?.invoke()
                unsubscribe = null
                val prev = handle
                handle = null
                prev
            }
            if (closedHandle != null) {
                runCatching { closedHandle.close() }
            }

            var fallbackNotice: String? = null
            withContext(ioDispatcher) {
                routerDir.mkdirs()
                workspaceDir.mkdirs()
                archiveDir.mkdirs()
                if (archiveExistingLocal && sessionFile.isFile && sessionFile.length() > 0L) {
                    val stamp = ARCHIVE_FORMAT.format(LocalDateTime.now())
                    var backup = File(archiveDir, "standalone-$stamp.jsonl")
                    var suffix = 1
                    while (backup.exists()) {
                        backup = File(archiveDir, "standalone-$stamp-${suffix++}.jsonl")
                    }
                    if (!sessionFile.renameTo(backup)) {
                        sessionFile.copyTo(backup, overwrite = true)
                        sessionFile.delete()
                    }
                }
                if (export.sessionJsonl.isNotBlank()) {
                    val tmp = File(routerDir, "session.jsonl.tmp")
                    tmp.writeText(export.sessionJsonl, Charsets.UTF_8)
                    if (!tmp.renameTo(sessionFile)) {
                        sessionFile.writeText(export.sessionJsonl, Charsets.UTF_8)
                        tmp.delete()
                    }
                } else if (sessionFile.exists()) {
                    sessionFile.delete()
                }

                val overrideFile = File(workspaceDir, "AGENTS.override.md")
                val defaultFile = File(workspaceDir, "AGENTS.md")
                val instContent = export.instructionsContent
                if (instContent != null && instContent.isNotBlank()) {
                    val safeName = if (export.instructionsFileName == "AGENTS.override.md") {
                        "AGENTS.override.md"
                    } else {
                        "AGENTS.md"
                    }
                    if (safeName == "AGENTS.md" && overrideFile.exists()) {
                        overrideFile.delete()
                    }
                    val target = File(workspaceDir, safeName)
                    target.writeText(instContent, Charsets.UTF_8)
                } else {
                    if (overrideFile.exists()) overrideFile.delete()
                    if (defaultFile.exists()) defaultFile.delete()
                }

                val pref = export.modelPreference
                if (pref != null) {
                    val providerAvailable = configuredProviderIds == null || pref.providerId in configuredProviderIds
                    val sdkModel = providers.sdkModel(pref.providerId, pref.modelId)
                    if (providerAvailable && sdkModel != null) {
                        writeModelOverride(pref)
                    } else {
                        if (modelOverrideFile.exists()) modelOverrideFile.delete()
                        fallbackNotice = "${pref.providerId}/${pref.modelId}"
                    }
                } else if (modelOverrideFile.exists()) {
                    modelOverrideFile.delete()
                }
            }

            mutex.withLock {
                committedMessages = emptyList()
                liveMessages.clear()
                streamingAssistant = null
                activeRunId = null
                turnLaunching = false
                abortedTurn.set(false)
            }
            openFreshOrExistingHandle()
            fallbackNotice
        }
    }

    suspend fun appendContextNote(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        ensureLoaded()
        val currentHandle = mutex.withLock { handle } ?: return
        runCatching {
            currentHandle.appendCustomMessage(
                customType = "super.context_note",
                payloadJson = buildJsonObject { put("note", clean) }.toString(),
                text = clean,
                display = false,
            )
        }
    }

    suspend fun changeModel(providerId: String, modelId: String, thinkingLevel: ThinkingLevel) {
        ensureLoaded()
        val currentHandle = mutex.withLock { handle } ?: error("Super session is unavailable")
        val resolved = providers.resolveConfig(ModelConfig(providerId, modelId, thinkingLevel))
        val sdkModel = providers.sdkModel(resolved.providerId, resolved.modelId)
            ?: error("Model not found: ${resolved.providerId}/${resolved.modelId}")
        withContext(ioDispatcher) {
            currentHandle.setModel(sdkModel, resolved.thinkingLevel.runtimeValue())
            writeModelOverride(resolved)
        }
        syncModelState(currentHandle)
        _dirty.tryEmit(Unit)
    }

    suspend fun changeThinking(thinkingLevel: ThinkingLevel) {
        ensureLoaded()
        val currentHandle = mutex.withLock { handle } ?: error("Super session is unavailable")
        withContext(ioDispatcher) {
            currentHandle.setThinkingLevel(thinkingLevel.runtimeValue())
            val updatedConfig = ModelConfig(
                providerId = currentHandle.model.provider,
                modelId = currentHandle.model.id,
                thinkingLevel = thinkingLevel,
            )
            writeModelOverride(updatedConfig)
        }
        syncModelState(currentHandle)
        _dirty.tryEmit(Unit)
    }

    private suspend fun ensureConfiguredHandleModel(currentHandle: SessionHandle) {
        val configured = configuredProviderIds?.invoke()
        if (configured != null && configured.isNotEmpty() && currentHandle.model.provider !in configured) {
            syncDefaultModel(initialModelConfig())
        }
    }

    suspend fun syncDefaultModel(config: ModelConfig) {
        loadMutex.withLock {
            val configured = configuredProviderIds?.invoke()
            val rawOverride = withContext(ioDispatcher) { readModelOverride() }
            val validOverride = rawOverride?.takeIf {
                configured == null || configured.isEmpty() || it.providerId in configured
            }
            if (validOverride != null) return
            if (rawOverride != null) {
                withContext(ioDispatcher) { modelOverrideFile.delete() }
            }
            val resolved = resolveConfiguredModel(config)
            val sdkModel = providers.sdkModel(resolved.providerId, resolved.modelId) ?: return
            val currentHandle = mutex.withLock {
                if (activeTurnJob?.isActive == true) null else handle
            } ?: return
            if (currentHandle.model.provider == resolved.providerId &&
                currentHandle.model.id == resolved.modelId &&
                thinkingLevelOf(currentHandle.thinkingLevel) == resolved.thinkingLevel
            ) {
                return
            }
            withContext(ioDispatcher) {
                currentHandle.setModel(sdkModel, resolved.thinkingLevel.runtimeValue())
            }
            syncModelState(currentHandle)
        }
    }

    private fun resolveConfiguredModel(preferred: ModelConfig): ModelConfig {
        val resolvedPreferred = providers.resolveConfig(preferred)
        val configured = configuredProviderIds?.invoke()
        if (configured == null || configured.isEmpty()) return resolvedPreferred
        if (resolvedPreferred.providerId in configured &&
            providers.sdkModel(resolvedPreferred.providerId, resolvedPreferred.modelId) != null
        ) {
            return resolvedPreferred
        }
        val fallbackSummary = providers.summaries.firstOrNull { summary ->
            summary.id in configured && providers.models(summary.id).isNotEmpty()
        } ?: return resolvedPreferred
        val fallbackOption = providers.models(fallbackSummary.id).firstOrNull() ?: return resolvedPreferred
        return providers.resolveConfig(
            ModelConfig(
                providerId = fallbackSummary.id,
                modelId = fallbackOption.id,
                thinkingLevel = fallbackOption.thinkingLevels.resolveThinkingLevel(ThinkingLevel.OFF),
            ),
        )
    }

    suspend fun answerQuestion(requestId: String, answers: List<QuestionAnswer>) {
        questionCenter.answer(requestId, answers)
    }

    suspend fun cancelQuestion(requestId: String) {
        questionCenter.cancel(requestId)
    }

    fun dismissError() {
        _state.update { it.copy(error = null) }
    }

    private suspend fun openFreshOrExistingHandle() {
        val (opened, history, usage, archivedCount) = withContext(ioDispatcher) {
            routerDir.mkdirs()
            workspaceDir.mkdirs()
            archiveDir.mkdirs()
            val rawOverride = readModelOverride()
            val configured = configuredProviderIds?.invoke()
            val override = rawOverride?.takeIf {
                configured == null || configured.isEmpty() || it.providerId in configured
            }
            if (rawOverride != null && override == null) {
                modelOverrideFile.delete()
            }
            val fallbackConfig = override ?: resolveConfiguredModel(initialModelConfig())
            val hasOverride = override != null
            lastHadEnabledGroups = groupGateway?.currentGroups()?.any { it.enabledInSuper } == true
            val session = sessionFactory.open(
                workspaceDir = workspaceDir,
                sessionFile = sessionFile,
                config = fallbackConfig,
                questionCenter = questionCenter,
                extraSectionsProvider = { buildSystemSections() },
            )
            val loadedHistory = sanitizeHistory(session.history())
            if (!hasOverride &&
                (session.model.provider != fallbackConfig.providerId || session.model.id != fallbackConfig.modelId)
            ) {
                val resolved = resolveConfiguredModel(fallbackConfig)
                val sdkModel = providers.sdkModel(resolved.providerId, resolved.modelId)
                if (sdkModel != null) {
                    session.setModel(sdkModel, resolved.thinkingLevel.runtimeValue())
                }
            }
            OpenHandleSnapshot(
                handle = session,
                history = loadedHistory,
                usage = session.usage(),
                archivedCount = countArchivedFiles(),
            )
        }
        val unsub = opened.subscribe { event ->
            onSessionEvent(opened, event)
        }
        mutex.withLock {
            unsubscribe?.invoke()
            handle = opened
            unsubscribe = unsub
            committedMessages = history
            liveMessages.clear()
            streamingAssistant = null
        }
        syncModelState(opened)
        _state.update {
            it.copy(
                messages = committedMessages,
                busy = false,
                streamingText = "",
                streamingReasoning = "",
                streamingSteps = emptyList(),
                activeToolText = null,
                usage = usage,
                ready = true,
                error = null,
                archivedCount = archivedCount,
            )
        }
    }

    private data class OpenHandleSnapshot(
        val handle: SessionHandle,
        val history: List<AssistantMessage>,
        val usage: SessionUsage?,
        val archivedCount: Int,
    )

    private suspend fun tryLaunchOrPrepareWait(
        currentHandle: SessionHandle,
        promptText: String,
        displayUserText: String?,
        reminderTitle: String?,
        images: List<ImagePart>,
    ): DispatchAction {
        val runId = "srun-" + UUID.randomUUID().toString().replace("-", "").take(10)
        val nowMs = clock()
        val promptGate = CompletableDeferred<Unit>()
        var jobToStart: Job? = null
        val waitAction = mutex.withLock {
            if (turnLaunching || activeTurnJob?.isActive == true || currentHandle.isBusy) {
                return@withLock DispatchAction.Wait(activePromptGate, activeTurnJob)
            }
            turnLaunching = true
            idleDebounceJob?.cancel()
            idleDebounceJob = null
            abortedTurn.set(false)
            activeRunId = runId
            activePromptGate = promptGate
            liveMessages.clear()
            if (displayUserText != null) {
                appendLiveUserMessage(displayUserText, reminderTitle)
            }
            streamingAssistant = AssistantMessage(
                id = nextId.incrementAndGet(),
                role = AssistantRole.ASSISTANT,
                text = "",
                streaming = true,
                status = MessageStatus.RUNNING,
                startedAt = nowMs,
                runId = runId,
            )
            val lazyJob = scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
                var runStatus = RunStatus.DONE
                var runError: String? = null
                val gateWatcher = scope.launch(ioDispatcher) {
                    while (!currentHandle.isBusy && !promptGate.isCompleted) {
                        delay(2L)
                    }
                    promptGate.complete(Unit)
                }
                try {
                    currentHandle.prompt(promptText, images.takeIf { it.isNotEmpty() }, null)
                    if (abortedTurn.get()) {
                        runStatus = RunStatus.STOPPED
                    }
                } catch (cancelled: CancellationException) {
                    runStatus = RunStatus.STOPPED
                    throw cancelled
                } catch (error: Exception) {
                    runStatus = RunStatus.FAILED
                    runError = error.message ?: "Super turn failed"
                } finally {
                    gateWatcher.cancel()
                    promptGate.complete(Unit)
                    val finishedAt = clock()
                    val fallbackCommitted = mutex.withLock { committedMessages }
                    val committed = try {
                        sanitizeHistory(currentHandle.history())
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        logWarn("SuperThreadEngine", "Failed to read Super history", error)
                        fallbackCommitted
                    }
                    val usage = try {
                        currentHandle.usage()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        logWarn("SuperThreadEngine", "Failed to read Super usage", error)
                        null
                    }
                    var shouldReconfigure = false
                    mutex.withLock {
                        committedMessages = committed
                        liveMessages.clear()
                        streamingAssistant = null
                        activeRunId = null
                        activeTurnJob = null
                        turnLaunching = false
                        if (activePromptGate === promptGate) {
                            activePromptGate = null
                        }
                        if (pendingReconfigure) {
                            pendingReconfigure = false
                            shouldReconfigure = true
                        }
                    }
                    syncModelState(currentHandle)
                    _state.update {
                        it.copy(
                            messages = committed,
                            busy = false,
                            streamingText = "",
                            streamingReasoning = "",
                            streamingSteps = emptyList(),
                            activeToolText = null,
                            usage = usage ?: it.usage,
                            error = runError,
                            archivedCount = countArchivedFiles(),
                        )
                    }
                    val terminalEvent = if (runStatus == RunStatus.FAILED) {
                        RuntimeEvent.RunFailed(runId, runError.orEmpty())
                    } else {
                        val lastText = committed.lastOrNull { it.role == AssistantRole.ASSISTANT }?.text.orEmpty()
                        RuntimeEvent.RunFinished(runId, lastText, runStatus, finishedAt)
                    }
                    if (!_events.tryEmit(terminalEvent)) {
                        scope.launch { _events.emit(terminalEvent) }
                    }
                    _events.tryEmit(RuntimeEvent.ActivityChanged(runId, null))
                    _dirty.tryEmit(Unit)
                    if (shouldReconfigure) {
                        scope.launch { runCatching { reconfigure() } }
                    } else {
                        scheduleIdleMemoryDebounce(currentHandle)
                    }
                }
            }
            activeTurnJob = lazyJob
            jobToStart = lazyJob
            null
        }
        if (waitAction != null) return waitAction
        publishMessagesState(busy = true, activeToolText = null, error = null)
        _events.tryEmit(RuntimeEvent.RunStarted(runId, nowMs, displayUserText.orEmpty()))
        _events.tryEmit(RuntimeEvent.ActivityChanged(runId, RuntimeActivity.Thinking))
        jobToStart?.start()
        return DispatchAction.Launch
    }

    private suspend fun onSessionEvent(session: SessionHandle, event: SessionEvent) {
        when (event) {
            is SessionEvent.CompactionStarted -> {
                val entries = runCatching { session.branchEntries() }.getOrNull()
                memoryAgent?.launchCompactionSession(
                    sessionId = SuperRuntime.SUPER_THREAD_SESSION_ID,
                    sessionFile = sessionFile.absolutePath,
                    entries = entries,
                )
            }

            is SessionEvent.CompactionFinished -> {
                val committed = runCatching { sanitizeHistory(session.history()) }.getOrNull() ?: return
                val updatedUsage = runCatching { session.usage() }.getOrNull()
                mutex.withLock {
                    committedMessages = committed
                }
                publishMessagesState()
                if (updatedUsage != null) {
                    _state.update { it.copy(usage = updatedUsage) }
                }
                _dirty.tryEmit(Unit)
            }

            is SessionEvent.AgentEventReceived -> onAgentEvent(event.event)
            else -> Unit
        }
    }

    private suspend fun onAgentEvent(agentEvent: AgentEvent) {
        val nowMs = clock()
        val runId = mutex.withLock { activeRunId.orEmpty() }
        when (agentEvent) {
            is AgentEvent.AgentStart -> {
                mutex.withLock { activePromptGate }?.complete(Unit)
            }

            is AgentEvent.MessageStart -> {
                if (agentEvent.message.asLlmMessage() is UserMessage) {
                    val flushed = mutex.withLock {
                        val existingStreaming = streamingAssistant
                        if (existingStreaming != null &&
                            (existingStreaming.text.isNotBlank() || existingStreaming.steps.isNotEmpty())
                        ) {
                            liveMessages += existingStreaming.copy(
                                streaming = false,
                                status = MessageStatus.DONE,
                                finishedAt = nowMs,
                            )
                            streamingAssistant = null
                            true
                        } else {
                            false
                        }
                    }
                    if (flushed) {
                        publishMessagesState(activeToolText = null)
                    }
                }
            }

            is AgentEvent.MessageUpdate -> when (val update = agentEvent.assistantMessageEvent) {
                is TextDeltaEvent -> {
                    mutex.withLock {
                        val assistant = ensureStreamingAssistant(nowMs, runId)
                        val steps = assistant.steps.toMutableList()
                        val last = steps.lastOrNull()
                        if (last is AssistantStep.Text) {
                            steps[steps.lastIndex] = last.copy(text = last.text + update.delta)
                        } else {
                            steps += AssistantStep.Text(nextId.incrementAndGet(), update.delta)
                        }
                        streamingAssistant = assistant.copy(
                            text = assistant.text + update.delta,
                            steps = steps,
                        )
                    }
                    publishMessagesState()
                    _events.tryEmit(RuntimeEvent.TextDelta(runId, update.delta))
                }

                is ThinkingDeltaEvent -> {
                    mutex.withLock {
                        val assistant = ensureStreamingAssistant(nowMs, runId)
                        val steps = assistant.steps.toMutableList()
                        val last = steps.lastOrNull()
                        if (last is AssistantStep.Reasoning) {
                            steps[steps.lastIndex] = last.copy(text = last.text + update.delta)
                        } else {
                            steps += AssistantStep.Reasoning(nextId.incrementAndGet(), update.delta)
                        }
                        streamingAssistant = assistant.copy(steps = steps)
                    }
                    publishMessagesState()
                    _events.tryEmit(RuntimeEvent.ReasoningDelta(runId, update.delta))
                }

                is ToolCallStartEvent -> {
                    val call = update.partial.content.getOrNull(update.contentIndex) as? io.github.sadami3066.sora.sdk.ai.ToolCall
                    if (call != null && call.id.isNotBlank() && call.name.isNotBlank()) {
                        mutex.withLock {
                            val assistant = ensureStreamingAssistant(nowMs, runId)
                            if (assistant.steps.none { it is AssistantStep.Tool && it.trace.toolCallId == call.id }) {
                                val step = AssistantStep.Tool(
                                    ToolTrace(
                                        id = nextId.incrementAndGet(),
                                        name = call.name,
                                        arguments = emptyMap(),
                                        toolCallId = call.id,
                                        startedAt = nowMs,
                                    ),
                                )
                                streamingAssistant = assistant.copy(steps = assistant.steps + step)
                            }
                        }
                        publishMessagesState(activeToolText = call.name)
                        _events.tryEmit(RuntimeEvent.ToolCallStarted(runId, call.id, call.name, nowMs))
                    }
                }

                else -> Unit
            }

            is AgentEvent.ToolExecutionStart -> {
                val displayArgs = agentEvent.args.toDisplayArguments()
                mutex.withLock {
                    val assistant = ensureStreamingAssistant(nowMs, runId)
                    val steps = assistant.steps.toMutableList()
                    val index = steps.indexOfLast { it is AssistantStep.Tool && it.trace.toolCallId == agentEvent.toolCallId }
                    if (index >= 0) {
                        val trace = (steps[index] as AssistantStep.Tool).trace
                        steps[index] = AssistantStep.Tool(
                            trace.copy(
                                name = agentEvent.toolName.ifBlank { trace.name },
                                arguments = displayArgs.ifEmpty { trace.arguments },
                                rawArguments = agentEvent.args,
                                startedAt = trace.startedAt.takeIf { it > 0L } ?: nowMs,
                            ),
                        )
                    } else {
                        steps += AssistantStep.Tool(
                            ToolTrace(
                                id = nextId.incrementAndGet(),
                                name = agentEvent.toolName,
                                arguments = displayArgs,
                                rawArguments = agentEvent.args,
                                toolCallId = agentEvent.toolCallId,
                                startedAt = nowMs,
                            ),
                        )
                    }
                    streamingAssistant = assistant.copy(steps = steps)
                }
                publishMessagesState(activeToolText = agentEvent.toolName)
                _events.tryEmit(
                    RuntimeEvent.ToolStarted(
                        runId = runId,
                        callId = agentEvent.toolCallId,
                        name = agentEvent.toolName,
                        arguments = displayArgs,
                        rawArguments = agentEvent.args,
                        startedAt = nowMs,
                    ),
                )
            }

            is AgentEvent.ToolExecutionEnd -> {
                val payload = agentEvent.result.toToolResultPayload()
                val text = payload.text()
                val details = agentEvent.result.details as? JsonObject
                val status = if (agentEvent.isError) ToolActivityStatus.FAILED else ToolActivityStatus.DONE
                val (toolDurationMs, remainingActive) = mutex.withLock {
                    val assistant = ensureStreamingAssistant(nowMs, runId)
                    val steps = assistant.steps.toMutableList()
                    val index = steps.indexOfLast { it is AssistantStep.Tool && it.trace.toolCallId == agentEvent.toolCallId }
                    var duration = 0L
                    if (index >= 0) {
                        val trace = (steps[index] as AssistantStep.Tool).trace
                        duration = (nowMs - trace.startedAt).coerceAtLeast(0L)
                        steps[index] = AssistantStep.Tool(
                            trace.copy(
                                status = status,
                                output = text.takeIf { !agentEvent.isError && it.isNotBlank() },
                                error = text.takeIf { agentEvent.isError && it.isNotBlank() },
                                resultPayload = payload,
                                resultDetails = details,
                                durationMs = duration,
                            ),
                        )
                    } else {
                        steps += AssistantStep.Tool(
                            ToolTrace(
                                id = nextId.incrementAndGet(),
                                name = agentEvent.toolName,
                                arguments = emptyMap(),
                                status = status,
                                output = text.takeIf { !agentEvent.isError && it.isNotBlank() },
                                error = text.takeIf { agentEvent.isError && it.isNotBlank() },
                                toolCallId = agentEvent.toolCallId,
                                resultPayload = payload,
                                resultDetails = details,
                            ),
                        )
                    }
                    streamingAssistant = assistant.copy(steps = steps)
                    val active = steps.filterIsInstance<AssistantStep.Tool>()
                        .lastOrNull { it.trace.status == ToolActivityStatus.RUNNING }
                        ?.trace
                        ?.name
                    duration to active
                }
                publishMessagesState(activeToolText = remainingActive)
                _events.tryEmit(
                    RuntimeEvent.ToolFinished(
                        runId = runId,
                        callId = agentEvent.toolCallId,
                        name = agentEvent.toolName,
                        result = text,
                        isError = agentEvent.isError,
                        durationMs = toolDurationMs,
                        payload = payload,
                        details = details,
                    ),
                )
            }

            else -> Unit
        }
    }

    private fun appendLiveUserMessage(text: String, reminderTitle: String?) {
        liveMessages += AssistantMessage(
            id = nextId.incrementAndGet(),
            role = AssistantRole.USER,
            text = text,
            reminder = reminderTitle,
            startedAt = clock(),
        )
    }

    private fun ensureStreamingAssistant(nowMs: Long, runId: String): AssistantMessage =
        streamingAssistant ?: AssistantMessage(
            id = nextId.incrementAndGet(),
            role = AssistantRole.ASSISTANT,
            text = "",
            streaming = true,
            status = MessageStatus.RUNNING,
            startedAt = nowMs,
            runId = runId,
        ).also { streamingAssistant = it }

    private suspend fun publishMessagesState(
        busy: Boolean? = null,
        activeToolText: String? = _state.value.activeToolText,
        error: String? = _state.value.error,
    ) {
        val (snapshot, streaming) = mutex.withLock {
            val combined = buildList {
                addAll(committedMessages)
                addAll(liveMessages)
                streamingAssistant?.let { add(it) }
            }
            combined to streamingAssistant
        }
        val reasoning = streaming?.steps
            ?.filterIsInstance<AssistantStep.Reasoning>()
            ?.joinToString("\n") { it.text }
            .orEmpty()
        _state.update { current ->
            current.copy(
                messages = snapshot,
                busy = busy ?: current.busy,
                streamingText = streaming?.text.orEmpty(),
                streamingReasoning = reasoning,
                streamingSteps = streaming?.steps.orEmpty(),
                activeToolText = activeToolText,
                error = error,
            )
        }
    }

    private fun syncModelState(session: SessionHandle) {
        val providerId = session.model.provider
        val modelId = session.model.id
        val option = providers.models(providerId).firstOrNull { it.id == modelId }
        val label = option?.displayName ?: modelId
        val thinking = thinkingLevelOf(session.thinkingLevel)
        val levels = option?.thinkingLevels?.takeIf { it.isNotEmpty() } ?: listOf(ThinkingLevel.OFF)
        _state.update {
            it.copy(
                providerId = providerId,
                modelId = modelId,
                modelLabel = label,
                thinkingLevel = thinking,
                thinkingLevels = levels,
            )
        }
    }

    private fun scheduleIdleMemoryDebounce(session: SessionHandle) {
        if (memoryAgent == null) return
        if (idleDebounceMsProvider == null && idleDebounceMs <= 0L) return
        idleDebounceJob?.cancel()
        idleDebounceJob = scope.launch(ioDispatcher) {
            val waitMs = idleDebounceMsProvider?.invoke() ?: idleDebounceMs
            if (waitMs <= 0L) return@launch
            delay(waitMs)
            if (activeTurnJob?.isActive == true) return@launch
            val entries = runCatching { session.branchEntries() }.getOrNull() ?: return@launch
            memoryAgent.launchIdleSession(
                sessionId = SuperRuntime.SUPER_THREAD_SESSION_ID,
                sessionFile = sessionFile.absolutePath,
                entries = entries,
            )
        }
    }

    private fun buildSystemSections(): Map<String, String> = buildMap {
        val allGroups = groupGateway?.currentGroups().orEmpty()
        val selfDeviceId = selfDeviceIdProvider().trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
        val groupedBotKeys = buildGroupedBotKeys(allGroups, selfDeviceId)
        val standaloneBlueprints = currentBlueprints.filterNot { bp ->
            isBotInGroupedSet(bp, groupedBotKeys, selfDeviceId)
        }
        val enabledGroups = allGroups.filter { it.enabledInSuper }
        put(
            "super_role",
            wrapPromptSection(
                "super_role",
                superRoleInstructions(
                    profile = platformProfile,
                    multiDevice = multiDeviceModeProvider(),
                    hostDeviceName = hostDeviceNameProvider(),
                    blueprints = standaloneBlueprints,
                    hasEnabledGroups = enabledGroups.isNotEmpty(),
                ),
            ),
        )
        put("available_bots", wrapPromptSection("available_bots", formatAvailableBots(standaloneBlueprints)))
        if (enabledGroups.isNotEmpty()) {
            put(
                "available_groups",
                wrapPromptSection("available_groups", formatAvailableGroups(enabledGroups, currentBlueprints, selfDeviceId)),
            )
        }
        readSuperInstructions()?.let { instructions ->
            put("super_instructions", wrapPromptSection("super_instructions", instructions))
        }
    }

    private fun buildGroupedBotKeys(
        groups: List<io.github.sadami3066.sora.runtime.ProjectGroup>,
        selfDeviceId: String,
    ): Set<String> {
        if (groups.isEmpty()) return emptySet()
        val out = HashSet<String>()
        for (grp in groups) {
            for (ref in grp.memberBotRefs) {
                val trimmed = ref.trim()
                if (trimmed.isEmpty()) continue
                out += trimmed
                out += SuperRuntime.toCanonicalBotRef(trimmed, selfDeviceId)
                SuperRuntime.parseAnyBotRef(trimmed, selfDeviceId)?.let { (devId, botId) ->
                    out += SuperRuntime.canonicalBotRef(devId, botId)
                    if (devId == selfDeviceId || devId == SuperRuntime.DEFAULT_LOCAL_DEVICE_ID) {
                        out += SuperRuntime.canonicalBotRef(selfDeviceId, botId)
                        out += SuperRuntime.canonicalBotRef(SuperRuntime.DEFAULT_LOCAL_DEVICE_ID, botId)
                    }
                }
            }
        }
        return out
    }

    private fun isBotInGroupedSet(
        bp: BotBlueprint,
        groupedKeys: Set<String>,
        selfDeviceId: String,
    ): Boolean {
        if (groupedKeys.isEmpty()) return false
        if (bp.ref in groupedKeys) return true
        val canonical = SuperRuntime.canonicalBotRef(bp.deviceId, bp.botId)
        if (canonical in groupedKeys) return true
        if (bp.isOnDevice(selfDeviceId) && SuperRuntime.canonicalBotRef(SuperRuntime.DEFAULT_LOCAL_DEVICE_ID, bp.botId) in groupedKeys) {
            return true
        }
        return false
    }

    private fun formatAvailableGroups(
        enabledGroups: List<io.github.sadami3066.sora.runtime.ProjectGroup>,
        blueprints: List<BotBlueprint>,
        selfDeviceId: String,
    ): String {
        if (enabledGroups.isEmpty()) {
            return "No multi-bot teams (groups) are currently enabled in Sora Team."
        }
        val botsByRef = blueprints.associateBy { it.ref }
        return enabledGroups.joinToString("\n\n") { grp ->
            buildString {
                append("- id: ").append(grp.id)
                append(" | name: ").append(grp.name)
                grp.workingDir?.let { wd ->
                    append(" | cwd=").append(wd.path).append(" (device=").append(wd.deviceId).append(")")
                }
                if (grp.projectBrief.isNotBlank()) {
                    append("\n  brief: ").append(grp.projectBrief.trim().take(400))
                }
                append("\n  members (${grp.memberBotRefs.size}): ")
                if (grp.memberBotRefs.isEmpty()) {
                    append("none")
                } else {
                    append(
                        grp.memberBotRefs.joinToString("; ") { ref ->
                            val canonical = SuperRuntime.toCanonicalBotRef(ref, selfDeviceId)
                            val bp = botsByRef[ref] ?: botsByRef[canonical]
                            if (bp != null) {
                                val devName = bp.deviceName.ifBlank { bp.deviceId }
                                "${bp.name} (ref=$ref, device=$devName, ${if (bp.online) "online" else "offline"})"
                            } else {
                                ref
                            }
                        },
                    )
                }
            }
        }
    }

    private fun readSuperInstructions(): String? {
        val candidate = listOf("AGENTS.override.md", "AGENTS.md")
            .map { name -> File(workspaceDir, name) }
            .firstOrNull { file -> file.isFile && file.canRead() }
            ?: return null
        val bytes = runCatching {
            candidate.inputStream().use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                var remaining = MAX_SUPER_INSTRUCTIONS_BYTES
                while (remaining > 0) {
                    val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    remaining -= read
                }
                out.toByteArray()
            }
        }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        return String(bytes, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }

    private fun formatAvailableBots(blueprints: List<BotBlueprint>): String {
        val enabled = blueprints.filter { it.enabledInSuper }
        if (enabled.isEmpty()) {
            val directList = buildList {
                add("light conversation")
                add("memory")
                add("timers")
                if (platformProfile.hasCalendar) add("calendar")
                add("web queries")
            }.joinToString(", ")
            return "No assistants are enabled in the team yet. Handle $directList directly, or ask the user to enable team assistants."
        }
        val selfDeviceId = selfDeviceIdProvider().trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
        return enabled.joinToString("\n\n") { bot ->
            val devName = bot.deviceName.ifBlank { bot.deviceId }
            val deviceLabel = if (bot.isOnDevice(selfDeviceId)) {
                "$devName (${bot.deviceId}, host)"
            } else {
                "$devName (${bot.deviceId})"
            }
            val caps = buildList {
                if (bot.capabilities.skills.isNotEmpty()) {
                    add("skills=${bot.capabilities.skills.take(MAX_CAP_ITEMS).joinToString(",")}")
                }
                if (bot.capabilities.plugins.isNotEmpty()) {
                    add("plugins=${bot.capabilities.plugins.take(MAX_CAP_ITEMS).joinToString(",")}")
                }
                if (bot.capabilities.mcpServers.isNotEmpty()) {
                    add("mcp=${bot.capabilities.mcpServers.take(MAX_CAP_ITEMS).joinToString(",")}")
                }
                if (bot.capabilities.screenTools) add("screen=yes")
                if (bot.capabilities.miniappTools) add("miniapp=yes")
                if (bot.capabilities.browserTools) add("browser=yes")
                bot.capabilities.systemShell?.takeIf { it.isNotBlank() }?.let { add("system_shell=$it") }
                if (bot.capabilities.disabledBaseTools.isNotEmpty()) {
                    add("disabled_base=${bot.capabilities.disabledBaseTools.take(MAX_CAP_ITEMS).joinToString(",")}")
                }
            }.joinToString(" | ")
            buildString {
                append("- ref: ").append(bot.ref)
                append(" | name: ").append(bot.name)
                append(" | device: ").append(deviceLabel)
                bot.groupName?.takeIf { it.isNotBlank() }?.let { groupName ->
                    append(" | group=").append(groupName)
                    bot.groupWorkingDir?.takeIf { it.isNotBlank() }?.let { dir ->
                        append(" (").append(dir).append(")")
                    }
                }
                if (bot.intro.isNotBlank()) {
                    append("\n  intro: ").append(bot.intro.trim())
                }
                if (caps.isNotBlank()) {
                    append("\n  capabilities: ").append(caps)
                }
            }
        }
    }

    private fun countArchivedFiles(): Int =
        archiveDir.listFiles()?.count { it.isFile && it.name.endsWith(".jsonl") } ?: 0

    private fun readModelOverride(): ModelConfig? {
        if (!modelOverrideFile.isFile) return null
        val obj = runCatching { JSON.parseToJsonElement(modelOverrideFile.readText()) as? JsonObject }.getOrNull()
            ?: return null
        val providerId = (obj["providerId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val modelId = (obj["modelId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val thinking = thinkingLevelOf((obj["thinkingLevel"] as? JsonPrimitive)?.contentOrNull)
        return ModelConfig(providerId = providerId, modelId = modelId, thinkingLevel = thinking)
    }

    private fun writeModelOverride(config: ModelConfig) {
        routerDir.mkdirs()
        val obj = buildJsonObject {
            put("providerId", config.providerId)
            put("modelId", config.modelId)
            put("thinkingLevel", config.thinkingLevel.name)
        }
        val tmp = File(routerDir, "model.json.tmp")
        tmp.writeText(obj.toString())
        if (!tmp.renameTo(modelOverrideFile)) {
            modelOverrideFile.writeText(obj.toString())
            tmp.delete()
        }
    }

    companion object {
        const val DEFAULT_IDLE_DEBOUNCE_MS = 5 * 60_000L
        private const val EVENT_BUFFER_CAPACITY = 256
        private const val MAX_CAP_ITEMS = 8
        private const val MAX_SUPER_INSTRUCTIONS_BYTES = 64 * 1024
        private val ARCHIVE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        private val JSON = Json { ignoreUnknownKeys = true }

        val SUPER_ALLOWED_TOOLS: Set<String> = setOf(
            "read",
            "ls",
            "grep",
            "find",
            "memory_search",
            "memory_inspect_entity",
            "memory_read_archive",
            "memory_dispatch",
            "present",
            "ask_user_question",
            "timer",
            "calendar",
            "web_search",
            "web_fetch",
            "bot",
            "group",
        )

        private fun formatBotsStatusSummary(blueprints: List<BotBlueprint>): String? {
            val enabled = blueprints.filter { it.enabledInSuper }
            if (enabled.isEmpty()) return null
            val entries = enabled.joinToString(", ") { bot ->
                val state = when {
                    !bot.online -> "offline"
                    bot.busy -> "busy"
                    else -> "idle"
                }
                "${bot.name}(${bot.ref}):$state"
            }
            return "[bots_status $entries]"
        }

        private val CALLER_HEADER_REGEX = Regex("^\\[super_caller [^\\]]+\\]\\n?")
        private val BOTS_STATUS_HEADER_REGEX = Regex("^\\[bots_status [^\\]]+\\]\\n?")

        private fun formatCallerPrompt(
            cleanText: String,
            caller: SuperCallerContext?,
            botsStatusLine: String? = null,
        ): String {
            val headers = buildList {
                if (caller != null && caller.deviceId.isNotBlank()) {
                    val safeName = caller.deviceName.replace("\"", "'").replace("]", ")").trim().ifEmpty { caller.deviceId }
                    val safePlatform = caller.platform.replace("\"", "'").replace("]", ")").trim().ifEmpty { "unknown" }
                    add("""[super_caller device="$safeName" platform="$safePlatform" id="${caller.deviceId}"]""")
                }
                botsStatusLine?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            if (headers.isEmpty()) return cleanText
            val prefix = headers.joinToString("\n")
            return if (cleanText.isEmpty()) prefix else "$prefix\n$cleanText"
        }

        fun sanitizeHistory(messages: List<AssistantMessage>): List<AssistantMessage> =
            messages.map { msg ->
                if (msg.role == AssistantRole.USER &&
                    (msg.text.startsWith("[super_caller ") || msg.text.startsWith("[bots_status "))
                ) {
                    val cleaned = msg.text
                        .replaceFirst(CALLER_HEADER_REGEX, "")
                        .replaceFirst(BOTS_STATUS_HEADER_REGEX, "")
                    if (cleaned != msg.text) msg.copy(text = cleaned) else msg
                } else {
                    msg
                }
            }

        private fun superRoleInstructions(
            profile: SuperPlatformProfile = SuperPlatformProfile(),
            multiDevice: Boolean = false,
            hostDeviceName: String = "",
            blueprints: List<BotBlueprint> = emptyList(),
            hasEnabledGroups: Boolean = false,
        ): String {
            val activeTeam = if (multiDevice) blueprints.filter { it.enabledInSuper } else emptyList()
            val canDelegateScreen = profile.hasScreenAutomation || activeTeam.any { it.capabilities.screenTools }
            val canDelegateMiniapps = profile.hasMiniapps || activeTeam.any { it.capabilities.miniappTools }
            val canDelegatePlugins = profile.hasPlugins || activeTeam.any { it.capabilities.plugins.isNotEmpty() }
            val directCapabilities = buildList {
                add("personal memory (search/inspect/read archive and async memory_dispatch)")
                add("timers (including Sora and Bot timers)")
                if (profile.hasCalendar) add("calendar events")
                add("quick web lookups")
            }.joinToString(", ")
            val delegateCapabilities = buildList {
                add("file writes/edits")
                add("shell execution")
                if (canDelegateScreen) add("screen automation")
                if (canDelegateMiniapps) add("miniapp authoring")
                if (canDelegatePlugins) add("plugins")
                add("MCP")
                add("tasks targeting another device")
            }.joinToString(", ")
            val deviceLocation = if (profile.isDesktop) "the local computer's" else "the phone's"
            val identityLine = if (multiDevice) {
                val hostDesc = hostDeviceName.takeIf { it.isNotBlank() } ?: profile.deviceNoun
                "You are Sora, the user's single unified Personal Agent & Task Router across all connected devices (currently hosted on $hostDesc). When a user message starts with [super_caller device=\"...\" platform=\"...\" id=\"...\"], the user is currently typing from that device—treat references like 'this phone' / 'this device' / 'here' as referring to that caller device and delegate device-specific actions to a bot on that device via the bot tool."
            } else {
                "You are Sora, the user's single persistent Personal Agent & Task Router on ${profile.deviceNoun}."
            }
            return """
            $identityLine
            - Respond quickly and naturally. Handle light conversation, $directCapabilities directly without delegating.
            - You also have read-only local query tools (read, ls, grep, find) with explicit absolute paths to inspect $deviceLocation files and environment before answering or delegating. Do not fabricate file edits or shell outputs—delegate $delegateCapabilities to a suitable enabled bot from <available_bots> using the bot tool.
            - bot(action=send) runs asynchronously and returns immediately. Acknowledge dispatch clearly and never claim a task finished before receiving its completion receipt. If you decide on a Bot question after a [Bot waiting-input timeout] notice, report your decision clearly to the user.
            - When a Bot produces files, images, videos, or html reports (returned as bot-artifact://<botRef>/<artifactId> URIs), call present(items=[...]) with those bot-artifact:// paths so the user gets native rich preview cards. Do not fabricate local file paths for remote artifacts.
        """.trimIndent() + if (hasEnabledGroups) {
                "\n- Coordinated multi-bot teams listed in <available_groups> handle tasks via group(action=list|send|steer|inspect|stop|answer|dismiss). Bots belonging to a team are omitted from <available_bots> so work flows cleanly through their team."
            } else {
                ""
            }
        }

        fun defaultFactory(
            agentDir: File,
            credentials: CredentialStore,
            transport: HttpTransport,
            providers: ProviderCatalog,
            personalization: suspend () -> Personalization,
            memoryStore: MemoryStore?,
            timerService: () -> TimerService,
            miniappStore: MiniappStore? = null,
            extraTools: () -> List<CodingTool>,
            botGateway: BotOrchestrationGateway,
            botTargetValidator: (suspend (String) -> Boolean)? = null,
            cardExists: (String) -> Boolean,
            artifactResolver: suspend (String) -> File?,
            compactionSettingsProvider: () -> CompactionSettings,
            hostEnvironment: HostEnvironmentProvider? = null,
            sharedStorage: suspend () -> Boolean = { false },
            storageMounts: suspend () -> List<StorageMountInfo> = { emptyList() },
            timerFactory: (TimerService, SessionBinding) -> List<CodingTool> = { service, binding ->
                timerTools(
                    service = service,
                    binding = binding,
                    scope = TimerToolScope.SORA_AND_BOTS,
                    botTargetValidator = botTargetValidator,
                    hasCalendarTool = true,
                )
            },
            memoryAgent: MemoryAgentService? = null,
            hostPlatformLabel: String = "Android",
            platformProfile: SuperPlatformProfile = SuperPlatformProfile(),
            promptAppDataDir: File? = null,
            groupGateway: GroupSuperGateway? = null,
            blueprintsProvider: () -> List<BotBlueprint> = { emptyList() },
            selfDeviceIdProvider: () -> String = { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID },
        ): SuperEngineFactory = SuperEngineFactory { workspaceDir, sessionFile, config, questionCenter, extraSectionsProvider ->
            val superTimerBinding = SessionBinding(supportsChatDelivery = true)
            superTimerBinding.bind(
                BoundSession(
                    sessionId = SuperRuntime.SUPER_THREAD_SESSION_ID,
                    sessionFile = sessionFile.absolutePath,
                    cwd = workspaceDir.absolutePath,
                    botId = SuperRuntime.SORA_TIMER_TARGET,
                ),
            )
            val toolContext = AppToolContext(
                questionCenter = questionCenter,
                supportsPlugins = platformProfile.hasPlugins,
                extraToolFactories = listOf(
                    { _, binding ->
                        buildList {
                            if (memoryStore != null) {
                                addAll(
                                    memoryTools(
                                        store = memoryStore,
                                        agentService = memoryAgent,
                                        scope = { MemoryAccessScope.PERSONAL },
                                        allowDispatch = { memoryAgent != null },
                                        sessionId = { SuperRuntime.SUPER_THREAD_SESSION_ID },
                                        isSessionExcluded = { false },
                                    ),
                                )
                            }
                            add(
                                presentTool(
                                    miniappLookup = miniappStore?.let(::miniappLookup),
                                    session = { binding.current() },
                                    cardExists = { id -> binding.hasCardToolResult(id) || cardExists(id) },
                                    artifactResolver = artifactResolver,
                                    miniappsEnabled = platformProfile.hasMiniapps,
                                ),
                            )
                            addAll(timerFactory(timerService(), superTimerBinding))
                            addAll(extraTools())
                            add(botOrchestrationTool(botGateway))
                            if (groupGateway != null && groupGateway.currentGroups().any { it.enabledInSuper }) {
                                add(groupOrchestrationTool(groupGateway, blueprintsProvider, selfDeviceIdProvider))
                            }
                        }
                    },
                ),
            )
            val engine = PiSessionEngine(
                workspace = workspaceDir,
                agentDir = agentDir,
                credentials = credentials,
                transport = transport,
                hostEnvironment = hostEnvironment,
                providers = providers,
                personalization = personalization,
                sharedStorage = sharedStorage,
                storageMounts = storageMounts,
                toolContext = toolContext,
                memory = memoryStore,
                promptAppDataDir = promptAppDataDir ?: if (platformProfile.isDesktop) agentDir else null,
                compactionSettingsProvider = compactionSettingsProvider,
                extraSystemPromptSectionsProvider = extraSectionsProvider,
                defaultShellEnabled = false,
                defaultMcpEnabled = false,
                defaultToolsFilter = { it.name in SUPER_ALLOWED_TOOLS },
                captureMemoryOnClose = false,
                includePromptResources = false,
                readOnlyPathsPrompt = true,
                enableReadOnlyQueryTools = true,
                memoryScope = { MemoryAccessScope.PERSONAL },
                awaitMemoryReady = { memoryAgent?.awaitHighPriority(1_500L) },
                environmentLinesOverride = {
                    if (platformProfile.isDesktop) {
                        val envLines = hostEnvironment?.current()?.promptLines.orEmpty()
                        envLines + "Role: Sora desktop orchestrator (read-only local inspection via read/ls/grep/find; delegate file edits, shell execution, and MCP tasks directly to bots)."
                    } else {
                        val access = hostEnvironment?.current()?.access?.name?.lowercase() ?: "local"
                        listOf(
                            "Platform: $hostPlatformLabel Sora orchestrator (read-only local inspection via read/ls/grep/find; host access: $access; delegate file writes, bash, screen, miniapp, plugins and MCP directly to bots).",
                        )
                    }
                },
            )
            engine.create(file = sessionFile.absolutePath, config = config)
        }
    }
}
