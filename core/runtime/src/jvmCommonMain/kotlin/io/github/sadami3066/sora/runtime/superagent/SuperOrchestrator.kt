package io.github.sadami3066.sora.runtime.superagent

import io.github.sadami3066.sora.runtime.AgentRuntime
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchMilestone
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotDispatchStatus
import io.github.sadami3066.sora.runtime.BotDispatchTurnResult
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.DispatchedArtifactRef
import io.github.sadami3066.sora.runtime.DispatchedCardRef
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.NewTimer
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.ProjectGroup
import io.github.sadami3066.sora.runtime.ProviderDirectory
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.QuestionCenter
import io.github.sadami3066.sora.runtime.RunStatus
import io.github.sadami3066.sora.runtime.RuntimeActivity
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SuperCallerContext
import io.github.sadami3066.sora.runtime.SuperHostSnapshotData
import io.github.sadami3066.sora.runtime.SuperModelCatalog
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperRuntimeSettings
import io.github.sadami3066.sora.runtime.SuperSettingsPatch
import io.github.sadami3066.sora.runtime.SuperThreadState
import io.github.sadami3066.sora.runtime.SuperTimerExport
import io.github.sadami3066.sora.runtime.SuperTimerItem
import io.github.sadami3066.sora.runtime.SuperTimerSaveRequest
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.Timer
import io.github.sadami3066.sora.runtime.TimerPatch
import io.github.sadami3066.sora.runtime.TimerService
import io.github.sadami3066.sora.runtime.TimerTrigger
import io.github.sadami3066.sora.runtime.TurnSource
import io.github.sadami3066.sora.runtime.UserQuestion
import io.github.sadami3066.sora.runtime.logWarn
import io.github.sadami3066.sora.runtime.timerTriggerFromJsonObject
import io.github.sadami3066.sora.runtime.toJsonObject
import io.github.sadami3066.sora.runtime.toSuperTimerItem
import io.github.sadami3066.sora.runtime.toTimerTrigger
import io.github.sadami3066.sora.runtime.validationError
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class SuperOrchestrator(
    private val dispatchTracker: BotDispatchTracker,
    private val runtimeHost: AgentRuntime,
    private val localQuestionCenter: QuestionCenter? = null,
    private val localBotWorkspaceDirProvider: ((String) -> File)? = null,
    private val remoteDispatchGateway: RemoteBotDispatchGateway? = null,
    private val localBotsProvider: suspend () -> List<BotBlueprint>,
    private val remoteBotsProvider: suspend () -> List<BotBlueprint> = { emptyList() },
    private val timerService: (() -> TimerService)? = null,
    private val imageNormalizer: suspend (File) -> ImagePart? = { null },
    private val scope: CoroutineScope,
    private val coalesceWindowMs: Long = DEFAULT_COALESCE_WINDOW_MS,
    private val watchdogIntervalMs: Long = DEFAULT_WATCHDOG_INTERVAL_MS,
    private val settingsProvider: (() -> SuperRuntimeSettings)? = null,
    private val settingsUpdater: (suspend (SuperRuntimeSettings) -> SuperRuntimeSettings)? = null,
    private val providerDirectory: ProviderDirectory? = null,
    private val configuredProviderIdsProvider: (() -> Set<String>)? = null,
    private val selfDeviceIdProvider: () -> String = { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID },
    private val groupReminderDelivery: (suspend (groupId: String, targetMemberBotRefs: List<String>, text: String, reminderName: String?) -> Boolean)? = null,
    private val groupGateway: GroupSuperGateway? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    threadEngineFactory: (
        gateway: BotOrchestrationGateway,
        cardExists: (String) -> Boolean,
        artifactResolver: suspend (String) -> File?,
    ) -> SuperThreadEngine,
) : SuperRuntime {

    private val botGateway = object : BotOrchestrationGateway {
        override fun selfDeviceId(): String = currentSelfDeviceId()

        override fun isDeviceOnline(deviceId: String): Boolean =
            deviceId == currentSelfDeviceId() || _blueprints.value.any { it.deviceId == deviceId && it.online }

        override suspend fun listBots(query: String?): List<BotBlueprint> = gatewayListBots(query)

        override suspend fun listActiveDispatches(): List<BotDispatchRecord> {
            ensureStarted()
            return dispatchTracker.activeDispatches.value
        }

        override suspend fun sendToBot(
            botQuery: String,
            message: String,
            attachmentPaths: List<String>,
        ): BotDispatchRecord = gatewaySendToBot(botQuery, message, attachmentPaths)

        override suspend fun steerBot(botQuery: String, message: String): BotDispatchRecord? =
            gatewaySteerBot(botQuery, message)

        override suspend fun stopBot(botQuery: String) = gatewayStopBot(botQuery)

        override suspend fun inspectBot(botQuery: String, tail: Int): BotInspectResult =
            gatewayInspectBot(botQuery, tail)

        override suspend fun compactBot(botQuery: String) = gatewayCompactBot(botQuery)

        override suspend fun answerBotQuestion(
            botQuery: String,
            requestId: String,
            answers: List<QuestionAnswer>,
        ) = gatewayAnswerBotQuestion(botQuery, requestId, answers, bySuper = true)

        override suspend fun dismissBotQuestion(
            botQuery: String,
            requestId: String,
        ) = gatewayDismissBotQuestion(botQuery, requestId, bySuper = true)
    }

    private val threadEngine: SuperThreadEngine = threadEngineFactory(
        botGateway,
        { cardId -> cardById(cardId) != null },
        ::resolveArtifactFile,
    )

    override val threadState: StateFlow<SuperThreadState> = threadEngine.state
    override val activeDispatches: StateFlow<List<BotDispatchRecord>> = dispatchTracker.activeDispatches

    private val _blueprints = MutableStateFlow<List<BotBlueprint>>(emptyList())
    override val blueprints: StateFlow<List<BotBlueprint>> = _blueprints.asStateFlow()

    override val pendingBotQuestions: StateFlow<List<PendingQuestion>> = dispatchTracker.activeDispatches
        .map { list -> list.mapNotNull { it.pendingQuestion } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _dispatchProgress = MutableSharedFlow<BotDispatchProgressEvent>(extraBufferCapacity = PROGRESS_BUFFER)
    override val dispatchProgress: SharedFlow<BotDispatchProgressEvent> = _dispatchProgress.asSharedFlow()

    override val superThreadEvents: SharedFlow<RuntimeEvent> = threadEngine.events

    private val _stateDirty = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    val stateDirty: SharedFlow<Unit> = _stateDirty.asSharedFlow()

    private val _cardsUpdated = MutableSharedFlow<List<DispatchedCardRef>>(extraBufferCapacity = 32)
    val cardsUpdated: SharedFlow<List<DispatchedCardRef>> = _cardsUpdated.asSharedFlow()

    private val hostActive = AtomicBoolean(true)
    @Volatile
    private var pausedTimerIdsForHandover: List<String> = emptyList()
    private val started = AtomicBoolean(false)
    private val initMutex = Mutex()
    private val milestoneMutex = Mutex()
    private val settingsMutex = Mutex()
    private val pendingMilestones = mutableListOf<BotDispatchMilestone>()
    private var coalesceJob: Job? = null
    private var watchdogJob: Job? = null

    private val stalledAlerted = ConcurrentHashMap.newKeySet<String>()
    private val questionStartedAt = ConcurrentHashMap<String, Long>()
    private val escalatedQuestionIds = ConcurrentHashMap.newKeySet<String>()
    private val lastDeltaProgressUpdateMs = ConcurrentHashMap<String, Long>()
    private val lastStalledReprobeMs = ConcurrentHashMap<String, Long>()

    override fun bindTimerHandler() {
        registerTimerHandler()
    }

    override suspend fun ensureStarted() = withContext(Dispatchers.IO) {
        if (!started.get()) {
            initMutex.withLock {
                if (!started.get()) {
                    dispatchTracker.ensure()
                    dispatchTracker.migrateCanonicalIdentity(currentSelfDeviceId())
                    registerTimerHandler()
                    startCollectors()
                    startWatchdog()
                    rebuildBlueprints()
                    reconcileStaleLocalDispatches()
                    try {
                        val remoteDispatches = dispatchTracker.activeDispatches.value.filter { it.isRemoteToHost() }
                        if (remoteDispatches.isNotEmpty()) {
                            remoteDispatchGateway?.reattachActiveDispatches(remoteDispatches)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        logWarn("SuperOrchestrator", "Failed to reattach remote dispatches on start", error)
                    }
                    started.set(true)
                }
            }
        }
        threadEngine.ensureLoaded()
    }

    private fun currentSelfDeviceId(): String =
        selfDeviceIdProvider().trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }

    private fun BotDispatchRecord.isRemoteToHost(): Boolean = !isOnDevice(currentSelfDeviceId())

    private fun BotBlueprint.isRemoteToHost(): Boolean = !isOnDevice(currentSelfDeviceId())

    suspend fun migrateIdentity(newDeviceId: String) {
        dispatchTracker.migrateCanonicalIdentity(newDeviceId)
        rebuildBlueprints()
    }

    fun isHostActive(): Boolean = hostActive.get()

    fun setHostActive(active: Boolean) {
        val prev = hostActive.getAndSet(active)
        if (active && !prev && started.get()) {
            registerTimerHandler()
            scope.launch { runCatching { rebuildBlueprints() } }
        }
    }

    fun routerWorkspaceDir(): File = threadEngine.workspaceDir

    override suspend fun send(text: String, images: List<ImagePart>) {
        send(text, images, caller = null)
    }

    override suspend fun send(
        text: String,
        images: List<ImagePart>,
        caller: SuperCallerContext?,
    ) {
        ensureStarted()
        threadEngine.send(text, images, caller)
    }

    override suspend fun steer(text: String, images: List<ImagePart>) {
        steer(text, images, caller = null)
    }

    override suspend fun steer(
        text: String,
        images: List<ImagePart>,
        caller: SuperCallerContext?,
    ) {
        ensureStarted()
        threadEngine.steer(text, images, caller)
    }

    override fun abortSuper() {
        threadEngine.abort()
    }

    override suspend fun compactSuper() {
        ensureStarted()
        threadEngine.compact()
    }

    override suspend fun archiveAndResetSuper() {
        ensureStarted()
        threadEngine.archiveAndReset()
    }

    override suspend fun answerSuperQuestion(requestId: String, answers: List<QuestionAnswer>) {
        ensureStarted()
        threadEngine.answerQuestion(requestId, answers)
    }

    override suspend fun cancelSuperQuestion(requestId: String) {
        ensureStarted()
        threadEngine.cancelQuestion(requestId)
    }

    override suspend fun answerBotQuestion(
        botRef: String,
        requestId: String,
        answers: List<QuestionAnswer>,
    ) {
        gatewayAnswerBotQuestion(botRef, requestId, answers, bySuper = false)
    }

    override suspend fun dismissBotQuestion(botRef: String, requestId: String) {
        gatewayDismissBotQuestion(botRef, requestId, bySuper = false)
    }

    override suspend fun stopDispatchedBot(botRef: String) {
        gatewayStopBot(botRef)
    }

    override suspend fun inspectBot(botRef: String, tail: Int): BotInspectResult? {
        ensureStarted()
        val bp = resolveBlueprintOrNull(botRef) ?: return null
        return inspectBlueprint(bp, tail)
    }

    override suspend fun setBotEnabledInSuper(botRef: String, enabled: Boolean) {
        ensureStarted()
        val selfId = currentSelfDeviceId()
        val canonical = SuperRuntime.toCanonicalBotRef(botRef, selfId)
        dispatchTracker.setBotEnabled(canonical, enabled, selfId)
        val parsed = SuperRuntime.parseAnyBotRef(canonical, selfId)
        if (parsed != null && parsed.first == selfId) {
            runCatching { runtimeHost.updateWorkspaceSuperEnabled(parsed.second, enabled) }
        } else if (parsed != null) {
            val bp = _blueprints.value.firstOrNull { it.ref.equals(canonical, ignoreCase = true) }
            if (bp != null && bp.online) {
                runCatching { remoteDispatchGateway?.setBotEnabledInSuper(bp, enabled) }
            }
        }
        rebuildBlueprints()
        emitDirtyIfActive()
    }

    override suspend fun listSuperModels(): SuperModelCatalog? {
        val dir = providerDirectory ?: return null
        val configured = configuredProviderIdsProvider?.invoke()
        val summaries = if (configured != null) {
            dir.summaries.filter { it.id in configured }
        } else {
            dir.summaries
        }
        val models = summaries.associate { summary ->
            summary.id to dir.models(summary.id)
        }
        return SuperModelCatalog(providers = summaries, modelsByProvider = models)
    }

    override suspend fun readSuperSettings(): SuperRuntimeSettings? =
        settingsProvider?.invoke() ?: run {
            dispatchTracker.ensure()
            dispatchTracker.readSettings()
        }

    override suspend fun updateSuperSettings(settings: SuperRuntimeSettings): SuperRuntimeSettings? =
        settingsMutex.withLock {
            val normalized = settings.normalized()
            val updated = settingsUpdater?.invoke(normalized) ?: dispatchTracker.updateSettings(normalized)
            rebuildBlueprints()
            emitDirtyIfActive()
            updated
        }

    override suspend fun patchSuperSettings(patch: SuperSettingsPatch): SuperRuntimeSettings? =
        settingsMutex.withLock {
            val base = readSuperSettings() ?: SuperRuntimeSettings()
            val next = patch.applyTo(base)
            val updated = settingsUpdater?.invoke(next) ?: dispatchTracker.updateSettings(next)
            rebuildBlueprints()
            emitDirtyIfActive()
            updated
        }

    override suspend fun listSuperTimers(): List<SuperTimerItem> {
        val service = timerService?.invoke() ?: return emptyList()
        return service.list()
            .filter { SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) }
            .map { it.toSuperTimerItem() }
    }

    override suspend fun saveSuperTimer(id: String?, request: SuperTimerSaveRequest): SuperTimerItem? {
        val service = timerService?.invoke()
            ?: throw IllegalStateException("Timers are unavailable on the Super host")
        val targetBotId = request.targetBotId.trim().ifEmpty { SuperRuntime.SORA_TIMER_TARGET }
        require(SuperRuntime.isSuperManagedTimerTarget(targetBotId)) {
            "Super timers only support target '${SuperRuntime.SORA_TIMER_TARGET}' or '${SuperRuntime.GROUP_TIMER_TARGET_PREFIX}<id>', got '$targetBotId'"
        }
        val trigger = request.toTimerTrigger()
        if (request.enabled) {
            trigger.validationError(ZonedDateTime.now())?.let { err ->
                throw IllegalArgumentException(err)
            }
        }
        val cleanName = request.name.trim().also { require(it.isNotEmpty()) { "Timer name is required" } }
        val cleanPrompt = request.prompt.trim().also { require(it.isNotEmpty()) { "Timer prompt is required" } }
        val cleanMembers = if (SuperRuntime.isGroupTimerTarget(targetBotId)) {
            request.targetMemberBotRefs.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        } else {
            emptyList()
        }
        val cleanId = id?.trim()?.takeIf { it.isNotEmpty() }
        val saved = if (cleanId == null) {
            service.create(
                NewTimer(
                    name = cleanName,
                    prompt = cleanPrompt,
                    trigger = trigger,
                    enabled = request.enabled,
                    targetBotId = targetBotId,
                    targetMemberBotRefs = cleanMembers,
                ),
            )
        } else {
            val existing = service.list()
                .firstOrNull { it.id == cleanId && SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) }
                ?: return null
            service.update(
                existing.id,
                TimerPatch(
                    name = cleanName,
                    prompt = cleanPrompt,
                    trigger = trigger,
                    enabled = request.enabled,
                    targetBotId = targetBotId,
                    targetMemberBotRefs = cleanMembers,
                ),
            ) ?: return null
        }
        emitDirtyIfActive()
        return saved.toSuperTimerItem()
    }

    override suspend fun toggleSuperTimer(id: String, enabled: Boolean): SuperTimerItem? {
        val service = timerService?.invoke()
            ?: throw IllegalStateException("Timers are unavailable on the Super host")
        val existing = service.list()
            .firstOrNull { it.id == id && SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) }
            ?: return null
        val updated = service.update(existing.id, TimerPatch(enabled = enabled)) ?: return null
        emitDirtyIfActive()
        return updated.toSuperTimerItem()
    }

    override suspend fun deleteSuperTimer(id: String): Boolean {
        val service = timerService?.invoke() ?: return false
        val existing = service.list()
            .firstOrNull { it.id == id && SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) }
            ?: return false
        val deleted = service.delete(existing.id)
        if (deleted) emitDirtyIfActive()
        return deleted
    }

    override suspend fun runSuperTimerNow(id: String): Boolean {
        val service = timerService?.invoke()
            ?: throw IllegalStateException("Timers are unavailable on the Super host")
        val existing = service.list()
            .firstOrNull { it.id == id && SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) }
            ?: return false
        return service.runNow(existing.id).isSuccess
    }

    override suspend fun readSuperInstructions(): String =
        threadEngine.readInstructions()

    override suspend fun writeSuperInstructions(content: String) {
        threadEngine.writeInstructions(content)
        emitDirtyIfActive()
    }

    suspend fun pruneRemovedDevice(deviceId: String) {
        dispatchTracker.pruneRemovedDevice(deviceId)
        rebuildBlueprints()
    }

    suspend fun enableRestoredSuperTimers() {
        val toRestore = pausedTimerIdsForHandover
        pausedTimerIdsForHandover = emptyList()
        if (toRestore.isEmpty()) return
        val service = timerService?.invoke() ?: return
        for (timerId in toRestore) {
            runCatching { service.update(timerId, TimerPatch(enabled = true)) }
        }
    }

    suspend fun disableSuperTimers() {
        val service = timerService?.invoke() ?: return
        if (pausedTimerIdsForHandover.isEmpty()) {
            pausedTimerIdsForHandover = runCatching {
                service.list()
                    .filter { SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) && it.enabled }
                    .map { it.id }
            }.getOrDefault(emptyList())
        }
        runCatching { service.disableMatchingTargets(SuperRuntime::isSuperManagedTimerTarget) }
    }

    suspend fun exportHostSnapshot(
        selfDeviceId: String,
        selfDeviceName: String,
        epoch: Long,
    ): SuperHostSnapshotData {
        dispatchTracker.ensure()
        val routerExport = threadEngine.exportSnapshot()
        return buildHostSnapshot(routerExport, selfDeviceId, selfDeviceName, epoch)
    }

    suspend fun pauseAndExportForHandover(
        selfDeviceId: String,
        selfDeviceName: String,
        epoch: Long,
        abortIfBusy: Boolean,
    ): SuperHostSnapshotData {
        dispatchTracker.ensure()
        val routerExport = threadEngine.pauseAndExport(abortIfBusy)
        val service = timerService?.invoke()
        pausedTimerIdsForHandover = if (service != null) {
            runCatching {
                service.list()
                    .filter { SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) && it.enabled }
                    .map { it.id }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val snapshot = buildHostSnapshot(routerExport, selfDeviceId, selfDeviceName, epoch)
        setHostActive(false)
        disableSuperTimers()
        return snapshot
    }

    suspend fun resumeAfterFailedHandover() {
        val toRestore = pausedTimerIdsForHandover
        pausedTimerIdsForHandover = emptyList()
        setHostActive(true)
        val service = timerService?.invoke() ?: return
        for (timerId in toRestore) {
            runCatching { service.update(timerId, TimerPatch(enabled = true)) }
        }
    }

    suspend fun importHostSnapshot(
        snapshot: SuperHostSnapshotData,
        selfDeviceId: String,
        archiveExistingLocal: Boolean,
    ): String? {
        ensureStarted()
        val cleanSelfId = selfDeviceId.trim().ifEmpty { currentSelfDeviceId() }
        val mappedWhitelist = LinkedHashMap<String, Boolean>()
        snapshot.canonicalWhitelist.forEach { (rawRef, enabled) ->
            mappedWhitelist[SuperRuntime.toCanonicalBotRef(rawRef, snapshot.sourceDeviceId)] = enabled
        }
        dispatchTracker.replaceWhitelist(mappedWhitelist)
        dispatchTracker.clearAllDispatches()
        dispatchTracker.putCards(snapshot.cards)
        if (snapshot.cards.isNotEmpty()) {
            _cardsUpdated.tryEmit(dispatchTracker.allCards())
        }

        runCatching {
            settingsUpdater?.invoke(snapshot.settings) ?: dispatchTracker.updateSettings(snapshot.settings)
        }
        val configured = configuredProviderIdsProvider?.invoke()
        val modelFallback = threadEngine.importSnapshot(
            export = snapshot.router,
            archiveExistingLocal = archiveExistingLocal,
            configuredProviderIds = configured,
        )
        timerService?.invoke()?.let { service ->
            val migratedTimers = snapshot.timers.mapNotNull { t ->
                val trigger = runCatching {
                    timerTriggerFromJsonObject(SNAPSHOT_JSON.parseToJsonElement(t.triggerJson).jsonObject)
                }.getOrNull() ?: return@mapNotNull null
                val cleanTarget = t.targetBotId.trim().takeIf {
                    SuperRuntime.isSuperManagedTimerTarget(it)
                } ?: SuperRuntime.SORA_TIMER_TARGET
                NewTimer(
                    name = t.name,
                    prompt = t.prompt,
                    trigger = trigger,
                    enabled = t.enabled,
                    targetBotId = cleanTarget,
                    targetMemberBotRefs = t.targetMemberBotRefs,
                    idOverride = t.id,
                    zoneId = t.zoneId,
                    lastDeliveredAt = t.lastDeliveredAt,
                    createdAt = t.createdAt.takeIf { it > 0L },
                )
            }
            runCatching {
                service.replaceMatchingTargets(SuperRuntime::isSuperManagedTimerTarget, migratedTimers)
            }
        }
        if (cleanSelfId.isNotBlank()) {
            dispatchTracker.migrateCanonicalIdentity(cleanSelfId)
        }
        setHostActive(true)
        rebuildBlueprints()
        return modelFallback
    }

    private suspend fun buildHostSnapshot(
        routerExport: io.github.sadami3066.sora.runtime.SuperRouterExport,
        selfDeviceId: String,
        selfDeviceName: String,
        epoch: Long,
    ): SuperHostSnapshotData {
        val canonicalWhitelist = LinkedHashMap<String, Boolean>()
        dispatchTracker.currentWhitelist().forEach { (ref, enabled) ->
            canonicalWhitelist[SuperRuntime.toCanonicalBotRef(ref, selfDeviceId)] = enabled
        }
        val canonicalBlueprints = _blueprints.value.map { bp ->
            val bpDeviceId = bp.deviceId
                .trim()
                .takeIf { it.isNotEmpty() && it != SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
                ?: SuperRuntime.parseAnyBotRef(bp.ref, selfDeviceId)?.first
                ?: selfDeviceId
            val bpRef = SuperRuntime.canonicalBotRef(bpDeviceId, bp.botId)
            bp.copy(
                ref = bpRef,
                deviceId = bpDeviceId,
                deviceName = bp.deviceName.ifBlank { if (bpDeviceId == selfDeviceId) selfDeviceName else bpDeviceId },
            )
        }
        val currentZoneId = java.time.ZoneId.systemDefault().id
        val timers = timerService?.invoke()?.let { service ->
            runCatching {
                service.list()
                    .filter { SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) }
                    .map { timer ->
                        SuperTimerExport(
                            name = timer.name,
                            prompt = timer.prompt,
                            triggerJson = timer.trigger.toJsonObject().toString(),
                            enabled = timer.enabled,
                            targetBotId = timer.targetBotId,
                            targetMemberBotRefs = timer.targetMemberBotRefs,
                            id = timer.id,
                            zoneId = currentZoneId,
                            lastDeliveredAt = timer.lastDeliveredAt,
                            createdAt = timer.createdAt,
                        )
                    }
            }.getOrDefault(emptyList())
        }.orEmpty()
        return SuperHostSnapshotData(
            schemaVersion = 1,
            exportedAt = clock(),
            sourceDeviceId = selfDeviceId,
            sourceDeviceName = selfDeviceName,
            epoch = epoch,
            router = routerExport,
            settings = readSuperSettings() ?: SuperRuntimeSettings(),
            canonicalWhitelist = canonicalWhitelist,
            timers = timers,
            blueprints = canonicalBlueprints,
            cards = dispatchTracker.allCards(),
        )
    }

    private fun emitDirtyIfActive() {
        if (hostActive.get()) {
            _stateDirty.tryEmit(Unit)
        }
    }

    override suspend fun refreshBlueprints() {
        dispatchTracker.ensure()
        rebuildBlueprints()
    }

    override suspend fun changeSuperModel(
        providerId: String,
        modelId: String,
        thinkingLevel: ThinkingLevel,
    ) {
        ensureStarted()
        threadEngine.changeModel(providerId, modelId, thinkingLevel)
    }

    override suspend fun changeSuperThinking(thinkingLevel: ThinkingLevel) {
        ensureStarted()
        threadEngine.changeThinking(thinkingLevel)
    }

    suspend fun syncDefaultModel(config: ModelConfig) {
        threadEngine.syncDefaultModel(config)
    }

    override suspend fun resolveArtifactFile(refOrPath: String): File? {
        val cleaned = refOrPath.trim().trim('<', '>', '"', '\'')
        if (cleaned.isEmpty()) return null
        if (cleaned.startsWith(SuperRuntime.BOT_ARTIFACT_SCHEME)) {
            val rest = cleaned.removePrefix(SuperRuntime.BOT_ARTIFACT_SCHEME)
            val slash = rest.lastIndexOf('/')
            val artifact = if (slash > 0 && slash < rest.lastIndex) {
                val botRef = rest.substring(0, slash)
                val artifactId = rest.substring(slash + 1)
                dispatchTracker.findArtifact(botRef, artifactId) ?: dispatchTracker.findArtifactById(artifactId)
            } else {
                dispatchTracker.findArtifactById(rest)
            } ?: return null
            if (artifact.path.isNotBlank()) {
                val local = File(artifact.path)
                if (local.isFile) return local
            }
            if (artifact.remoteDeviceId != null || artifact.remoteArtifactId != null) {
                return remoteDispatchGateway?.resolveArtifactFile(artifact)
            }
            return null
        }
        val direct = File(cleaned)
        return direct.takeIf { it.isFile && it.canRead() }
    }

    override fun cardById(cardId: String): DispatchedCardRef? = dispatchTracker.cardById(cardId)

    override fun allCards(): List<DispatchedCardRef> = dispatchTracker.allCards()

    override fun dismissError() {
        threadEngine.dismissError()
    }

    private suspend fun gatewayListBots(query: String?): List<BotBlueprint> {
        ensureStarted()
        val enabled = _blueprints.value.filter { it.enabledInSuper && findGroupForBlueprint(it) == null }
        val clean = query?.trim()?.takeIf { it.isNotEmpty() } ?: return enabled
        return enabled.filter { bp ->
            bp.ref.equals(clean, ignoreCase = true) ||
                bp.botId.equals(clean, ignoreCase = true) ||
                bp.name.contains(clean, ignoreCase = true)
        }
    }

    private suspend fun gatewaySendToBot(
        botQuery: String,
        message: String,
        attachmentPaths: List<String>,
    ): BotDispatchRecord {
        ensureStarted()
        val bp = resolveEnabledBlueprint(botQuery)
        val cleanMessage = message.trim()
        require(cleanMessage.isNotEmpty() || attachmentPaths.isNotEmpty()) { "message must not be empty" }
        if (bp.isRemoteToHost() && !bp.online) {
            throw IllegalStateException("Remote device '${bp.deviceName.ifBlank { bp.deviceId }}' is currently offline.")
        }

        val dispatchId = "disp-" + UUID.randomUUID().toString().replace("-", "").take(12)
        val staged = prepareAttachments(bp, dispatchId, attachmentPaths)
        val finalPrompt = appendStagedAttachmentsNote(cleanMessage, staged.stagedPaths)

        if (bp.isRemoteToHost()) {
            val remote = requireRemoteGateway()
            val record = remote.dispatch(
                blueprint = bp,
                dispatchId = dispatchId,
                message = finalPrompt,
                images = staged.images,
                attachmentPaths = staged.stagedPaths,
            )
            dispatchTracker.upsertDispatch(record)
            _dispatchProgress.tryEmit(
                BotDispatchProgressEvent.StatusChanged(
                    botRef = record.botRef,
                    dispatchId = record.dispatchId,
                    status = record.status,
                    activeStepText = record.activeStepText,
                ),
            )
            rebuildBlueprints()
            return record
        }

        val now = clock()
        val initialStatus = if (isLocalBotBusy(bp.botId)) BotDispatchStatus.QUEUED else BotDispatchStatus.RUNNING
        val provisional = BotDispatchRecord(
            dispatchId = dispatchId,
            botRef = bp.ref,
            botId = bp.botId,
            botName = bp.name,
            botAvatar = bp.avatar,
            deviceId = bp.deviceId,
            deviceName = bp.deviceName,
            status = initialStatus,
            promptPreview = finalPrompt.take(MAX_PROMPT_PREVIEW),
            startedAt = now,
            updatedAt = now,
            lastProgressAt = now,
        )
        dispatchTracker.upsertDispatch(provisional)

        val accepted = try {
            runtimeHost.dispatchToBot(
                botId = bp.botId,
                dispatchId = dispatchId,
                text = finalPrompt,
                images = staged.images,
            )
        } catch (cancelled: CancellationException) {
            dispatchTracker.removeDispatch(bp.ref, dispatchId)
            throw cancelled
        } catch (err: Exception) {
            dispatchTracker.removeDispatch(bp.ref, dispatchId)
            throw err
        }

        val actualStatus = if (accepted.queued) BotDispatchStatus.QUEUED else BotDispatchStatus.RUNNING
        val finalRecord = if (actualStatus != initialStatus) {
            dispatchTracker.updateDispatchById(dispatchId) { current ->
                current.copy(status = actualStatus, updatedAt = clock())
            } ?: provisional.copy(status = actualStatus)
        } else {
            provisional
        }
        _dispatchProgress.tryEmit(
            BotDispatchProgressEvent.StatusChanged(
                botRef = finalRecord.botRef,
                dispatchId = finalRecord.dispatchId,
                status = finalRecord.status,
                activeStepText = finalRecord.activeStepText,
            ),
        )
        rebuildBlueprints()
        return finalRecord
    }

    private suspend fun gatewaySteerBot(botQuery: String, message: String): BotDispatchRecord? {
        ensureStarted()
        val bp = resolveEnabledBlueprint(botQuery)
        val clean = message.trim()
        require(clean.isNotEmpty()) { "message must not be empty" }
        if (bp.isRemoteToHost()) {
            if (!bp.online) {
                throw IllegalStateException("Remote device '${bp.deviceName.ifBlank { bp.deviceId }}' is currently offline.")
            }
            requireRemoteGateway().steer(bp, clean)
            return dispatchTracker.activeDispatchForBot(bp.ref)
        }
        val opened = runtimeHost.openBotSession(bp.botId)
        runtimeHost.steer(opened.sessionId, clean)
        return dispatchTracker.activeDispatchForBot(bp.ref)
    }

    private suspend fun gatewayStopBot(botQuery: String) {
        ensureStarted()
        val bp = resolveBlueprintOrThrow(botQuery)
        if (bp.isRemoteToHost()) {
            if (bp.online) {
                runCatching { requireRemoteGateway().stop(bp) }
                    .onFailure { err ->
                        val msg = err.message.orEmpty().lowercase()
                        val isOfflineOrGone = msg.contains("offline") ||
                            msg.contains("not_connected") ||
                            msg.contains("timeout") ||
                            msg.contains("not_found")
                        if (!isOfflineOrGone) throw err
                    }
            }
        } else {
            runtimeHost.stopBot(bp.botId, cancelQueuedDispatches = true)
        }
        clearLocalTrackingForBotRef(bp.ref)
        dispatchTracker.removeDispatch(bp.ref, expectedDispatchId = null)
        rebuildBlueprints()
    }

    private suspend fun gatewayInspectBot(botQuery: String, tail: Int): BotInspectResult {
        ensureStarted()
        val bp = resolveBlueprintOrThrow(botQuery)
        return inspectBlueprint(bp, tail)
    }

    private suspend fun inspectBlueprint(bp: BotBlueprint, tail: Int): BotInspectResult {
        if (bp.isRemoteToHost()) {
            if (!bp.online) {
                throw IllegalStateException("Remote device '${bp.deviceName.ifBlank { bp.deviceId }}' is currently offline.")
            }
            return requireRemoteGateway().inspect(bp, tail)
        }
        val opened = runtimeHost.openBotSession(bp.botId)
        val messages = runtimeHost.history(opened.sessionId).takeLast(tail.coerceAtLeast(1))
        val usage = runtimeHost.usage(opened.sessionId)
        val activeDispatch = dispatchTracker.activeDispatchForBot(bp.ref)
        val pendingQuestion = activeDispatch?.pendingQuestion
            ?: localQuestionCenter?.pending?.value?.firstOrNull { q ->
                q.sessionId == opened.sessionId || runtimeHost.botIdForSession(q.sessionId) == bp.botId
            }
        val busy = opened.sessionId in runtimeHost.busySessionIds.value || activeDispatch != null
        val stepText = activeDispatch?.activeStepText
            ?: (runtimeHost.activeRuns.value[opened.sessionId]?.activity as? RuntimeActivity.RunningTool)?.name?.let { "Running $it" }
        return BotInspectResult(
            botRef = bp.ref,
            botId = bp.botId,
            botName = bp.name,
            deviceId = bp.deviceId,
            busy = busy,
            activeStepText = stepText,
            historyMessages = messages,
            pendingQuestion = pendingQuestion,
            usage = usage,
            activeDispatch = activeDispatch,
        )
    }

    private suspend fun gatewayCompactBot(botQuery: String) {
        ensureStarted()
        val bp = resolveEnabledBlueprint(botQuery)
        if (bp.isRemoteToHost()) {
            if (!bp.online) {
                throw IllegalStateException("Remote device '${bp.deviceName.ifBlank { bp.deviceId }}' is currently offline.")
            }
            requireRemoteGateway().compact(bp)
            return
        }
        val opened = runtimeHost.openBotSession(bp.botId)
        runtimeHost.compact(opened.sessionId)
    }

    private suspend fun gatewayAnswerBotQuestion(
        botQuery: String,
        requestId: String,
        answers: List<QuestionAnswer>,
        bySuper: Boolean,
    ) {
        ensureStarted()
        val bp = resolveBlueprintOrThrow(botQuery)
        if (bp.isRemoteToHost()) {
            if (!bp.online) {
                throw IllegalStateException("Remote device '${bp.deviceName.ifBlank { bp.deviceId }}' is currently offline.")
            }
            requireRemoteGateway().answerQuestion(bp, requestId, answers, bySuper = bySuper)
        } else {
            localQuestionCenter?.answer(requestId, answers)
        }
        questionStartedAt.remove(requestId)
        escalatedQuestionIds.remove(requestId)
        val active = dispatchTracker.activeDispatchForBot(bp.ref)
        if (active?.pendingQuestion?.requestId == requestId) {
            dispatchTracker.updateDispatchById(active.dispatchId) { record ->
                record.copy(
                    status = BotDispatchStatus.RUNNING,
                    pendingQuestion = null,
                    updatedAt = clock(),
                    lastProgressAt = clock(),
                )
            }
            _dispatchProgress.tryEmit(BotDispatchProgressEvent.ApprovalResolved(bp.ref, active.dispatchId, requestId))
        }
        if (!bySuper) {
            val summary = formatAnswerSummary(answers)
            threadEngine.appendContextNote(
                "User directly answered question for ${bp.name} (${bp.ref}): $summary",
            )
        }
    }

    private suspend fun gatewayDismissBotQuestion(
        botQuery: String,
        requestId: String,
        bySuper: Boolean,
    ) {
        ensureStarted()
        val bp = resolveBlueprintOrThrow(botQuery)
        if (bp.isRemoteToHost()) {
            if (!bp.online) {
                throw IllegalStateException("Remote device '${bp.deviceName.ifBlank { bp.deviceId }}' is currently offline.")
            }
            requireRemoteGateway().dismissQuestion(bp, requestId, bySuper = bySuper)
        } else {
            localQuestionCenter?.cancel(requestId)
        }
        questionStartedAt.remove(requestId)
        escalatedQuestionIds.remove(requestId)
        val active = dispatchTracker.activeDispatchForBot(bp.ref)
        if (active?.pendingQuestion?.requestId == requestId) {
            dispatchTracker.updateDispatchById(active.dispatchId) { record ->
                record.copy(
                    status = BotDispatchStatus.RUNNING,
                    pendingQuestion = null,
                    updatedAt = clock(),
                    lastProgressAt = clock(),
                )
            }
            _dispatchProgress.tryEmit(BotDispatchProgressEvent.ApprovalResolved(bp.ref, active.dispatchId, requestId))
        }
        if (!bySuper) {
            threadEngine.appendContextNote(
                "User dismissed question for ${bp.name} (${bp.ref}).",
            )
        }
    }

    private data class PreparedAttachments(
        val images: List<ImagePart>,
        val stagedPaths: List<String>,
    )

    private suspend fun prepareAttachments(
        bp: BotBlueprint,
        dispatchId: String,
        attachmentPaths: List<String>,
    ): PreparedAttachments = withContext(Dispatchers.IO) {
        if (attachmentPaths.isEmpty()) return@withContext PreparedAttachments(emptyList(), emptyList())
        val images = mutableListOf<ImagePart>()
        val stagedPaths = mutableListOf<String>()
        val localWorkspaceDir = if (!bp.isRemoteToHost()) resolveLocalBotWorkspaceDir(bp.botId) else null

        for ((idx, raw) in attachmentPaths.withIndex()) {
            val clean = raw.trim().trim('<', '>', '"', '\'')
            if (clean.isEmpty()) continue
            val resolved = resolveArtifactFile(clean)
                ?: throw IllegalArgumentException("Attachment file not accessible: $clean")
            val ext = resolved.extension.lowercase(Locale.ROOT)
            if (ext in IMAGE_EXTENSIONS) {
                runCatching { imageNormalizer(resolved) }.getOrNull()?.let { images += it }
            }
            if (bp.isRemoteToHost()) {
                val gateway = remoteDispatchGateway
                    ?: throw IllegalStateException("Remote Bot dispatch is not configured")
                val remotePath = try {
                    gateway.stageInputFile(
                        deviceId = bp.deviceId,
                        botId = bp.botId,
                        relativePath = "inbox/$dispatchId/${idx}_${resolved.name}",
                        file = resolved,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    throw IllegalStateException("Failed to stage attachment '$clean' to '${bp.deviceId}': ${error.message}", error)
                } ?: throw IllegalStateException("Failed to stage attachment '$clean' to '${bp.deviceId}'")
                stagedPaths += remotePath
            } else if (localWorkspaceDir != null) {
                val inboxDir = File(File(localWorkspaceDir, "inbox"), dispatchId).apply { mkdirs() }
                val target = File(inboxDir, "${idx}_${resolved.name}")
                try {
                    resolved.copyTo(target, overwrite = true)
                    stagedPaths += target.absolutePath
                } catch (error: Exception) {
                    throw IllegalStateException("Failed to stage attachment '$clean': ${error.message}", error)
                }
            } else {
                stagedPaths += resolved.absolutePath
            }
        }
        PreparedAttachments(images = images, stagedPaths = stagedPaths)
    }

    private suspend fun resolveLocalBotWorkspaceDir(botId: String): File? {
        localBotWorkspaceDirProvider?.invoke(botId)?.let { return it }
        val cwd = runtimeHost.workspaces().firstOrNull { it.id == botId && it.remote == null }?.cwd ?: return null
        return File(cwd)
    }

    private fun appendStagedAttachmentsNote(message: String, stagedPaths: List<String>): String {
        if (stagedPaths.isEmpty()) return message
        return buildString {
            if (message.isNotBlank()) {
                append(message).append("\n\n")
            }
            append("[Attached files]")
            stagedPaths.forEach { path ->
                append("\n- ").append(path)
            }
        }
    }

    private fun isLocalBotBusy(botId: String): Boolean {
        val sessionId = runtimeHost.botSessionId(botId) ?: return false
        return sessionId in runtimeHost.busySessionIds.value
    }

    private fun findGroupForBlueprint(bp: BotBlueprint): ProjectGroup? {
        val groups = groupGateway?.currentGroups().orEmpty()
        if (groups.isEmpty()) return null
        val selfId = currentSelfDeviceId()
        val canonicalBp = SuperRuntime.canonicalBotRef(bp.deviceId, bp.botId)
        val localAlias = SuperRuntime.canonicalBotRef(SuperRuntime.DEFAULT_LOCAL_DEVICE_ID, bp.botId)
        val selfAlias = SuperRuntime.canonicalBotRef(selfId, bp.botId)
        val bpIsLocal = bp.deviceId == selfId || bp.deviceId == SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
        return groups.firstOrNull { grp ->
            grp.memberBotRefs.any { member ->
                val cleanMember = member.trim()
                val canonicalMember = SuperRuntime.toCanonicalBotRef(cleanMember, selfId)
                cleanMember.equals(bp.ref, ignoreCase = true) ||
                    canonicalMember.equals(canonicalBp, ignoreCase = true) ||
                    (bpIsLocal && (cleanMember.equals(localAlias, ignoreCase = true) || canonicalMember.equals(selfAlias, ignoreCase = true)))
            }
        }
    }

    private fun resolveEnabledBlueprint(query: String): BotBlueprint {
        val bp = resolveBlueprintOrNull(query)
            ?: throw IllegalArgumentException("Bot '$query' is not available in <available_bots>.")
        findGroupForBlueprint(bp)?.let { grp ->
            throw IllegalStateException(
                "Bot '${bp.name}' belongs to team '${grp.name}' (${grp.id}) and must be coordinated via the group tool.",
            )
        }
        if (!bp.enabledInSuper) {
            throw IllegalArgumentException("Bot '${bp.name}' (${bp.ref}) is not enabled for Sora dispatch.")
        }
        return bp
    }

    private fun resolveBlueprintOrThrow(query: String): BotBlueprint =
        resolveBlueprintOrNull(query)
            ?: throw IllegalArgumentException("Bot '$query' not found.")

    private fun resolveBlueprintOrNull(query: String): BotBlueprint? {
        val clean = query.trim()
        if (clean.isEmpty()) return null
        val selfId = currentSelfDeviceId()
        val all = _blueprints.value
        val byExactRef = all.firstOrNull { it.ref.equals(clean, ignoreCase = true) }
        val canonicalQuery = SuperRuntime.toCanonicalBotRef(clean, selfId)
        val byRef = byExactRef ?: all.firstOrNull { it.ref.equals(canonicalQuery, ignoreCase = true) }
        if (byRef != null) return byRef

        val byId = all.filter { it.botId.equals(clean, ignoreCase = true) }
        if (byId.size == 1) return byId.first()
        if (byId.size > 1) {
            val refs = byId.joinToString(", ") { it.ref }
            throw IllegalArgumentException("Ambiguous bot '$clean'. Use exact ref: $refs")
        }
        val byName = all.filter { it.name.equals(clean, ignoreCase = true) }
        if (byName.size == 1) return byName.first()
        if (byName.size > 1) {
            val refs = byName.joinToString(", ") { "${it.name} (${it.ref})" }
            throw IllegalArgumentException("Multiple bots named '$clean'. Use exact ref: $refs")
        }
        return null
    }

    private fun registerTimerHandler() {
        val service = timerService?.invoke() ?: return
        service.externalReminderHandler = { targetBotId, prompt, reminderName ->
            if (targetBotId != SuperRuntime.SORA_TIMER_TARGET || !hostActive.get()) {
                false
            } else {
                ensureStarted()
                threadEngine.deliverReminder(prompt, reminderName)
                true
            }
        }
        service.groupReminderHandler = groupReminder@{ groupId, targetMemberBotRefs, prompt, reminderName ->
            if (!hostActive.get()) {
                throw IllegalStateException("Super host is currently inactive")
            }
            val delivery = groupReminderDelivery
                ?: throw IllegalStateException("Group reminder delivery is unavailable")
            delivery(groupId, targetMemberBotRefs, prompt, reminderName)
        }
    }

    private fun startCollectors() {
        scope.launch {
            runtimeHost.dispatchResults.collect { result ->
                handleLocalDispatchResult(result)
            }
        }
        scope.launch {
            runtimeHost.events.collect { scoped ->
                handleLocalSessionEvent(scoped.sessionId, scoped.event)
            }
        }
        scope.launch {
            runtimeHost.busySessionIds.collect {
                rebuildBlueprints()
            }
        }
        localQuestionCenter?.let { center ->
            scope.launch {
                center.pending.collect { pending ->
                    syncLocalPendingQuestions(pending)
                }
            }
        }
        remoteDispatchGateway?.let { remote ->
            scope.launch {
                remote.progressEvents.collect { event ->
                    handleRemoteProgressEvent(event)
                }
            }
            scope.launch {
                remote.milestones.collect { milestone ->
                    handleRemoteMilestone(milestone)
                }
            }
            scope.launch {
                remote.deviceLinkEvents.collect { (deviceId, offline) ->
                    dispatchTracker.setDeviceLinkOffline(deviceId, offline)
                }
            }
        }
        scope.launch {
            threadEngine.dirty.collect {
                emitDirtyIfActive()
            }
        }
        scope.launch {
            dispatchTracker.whitelist.collect {
                rebuildBlueprints()
            }
        }
        groupGateway?.let { gateway ->
            scope.launch {
                gateway.groupUpdates.collect { update ->
                    if (!hostActive.get()) return@collect
                    val receipt = formatGroupUpdateReceipt(update)
                    if (receipt.isNotBlank()) {
                        runCatching { threadEngine.followUp(receipt) }
                    }
                }
            }
        }
    }

    private fun formatGroupUpdateReceipt(update: GroupSuperUpdate): String {
        val budget = effectiveReceiptMaxChars()
        return buildString {
            append("[Group update]\n\n")
            append("group: ").append(update.groupName).append(" (").append(update.groupId)
                .append(") | messageId=").append(update.messageId)
                .append(" | member=").append(update.botName).append(" (").append(update.botRef)
                .append(") | status=").append(update.status.wireValue())
            update.pendingQuestion?.let { pq ->
                append("\npending_question requestId=").append(pq.requestId).append(": ")
                append(pq.questions.joinToString("; ") { q -> "id=${q.id}: ${q.question}" })
                append("\naction_hint: Decide with group(action=answer|dismiss, group=\"")
                    .append(update.groupId).append("\", messageId=\"").append(update.messageId)
                    .append("\", member=\"").append(update.botRef).append("\", requestId=\"")
                    .append(pq.requestId).append("\").")
            }
            if (update.summary.isNotBlank()) {
                append("\nsummary: ").append(update.summary.trim().take(budget))
            } else if (!update.error.isNullOrBlank()) {
                append("\nerror: ").append(update.error.trim().take(budget))
            }
            if (update.cardTitles.isNotEmpty()) {
                append("\ncards: ").append(update.cardTitles.joinToString(", "))
            }
        }
    }

    private suspend fun reconcileStaleLocalDispatches() {
        val selfId = currentSelfDeviceId()
        val busyIds = runtimeHost.busySessionIds.value
        val stale = dispatchTracker.activeDispatches.value.filter { record ->
            if (!record.isOnDevice(selfId)) return@filter false
            val sessionId = runtimeHost.botSessionId(record.botId)
            sessionId == null || sessionId !in busyIds
        }
        for (record in stale) {
            dispatchTracker.removeDispatch(record.botRef, record.dispatchId)
        }
    }

    private suspend fun handleLocalDispatchResult(result: BotDispatchTurnResult) {
        if (result.source != TurnSource.SORA_DISPATCH) return
        val selfId = currentSelfDeviceId()
        val botRef = SuperRuntime.canonicalBotRef(selfId, result.botId)
        val removed = dispatchTracker.removeDispatch(botRef, expectedDispatchId = result.dispatchId)
        stalledAlerted.remove(result.dispatchId)
        lastDeltaProgressUpdateMs.remove(result.dispatchId)
        removed?.pendingQuestion?.requestId?.let { reqId ->
            questionStartedAt.remove(reqId)
            escalatedQuestionIds.remove(reqId)
        }

        val canonicalArtifacts = result.artifacts.map { art ->
            art.copy(botRef = botRef)
        }
        val canonicalCards = result.cards.map { card ->
            card.copy(botRef = botRef)
        }
        dispatchTracker.recordArtifactsAndCards(canonicalArtifacts, canonicalCards)
        if (canonicalCards.isNotEmpty()) {
            _cardsUpdated.tryEmit(dispatchTracker.allCards())
        }
        rebuildBlueprints()

        if (!hostActive.get()) return
        val botName = removed?.botName
            ?: _blueprints.value.firstOrNull { it.ref == botRef }?.name
            ?: result.botId
        val milestone: BotDispatchMilestone = when (result.status) {
            RunStatus.DONE -> BotDispatchMilestone.Completed(
                dispatchId = result.dispatchId,
                botRef = botRef,
                botName = botName,
                summary = result.summaryText,
                artifacts = canonicalArtifacts,
                cards = canonicalCards,
                timestamp = result.finishedAt,
            )
            RunStatus.FAILED -> BotDispatchMilestone.Failed(
                dispatchId = result.dispatchId,
                botRef = botRef,
                botName = botName,
                error = result.errorMessage.orEmpty().ifBlank { "Dispatch turn failed." },
                artifacts = canonicalArtifacts,
                cards = canonicalCards,
                timestamp = result.finishedAt,
            )
            RunStatus.STOPPED -> BotDispatchMilestone.Aborted(
                dispatchId = result.dispatchId,
                botRef = botRef,
                botName = botName,
                timestamp = result.finishedAt,
            )
        }
        enqueueMilestone(milestone)
    }

    private suspend fun handleLocalSessionEvent(sessionId: String, event: RuntimeEvent) {
        val botId = runtimeHost.botIdForSession(sessionId)
            ?: AgentRuntime.parseBotSessionId(sessionId)
            ?: return
        val botRef = SuperRuntime.canonicalBotRef(currentSelfDeviceId(), botId)
        val now = clock()

        if (event is RuntimeEvent.TurnInjected && event.source == TurnSource.SORA_DISPATCH) {
            val matches = dispatchTracker.activeDispatches.value.filter { it.botRef == botRef }
            val hasRunning = matches.any { it.status != BotDispatchStatus.QUEUED }
            if (!hasRunning) {
                val oldestQueued = matches
                    .filter { it.status == BotDispatchStatus.QUEUED }
                    .minByOrNull { it.startedAt }
                if (oldestQueued != null) {
                    val promoted = dispatchTracker.updateDispatchById(oldestQueued.dispatchId) { record ->
                        record.copy(
                            status = BotDispatchStatus.RUNNING,
                            updatedAt = now,
                            lastProgressAt = now,
                        )
                    }
                    if (promoted != null) {
                        _dispatchProgress.tryEmit(
                            BotDispatchProgressEvent.StatusChanged(
                                botRef = botRef,
                                dispatchId = promoted.dispatchId,
                                status = BotDispatchStatus.RUNNING,
                                activeStepText = promoted.activeStepText,
                            ),
                        )
                    }
                }
            }
            return
        }

        val active = dispatchTracker.activeDispatches.value.firstOrNull {
            it.botRef == botRef && it.status != BotDispatchStatus.QUEUED
        } ?: return

        when (event) {
            is RuntimeEvent.ToolStarted -> {
                stalledAlerted.remove(active.dispatchId)
                val step = "Running ${event.name}"
                dispatchTracker.updateDispatchById(active.dispatchId) { record ->
                    record.copy(
                        status = if (record.status == BotDispatchStatus.STALLED) BotDispatchStatus.RUNNING else record.status,
                        activeStepText = step,
                        updatedAt = now,
                        lastProgressAt = now,
                    )
                }
                _dispatchProgress.tryEmit(
                    BotDispatchProgressEvent.StatusChanged(
                        botRef = botRef,
                        dispatchId = active.dispatchId,
                        status = if (active.status == BotDispatchStatus.STALLED) BotDispatchStatus.RUNNING else active.status,
                        activeStepText = step,
                    ),
                )
            }

            is RuntimeEvent.ToolFinished -> {
                stalledAlerted.remove(active.dispatchId)
                dispatchTracker.updateDispatchById(active.dispatchId) { record ->
                    record.copy(
                        status = if (record.status == BotDispatchStatus.STALLED) BotDispatchStatus.RUNNING else record.status,
                        activeStepText = null,
                        updatedAt = now,
                        lastProgressAt = now,
                    )
                }
            }

            is RuntimeEvent.RunStarted,
            is RuntimeEvent.TextDelta,
            is RuntimeEvent.ReasoningDelta -> {
                stalledAlerted.remove(active.dispatchId)
                val lastWrite = lastDeltaProgressUpdateMs[active.dispatchId] ?: 0L
                if (active.status == BotDispatchStatus.STALLED || now - lastWrite >= DELTA_PROGRESS_THROTTLE_MS) {
                    lastDeltaProgressUpdateMs[active.dispatchId] = now
                    dispatchTracker.updateDispatchById(active.dispatchId) { record ->
                        record.copy(
                            status = if (record.status == BotDispatchStatus.STALLED) BotDispatchStatus.RUNNING else record.status,
                            updatedAt = now,
                            lastProgressAt = now,
                        )
                    }
                }
            }

            else -> Unit
        }
    }

    private suspend fun syncLocalPendingQuestions(pending: List<PendingQuestion>) {
        val selfId = currentSelfDeviceId()
        val now = clock()
        val pendingByRequestId = pending.associateBy { it.requestId }
        val activeLocalDispatches = dispatchTracker.activeDispatches.value.filter { it.isOnDevice(selfId) }

        // Clear resolved or cancelled questions
        for (dispatch in activeLocalDispatches) {
            val prevQ = dispatch.pendingQuestion ?: continue
            if (prevQ.requestId !in pendingByRequestId) {
                questionStartedAt.remove(prevQ.requestId)
                escalatedQuestionIds.remove(prevQ.requestId)
                dispatchTracker.updateDispatchById(dispatch.dispatchId) { current ->
                    current.copy(
                        status = BotDispatchStatus.RUNNING,
                        pendingQuestion = null,
                        updatedAt = now,
                        lastProgressAt = now,
                    )
                }
                _dispatchProgress.tryEmit(
                    BotDispatchProgressEvent.ApprovalResolved(
                        botRef = dispatch.botRef,
                        dispatchId = dispatch.dispatchId,
                        requestId = prevQ.requestId,
                    ),
                )
            }
        }

        // Attach newly raised questions belonging to a dispatched local Bot
        for (question in pending) {
            val botId = runtimeHost.botIdForSession(question.sessionId) ?: continue
            val botRef = SuperRuntime.canonicalBotRef(selfId, botId)
            val dispatch = dispatchTracker.activeDispatches.value.firstOrNull {
                it.botRef == botRef && it.status != BotDispatchStatus.QUEUED
            } ?: continue
            if (dispatch.pendingQuestion?.requestId == question.requestId) continue
            questionStartedAt.putIfAbsent(question.requestId, now)
            dispatchTracker.updateDispatchById(dispatch.dispatchId) { current ->
                current.copy(
                    status = BotDispatchStatus.WAITING_INPUT,
                    pendingQuestion = question,
                    updatedAt = now,
                    lastProgressAt = now,
                )
            }
            _dispatchProgress.tryEmit(
                BotDispatchProgressEvent.ApprovalRequested(
                    botRef = botRef,
                    dispatchId = dispatch.dispatchId,
                    question = question,
                ),
            )
        }
    }

    private suspend fun handleRemoteProgressEvent(event: BotDispatchProgressEvent) {
        val now = clock()
        when (event) {
            is BotDispatchProgressEvent.StatusChanged -> {
                if (event.isProgress) {
                    stalledAlerted.remove(event.dispatchId)
                    lastStalledReprobeMs.remove(event.dispatchId)
                }
                dispatchTracker.updateDispatchById(event.dispatchId) { record ->
                    if (!event.isProgress) {
                        record.copy(
                            activeStepText = event.activeStepText ?: record.activeStepText,
                            updatedAt = now,
                        )
                    } else {
                        val nextStatus = if (record.status == BotDispatchStatus.STALLED && event.status == BotDispatchStatus.STALLED) {
                            BotDispatchStatus.RUNNING
                        } else {
                            event.status
                        }
                        record.copy(
                            status = nextStatus,
                            activeStepText = event.activeStepText ?: record.activeStepText,
                            updatedAt = now,
                            lastProgressAt = now,
                        )
                    }
                }
            }
            is BotDispatchProgressEvent.ApprovalRequested -> {
                questionStartedAt.putIfAbsent(event.question.requestId, now)
                dispatchTracker.updateDispatchById(event.dispatchId) { record ->
                    record.copy(
                        status = BotDispatchStatus.WAITING_INPUT,
                        pendingQuestion = event.question,
                        updatedAt = now,
                        lastProgressAt = now,
                    )
                }
            }
            is BotDispatchProgressEvent.ApprovalResolved -> {
                questionStartedAt.remove(event.requestId)
                escalatedQuestionIds.remove(event.requestId)
                dispatchTracker.updateDispatchById(event.dispatchId) { record ->
                    record.copy(
                        status = BotDispatchStatus.RUNNING,
                        pendingQuestion = null,
                        updatedAt = now,
                        lastProgressAt = now,
                    )
                }
            }
        }
        _dispatchProgress.tryEmit(event)
    }

    private suspend fun handleRemoteMilestone(milestone: BotDispatchMilestone) {
        val removed = when (milestone) {
            is BotDispatchMilestone.Completed -> {
                dispatchTracker.recordArtifactsAndCards(milestone.artifacts, milestone.cards)
                if (milestone.cards.isNotEmpty()) {
                    _cardsUpdated.tryEmit(dispatchTracker.allCards())
                }
                val prev = dispatchTracker.removeDispatch(milestone.botRef, expectedDispatchId = milestone.dispatchId)
                rebuildBlueprints()
                prev
            }
            is BotDispatchMilestone.Failed -> {
                dispatchTracker.recordArtifactsAndCards(milestone.artifacts, milestone.cards)
                if (milestone.cards.isNotEmpty()) {
                    _cardsUpdated.tryEmit(dispatchTracker.allCards())
                }
                val prev = dispatchTracker.removeDispatch(milestone.botRef, expectedDispatchId = milestone.dispatchId)
                rebuildBlueprints()
                prev
            }
            is BotDispatchMilestone.Aborted -> {
                val prev = dispatchTracker.removeDispatch(milestone.botRef, expectedDispatchId = milestone.dispatchId)
                rebuildBlueprints()
                prev
            }
            is BotDispatchMilestone.Stalled,
            is BotDispatchMilestone.WaitingInputTimeout -> null
        }
        if (milestone !is BotDispatchMilestone.Stalled && milestone !is BotDispatchMilestone.WaitingInputTimeout) {
            stalledAlerted.remove(milestone.dispatchId)
            lastDeltaProgressUpdateMs.remove(milestone.dispatchId)
            lastStalledReprobeMs.remove(milestone.dispatchId)
            removed?.pendingQuestion?.requestId?.let { reqId ->
                questionStartedAt.remove(reqId)
                escalatedQuestionIds.remove(reqId)
            }
        }
        if (hostActive.get()) {
            enqueueMilestone(milestone)
        }
    }

    private fun startWatchdog() {
        if (watchdogJob?.isActive == true || watchdogIntervalMs <= 0L) return
        watchdogJob = scope.launch {
            while (isActive) {
                delay(watchdogIntervalMs)
                if (!hostActive.get()) continue
                runCatching { checkLocalWatchdogs() }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        logWarn("SuperOrchestrator", "Watchdog check failed", err)
                    }
            }
        }
    }

    private suspend fun checkLocalWatchdogs() {
        val selfId = currentSelfDeviceId()
        val settings = readSuperSettings() ?: SuperRuntimeSettings()
        val stallTimeoutMs = settings.stallTimeoutMs
        val hardTimeoutMs = if (stallTimeoutMs > 0L) maxOf(stallTimeoutMs * 3L, HARD_TIMEOUT_FLOOR_MS) else 0L
        val questionTimeoutMs = settings.questionTimeoutMs
        val now = clock()
        val activeLocal = dispatchTracker.activeDispatches.value.filter { it.isOnDevice(selfId) }

        for (dispatch in activeLocal) {
            if ((dispatch.status == BotDispatchStatus.RUNNING || dispatch.status == BotDispatchStatus.STALLED) &&
                hardTimeoutMs > 0L &&
                now - dispatch.lastProgressAt >= hardTimeoutMs
            ) {
                abortTimedOutDispatch(dispatch, now, hardTimeoutMs)
                continue
            }
            if (dispatch.status == BotDispatchStatus.RUNNING &&
                stallTimeoutMs > 0L &&
                now - dispatch.lastProgressAt >= stallTimeoutMs &&
                stalledAlerted.add(dispatch.dispatchId)
            ) {
                dispatchTracker.updateDispatchById(dispatch.dispatchId) { record ->
                    record.copy(status = BotDispatchStatus.STALLED, updatedAt = now)
                }
                _dispatchProgress.tryEmit(
                    BotDispatchProgressEvent.StatusChanged(
                        botRef = dispatch.botRef,
                        dispatchId = dispatch.dispatchId,
                        status = BotDispatchStatus.STALLED,
                        activeStepText = dispatch.activeStepText,
                        isProgress = false,
                    ),
                )
                enqueueMilestone(
                    BotDispatchMilestone.Stalled(
                        dispatchId = dispatch.dispatchId,
                        botRef = dispatch.botRef,
                        botName = dispatch.botName,
                        elapsedMs = now - dispatch.lastProgressAt,
                        lastStepText = dispatch.activeStepText,
                        timestamp = now,
                    ),
                )
            }
            val pq = dispatch.pendingQuestion
            if (dispatch.status == BotDispatchStatus.WAITING_INPUT && pq != null && questionTimeoutMs > 0L) {
                val startedAt = questionStartedAt.getOrPut(pq.requestId) {
                    dispatch.updatedAt.takeIf { it > 0L } ?: now
                }
                val waited = now - startedAt
                if (waited >= questionTimeoutMs && escalatedQuestionIds.add(pq.requestId)) {
                    enqueueMilestone(
                        BotDispatchMilestone.WaitingInputTimeout(
                            dispatchId = dispatch.dispatchId,
                            botRef = dispatch.botRef,
                            botName = dispatch.botName,
                            requestId = pq.requestId,
                            questions = pq.questions,
                            waitedMs = waited,
                            timestamp = now,
                        ),
                    )
                }
            }
        }
        val activeRemote = dispatchTracker.activeDispatches.value.filter { !it.isOnDevice(selfId) }
        for (dispatch in activeRemote) {
            if (dispatch.linkOffline) continue
            if ((dispatch.status == BotDispatchStatus.RUNNING || dispatch.status == BotDispatchStatus.STALLED) &&
                hardTimeoutMs > 0L &&
                now - dispatch.lastProgressAt >= hardTimeoutMs
            ) {
                runCatching { remoteDispatchGateway?.probeDispatchState(dispatch) }
                val latestAfterProbe = dispatchTracker.activeDispatchById(dispatch.dispatchId) ?: continue
                if ((latestAfterProbe.status == BotDispatchStatus.RUNNING || latestAfterProbe.status == BotDispatchStatus.STALLED) &&
                    clock() - latestAfterProbe.lastProgressAt >= hardTimeoutMs
                ) {
                    abortTimedOutDispatch(latestAfterProbe, clock(), hardTimeoutMs)
                    continue
                }
            }
            if (dispatch.status == BotDispatchStatus.STALLED) {
                val lastProbe = lastStalledReprobeMs[dispatch.dispatchId] ?: 0L
                if (now - lastProbe >= STALLED_REPROBE_INTERVAL_MS) {
                    lastStalledReprobeMs[dispatch.dispatchId] = now
                    runCatching { remoteDispatchGateway?.probeDispatchState(dispatch) }
                }
            }
            if (dispatch.status == BotDispatchStatus.RUNNING &&
                stallTimeoutMs > 0L &&
                now - dispatch.lastProgressAt >= stallTimeoutMs
            ) {
                runCatching { remoteDispatchGateway?.probeDispatchState(dispatch) }
                val latest = dispatchTracker.activeDispatchById(dispatch.dispatchId) ?: continue
                if (latest.status == BotDispatchStatus.RUNNING &&
                    clock() - latest.lastProgressAt >= stallTimeoutMs &&
                    stalledAlerted.add(latest.dispatchId)
                ) {
                    lastStalledReprobeMs[latest.dispatchId] = clock()
                    dispatchTracker.updateDispatchById(latest.dispatchId) { record ->
                        record.copy(status = BotDispatchStatus.STALLED, updatedAt = clock())
                    }
                    _dispatchProgress.tryEmit(
                        BotDispatchProgressEvent.StatusChanged(
                            botRef = latest.botRef,
                            dispatchId = latest.dispatchId,
                            status = BotDispatchStatus.STALLED,
                            activeStepText = latest.activeStepText,
                            isProgress = false,
                        ),
                    )
                    enqueueMilestone(
                        BotDispatchMilestone.Stalled(
                            dispatchId = latest.dispatchId,
                            botRef = latest.botRef,
                            botName = latest.botName,
                            elapsedMs = clock() - latest.lastProgressAt,
                            lastStepText = latest.activeStepText,
                            timestamp = clock(),
                        ),
                    )
                }
            }
            val pq = dispatch.pendingQuestion
            if (dispatch.status == BotDispatchStatus.WAITING_INPUT && pq != null && questionTimeoutMs > 0L) {
                val startedAt = questionStartedAt.getOrPut(pq.requestId) {
                    dispatch.updatedAt.takeIf { it > 0L } ?: now
                }
                val waited = now - startedAt
                if (waited >= questionTimeoutMs && escalatedQuestionIds.add(pq.requestId)) {
                    enqueueMilestone(
                        BotDispatchMilestone.WaitingInputTimeout(
                            dispatchId = dispatch.dispatchId,
                            botRef = dispatch.botRef,
                            botName = dispatch.botName,
                            requestId = pq.requestId,
                            questions = pq.questions,
                            waitedMs = waited,
                            timestamp = now,
                        ),
                    )
                }
            }
        }
    }

    private suspend fun enqueueMilestone(milestone: BotDispatchMilestone) {
        if (milestone is BotDispatchMilestone.Aborted) return
        val windowMs = effectiveCoalesceWindowMs()
        milestoneMutex.withLock {
            pendingMilestones.removeAll { it.dispatchId == milestone.dispatchId }
            pendingMilestones += milestone
            if (coalesceJob?.isActive == true) return
            coalesceJob = scope.launch {
                if (windowMs > 0L) delay(windowMs)
                flushMilestones()
            }
        }
    }

    private suspend fun flushMilestones() {
        val batch = milestoneMutex.withLock {
            if (pendingMilestones.isEmpty()) {
                coalesceJob = null
                return
            }
            val drained = pendingMilestones.toList()
            pendingMilestones.clear()
            coalesceJob = null
            drained
        }
        val latestByDispatch = LinkedHashMap<String, BotDispatchMilestone>()
        for (item in batch) {
            latestByDispatch[item.dispatchId] = item
        }
        val message = formatMilestoneReceipt(latestByDispatch.values.toList())
        if (message.isNotBlank()) {
            try {
                threadEngine.followUp(message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logWarn("SuperOrchestrator", "Failed to deliver bot update to Sora thread", error)
            }
        }
    }

    private fun formatMilestoneReceipt(milestones: List<BotDispatchMilestone>): String {
        val visible = milestones.filter { it !is BotDispatchMilestone.Aborted }
        if (visible.isEmpty()) return ""
        val maxReceiptChars = effectiveReceiptMaxChars()
        data class MilestoneParts(
            val header: String,
            val bodyLabel: String?,
            val rawBody: String,
            val footer: String,
        )
        val parts = visible.map { milestone ->
            when (milestone) {
                is BotDispatchMilestone.Completed -> MilestoneParts(
                    header = "dispatch_id: ${milestone.dispatchId} | bot: ${milestone.botName} (${milestone.botRef}) | status: completed",
                    bodyLabel = "\nsummary: ",
                    rawBody = milestone.summary.trim(),
                    footer = buildString { appendArtifactsAndCards(milestone.artifacts, milestone.cards) },
                )

                is BotDispatchMilestone.Failed -> MilestoneParts(
                    header = "dispatch_id: ${milestone.dispatchId} | bot: ${milestone.botName} (${milestone.botRef}) | status: failed",
                    bodyLabel = "\nerror: ",
                    rawBody = milestone.error.trim(),
                    footer = buildString { appendArtifactsAndCards(milestone.artifacts, milestone.cards) },
                )

                is BotDispatchMilestone.Stalled -> MilestoneParts(
                    header = "dispatch_id: ${milestone.dispatchId} | bot: ${milestone.botName} (${milestone.botRef}) | status: stalled (no progress for ${milestone.elapsedMs / 1000L}s)",
                    bodyLabel = "\nlast_step: ",
                    rawBody = milestone.lastStepText?.trim().orEmpty(),
                    footer = "\nnote: The Bot is still active without recent progress; inspect or steer first before stopping.",
                )

                is BotDispatchMilestone.WaitingInputTimeout -> MilestoneParts(
                    header = "[Bot waiting-input timeout] dispatch_id: ${milestone.dispatchId} | bot: ${milestone.botName} (${milestone.botRef}) | request_id: ${milestone.requestId} | waited: ${milestone.waitedMs / 1000L}s",
                    bodyLabel = "\nquestions:\n",
                    rawBody = formatEscalatedQuestions(milestone.questions),
                    footer = "\naction_hint: User did not answer within timeout. Review and decide with bot(action=answer|dismiss) or bot(action=stop), and report to the user.",
                )

                is BotDispatchMilestone.Aborted -> MilestoneParts("", null, "", "")
            }
        }
        val headerPrefix = "[Bot update]"
        return buildString {
            append(headerPrefix)
            for (part in parts) {
                append("\n\n")
                append(part.header)
                if (part.rawBody.isNotEmpty() && part.bodyLabel != null) {
                    val fixedChars = part.header.length + part.bodyLabel.length + part.footer.length
                    val bodyBudget = (maxReceiptChars - fixedChars).coerceAtLeast(MIN_MILESTONE_BODY_CHARS)
                    append(part.bodyLabel)
                    append(part.rawBody.take(bodyBudget))
                }
                append(part.footer)
            }
        }
    }

    private fun formatEscalatedQuestions(questions: List<UserQuestion>): String = buildString {
        questions.forEachIndexed { index, q ->
            if (index > 0) append('\n')
            append("- id: ").append(q.id).append(" | prompt: ").append(q.question.trim())
            if (q.options.isNotEmpty()) {
                val opts = q.options.joinToString(", ") { opt ->
                    if (opt.description.isNullOrBlank()) opt.label else "${opt.label} (${opt.description})"
                }
                append(" | options: [").append(opts).append(']')
            }
        }
    }

    private fun StringBuilder.appendArtifactsAndCards(
        artifacts: List<DispatchedArtifactRef>,
        cards: List<DispatchedCardRef>,
    ) {
        if (artifacts.isNotEmpty()) {
            val formatted = artifacts.joinToString(", ") { art ->
                val uri = SuperRuntime.botArtifactUri(art.botRef, art.artifactId)
                "$uri (${art.kind}: ${art.name})"
            }
            append("\nartifact_uris: ").append(formatted)
        }
        if (cards.isNotEmpty()) {
            val formatted = cards.joinToString(", ") { card ->
                val title = card.title?.takeIf { it.isNotBlank() } ?: card.toolName
                "${card.cardId} (${card.toolName}: $title)"
            }
            append("\ncard_ids: ").append(formatted)
        }
    }

    private fun formatAnswerSummary(answers: List<QuestionAnswer>): String =
        answers.joinToString("; ") { ans ->
            if (ans.skipped) {
                "${ans.questionId}: (skipped)"
            } else {
                val parts = ans.selected + listOfNotNull(ans.custom?.trim()?.takeIf { it.isNotEmpty() })
                val values = parts.joinToString(", ").ifBlank { "(empty)" }
                "${ans.questionId}: $values"
            }
        }.take(240)

    private suspend fun rebuildBlueprints() {
        val selfId = currentSelfDeviceId()
        val local = runCatching { localBotsProvider() }.getOrDefault(emptyList())
        val remote = runCatching { remoteBotsProvider() }.getOrDefault(emptyList())
        val busySessions = runtimeHost.busySessionIds.value
        val activeByRef = dispatchTracker.activeDispatches.value.groupBy { it.botRef }

        val byRef = LinkedHashMap<String, BotBlueprint>()
        local.forEach { bot ->
            val resolvedDevice = bot.deviceId
                .trim()
                .takeIf { it.isNotEmpty() && it != SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
                ?: selfId
            val canonicalRef = SuperRuntime.canonicalBotRef(resolvedDevice, bot.botId)
            val sessionId = runtimeHost.botSessionId(bot.botId)
            val busy = (sessionId != null && sessionId in busySessions) ||
                activeByRef[canonicalRef].orEmpty().isNotEmpty()
            byRef[canonicalRef] = bot.copy(
                ref = canonicalRef,
                deviceId = resolvedDevice,
                enabledInSuper = dispatchTracker.isBotEnabled(canonicalRef, selfId) && bot.enabledInSuper,
                busy = busy,
            )
        }
        remote.forEach { bot ->
            val resolvedDevice = bot.deviceId.trim().ifEmpty {
                SuperRuntime.parseAnyBotRef(bot.ref)?.first ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
            }
            val canonicalRef = SuperRuntime.canonicalBotRef(resolvedDevice, bot.botId)
            if (!byRef.containsKey(canonicalRef)) {
                val busy = bot.busy || activeByRef[canonicalRef].orEmpty().isNotEmpty()
                byRef[canonicalRef] = bot.copy(
                    ref = canonicalRef,
                    deviceId = resolvedDevice,
                    enabledInSuper = dispatchTracker.isBotEnabled(canonicalRef, selfId) && bot.enabledInSuper,
                    busy = busy,
                )
            }
        }
        val merged = byRef.values.toList()
        _blueprints.value = merged
        threadEngine.updateBlueprints(merged)
    }

    private suspend fun abortTimedOutDispatch(
        dispatch: BotDispatchRecord,
        nowMs: Long,
        hardTimeoutMs: Long,
    ) {
        val bp = _blueprints.value.firstOrNull { it.ref == dispatch.botRef }
        if (dispatch.isOnDevice(currentSelfDeviceId())) {
            runCatching { runtimeHost.stopBot(dispatch.botId, cancelQueuedDispatches = false) }
        } else if (bp != null) {
            runCatching { remoteDispatchGateway?.stop(bp) }
        }
        clearLocalTrackingForBotRef(dispatch.botRef)
        dispatchTracker.removeDispatch(dispatch.botRef, expectedDispatchId = dispatch.dispatchId)
        rebuildBlueprints()
        if (hostActive.get()) {
            enqueueMilestone(
                BotDispatchMilestone.Failed(
                    dispatchId = dispatch.dispatchId,
                    botRef = dispatch.botRef,
                    botName = dispatch.botName,
                    error = "Dispatch exceeded hard timeout (${hardTimeoutMs / 60_000L}m without progress) and was stopped.",
                    timestamp = nowMs,
                ),
            )
        }
    }

    private fun clearLocalTrackingForBotRef(botRef: String) {
        dispatchTracker.activeDispatches.value
            .filter { it.botRef == botRef }
            .forEach { record ->
                stalledAlerted.remove(record.dispatchId)
                lastDeltaProgressUpdateMs.remove(record.dispatchId)
                lastStalledReprobeMs.remove(record.dispatchId)
                record.pendingQuestion?.requestId?.let { reqId ->
                    questionStartedAt.remove(reqId)
                    escalatedQuestionIds.remove(reqId)
                }
            }
    }

    private fun effectiveCoalesceWindowMs(): Long =
        (settingsProvider?.invoke()?.coalesceWindowMs ?: coalesceWindowMs).coerceAtLeast(0L)

    private fun effectiveReceiptMaxChars(): Int =
        (settingsProvider?.invoke()?.receiptMaxChars ?: DEFAULT_RECEIPT_MAX_CHARS)
            .coerceAtLeast(MIN_MILESTONE_BODY_CHARS)

    private fun requireRemoteGateway(): RemoteBotDispatchGateway =
        remoteDispatchGateway ?: error("Remote Bot dispatch is not configured")

    companion object {
        const val DEFAULT_COALESCE_WINDOW_MS = 1_500L
        const val DEFAULT_WATCHDOG_INTERVAL_MS = 5_000L
        private val SNAPSHOT_JSON = Json { ignoreUnknownKeys = true }
        private const val PROGRESS_BUFFER = 512
        private const val DEFAULT_RECEIPT_MAX_CHARS = 1_500
        private const val MIN_MILESTONE_BODY_CHARS = 120
        private const val MAX_PROMPT_PREVIEW = 180
        private const val DELTA_PROGRESS_THROTTLE_MS = 1_000L
        private const val STALLED_REPROBE_INTERVAL_MS = 60_000L
        private const val HARD_TIMEOUT_FLOOR_MS = 30L * 60_000L
        private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif")
    }
}
