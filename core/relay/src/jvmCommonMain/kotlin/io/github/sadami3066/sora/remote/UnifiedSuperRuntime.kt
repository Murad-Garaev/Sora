package io.github.sadami3066.sora.remote

import io.github.sadami3066.sora.data.relay.RelayAccountStore
import io.github.sadami3066.sora.data.relay.RelayLive
import io.github.sadami3066.sora.data.relay.RelayLiveState
import io.github.sadami3066.sora.data.relay.RelaySuperHostApi
import io.github.sadami3066.sora.data.relay.RelaySuperHostConflictException
import io.github.sadami3066.sora.data.relay.RelaySuperHostInfo
import io.github.sadami3066.sora.data.relay.RemoteCallOutcome
import io.github.sadami3066.sora.data.relay.RemoteSuperServer
import io.github.sadami3066.sora.data.relay.SuperWireCodec
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.DispatchedCardRef
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SuperCallerContext
import io.github.sadami3066.sora.runtime.SuperHostCandidate
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperHostNoticeKind
import io.github.sadami3066.sora.runtime.SuperHostStatus
import io.github.sadami3066.sora.runtime.SuperModelCatalog
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperRuntimeSettings
import io.github.sadami3066.sora.runtime.SuperSettingsPatch
import io.github.sadami3066.sora.runtime.SuperSwitchHostResult
import io.github.sadami3066.sora.runtime.SuperThreadState
import io.github.sadami3066.sora.runtime.SuperTimerItem
import io.github.sadami3066.sora.runtime.SuperTimerSaveRequest
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.logWarn
import io.github.sadami3066.sora.runtime.superagent.SuperOrchestrator
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

@OptIn(ExperimentalCoroutinesApi::class)
class UnifiedSuperRuntime(
    val localOrchestrator: SuperOrchestrator,
    private val relayLive: RelayLive,
    private val relayAccounts: RelayAccountStore,
    private val superHostApi: RelaySuperHostApi,
    private val transport: RemoteAgentTransport,
    private val superDir: File,
    private val localPlatform: String,
    private val localDeviceNameProvider: () -> String,
    private val scope: CoroutineScope,
    private val snapshotDebounceMs: Long = DEFAULT_SNAPSHOT_DEBOUNCE_MS,
) : SuperRuntime {
    private val stateMetaFile = File(superDir, "super_host_state.json")
    private val roleMutex = Mutex()
    private val switchMutex = Mutex()
    private val snapshotMutex = Mutex()
    private val switchingInProgress = AtomicBoolean(false)

    private var appliedAccountId: String = ""
    private var appliedEpoch: Long = 0L
    private var appliedSnapshotRevision: Long = 0L
    private var importedEpoch: Long = 0L
    private var pendingImportRetry: Boolean = false
    private var importRetryCount: Int = 0
    private var lastImportError: String? = null
    private var importRetryJob: Job? = null
    private var handoverFallbackJob: Job? = null
    private var snapshotDebounceJob: Job? = null

    private val _hostStatus = MutableStateFlow(SuperHostStatus(mode = SuperHostMode.LOCAL_STANDALONE))
    override val hostStatus: StateFlow<SuperHostStatus> = _hostStatus.asStateFlow()

    val remoteClient: RemoteSuperClient = RemoteSuperClient(
        transport = transport,
        cacheDir = superDir,
        scope = scope,
        selfCallerProvider = ::buildSelfCallerContext,
        onHostConflict = {
            scope.launch { refreshSuperHostFromRelay() }
        },
    )

    val remoteSuperServer: RemoteSuperServer = RemoteSuperServer(
        orchestrator = localOrchestrator,
        send = relayLive::sendRawFrame,
        scope = scope,
        isActiveHost = {
            val mode = _hostStatus.value.mode
            mode == SuperHostMode.LOCAL_HOST && !switchingInProgress.get()
        },
        currentEpoch = { _hostStatus.value.epoch },
        onPrepareHandover = { abortIfBusy -> prepareLocalHandover(abortIfBusy) },
        deviceLookup = { deviceId -> relayLive.devices.value.firstOrNull { it.deviceId == deviceId } },
        onCancelHandover = {
            cancelHandoverFallback()
            localOrchestrator.resumeAfterFailedHandover()
        },
    )

    private val useRemoteFlow: StateFlow<Boolean> = _hostStatus
        .map { st ->
            st.mode == SuperHostMode.REMOTE_CLIENT ||
                st.mode == SuperHostMode.REMOTE_OFFLINE ||
                (st.mode == SuperHostMode.HANDOVER_SWITCHING && st.hostDeviceId != relayLive.currentAccount()?.deviceId)
        }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, false)

    override val threadState: StateFlow<SuperThreadState> = useRemoteFlow
        .flatMapLatest { remote -> if (remote) remoteClient.threadState else localOrchestrator.threadState }
        .stateIn(scope, SharingStarted.Eagerly, SuperThreadState())

    override val activeDispatches: StateFlow<List<BotDispatchRecord>> = useRemoteFlow
        .flatMapLatest { remote -> if (remote) remoteClient.activeDispatches else localOrchestrator.activeDispatches }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val blueprints: StateFlow<List<BotBlueprint>> = useRemoteFlow
        .flatMapLatest { remote -> if (remote) remoteClient.blueprints else localOrchestrator.blueprints }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val pendingBotQuestions: StateFlow<List<PendingQuestion>> = useRemoteFlow
        .flatMapLatest { remote ->
            if (remote) remoteClient.pendingBotQuestions else localOrchestrator.pendingBotQuestions
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val dispatchProgress: SharedFlow<BotDispatchProgressEvent> =
        merge(localOrchestrator.dispatchProgress, remoteClient.dispatchProgress)
            .let { flow ->
                val shared = kotlinx.coroutines.flow.MutableSharedFlow<BotDispatchProgressEvent>(extraBufferCapacity = 256)
                scope.launch { flow.collect { shared.tryEmit(it) } }
                shared.asSharedFlow()
            }

    override val superThreadEvents: SharedFlow<RuntimeEvent> =
        merge(localOrchestrator.superThreadEvents, remoteClient.superThreadEvents)
            .let { flow ->
                val shared = kotlinx.coroutines.flow.MutableSharedFlow<RuntimeEvent>(extraBufferCapacity = 256)
                scope.launch { flow.collect { shared.tryEmit(it) } }
                shared.asSharedFlow()
            }

    val candidateDevices: StateFlow<List<SuperHostCandidate>> = combine(
        relayAccounts.account,
        relayLive.state,
        relayLive.devices,
        relayLive.superHost,
        relayLive.allowRemote,
    ) { account, relayState, peers, hostInfo, allowRemote ->
        if (account == null) return@combine emptyList()
        val hostId = hostInfo?.deviceId
        val selfOnline = relayState == RelayLiveState.Online
        val selfCandidate = SuperHostCandidate(
            deviceId = account.deviceId,
            name = account.deviceName.ifBlank { localDeviceNameProvider() },
            platform = localPlatform,
            online = selfOnline,
            supportsSuperHost = allowRemote,
            isSelf = true,
            isCurrentHost = hostId == account.deviceId,
            lastSeen = System.currentTimeMillis(),
            remoteAccessDisabled = !allowRemote,
        )
        val peerCandidates = peers.map { dev ->
            val hasMeshV2 = CAPABILITY_MESH_V2 in dev.capabilities
            val supportsHost = CAPABILITY_SUPER_HOST in dev.capabilities
            SuperHostCandidate(
                deviceId = dev.deviceId,
                name = dev.name.ifBlank { dev.deviceId },
                platform = dev.platform,
                online = selfOnline && dev.online,
                supportsSuperHost = supportsHost,
                isSelf = false,
                isCurrentHost = hostId == dev.deviceId,
                lastSeen = dev.lastSeen,
                remoteAccessDisabled = hasMeshV2 && !supportsHost,
            )
        }
        listOf(selfCandidate) + peerCandidates
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        loadPersistedHostState()
        relayLive.attachSuperServer(remoteSuperServer)
        startReconcilers()
    }

    fun isMultiDeviceMode(): Boolean = _hostStatus.value.mode != SuperHostMode.LOCAL_STANDALONE

    fun isCurrentDeviceActiveHost(): Boolean {
        val accountId = relayLive.currentAccount()?.deviceId ?: return false
        val hostId = relayLive.superHost.value?.deviceId ?: _hostStatus.value.hostDeviceId
        return hostId == accountId && _hostStatus.value.mode == SuperHostMode.LOCAL_HOST
    }

    fun activeHostDeviceName(): String =
        _hostStatus.value.hostDeviceName.ifBlank { localDeviceNameProvider() }

    private fun delegate(): SuperRuntime =
        if (useRemoteFlow.value) remoteClient else localOrchestrator

    override fun bindTimerHandler() {
        val mode = _hostStatus.value.mode
        if (mode == SuperHostMode.REMOTE_CLIENT || mode == SuperHostMode.REMOTE_OFFLINE) return
        localOrchestrator.bindTimerHandler()
    }

    override suspend fun ensureStarted() {
        delegate().ensureStarted()
    }

    override suspend fun send(text: String, images: List<ImagePart>) {
        ensureWritable()
        delegate().send(text, images, if (useRemoteFlow.value) buildSelfCallerContext() else null)
    }

    override suspend fun send(text: String, images: List<ImagePart>, caller: SuperCallerContext?) {
        ensureWritable()
        delegate().send(text, images, caller ?: if (useRemoteFlow.value) buildSelfCallerContext() else null)
    }

    override suspend fun steer(text: String, images: List<ImagePart>) {
        ensureWritable()
        delegate().steer(text, images, if (useRemoteFlow.value) buildSelfCallerContext() else null)
    }

    override suspend fun steer(text: String, images: List<ImagePart>, caller: SuperCallerContext?) {
        ensureWritable()
        delegate().steer(text, images, caller ?: if (useRemoteFlow.value) buildSelfCallerContext() else null)
    }

    override fun abortSuper() {
        delegate().abortSuper()
    }

    override suspend fun compactSuper() {
        ensureWritable()
        delegate().compactSuper()
    }

    override suspend fun archiveAndResetSuper() {
        ensureWritable()
        delegate().archiveAndResetSuper()
    }

    override suspend fun answerSuperQuestion(requestId: String, answers: List<QuestionAnswer>) {
        ensureWritable()
        delegate().answerSuperQuestion(requestId, answers)
    }

    override suspend fun cancelSuperQuestion(requestId: String) {
        ensureWritable()
        delegate().cancelSuperQuestion(requestId)
    }

    override suspend fun answerBotQuestion(botRef: String, requestId: String, answers: List<QuestionAnswer>) {
        ensureWritable()
        delegate().answerBotQuestion(botRef, requestId, answers)
    }

    override suspend fun dismissBotQuestion(botRef: String, requestId: String) {
        ensureWritable()
        delegate().dismissBotQuestion(botRef, requestId)
    }

    override suspend fun stopDispatchedBot(botRef: String) {
        ensureWritable()
        delegate().stopDispatchedBot(botRef)
    }

    override suspend fun inspectBot(botRef: String, tail: Int): BotInspectResult? =
        delegate().inspectBot(botRef, tail)

    override suspend fun setBotEnabledInSuper(botRef: String, enabled: Boolean) {
        ensureWritable()
        delegate().setBotEnabledInSuper(botRef, enabled)
    }

    override suspend fun refreshBlueprints() {
        delegate().refreshBlueprints()
    }

    override suspend fun changeSuperModel(providerId: String, modelId: String, thinkingLevel: ThinkingLevel) {
        ensureWritable()
        delegate().changeSuperModel(providerId, modelId, thinkingLevel)
    }

    override suspend fun changeSuperThinking(thinkingLevel: ThinkingLevel) {
        ensureWritable()
        delegate().changeSuperThinking(thinkingLevel)
    }

    override suspend fun resolveArtifactFile(refOrPath: String): File? =
        delegate().resolveArtifactFile(refOrPath)

    override fun cardById(cardId: String): DispatchedCardRef? =
        delegate().cardById(cardId)

    override fun allCards(): List<DispatchedCardRef> =
        delegate().allCards()

    override fun dismissError() {
        localOrchestrator.dismissError()
        remoteClient.dismissError()
        _hostStatus.update { it.copy(error = null) }
    }

    override fun dismissHostNotice() {
        _hostStatus.update { it.copy(notice = null, noticeKind = null, noticeArg = null) }
    }

    override suspend fun listSuperModels(): SuperModelCatalog? =
        delegate().listSuperModels()

    override suspend fun readSuperSettings(): SuperRuntimeSettings? =
        delegate().readSuperSettings()

    override suspend fun updateSuperSettings(settings: SuperRuntimeSettings): SuperRuntimeSettings? {
        ensureWritable()
        return delegate().updateSuperSettings(settings)
    }

    override suspend fun patchSuperSettings(patch: SuperSettingsPatch): SuperRuntimeSettings? {
        ensureWritable()
        return delegate().patchSuperSettings(patch)
    }

    override suspend fun readSuperInstructions(): String? =
        delegate().readSuperInstructions()

    override suspend fun writeSuperInstructions(content: String) {
        ensureWritable()
        delegate().writeSuperInstructions(content)
    }

    override suspend fun listSuperTimers(): List<SuperTimerItem> =
        delegate().listSuperTimers()

    override suspend fun saveSuperTimer(id: String?, request: SuperTimerSaveRequest): SuperTimerItem? {
        ensureWritable()
        return delegate().saveSuperTimer(id, request)
    }

    override suspend fun toggleSuperTimer(id: String, enabled: Boolean): SuperTimerItem? {
        ensureWritable()
        return delegate().toggleSuperTimer(id, enabled)
    }

    override suspend fun deleteSuperTimer(id: String): Boolean {
        ensureWritable()
        return delegate().deleteSuperTimer(id)
    }

    override suspend fun runSuperTimerNow(id: String): Boolean {
        ensureWritable()
        return delegate().runSuperTimerNow(id)
    }

    override suspend fun stageClientAttachment(name: String, file: File): String? {
        ensureWritable()
        return delegate().stageClientAttachment(name, file)
    }

    override suspend fun retryHostConnection() {
        importRetryCount = 0
        lastImportError = null
        importRetryJob?.cancel()
        importRetryJob = null
        refreshSuperHostFromRelay()
        reconcileRole()
    }

    override suspend fun forceTakeoverWithoutSnapshot() {
        roleMutex.withLock {
            val account = relayAccounts.read() ?: return@withLock
            val superHost = relayLive.superHost.value ?: return@withLock
            if (superHost.deviceId != account.deviceId || !pendingImportRetry) return@withLock
            pendingImportRetry = false
            importRetryCount = 0
            lastImportError = null
            importRetryJob?.cancel()
            importRetryJob = null
            appliedAccountId = account.accountId
            appliedEpoch = superHost.epoch
            importedEpoch = superHost.epoch
            persistHostState()
            localOrchestrator.setHostActive(true)
            val meshUpgradeNames = computeMeshUpgradeNames(relayLive.state.value, relayLive.relayCapabilities.value)
            _hostStatus.value = SuperHostStatus(
                mode = SuperHostMode.LOCAL_HOST,
                selfDeviceId = account.deviceId,
                hostDeviceId = account.deviceId,
                hostDeviceName = account.deviceName.ifBlank { localDeviceNameProvider() },
                hostPlatform = localPlatform,
                epoch = superHost.epoch,
                hostOnline = relayLive.state.value == RelayLiveState.Online,
                lastSyncedAt = System.currentTimeMillis(),
                notice = meshUpgradeNames?.let { formatMeshUpgradeNotice(it) },
                noticeKind = if (meshUpgradeNames != null) SuperHostNoticeKind.MESH_UPGRADE else null,
                noticeArg = meshUpgradeNames,
            )
            if (relayLive.state.value == RelayLiveState.Online && superHost.snapshotRevision == null) {
                scheduleSnapshotPush(immediate = true)
            }
        }
    }

    suspend fun syncDefaultModel(config: io.github.sadami3066.sora.runtime.ModelConfig) {
        localOrchestrator.syncDefaultModel(config)
    }

    suspend fun pruneRemovedDevice(deviceId: String) {
        localOrchestrator.pruneRemovedDevice(deviceId)
    }

    suspend fun prepareForSignOut() {
        if (_hostStatus.value.mode != SuperHostMode.LOCAL_HOST) return
        val account = relayAccounts.read() ?: return
        val token = relayAccounts.token() ?: return
        val epoch = _hostStatus.value.epoch.takeIf { it >= 1L } ?: return
        withTimeoutOrNull(SIGN_OUT_FLUSH_TIMEOUT_MS) {
            runCatching {
                val snapshot = localOrchestrator.exportHostSnapshot(
                    selfDeviceId = account.deviceId,
                    selfDeviceName = account.deviceName.ifBlank { localDeviceNameProvider() },
                    epoch = epoch,
                )
                val gzip = SuperWireCodec.encodeSnapshotGzip(snapshot)
                superHostApi.pushSuperSnapshot(account, token, epoch, gzip)
            }
        }
    }

    suspend fun switchSuperHost(
        targetDeviceId: String,
        abortIfBusy: Boolean = false,
    ): SuperSwitchHostResult = switchMutex.withLock {
        val account = relayAccounts.read()
            ?: return@withLock SuperSwitchHostResult.Failed("Relay account is not connected", "not_linked")
        val token = relayAccounts.token()
            ?: return@withLock SuperSwitchHostResult.Failed("Relay token unavailable", "unauthorized")
        if (relayLive.state.value != RelayLiveState.Online) {
            return@withLock SuperSwitchHostResult.Failed("Current device is offline", "offline")
        }
        val cleanTarget = targetDeviceId.trim()
        val candidate = candidateDevices.value.firstOrNull { it.deviceId == cleanTarget }
            ?: return@withLock SuperSwitchHostResult.Failed("Target device not found", "not_found")
        if (!candidate.online) {
            return@withLock SuperSwitchHostResult.Failed("Target device is offline", "device_offline")
        }
        if (!candidate.supportsSuperHost) {
            return@withLock SuperSwitchHostResult.Failed("Target device needs an app update", "unsupported")
        }

        val currentHost = relayLive.superHost.value ?: runCatching {
            superHostApi.fetchSuperHost(account, token)
        }.getOrNull()
        val currentHostId = currentHost?.deviceId
        val currentEpoch = currentHost?.epoch
        if (currentHostId == cleanTarget && currentEpoch != null) {
            return@withLock SuperSwitchHostResult.Switched(cleanTarget, currentEpoch)
        }

        val prevStatus = _hostStatus.value
        switchingInProgress.set(true)
        _hostStatus.value = prevStatus.copy(
            mode = SuperHostMode.HANDOVER_SWITCHING,
            error = null,
        )
        var preparedLocalHandover = false
        var preparedRemoteHostId: String? = null
        var preparedExpectedEpoch: Long? = null
        var relaySwitched = false
        try {
            // Step 1: Gracefully prepare old host if online.
            if (currentHostId != null && currentEpoch != null) {
                if (currentHostId == account.deviceId) {
                    try {
                        prepareLocalHandover(abortIfBusy)
                        preparedLocalHandover = true
                    } catch (stateErr: IllegalStateException) {
                        if (stateErr.message == "super_busy" && !abortIfBusy) {
                            _hostStatus.value = prevStatus
                            return@withLock SuperSwitchHostResult.NeedsBusyConfirmation(
                                account.deviceName.ifBlank { localDeviceNameProvider() },
                            )
                        }
                        throw stateErr
                    }
                } else {
                    val oldPeer = relayLive.devices.value.firstOrNull { it.deviceId == currentHostId }
                    if (oldPeer?.online == true) {
                        val outcome = transport.callWithOutcome(
                            to = currentHostId,
                            method = "super.prepare_handover",
                            params = buildJsonObject {
                                put("expectedEpoch", currentEpoch)
                                put("abortIfBusy", abortIfBusy)
                            },
                            timeoutMillis = HANDOVER_PREPARE_TIMEOUT_MS,
                        )
                        if (outcome is RemoteCallOutcome.Ok) {
                            preparedRemoteHostId = currentHostId
                            preparedExpectedEpoch = currentEpoch
                        } else if (outcome is RemoteCallOutcome.Failed) {
                            if (outcome.error.code == "conflict" && outcome.error.message.contains("super_busy") && !abortIfBusy) {
                                _hostStatus.value = prevStatus
                                return@withLock SuperSwitchHostResult.NeedsBusyConfirmation(oldPeer.name)
                            }
                            if (outcome.error.code !in setOf("device_offline", "timeout", "peer_offline", "not_found")) {
                                _hostStatus.value = prevStatus
                                return@withLock SuperSwitchHostResult.Failed(outcome.error.message, outcome.error.code)
                            }
                        }
                    }
                }
            }

            // Step 2: Atomically switch super host on Relay (increments epoch & broadcasts).
            val updated = superHostApi.setSuperHost(
                account = account,
                token = token,
                targetDeviceId = cleanTarget,
                expectedEpoch = currentEpoch,
            )
            relaySwitched = true
            cancelHandoverFallback()
            relayLive.updateSuperHostFromHttp(updated, reason = "switch")
            switchingInProgress.set(false)
            val fallbackNotice = reconcileRoleInternal()
            SuperSwitchHostResult.Switched(
                hostDeviceId = updated.deviceId,
                epoch = updated.epoch,
                modelFallbackNotice = fallbackNotice,
            )
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                if (!relaySwitched) {
                    if (preparedLocalHandover) {
                        cancelHandoverFallback()
                        localOrchestrator.resumeAfterFailedHandover()
                    } else if (preparedRemoteHostId != null) {
                        cancelRemoteHandover(preparedRemoteHostId, preparedExpectedEpoch)
                    }
                    _hostStatus.value = prevStatus
                }
            }
            throw cancelled
        } catch (conflict: RelaySuperHostConflictException) {
            withContext(NonCancellable) {
                if (!relaySwitched) {
                    if (preparedLocalHandover) {
                        cancelHandoverFallback()
                        localOrchestrator.resumeAfterFailedHandover()
                    } else if (preparedRemoteHostId != null) {
                        cancelRemoteHandover(preparedRemoteHostId, preparedExpectedEpoch)
                    }
                    _hostStatus.value = prevStatus.copy(error = conflict.message)
                }
            }
            SuperSwitchHostResult.Failed(conflict.message ?: "Conflict", conflict.code)
        } catch (error: Exception) {
            withContext(NonCancellable) {
                if (!relaySwitched) {
                    if (preparedLocalHandover) {
                        cancelHandoverFallback()
                        localOrchestrator.resumeAfterFailedHandover()
                    } else if (preparedRemoteHostId != null) {
                        cancelRemoteHandover(preparedRemoteHostId, preparedExpectedEpoch)
                    }
                    _hostStatus.value = prevStatus.copy(error = error.message)
                }
            }
            logWarn("UnifiedSuperRuntime", "Failed to switch Super host", error)
            SuperSwitchHostResult.Failed(error.message ?: "Failed to switch Super host")
        } finally {
            switchingInProgress.set(false)
        }
    }

    private suspend fun cancelRemoteHandover(hostDeviceId: String, expectedEpoch: Long?) {
        withTimeoutOrNull(CANCEL_HANDOVER_TIMEOUT_MS) {
            runCatching {
                transport.callWithOutcome(
                    to = hostDeviceId,
                    method = "super.cancel_handover",
                    params = buildJsonObject {
                        expectedEpoch?.let { put("expectedEpoch", it) }
                    },
                    timeoutMillis = CANCEL_HANDOVER_TIMEOUT_MS,
                )
            }
        }
    }

    private fun scheduleHandoverFallback(accountId: String, expectedEpoch: Long) {
        handoverFallbackJob?.cancel()
        handoverFallbackJob = scope.launch {
            delay(HANDOVER_FALLBACK_TIMEOUT_MS)
            val currentHost = relayLive.superHost.value
            val currentAcc = relayAccounts.read()
            if (currentAcc?.accountId == accountId &&
                (currentHost == null || (currentHost.deviceId == currentAcc.deviceId && currentHost.epoch == expectedEpoch)) &&
                !localOrchestrator.isHostActive()
            ) {
                logWarn("UnifiedSuperRuntime", "Handover fallback timer elapsed without claim; resuming local Super host")
                localOrchestrator.resumeAfterFailedHandover()
                reconcileRole()
            }
        }
    }

    private fun cancelHandoverFallback() {
        handoverFallbackJob?.cancel()
        handoverFallbackJob = null
    }

    private suspend fun prepareLocalHandover(abortIfBusy: Boolean): Pair<Long, Long> {
        val account = relayAccounts.read() ?: error("Relay account missing")
        val token = relayAccounts.token() ?: error("Relay token missing")
        val epoch = relayLive.superHost.value?.epoch ?: _hostStatus.value.epoch
        val snapshot = localOrchestrator.pauseAndExportForHandover(
            selfDeviceId = account.deviceId,
            selfDeviceName = account.deviceName.ifBlank { localDeviceNameProvider() },
            epoch = epoch,
            abortIfBusy = abortIfBusy,
        )
        val pushed = try {
            val gzip = SuperWireCodec.encodeSnapshotGzip(snapshot)
            superHostApi.pushSuperSnapshot(account, token, epoch, gzip)
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                localOrchestrator.resumeAfterFailedHandover()
            }
            throw error
        }
        appliedAccountId = account.accountId
        appliedEpoch = epoch
        appliedSnapshotRevision = pushed.revision
        persistHostState()
        scheduleHandoverFallback(account.accountId, epoch)
        return epoch to pushed.revision
    }

    private fun ensureWritable() {
        val st = _hostStatus.value
        if (st.mode == SuperHostMode.REMOTE_OFFLINE) {
            throw IllegalStateException("Super host '${st.hostDeviceName}' is currently offline")
        }
        if (st.mode == SuperHostMode.HANDOVER_SWITCHING) {
            throw IllegalStateException("Switching Super host, please wait")
        }
    }

    private fun startReconcilers() {
        scope.launch {
            combine(
                relayAccounts.account,
                relayLive.state,
                relayLive.superHost,
                relayLive.devices,
                relayLive.relayCapabilities,
            ) { account, liveState, superHost, devices, relayCaps ->
                ReconcileTrigger(account, liveState, superHost, devices.associate { it.deviceId to it.online }, relayCaps)
            }.distinctUntilChanged().collect {
                reconcileRole()
            }
        }
        scope.launch {
            relayLive.superHostEvents.collect {
                reconcileRole()
            }
        }
        scope.launch {
            localOrchestrator.stateDirty.collect {
                if (_hostStatus.value.mode == SuperHostMode.LOCAL_HOST && !switchingInProgress.get()) {
                    scheduleSnapshotPush()
                }
            }
        }
        scope.launch {
            remoteClient.lastSyncedAt.collect { syncedAt ->
                if (syncedAt != null && useRemoteFlow.value) {
                    _hostStatus.update { it.copy(lastSyncedAt = syncedAt) }
                }
            }
        }
    }

    private data class ReconcileTrigger(
        val account: io.github.sadami3066.sora.data.relay.RelayAccount?,
        val liveState: RelayLiveState,
        val superHost: RelaySuperHostInfo?,
        val peerOnlineMap: Map<String, Boolean>,
        val relayCaps: List<String>,
    )

    private suspend fun reconcileRole() {
        if (switchingInProgress.get()) return
        runCatching { reconcileRoleInternal() }
            .onFailure { err ->
                if (err is CancellationException) throw err
                logWarn("UnifiedSuperRuntime", "Role reconciliation failed", err)
            }
    }

    private suspend fun reconcileRoleInternal(): String? = roleMutex.withLock {
        val account = relayAccounts.read()
        val liveState = relayLive.state.value
        val relayCaps = relayLive.relayCapabilities.value
        val superHost = relayLive.superHost.value

        // 1. Standalone (not linked to Relay)
        if (account == null) {
            cancelHandoverFallback()
            remoteClient.resetAllCachedState()
            remoteSuperServer.reset()
            pendingImportRetry = false
            importRetryCount = 0
            importRetryJob?.cancel()
            importRetryJob = null
            importedEpoch = 0L
            appliedAccountId = ""
            appliedEpoch = 0L
            appliedSnapshotRevision = 0L
            persistHostState()
            localOrchestrator.setHostActive(true)
            localOrchestrator.enableRestoredSuperTimers()
            _hostStatus.value = SuperHostStatus(
                mode = SuperHostMode.LOCAL_STANDALONE,
                selfDeviceId = SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
                hostDeviceId = SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
                hostDeviceName = localDeviceNameProvider(),
                hostPlatform = localPlatform,
                hostOnline = true,
            )
            return@withLock null
        }

        localOrchestrator.migrateIdentity(account.deviceId)
        val meshUpgradeNames = computeMeshUpgradeNames(liveState, relayCaps)
        val meshUpgradeNotice = meshUpgradeNames?.let { formatMeshUpgradeNotice(it) }

        // 2. Linked, Relay online, but older Relay without super-host capability -> safe local fallback
        if (liveState == RelayLiveState.Online && relayCaps.isNotEmpty() && CAPABILITY_SUPER_HOST !in relayCaps) {
            cancelHandoverFallback()
            remoteClient.clearHostBinding()
            pendingImportRetry = false
            importRetryCount = 0
            lastImportError = null
            importedEpoch = 0L
            appliedEpoch = 0L
            appliedSnapshotRevision = 0L
            persistHostState()
            localOrchestrator.setHostActive(true)
            localOrchestrator.enableRestoredSuperTimers()
            _hostStatus.value = SuperHostStatus(
                mode = SuperHostMode.LOCAL_STANDALONE,
                selfDeviceId = account.deviceId,
                hostDeviceId = account.deviceId,
                hostDeviceName = account.deviceName.ifBlank { localDeviceNameProvider() },
                hostPlatform = localPlatform,
                hostOnline = true,
                notice = meshUpgradeNotice,
                noticeKind = if (meshUpgradeNames != null) SuperHostNoticeKind.MESH_UPGRADE else null,
                noticeArg = meshUpgradeNames,
            )
            return@withLock null
        }

        // 3. Linked, but superHost not yet known (or cleared on Relay v2 when previous host was revoked)
        if (superHost == null) {
            if (liveState != RelayLiveState.Online && appliedAccountId == account.accountId && appliedEpoch > 0L) {
                // Keep previous known role while reconnecting to Relay
                if (_hostStatus.value.mode == SuperHostMode.REMOTE_CLIENT) {
                    remoteClient.disconnectLiveOnly()
                    _hostStatus.update {
                        it.copy(
                            mode = SuperHostMode.REMOTE_OFFLINE,
                            selfDeviceId = account.deviceId,
                            hostOnline = false,
                        )
                    }
                }
                return@withLock null
            }
            cancelHandoverFallback()
            remoteClient.clearHostBinding()
            pendingImportRetry = false
            importRetryCount = 0
            lastImportError = null
            importedEpoch = 0L
            if (appliedAccountId == account.accountId && appliedEpoch > 0L && liveState == RelayLiveState.Online) {
                appliedEpoch = 0L
                appliedSnapshotRevision = 0L
                persistHostState()
            }
            localOrchestrator.setHostActive(true)
            localOrchestrator.enableRestoredSuperTimers()
            _hostStatus.value = SuperHostStatus(
                mode = SuperHostMode.LOCAL_STANDALONE,
                selfDeviceId = account.deviceId,
                hostDeviceId = account.deviceId,
                hostDeviceName = account.deviceName.ifBlank { localDeviceNameProvider() },
                hostPlatform = localPlatform,
                hostOnline = true,
                notice = meshUpgradeNotice,
                noticeKind = if (meshUpgradeNames != null) SuperHostNoticeKind.MESH_UPGRADE else null,
                noticeArg = meshUpgradeNames,
            )
            return@withLock null
        }

        // 4. Self IS the designated Super Host!
        if (superHost.deviceId == account.deviceId) {
            remoteClient.clearHostBinding()
            var fallbackNotice: String? = null
            val needsImportCheck = pendingImportRetry ||
                appliedAccountId != account.accountId ||
                appliedEpoch != superHost.epoch
            if (needsImportCheck) {
                val token = relayAccounts.token()
                if (token == null || liveState != RelayLiveState.Online) {
                    pendingImportRetry = true
                } else {
                    try {
                        val download = superHostApi.pullSuperSnapshot(account, token)
                        if (download != null &&
                            (download.hostDeviceId != account.deviceId || download.revision > appliedSnapshotRevision)
                        ) {
                            val decoded = SuperWireCodec.decodeSnapshotGzip(download.payloadGzip)
                                ?: error("Failed to decode Super snapshot")
                            fallbackNotice = localOrchestrator.importHostSnapshot(
                                snapshot = decoded,
                                selfDeviceId = account.deviceId,
                                archiveExistingLocal = true,
                            )
                            appliedSnapshotRevision = download.revision
                        }
                        appliedAccountId = account.accountId
                        appliedEpoch = superHost.epoch
                        importedEpoch = superHost.epoch
                        pendingImportRetry = false
                        importRetryCount = 0
                        lastImportError = null
                        importRetryJob?.cancel()
                        importRetryJob = null
                        persistHostState()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        logWarn("UnifiedSuperRuntime", "Failed to pull Super snapshot before becoming host", error)
                        lastImportError = error.message?.takeIf { it.isNotBlank() } ?: "Failed to sync Super snapshot"
                        pendingImportRetry = true
                        scheduleImportRetry()
                    }
                }
            } else {
                importedEpoch = superHost.epoch
                importRetryCount = 0
                lastImportError = null
                importRetryJob?.cancel()
                importRetryJob = null
            }
            if (pendingImportRetry) {
                localOrchestrator.setHostActive(false)
                val retriesExhausted = importRetryCount >= MAX_IMPORT_RETRIES
                _hostStatus.value = SuperHostStatus(
                    mode = SuperHostMode.HANDOVER_SWITCHING,
                    selfDeviceId = account.deviceId,
                    hostDeviceId = account.deviceId,
                    hostDeviceName = account.deviceName.ifBlank { localDeviceNameProvider() },
                    hostPlatform = localPlatform,
                    epoch = superHost.epoch,
                    hostOnline = liveState == RelayLiveState.Online,
                    lastSyncedAt = superHost.snapshotUpdatedAt ?: _hostStatus.value.lastSyncedAt,
                    notice = if (retriesExhausted) {
                        lastImportError ?: "Failed to sync Sora snapshot after retries"
                    } else {
                        "正在同步 Sora 状态快照…"
                    },
                    noticeKind = if (retriesExhausted) SuperHostNoticeKind.SYNC_FAILED else SuperHostNoticeKind.SYNCING_SNAPSHOT,
                    noticeArg = if (retriesExhausted) lastImportError else null,
                    error = if (retriesExhausted) lastImportError else null,
                )
                return@withLock fallbackNotice
            }
            localOrchestrator.setHostActive(true)
            val prevStatus = _hostStatus.value
            val preservedFallback = if (
                prevStatus.mode == SuperHostMode.LOCAL_HOST &&
                prevStatus.epoch == superHost.epoch &&
                prevStatus.noticeKind == SuperHostNoticeKind.MODEL_FALLBACK
            ) {
                prevStatus.noticeArg ?: prevStatus.notice
            } else {
                null
            }
            val (nextNotice, nextNoticeKind, nextNoticeArg) = when {
                fallbackNotice != null -> Triple(fallbackNotice, SuperHostNoticeKind.MODEL_FALLBACK, fallbackNotice)
                meshUpgradeNames != null -> Triple(meshUpgradeNotice, SuperHostNoticeKind.MESH_UPGRADE, meshUpgradeNames)
                preservedFallback != null -> Triple(preservedFallback, SuperHostNoticeKind.MODEL_FALLBACK, preservedFallback)
                else -> Triple(null, null, null)
            }
            _hostStatus.value = SuperHostStatus(
                mode = SuperHostMode.LOCAL_HOST,
                selfDeviceId = account.deviceId,
                hostDeviceId = account.deviceId,
                hostDeviceName = account.deviceName.ifBlank { localDeviceNameProvider() },
                hostPlatform = localPlatform,
                epoch = superHost.epoch,
                hostOnline = true,
                lastSyncedAt = superHost.snapshotUpdatedAt ?: System.currentTimeMillis(),
                notice = nextNotice,
                noticeKind = nextNoticeKind,
                noticeArg = nextNoticeArg,
            )
            // If Relay does not have a snapshot yet, push initial snapshot once after import succeeds.
            if (!pendingImportRetry &&
                importedEpoch == superHost.epoch &&
                liveState == RelayLiveState.Online &&
                superHost.snapshotRevision == null
            ) {
                scheduleSnapshotPush(immediate = true)
            }
            return@withLock fallbackNotice
        }

        // 5. Another device is the designated Super Host -> Demote local & act as Remote Client!
        cancelHandoverFallback()
        if (localOrchestrator.isHostActive()) {
            localOrchestrator.abortSuper()
            localOrchestrator.setHostActive(false)
            localOrchestrator.disableSuperTimers()
            remoteSuperServer.notifyHostDemoted()
        }
        pendingImportRetry = false
        importRetryCount = 0
        lastImportError = null
        importRetryJob?.cancel()
        importRetryJob = null
        importedEpoch = 0L
        appliedAccountId = account.accountId
        appliedEpoch = superHost.epoch
        persistHostState()

        val peer = relayLive.devices.value.firstOrNull { it.deviceId == superHost.deviceId }
        val hostName = peer?.name?.takeIf { it.isNotBlank() } ?: superHost.deviceId
        val hostPlatform = peer?.platform.orEmpty()
        val hostOnline = liveState == RelayLiveState.Online && peer?.online == true

        if (hostOnline) {
            val connected = remoteClient.connect(superHost.deviceId, superHost.epoch)
            if (connected) {
                _hostStatus.value = SuperHostStatus(
                    mode = SuperHostMode.REMOTE_CLIENT,
                    selfDeviceId = account.deviceId,
                    hostDeviceId = superHost.deviceId,
                    hostDeviceName = hostName,
                    hostPlatform = hostPlatform,
                    epoch = superHost.epoch,
                    hostOnline = true,
                    lastSyncedAt = remoteClient.lastSyncedAt.value ?: superHost.snapshotUpdatedAt,
                    notice = meshUpgradeNotice,
                    noticeKind = if (meshUpgradeNames != null) SuperHostNoticeKind.MESH_UPGRADE else null,
                    noticeArg = meshUpgradeNames,
                )
                return@withLock null
            }
        }

        // Super Host offline (or Relay offline / subscribe failed): read-only cache + Relay snapshot fallback
        remoteClient.disconnectLiveOnly()
        if (liveState == RelayLiveState.Online) {
            val token = relayAccounts.token()
            if (token != null) {
                runCatching { superHostApi.pullSuperSnapshot(account, token) }.getOrNull()?.let { download ->
                    SuperWireCodec.decodeSnapshotGzip(download.payloadGzip)?.let { decoded ->
                        remoteClient.applyOfflineSnapshotFallback(decoded, download.updatedAt)
                    }
                }
            }
        }
        _hostStatus.value = SuperHostStatus(
            mode = SuperHostMode.REMOTE_OFFLINE,
            selfDeviceId = account.deviceId,
            hostDeviceId = superHost.deviceId,
            hostDeviceName = hostName,
            hostPlatform = hostPlatform,
            epoch = superHost.epoch,
            hostOnline = false,
            lastSyncedAt = remoteClient.lastSyncedAt.value ?: superHost.snapshotUpdatedAt,
            notice = meshUpgradeNotice,
            noticeKind = if (meshUpgradeNames != null) SuperHostNoticeKind.MESH_UPGRADE else null,
            noticeArg = meshUpgradeNames,
        )
        null
    }

    private fun scheduleImportRetry() {
        if (importRetryJob?.isActive == true) return
        if (importRetryCount >= MAX_IMPORT_RETRIES) {
            _hostStatus.update { cur ->
                if (cur.mode == SuperHostMode.HANDOVER_SWITCHING && pendingImportRetry) {
                    cur.copy(
                        notice = lastImportError ?: "Failed to sync Sora snapshot after retries",
                        noticeKind = SuperHostNoticeKind.SYNC_FAILED,
                        noticeArg = lastImportError,
                        error = lastImportError,
                    )
                } else {
                    cur
                }
            }
            return
        }
        val delayMs = (IMPORT_RETRY_DELAY_MS * (1L shl importRetryCount.coerceAtMost(4)))
            .coerceAtMost(MAX_IMPORT_RETRY_DELAY_MS)
        importRetryCount += 1
        importRetryJob = scope.launch {
            delay(delayMs)
            importRetryJob = null
            if (pendingImportRetry && relayLive.state.value == RelayLiveState.Online) {
                reconcileRole()
            }
        }
    }

    private fun scheduleSnapshotPush(immediate: Boolean = false) {
        snapshotDebounceJob?.cancel()
        snapshotDebounceJob = scope.launch(Dispatchers.IO) {
            if (!immediate && snapshotDebounceMs > 0L) delay(snapshotDebounceMs)
            pushSnapshotNow()
        }
    }

    private suspend fun pushSnapshotNow() = snapshotMutex.withLock {
        if (_hostStatus.value.mode != SuperHostMode.LOCAL_HOST || switchingInProgress.get()) return@withLock
        if (relayLive.state.value != RelayLiveState.Online) return@withLock
        val account = relayAccounts.read() ?: return@withLock
        val token = relayAccounts.token() ?: return@withLock
        val epoch = _hostStatus.value.epoch.takeIf { it >= 1L } ?: return@withLock
        if (pendingImportRetry || importedEpoch != epoch) return@withLock
        try {
            val snapshot = localOrchestrator.exportHostSnapshot(
                selfDeviceId = account.deviceId,
                selfDeviceName = account.deviceName.ifBlank { localDeviceNameProvider() },
                epoch = epoch,
            )
            val gzip = SuperWireCodec.encodeSnapshotGzip(snapshot)
            val result = superHostApi.pushSuperSnapshot(account, token, epoch, gzip)
            appliedSnapshotRevision = result.revision
            persistHostState()
            _hostStatus.update { it.copy(lastSyncedAt = result.updatedAt) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (conflict: RelaySuperHostConflictException) {
            logWarn("UnifiedSuperRuntime", "Snapshot push fenced by Relay: ${conflict.message}")
            refreshSuperHostFromRelay()
        } catch (error: Exception) {
            logWarn("UnifiedSuperRuntime", "Failed to push Super snapshot", error)
        }
    }

    private suspend fun refreshSuperHostFromRelay() {
        val account = relayAccounts.read() ?: return
        val token = relayAccounts.token() ?: return
        runCatching { superHostApi.fetchSuperHost(account, token) }
            .onSuccess { info -> relayLive.updateSuperHostFromHttp(info, reason = "refresh") }
    }

    private fun buildSelfCallerContext(): SuperCallerContext? {
        val account = relayLive.currentAccount() ?: return null
        return SuperCallerContext(
            deviceId = account.deviceId,
            deviceName = account.deviceName.ifBlank { localDeviceNameProvider() },
            platform = localPlatform,
        )
    }

    private fun loadPersistedHostState() {
        if (!stateMetaFile.isFile) return
        runCatching {
            val obj = JSON.parseToJsonElement(stateMetaFile.readText(Charsets.UTF_8)).jsonObject
            appliedAccountId = (obj["accountId"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            appliedEpoch = (obj["appliedEpoch"] as? JsonPrimitive)?.longOrNull ?: 0L
            appliedSnapshotRevision = (obj["appliedSnapshotRevision"] as? JsonPrimitive)?.longOrNull ?: 0L
        }
    }

    private fun persistHostState() {
        runCatching {
            superDir.mkdirs()
            val payload = buildJsonObject {
                put("accountId", appliedAccountId)
                put("appliedEpoch", appliedEpoch)
                put("appliedSnapshotRevision", appliedSnapshotRevision)
            }
            val tmp = File(superDir, "super_host_state.json.tmp")
            tmp.writeText(payload.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(stateMetaFile)) {
                stateMetaFile.writeText(payload.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun computeMeshUpgradeNames(liveState: RelayLiveState, relayCaps: List<String>): String? {
        if (liveState != RelayLiveState.Online || CAPABILITY_MESH_V2 !in relayCaps) return null
        val outdated = relayLive.devices.value
            .filter { it.online && CAPABILITY_REMOTE_BOT in it.capabilities && CAPABILITY_MESH_V2 !in it.capabilities }
        if (outdated.isEmpty()) return null
        return outdated.joinToString(", ") { it.name.ifBlank { it.deviceId } }
    }

    private fun formatMeshUpgradeNotice(names: String): String =
        "以下在线设备版本较旧，建议升级以获得完整多端同步：$names"

    companion object {
        private const val CAPABILITY_REMOTE_BOT = "remote-bot"
        private const val CAPABILITY_SUPER_HOST = "super-host"
        private const val CAPABILITY_MESH_V2 = "mesh-v2"
        private const val IMPORT_RETRY_DELAY_MS = 5_000L
        private const val MAX_IMPORT_RETRY_DELAY_MS = 60_000L
        private const val MAX_IMPORT_RETRIES = 6
        private const val DEFAULT_SNAPSHOT_DEBOUNCE_MS = 2_000L
        private const val HANDOVER_PREPARE_TIMEOUT_MS = 15_000L
        private const val CANCEL_HANDOVER_TIMEOUT_MS = 3_000L
        private const val HANDOVER_FALLBACK_TIMEOUT_MS = 30_000L
        private const val SIGN_OUT_FLUSH_TIMEOUT_MS = 3_000L
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
