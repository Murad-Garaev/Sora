package io.github.sadami3066.sora.data.relay

import io.github.sadami3066.sora.data.AgentDocStore
import io.github.sadami3066.sora.data.BundledSkillNames
import io.github.sadami3066.sora.data.WorkspaceToolPolicyStore
import io.github.sadami3066.sora.remote.RemoteStreamClosed
import io.github.sadami3066.sora.runtime.AgentRuntime
import io.github.sadami3066.sora.runtime.GroupDispatchMode
import io.github.sadami3066.sora.runtime.GroupFeedPage
import io.github.sadami3066.sora.runtime.GroupMessage
import io.github.sadami3066.sora.runtime.GroupReply
import io.github.sadami3066.sora.runtime.GroupWorkingDir
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.ProjectGroup
import io.github.sadami3066.sora.runtime.ProviderDirectory
import io.github.sadami3066.sora.runtime.QuestionCenter
import io.github.sadami3066.sora.runtime.RuntimeWorkspace
import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

enum class RelayLiveState {
    Disabled,
    Connecting,
    Online,
    Offline,
    Unauthorized,
}

sealed interface RemoteHistoryOutcome {
    data class Ok(val history: RemoteHistoryDto) : RemoteHistoryOutcome

    data object RelayUpgradeRequired : RemoteHistoryOutcome

    data object PeerUpgradeRequired : RemoteHistoryOutcome

    data class Failed(val error: RemoteCallError) : RemoteHistoryOutcome
}

class RelayLive(
    private val scope: CoroutineScope,
    private val accounts: RelayStore,
    private val host: AgentRuntime,
    private val appVersion: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    questionCenter: QuestionCenter? = null,
    avatarStorageDir: File? = null,
    providerCatalog: () -> ProviderDirectory? = { null },
    configuredProviderIds: (() -> Set<String>)? = null,
    agentDocStore: () -> AgentDocStore? = { null },
    slashCommands: suspend (String) -> List<RemoteCommandSpec> = { emptyList() },
    private val workspaceToolPolicies: () -> WorkspaceToolPolicyStore? = { null },
    private val installedCapabilities: suspend (String) -> RemoteCapabilitiesInventory = { RemoteCapabilitiesInventory() },
    expandSkillPrompt: suspend (String, String) -> String = { _, text -> text },
    private val onRemoteMemoryChanged: (Long) -> Unit = {},
    private val platform: String = "android",
    private val osTag: String = "",
    private val profileApi: RelayProfileApi = RelayClient(platform = platform, appVersion = appVersion),
    private val groupsApi: RelayGroupsApi = (profileApi as? RelayGroupsApi) ?: RelayClient(platform = platform, appVersion = appVersion),
    timerService: () -> io.github.sadami3066.sora.runtime.TimerService? = { null },
    resolveWorkingDir: suspend (RuntimeWorkspace) -> String = { it.cwd },
    resolveGroupWorkingDir: suspend (String) -> String? = { null },
    onGroupTurnDispatched: suspend (sessionId: String, botId: String, groupId: String, groupMessageId: String, queued: Boolean) -> Unit = { _, _, _, _, _ -> },
    onGroupRemotePrompt: (suspend (botId: String, groupId: String, groupMessageId: String, text: String, images: List<ImagePart>, attempt: Int, mode: GroupDispatchMode) -> GroupPromptRemoteResult)? = null,
    onGroupRemoteStop: (suspend (groupId: String, botId: String?, messageId: String?, cancelQueued: Boolean) -> Unit)? = null,
    onGroupRemoteQueueCancel: (suspend (groupId: String, groupMessageId: String, botId: String, attempt: Int) -> Boolean)? = null,
    onGroupRemoteQueuePromote: (suspend (groupId: String, groupMessageId: String, botId: String, attempt: Int) -> Boolean)? = null,
    deviceFileHandler: DeviceFileSystemHandler? = null,
    artifactFileAccessor: ArtifactFileAccessor = JvmArtifactFileAccessor,
    allowedPresentedRoots: () -> List<String> = { emptyList() },
    onBotDeleted: suspend (botId: String, sessionIds: List<String>) -> Unit = { _, _ -> },
    terminalBackend: RemoteTerminalBackend? = null,
) : GroupRelayGateway {
    private val socket = RelaySocket(scope, io)
    private val mutex = Mutex()
    private val devicesMutex = Mutex()
    private val calls = RemoteCallTracker()
    private val avatarDataCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String?>>()
    private val botCache = java.util.concurrent.ConcurrentHashMap<String, CachedRelayBot>()
    private val server = RemoteAgentServer(
        host = host,
        bots = ::bots,
        send = ::send,
        scope = scope,
        questionCenter = questionCenter,
        onBotsChanged = { refreshBots() },
        onSyncEvent = ::emitSyncEvent,
        avatarStorageDir = avatarStorageDir,
        providerCatalog = providerCatalog,
        configuredProviderIds = configuredProviderIds,
        agentDocStore = agentDocStore,
        slashCommands = slashCommands,
        workspaceToolPolicies = workspaceToolPolicies,
        installedCapabilities = installedCapabilities,
        expandSkillPrompt = expandSkillPrompt,
        timerService = timerService,
        resolveWorkingDir = resolveWorkingDir,
        resolveGroupWorkingDir = resolveGroupWorkingDir,
        onGroupTurnDispatched = onGroupTurnDispatched,
        onGroupRemotePrompt = onGroupRemotePrompt,
        onGroupRemoteStop = onGroupRemoteStop,
        onGroupRemoteQueueCancel = onGroupRemoteQueueCancel,
        onGroupRemoteQueuePromote = onGroupRemoteQueuePromote,
        allowRemote = { _allowRemote.value },
        deviceFileHandler = deviceFileHandler,
        artifactFileAccessor = artifactFileAccessor,
        allowedPresentedRoots = allowedPresentedRoots,
        onBotDeleted = onBotDeleted,
    )

    private val serverHasDeviceFs: Boolean = deviceFileHandler != null
    private val terminalHandler: RemoteTerminalHandler? = terminalBackend?.let {
        RemoteTerminalHandler(backend = it, send = ::send, scope = scope, io = io)
    }
    private val serverHasRemoteTerminal: Boolean = terminalHandler != null

    private val _state = MutableStateFlow(RelayLiveState.Disabled)
    val state: StateFlow<RelayLiveState> = _state.asStateFlow()

    private val _devices = MutableStateFlow<List<RelayDevice>>(emptyList())
    val devices: StateFlow<List<RelayDevice>> = _devices.asStateFlow()

    private val _relayCapabilities = MutableStateFlow<List<String>>(emptyList())
    val relayCapabilities: StateFlow<List<String>> = _relayCapabilities.asStateFlow()

    private val _superHost = MutableStateFlow<RelaySuperHostInfo?>(null)
    val superHost: StateFlow<RelaySuperHostInfo?> = _superHost.asStateFlow()

    private val _superHostEvents = MutableSharedFlow<RelaySuperHostChangedEvent>(extraBufferCapacity = 32)
    val superHostEvents: SharedFlow<RelaySuperHostChangedEvent> = _superHostEvents.asSharedFlow()

    private val _userProfile = MutableStateFlow<RelayUserProfile?>(null)
    val userProfile: StateFlow<RelayUserProfile?> = _userProfile.asStateFlow()

    private val _groups = MutableStateFlow<List<ProjectGroup>>(emptyList())
    override val relayGroups: StateFlow<List<ProjectGroup>> = _groups.asStateFlow()

    private val _groupPushEvents = MutableSharedFlow<GroupRelayPushEvent>(extraBufferCapacity = SYNC_EVENT_BUFFER)
    override val relayGroupPushEvents: SharedFlow<GroupRelayPushEvent> = _groupPushEvents.asSharedFlow()

    private val _removedDevices = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val removedDevices: SharedFlow<String> = _removedDevices.asSharedFlow()

    private val _signedOutEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    val signedOutEvents: SharedFlow<Unit> = _signedOutEvents.asSharedFlow()

    @Volatile
    private var superServer: RemoteSuperServer? = null

    fun attachSuperServer(server: RemoteSuperServer?) {
        superServer = server
        if (started && account != null) {
            scope.launch(io) { reconcile() }
        }
    }

    fun currentAccount(): RelayAccount? = account

    fun readPresentedArtifact(botId: String, artifactId: String): PresentedArtifactSnapshot? =
        server.readPresentedArtifact(botId, artifactId)

    fun registerPresentedFile(
        botId: String,
        path: String,
        mime: String?,
        name: String?,
        cwd: String? = null,
    ): Pair<String, Long>? = server.registerPresentedFile(botId, path, mime, name, cwd)

    fun sendRawFrame(frame: JsonObject): Boolean = send(frame)

    fun updateSuperHostFromHttp(info: RelaySuperHostInfo?, reason: String = "switch") {
        val prev = _superHost.value
        _superHost.value = info
        if (prev != info) {
            _superHostEvents.tryEmit(RelaySuperHostChangedEvent(info, reason))
        }
    }

    internal suspend fun simulateRelayFrameForTesting(frame: RelayServerFrame) {
        if (frame is RelayServerFrame.HelloOk) {
            started = true
            pendingOnline = true
        }
        onFrame(frame)
    }

    internal suspend fun simulateRelayFrameForTesting(
        account: RelayAccount,
        frame: RelayServerFrame,
        allowRemote: Boolean = true,
    ) {
        this.account = account
        _allowRemote.value = allowRemote
        if (frame is RelayServerFrame.HelloOk) {
            started = true
            pendingOnline = true
        }
        onFrame(frame)
    }

    val remoteBots: StateFlow<List<RemoteBot>> = combine(_devices, _state) { devices, state ->
        val linked = state == RelayLiveState.Online
        devices.flatMap { device ->
            device.bots.map { bot ->
                RemoteBot(
                    deviceId = device.deviceId,
                    deviceName = device.name,
                    botId = bot.id,
                    botName = bot.name,
                    online = linked && device.online,
                    avatar = bot.avatar,
                    capabilities = device.capabilities,
                    intro = bot.intro,
                    botCapabilities = bot.capabilities,
                    platform = device.platform,
                    busy = bot.busy,
                    lastMessagePreview = bot.lastMessagePreview,
                    lastMessageAt = bot.lastMessageAt,
                    customCwd = bot.customCwd,
                    enabledInSuper = bot.enabledInSuper,
                )
            }
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _allowRemote = MutableStateFlow(false)
    val allowRemote: StateFlow<Boolean> = _allowRemote.asStateFlow()

    private val _remoteEvents = MutableSharedFlow<RemoteEvent>(extraBufferCapacity = REMOTE_EVENT_BUFFER)
    val remoteEvents: SharedFlow<RemoteEvent> = _remoteEvents.asSharedFlow()

    private val _streamClosures = MutableSharedFlow<RemoteStreamClosed>(extraBufferCapacity = REMOTE_EVENT_BUFFER)
    val streamClosures: SharedFlow<RemoteStreamClosed> = _streamClosures.asSharedFlow()

    private val _syncEvents = MutableSharedFlow<RelaySyncEvent>(extraBufferCapacity = SYNC_EVENT_BUFFER)
    val syncEvents: SharedFlow<RelaySyncEvent> = _syncEvents.asSharedFlow()

    private val _lastCallError = MutableStateFlow<RemoteCallError?>(null)
    val lastCallError: StateFlow<RemoteCallError?> = _lastCallError.asStateFlow()

    @Volatile
    private var started = false

    @Volatile
    private var pendingOnline = false

    @Volatile
    private var helloApplied = false

    private val runEpoch = AtomicLong(0L)

    @Volatile
    private var account: RelayAccount? = null

    private var collectorJob: Job? = null

    fun start() {
        synchronized(this) {
            if (started) return
            started = true
            runEpoch.incrementAndGet()
            pendingOnline = false
            helloApplied = false
            collectorJob?.cancel()
            val parent = SupervisorJob(scope.coroutineContext[Job])
            collectorJob = parent
            val collectorScope = CoroutineScope(scope.coroutineContext + parent)
            launchCollectors(collectorScope)
        }
    }

    private fun launchCollectors(collectorScope: CoroutineScope) {
        collectorScope.launch {
            var hydrated = false
            var hydratedAccountId: String? = null
            accounts.account.collect { value ->
                val previous = account
                account = value
                if (value != null && (!hydrated || hydratedAccountId != value.accountId)) {
                    hydrated = true
                    hydratedAccountId = value.accountId
                    val cached = runCatching { accounts.readDevices() }.getOrDefault(emptyList())
                    if (cached.isNotEmpty()) {
                        devicesMutex.withLock {
                            if (_devices.value.isEmpty() && started && account?.accountId == value.accountId) {
                                _devices.value = cached
                            }
                        }
                    }
                } else if (value == null && previous != null) {
                    hydrated = false
                    hydratedAccountId = null
                    _userProfile.value = null
                    _groups.value = emptyList()
                    _superHost.value = null
                    devicesMutex.withLock {
                        _devices.value = emptyList()
                    }
                    _signedOutEvents.tryEmit(Unit)
                }
                reconcile()
            }
        }
        collectorScope.launch { accounts.allowRemote.collect { value -> _allowRemote.value = value; reconcile() } }
        collectorScope.launch { socket.state.collect { value -> onSocketState(value) } }
        collectorScope.launch { socket.frames.collect { frame -> onFrame(frame) } }
        collectorScope.launch {
            var previous: Map<String, io.github.sadami3066.sora.runtime.BotMessagePreview> = emptyMap()
            var seeded = false
            host.botPreviews.collect { current ->
                if (!seeded) {
                    seeded = true
                    previous = current
                    return@collect
                }
                for ((botId, preview) in current) {
                    if (previous[botId] != preview) {
                        emitSyncEvent(
                            RelaySyncEvent(
                                kind = "bot_activity",
                                botId = botId,
                                lastMessagePreview = preview.text,
                                lastMessageAt = preview.timestamp,
                                ts = preview.timestamp,
                            ),
                        )
                    }
                }
                val clearedAny = previous.keys.any { it !in current }
                previous = current
                if (clearedAny) {
                    refreshBots()
                }
            }
        }
    }

    fun stop() {
        synchronized(this) {
            started = false
            runEpoch.incrementAndGet()
            pendingOnline = false
            helloApplied = false
            collectorJob?.cancel()
            collectorJob = null
        }
        socket.stop()
        server.reset()
        superServer?.reset()
        terminalHandler?.reset()
        botCache.clear()
        avatarDataCache.clear()
        calls.failAll(RemoteCallError(RemoteCallCodes.DISCONNECTED, "relay stopped"))
        _streamClosures.tryEmit(RemoteStreamClosed.TransportDisconnected)
        _relayCapabilities.value = emptyList()
        _devices.value = emptyList()
        _superHost.value = null
        _userProfile.value = null
        _groups.value = emptyList()
        _state.value = RelayLiveState.Disabled
    }

    override fun isRelayGroupsOnline(): Boolean =
        started && _state.value == RelayLiveState.Online && "groups-v1" in _relayCapabilities.value

    private suspend fun relayAuth(): Pair<RelayAccount, String>? {
        val current = account ?: accounts.read() ?: return null
        val tok = accounts.token() ?: return null
        return current to tok
    }

    override suspend fun fetchGroupsRemote(): List<ProjectGroup>? {
        val (acc, tok) = relayAuth() ?: return null
        val list = groupsApi.listGroups(acc, tok)
        _groups.value = list
        return list
    }

    override suspend fun createGroupRemote(
        id: String?,
        name: String,
        projectBrief: String,
        workingDir: GroupWorkingDir?,
        memberBotRefs: List<String>,
        enabledInSuper: Boolean,
    ): RelayGroupMutationResult? {
        val (acc, tok) = relayAuth() ?: return null
        val res = groupsApi.createGroup(acc, tok, id, name, projectBrief, workingDir, memberBotRefs, enabledInSuper)
        res.groups?.let { _groups.value = it }
        return res
    }

    override suspend fun updateGroupRemote(
        groupId: String,
        name: String?,
        projectBrief: String?,
        workingDir: GroupWorkingDir?,
        clearWorkingDir: Boolean,
        enabledInSuper: Boolean?,
    ): RelayGroupMutationResult? {
        val (acc, tok) = relayAuth() ?: return null
        val res = groupsApi.updateGroup(acc, tok, groupId, name, projectBrief, workingDir, clearWorkingDir, enabledInSuper)
        res.groups?.let { _groups.value = it }
        return res
    }

    override suspend fun deleteGroupRemote(groupId: String): List<ProjectGroup>? {
        val (acc, tok) = relayAuth() ?: return null
        val groups = groupsApi.deleteGroup(acc, tok, groupId)
        _groups.value = groups
        return groups
    }

    override suspend fun inviteGroupMembersRemote(groupId: String, botRefs: List<String>): RelayGroupMutationResult? {
        val (acc, tok) = relayAuth() ?: return null
        val res = groupsApi.inviteGroupMembers(acc, tok, groupId, botRefs)
        res.groups?.let { _groups.value = it }
        return res
    }

    override suspend fun kickGroupMemberRemote(groupId: String, botRef: String): RelayGroupMutationResult? {
        val (acc, tok) = relayAuth() ?: return null
        val res = groupsApi.kickGroupMember(acc, tok, groupId, botRef)
        res.groups?.let { _groups.value = it }
        return res
    }

    override suspend fun listGroupMessagesRemote(groupId: String, limit: Int, beforeSeq: Long?): GroupFeedPage? {
        val (acc, tok) = relayAuth() ?: return null
        return groupsApi.listGroupMessages(acc, tok, groupId, limit, beforeSeq)
    }

    override suspend fun createGroupMessageRemote(groupId: String, message: GroupMessage): GroupMessage? {
        val (acc, tok) = relayAuth() ?: return null
        return groupsApi.createGroupMessage(acc, tok, groupId, message)
    }

    override suspend fun upsertGroupReplyRemote(reply: GroupReply): GroupReply? {
        val (acc, tok) = relayAuth() ?: return null
        return groupsApi.upsertGroupReply(acc, tok, reply)
    }

    fun reconnectNow(forceCycle: Boolean = false) {
        if (!started || account == null) return
        socket.reconnectNow(forceCycle = forceCycle)
    }

    suspend fun updateUserProfile(
        nickname: String? = null,
        avatarDataUrl: String? = null,
        clearAvatar: Boolean = false,
        updatedAt: Long = System.currentTimeMillis(),
    ): Result<RelayUserProfile> {
        val currentAccount = account ?: return Result.failure(IllegalStateException("Relay is not paired"))
        val token = accounts.token() ?: return Result.failure(IllegalStateException("Missing relay token"))
        val normalizedAvatar = when {
            clearAvatar -> null
            avatarDataUrl != null -> AvatarCodec.normalizeToDataUrl(avatarDataUrl)
                ?: return Result.failure(IllegalArgumentException("Invalid avatar image"))
            else -> null
        }
        return runCatching {
            val saved = profileApi.updateUserProfile(
                account = currentAccount,
                token = token,
                nickname = nickname,
                avatarDataUrl = normalizedAvatar,
                clearAvatar = clearAvatar,
                updatedAt = updatedAt,
            )
            _userProfile.value = saved
            saved
        }
    }

    fun isRemoteControlledSession(sessionId: String): Boolean = server.isRemoteControlledSession(sessionId)

    fun refreshBots() {
        botCache.clear()
        if (!started || account == null) return
        scope.launch { reconcile() }
    }

    suspend fun pruneRemoteBot(deviceId: String, botId: String) {
        val cleanBot = botId.trim().takeIf { it.isNotEmpty() } ?: return
        mutateDevice(deviceId) { dev ->
            val filteredBots = dev.bots.filterNot { it.id == cleanBot }
            if (filteredBots.size != dev.bots.size) dev.copy(bots = filteredBots) else dev
        }
    }

    suspend fun clearRemoteBotPreview(deviceId: String, botId: String) {
        val cleanBot = botId.trim().takeIf { it.isNotEmpty() } ?: return
        mutateDevice(deviceId) { dev ->
            var botChanged = false
            val nextBots = dev.bots.map { bot ->
                if (bot.id == cleanBot && (bot.lastMessagePreview != null || bot.lastMessageAt != null)) {
                    botChanged = true
                    bot.copy(lastMessagePreview = null, lastMessageAt = null)
                } else {
                    bot
                }
            }
            if (botChanged) dev.copy(bots = nextBots) else dev
        }
    }

    private suspend fun mutateDevice(deviceId: String, transform: (RelayDevice) -> RelayDevice) {
        val cleanDevice = deviceId.trim().takeIf { it.isNotEmpty() } ?: return
        val changed = devicesMutex.withLock {
            var updatedAny = false
            val next = _devices.value.map { dev ->
                if (dev.deviceId != cleanDevice) {
                    dev
                } else {
                    val updated = transform(dev)
                    if (updated !== dev) updatedAny = true
                    updated
                }
            }
            if (updatedAny) {
                _devices.value = next
            }
            updatedAny
        }
        if (changed) {
            persistDevicesAsync()
        }
    }

    suspend fun removeDevice(deviceId: String) {
        val removed = devicesMutex.withLock {
            val updated = _devices.value.filterNot { it.deviceId == deviceId }
            if (updated.size == _devices.value.size) return@withLock false
            _devices.value = updated
            runCatching { accounts.saveDevices(updated) }
            true
        }
        if (removed) {
            server.onPeerOffline(deviceId)
            superServer?.onPeerOffline(deviceId)
            _streamClosures.tryEmit(RemoteStreamClosed.PeerOffline(deviceId))
            _removedDevices.tryEmit(deviceId)
        }
    }

    suspend fun updateDeviceName(deviceId: String, name: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        devicesMutex.withLock {
            val current = _devices.value
            var changed = false
            val updated = current.map { device ->
                if (device.deviceId == deviceId && device.name != cleanName) {
                    changed = true
                    device.copy(name = cleanName)
                } else {
                    device
                }
            }
            if (changed) {
                _devices.value = updated
                runCatching { accounts.saveDevices(updated) }
            }
        }
    }

    fun setAllowRemote(enabled: Boolean) {
        scope.launch { accounts.setAllowRemote(enabled) }
    }

    fun sendRoute(to: String, method: String, params: JsonObject): Boolean =
        send(RelayFrames.route(routeId(), to, method, params))

    fun supportsCapability(deviceId: String, capability: String): Boolean {
        if (!_relayCapabilities.value.contains(capability)) return false
        val peer = _devices.value.firstOrNull { it.deviceId == deviceId }
        if (capability !in LEGACY_CAPABILITIES) {
            return peer != null && peer.capabilities.contains(capability)
        }
        if (peer == null) return true
        return peer.capabilities.isEmpty() || peer.capabilities.contains(capability)
    }

    fun supportsPeerCapability(deviceId: String, capability: String): Boolean {
        if (!_relayCapabilities.value.contains(capability)) return false
        val peer = _devices.value.firstOrNull { it.deviceId == deviceId } ?: return false
        return peer.capabilities.contains(capability)
    }

    fun emitSyncEvent(event: RelaySyncEvent) {
        if (!started || socket.state.value != RelaySocketState.Online) return
        if (!_relayCapabilities.value.contains(CAPABILITY_SYNC_EVENTS)) return
        send(
            RelayFrames.syncEvent(
                kind = event.kind,
                botId = event.botId,
                sessionId = event.sessionId,
                busy = event.busy,
                pendingApprovals = event.pendingApprovals,
                provider = event.provider,
                modelId = event.modelId,
                thinkingLevel = event.thinkingLevel,
                lastMessagePreview = event.lastMessagePreview,
                lastMessageAt = event.lastMessageAt,
                ts = event.ts,
            ),
        )
    }

    suspend fun getRemoteHistory(
        deviceId: String,
        botId: String,
        sessionId: String? = null,
    ): RemoteHistoryOutcome {
        when (val check = checkSessionBrowseSupport(deviceId)) {
            SessionBrowseCheck.Ok -> Unit
            SessionBrowseCheck.RelayUpgrade -> return RemoteHistoryOutcome.RelayUpgradeRequired
            SessionBrowseCheck.PeerUpgrade -> return RemoteHistoryOutcome.PeerUpgradeRequired
            is SessionBrowseCheck.Failed -> return RemoteHistoryOutcome.Failed(check.error)
        }
        val params = buildJsonObject {
            put("botId", botId)
            sessionId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("sessionId", it) }
        }
        return when (val outcome = callWithOutcome(deviceId, BOT_HISTORY, params)) {
            is RemoteCallOutcome.Ok -> {
                val parsed = RelayFrames.parseRemoteHistory(outcome.result)
                if (parsed != null) {
                    RemoteHistoryOutcome.Ok(parsed)
                } else {
                    RemoteHistoryOutcome.Failed(RemoteCallError("bad_response", "invalid session history response"))
                }
            }

            is RemoteCallOutcome.Failed -> {
                if (isUnsupportedMethodError(outcome.error)) {
                    RemoteHistoryOutcome.PeerUpgradeRequired
                } else {
                    RemoteHistoryOutcome.Failed(outcome.error)
                }
            }
        }
    }

    suspend fun call(
        to: String,
        method: String,
        params: JsonObject,
        timeoutMillis: Long = CALL_TIMEOUT_MILLIS,
        onRouteId: (String) -> Unit = {},
    ): JsonObject? {
        return when (val outcome = callWithOutcome(to, method, params, timeoutMillis, onRouteId)) {
            is RemoteCallOutcome.Ok -> {
                _lastCallError.value = null
                outcome.result
            }

            is RemoteCallOutcome.Failed -> {
                _lastCallError.value = outcome.error
                null
            }
        }
    }

    suspend fun callWithOutcome(
        to: String,
        method: String,
        params: JsonObject,
        timeoutMillis: Long = CALL_TIMEOUT_MILLIS,
        onRouteId: (String) -> Unit = {},
    ): RemoteCallOutcome {
        val hasIdempotencyKey = (params["clientRequestId"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
        val first = executeCallOnce(to, method, params, timeoutMillis, onRouteId)
        if (!hasIdempotencyKey || first !is RemoteCallOutcome.Failed) {
            return first
        }
        val retryableCode = first.error.code == RemoteCallCodes.NOT_CONNECTED ||
            first.error.code == RemoteCallCodes.DISCONNECTED
        if (!retryableCode || !started || account == null) {
            return first
        }
        val reconnected = withTimeoutOrNull(IDEMPOTENT_RECONNECT_WAIT_MILLIS) {
            _state.first { state ->
                state == RelayLiveState.Online ||
                    !started ||
                    state == RelayLiveState.Unauthorized ||
                    state == RelayLiveState.Disabled
            }
        }
        if (reconnected != RelayLiveState.Online) {
            return first
        }
        return executeCallOnce(to, method, params, timeoutMillis, onRouteId)
    }

    private suspend fun executeCallOnce(
        to: String,
        method: String,
        params: JsonObject,
        timeoutMillis: Long,
        onRouteId: (String) -> Unit,
    ): RemoteCallOutcome {
        if (socket.state.value != RelaySocketState.Online || !helloApplied) {
            val error = RemoteCallError(RemoteCallCodes.NOT_CONNECTED, "relay is not connected")
            _lastCallError.value = error
            return RemoteCallOutcome.Failed(error)
        }
        val id = routeId()
        onRouteId(id)
        val pending = calls.open(id)
        if (!send(RelayFrames.route(id, to, method, params))) {
            calls.settle(
                id,
                RemoteCallOutcome.Failed(RemoteCallError(RemoteCallCodes.NOT_CONNECTED, "relay is not connected")),
            )
        }
        val completed = try {
            withTimeoutOrNull(timeoutMillis) { pending.await() }
        } catch (cancelled: CancellationException) {
            calls.settle(id, RemoteCallOutcome.Failed(RemoteCallError(RemoteCallCodes.DISCONNECTED, "call cancelled")))
            throw cancelled
        }
        val outcome = completed
            ?: RemoteCallOutcome.Failed(RemoteCallError(RemoteCallCodes.TIMEOUT, "the device did not answer"))
        calls.settle(id, outcome)
        when (outcome) {
            is RemoteCallOutcome.Ok -> _lastCallError.value = null
            is RemoteCallOutcome.Failed -> _lastCallError.value = outcome.error
        }
        return outcome
    }

    private fun checkSessionBrowseSupport(deviceId: String): SessionBrowseCheck {
        if (socket.state.value != RelaySocketState.Online) {
            return SessionBrowseCheck.Failed(RemoteCallError(RemoteCallCodes.NOT_CONNECTED, "relay is not connected"))
        }
        val peer = _devices.value.firstOrNull { it.deviceId == deviceId }
        if (peer != null && !peer.online) {
            return SessionBrowseCheck.Failed(RemoteCallError(RemoteCallCodes.NOT_CONNECTED, "device is offline"))
        }
        return SessionBrowseCheck.Ok
    }

    private fun isUnsupportedMethodError(error: RemoteCallError): Boolean =
        error.code == "bad_request" && error.message.contains("unknown method", ignoreCase = true)

    private sealed interface SessionBrowseCheck {
        data object Ok : SessionBrowseCheck
        data object RelayUpgrade : SessionBrowseCheck
        data object PeerUpgrade : SessionBrowseCheck
        data class Failed(val error: RemoteCallError) : SessionBrowseCheck
    }

    private fun mergePresenceLocked(frame: RelayServerFrame.Presence, existing: List<RelayDevice>): List<RelayDevice> {
        val previous = existing.firstOrNull { it.deviceId == frame.deviceId }
        val merged = RelayDevice(
            deviceId = frame.deviceId,
            name = frame.name?.takeIf { it.isNotBlank() } ?: previous?.name ?: frame.deviceId,
            platform = frame.platform.ifEmpty { previous?.platform.orEmpty() },
            online = frame.online,
            lastSeen = if (frame.lastSeen > 0L) frame.lastSeen else (previous?.lastSeen ?: 0L),
            bots = if (frame.online) frame.bots ?: previous?.bots.orEmpty() else previous?.bots.orEmpty(),
            capabilities = frame.capabilities ?: previous?.capabilities.orEmpty(),
        )
        return existing.filterNot { it.deviceId == frame.deviceId } + merged
    }

    private fun mergeDevices(incoming: List<RelayDevice>, previous: List<RelayDevice>): List<RelayDevice> =
        incoming.map { device ->
            val cached = previous.firstOrNull { it.deviceId == device.deviceId }
            if (cached == null) {
                device
            } else {
                device.copy(
                    name = device.name.takeIf { it != device.deviceId } ?: cached.name,
                    platform = device.platform.ifEmpty { cached.platform },
                    bots = if (device.online) device.bots else cached.bots.ifEmpty { device.bots },
                    capabilities = if (device.capabilities.isNotEmpty()) device.capabilities else cached.capabilities,
                )
            }
        }

    private fun persistDevicesAsync() {
        val expectedEpoch = runEpoch.get()
        val expectedAccountId = account?.accountId ?: return
        scope.launch {
            devicesMutex.withLock {
                if (!started || runEpoch.get() != expectedEpoch || account?.accountId != expectedAccountId) {
                    return@withLock
                }
                runCatching { accounts.saveDevices(_devices.value) }
            }
        }
    }

    private data class CachedRelayBot(
        val cwd: String,
        val name: String,
        val avatarPath: String?,
        val intro: String?,
        val enabledInSuper: Boolean,
        val customCwd: String?,
        val capabilities: RelayBotCapabilities?,
        val encodedAvatar: String?,
    )

    private suspend fun bots(): List<RelayBot> = runCatching {
        val policyStore = workspaceToolPolicies()
        val busyIds = host.busySessionIds.value
        val localWorkspaces = host.workspaces().filter { workspace -> workspace.remote == null }
        val activeIds = localWorkspaces.mapTo(HashSet()) { it.id }
        botCache.keys.retainAll(activeIds)
        localWorkspaces.map { workspace ->
            val cached = botCache[workspace.id]
            val cacheHit = cached != null &&
                cached.cwd == workspace.cwd &&
                cached.name == workspace.name &&
                cached.avatarPath == workspace.avatar &&
                cached.intro == workspace.intro &&
                cached.enabledInSuper == workspace.enabledInSuper &&
                cached.customCwd == workspace.customCwd &&
                (cached.capabilities != null || policyStore == null)
            val resolved = if (cacheHit) {
                cached!!
            } else {
                val summary = if (policyStore != null) {
                    buildBotCapabilities(workspace, policyStore)
                } else {
                    null
                }
                val encodedAvatar = encodeBotAvatar(workspace.avatar)
                CachedRelayBot(
                    cwd = workspace.cwd,
                    name = workspace.name,
                    avatarPath = workspace.avatar,
                    intro = workspace.intro,
                    enabledInSuper = workspace.enabledInSuper,
                    customCwd = workspace.customCwd,
                    capabilities = summary,
                    encodedAvatar = encodedAvatar,
                ).also { botCache[workspace.id] = it }
            }
            val activeSid = host.botSessionId(workspace.id)
            RelayBot(
                id = workspace.id,
                name = workspace.name,
                avatar = resolved.encodedAvatar,
                intro = workspace.intro?.trim()?.take(RelayFrames.MAX_BOT_INTRO_LENGTH).orEmpty(),
                enabledInSuper = workspace.enabledInSuper,
                busy = activeSid != null && activeSid in busyIds,
                lastMessagePreview = workspace.lastMessagePreview,
                lastMessageAt = workspace.lastMessageAt,
                capabilities = resolved.capabilities,
                customCwd = workspace.customCwd,
            )
        }
    }.getOrDefault(emptyList())

    private suspend fun buildBotCapabilities(
        workspace: io.github.sadami3066.sora.runtime.RuntimeWorkspace,
        policyStore: WorkspaceToolPolicyStore,
    ): RelayBotCapabilities {
        val inventory = runCatching { installedCapabilities(workspace.cwd) }.getOrDefault(RemoteCapabilitiesInventory())
        val stored = policyStore.policyForCwd(workspace.cwd)
        val policy = if (workspace.isHome) stored.copy(allCapabilities = true) else stored
        val enabledSkills = policy.enabledSkills(inventory.skills.toSet())
            .filterNot { skill ->
                (skill == BundledSkillNames.SCREEN_OPS_SKILL && (!policy.screenTools || !inventory.screenToolsReady)) ||
                    (skill == BundledSkillNames.MINIAPP_SKILL && !policy.miniappTools)
            }
            .sorted()
        val installedPluginIds = inventory.plugins.mapTo(mutableSetOf()) { it.id }
        val enabledPluginIds = policy.enabledPlugins(installedPluginIds)
        val enabledPlugins = inventory.plugins
            .filter { it.id in enabledPluginIds }
            .map { it.name.ifBlank { it.id } }
            .sorted()
        val enabledMcp = policy.enabledMcpServers(inventory.mcpServers.toSet()).sorted()
        return RelayBotCapabilities(
            skills = enabledSkills,
            plugins = enabledPlugins,
            mcpServers = enabledMcp,
            screenTools = inventory.screenToolsSupported && policy.screenTools && inventory.screenToolsReady,
            miniappTools = inventory.miniappToolsSupported && policy.miniappTools,
            browserTools = inventory.browserToolsSupported && inventory.browserToolsReady &&
                policy.effectiveBrowserTools(defaultEnabled = true),
            memoryScope = policy.effectiveMemoryScope().wire,
            memoryDispatch = policy.effectiveMemoryDispatch(isHome = workspace.isHome),
            disabledBaseTools = policy.disabledBaseTools.sorted(),
            systemShell = inventory.systemShell,
        )
    }

    private fun encodeBotAvatar(path: String?): String? {
        val clean = path?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (clean.startsWith("data:", ignoreCase = true)) {
            return AvatarCodec.normalizeToDataUrl(clean)
        }
        val mtime = runCatching { java.io.File(clean).lastModified() }.getOrDefault(0L)
        val cached = avatarDataCache[clean]
        if (cached != null && cached.first == mtime) {
            return cached.second
        }
        val encoded = AvatarCodec.normalizeToDataUrl(clean)
        avatarDataCache[clean] = mtime to encoded
        return encoded
    }

    private fun send(frame: JsonObject): Boolean = socket.send(frame.toString())

    private fun routeId(): String = "pr-${System.currentTimeMillis().toString(36)}-${(0..0xFFFFFF).random().toString(36)}"

    private suspend fun reconcile() {
        val expectedEpoch = runEpoch.get()
        mutex.withLock {
            if (!started || runEpoch.get() != expectedEpoch) return
            val current = account
            val token = accounts.token()
            if (!started || runEpoch.get() != expectedEpoch || current == null || token == null) {
                socket.stop()
                server.reset()
                superServer?.reset()
                _relayCapabilities.value = emptyList()
                _superHost.value = null
                pendingOnline = false
                helloApplied = false
                _state.value = RelayLiveState.Disabled
                return
            }
            if (socket.state.value == RelaySocketState.Online) {
                resendHelloLocked(current)
                return
            }
            socket.start(current, token) {
                helloFrame(current).toString()
            }
        }
    }

    private suspend fun helloFrame(current: RelayAccount): JsonObject {
        val baseCaps = if (_allowRemote.value) {
            RELAY_CAPABILITIES.filter { cap ->
                (cap != "device-fs" || serverHasDeviceFs) &&
                    (cap != "remote-terminal" || serverHasRemoteTerminal)
            }
        } else {
            RELAY_CAPABILITIES_READONLY
        }
        val normalizedOs = osTag.trim().lowercase()
        val caps = if (normalizedOs.isNotEmpty()) {
            baseCaps + "os:$normalizedOs"
        } else {
            baseCaps
        }
        return RelayFrames.hello(
            deviceId = current.deviceId,
            platform = platform,
            appVersion = appVersion,
            bots = if (_allowRemote.value) bots() else emptyList(),
            capabilities = caps,
        )
    }

    private suspend fun resendHelloLocked(current: RelayAccount) {
        socket.send(helloFrame(current).toString())
    }

    private fun onSocketState(value: RelaySocketState) {
        if (value == RelaySocketState.Online) {
            pendingOnline = true
            if (helloApplied && started && account != null) {
                _state.value = RelayLiveState.Online
            }
            return
        }
        pendingOnline = false
        helloApplied = false
        _relayCapabilities.value = emptyList()
        calls.failAll(RemoteCallError(RemoteCallCodes.DISCONNECTED, "relay disconnected"))
        _streamClosures.tryEmit(RemoteStreamClosed.TransportDisconnected)
        if (value == RelaySocketState.Unauthorized || value == RelaySocketState.Stopped) {
            server.reset()
            superServer?.reset()
            terminalHandler?.reset()
        }
        if (value == RelaySocketState.Unauthorized) {
            _superHost.value = null
            _userProfile.value = null
            _groups.value = emptyList()
            _devices.value = emptyList()
            _signedOutEvents.tryEmit(Unit)
        }
        _state.value = when (value) {
            RelaySocketState.Stopped -> if (!started || account == null) {
                RelayLiveState.Disabled
            } else {
                RelayLiveState.Offline
            }

            RelaySocketState.Connecting -> RelayLiveState.Connecting
            RelaySocketState.Online -> RelayLiveState.Online
            RelaySocketState.Offline -> RelayLiveState.Offline
            RelaySocketState.Unauthorized -> RelayLiveState.Unauthorized
        }
    }

    private suspend fun onFrame(frame: RelayServerFrame) {
        when (frame) {
            is RelayServerFrame.HelloOk -> {
                val frameEpoch = runEpoch.get()
                val currentAccount = account ?: return
                if (!started) return
                _relayCapabilities.value = frame.capabilities
                _superHost.value = frame.superHost
                _userProfile.value = frame.profile
                frame.groups?.let { synced ->
                    _groups.value = synced
                }
                val self = currentAccount.deviceId
                val selfDevice = frame.devices.firstOrNull { it.deviceId == self }
                if (selfDevice != null && selfDevice.name.isNotBlank() && selfDevice.name != currentAccount.deviceName) {
                    scope.launch(io) {
                        if (!started || runEpoch.get() != frameEpoch || account != currentAccount) return@launch
                        val stored = runCatching { accounts.read() }.getOrNull()
                        val token = accounts.token()
                        if (stored?.deviceId == currentAccount.deviceId && !token.isNullOrBlank()) {
                            runCatching { accounts.save(currentAccount.copy(deviceName = selfDevice.name), token) }
                        }
                    }
                }
                devicesMutex.withLock {
                    if (!started || runEpoch.get() != frameEpoch || account != currentAccount) return
                    val updated = mergeDevices(
                        incoming = frame.devices.filter { device -> device.deviceId != self },
                        previous = _devices.value,
                    )
                    _devices.value = updated
                    persistDevicesAsync()
                }
                if (!started || runEpoch.get() != frameEpoch || account != currentAccount) return
                helloApplied = true
                if (pendingOnline || socket.state.value == RelaySocketState.Online) {
                    _state.value = RelayLiveState.Online
                }
                if ("groups-v1" in frame.capabilities) {
                    val ev = GroupRelayPushEvent.RelayOnline(frame.groups)
                    if (!_groupPushEvents.tryEmit(ev)) {
                        scope.launch { _groupPushEvents.emit(ev) }
                    }
                }
                onRemoteMemoryChanged(frame.memoryVersion)
            }

            is RelayServerFrame.Presence -> {
                val frameEpoch = runEpoch.get()
                val currentAccount = account
                val self = currentAccount?.deviceId
                if (frame.deviceId == self) {
                    val newName = frame.name?.takeIf { it.isNotBlank() }
                    if (currentAccount != null && newName != null && newName != currentAccount.deviceName) {
                        scope.launch(io) {
                            if (!started || runEpoch.get() != frameEpoch || account != currentAccount) return@launch
                            val stored = runCatching { accounts.read() }.getOrNull()
                            val token = accounts.token()
                            if (stored?.deviceId == currentAccount.deviceId && !token.isNullOrBlank()) {
                                runCatching { accounts.save(currentAccount.copy(deviceName = newName), token) }
                            }
                        }
                    }
                    return
                }
                var transitionedOnline = false
                devicesMutex.withLock {
                    val existing = _devices.value
                    val previousOnline = existing.firstOrNull { it.deviceId == frame.deviceId }?.online == true
                    transitionedOnline = frame.online && (frame.reconnected || !previousOnline)
                    val updated = mergePresenceLocked(frame, existing)
                    if (updated !== existing) {
                        _devices.value = updated
                        persistDevicesAsync()
                    }
                }
                if (!frame.online) {
                    server.onPeerOffline(frame.deviceId)
                    superServer?.onPeerOffline(frame.deviceId)
                    terminalHandler?.onPeerOffline(frame.deviceId)
                    _streamClosures.tryEmit(RemoteStreamClosed.PeerOffline(frame.deviceId))
                } else if (transitionedOnline) {
                    _streamClosures.tryEmit(RemoteStreamClosed.PeerReconnected(frame.deviceId))
                }
            }

            is RelayServerFrame.DeviceRemoved -> {
                val removedId = frame.deviceId
                if (removedId == account?.deviceId) {
                    onSocketState(RelaySocketState.Unauthorized)
                    return
                }
                devicesMutex.withLock {
                    val existing = _devices.value
                    val updated = existing.filterNot { it.deviceId == removedId }
                    if (updated.size != existing.size) {
                        _devices.value = updated
                        persistDevicesAsync()
                    }
                }
                server.onPeerOffline(removedId)
                superServer?.onPeerOffline(removedId)
                terminalHandler?.onPeerOffline(removedId)
                _streamClosures.tryEmit(RemoteStreamClosed.PeerOffline(removedId))
                _removedDevices.tryEmit(removedId)
            }

            is RelayServerFrame.MemoryChanged -> onRemoteMemoryChanged(frame.version)
            is RelayServerFrame.SuperHostChanged -> {
                _superHost.value = frame.superHost
                if (!_superHostEvents.tryEmit(RelaySuperHostChangedEvent(frame.superHost, frame.reason))) {
                    scope.launch { _superHostEvents.emit(RelaySuperHostChangedEvent(frame.superHost, frame.reason)) }
                }
            }
            is RelayServerFrame.ProfileChanged -> {
                _userProfile.value = frame.profile
            }
            is RelayServerFrame.GroupsChanged -> {
                _groups.value = frame.groups
                if (!_groupPushEvents.tryEmit(GroupRelayPushEvent.GroupsSynced(frame.groups))) {
                    scope.launch { _groupPushEvents.emit(GroupRelayPushEvent.GroupsSynced(frame.groups)) }
                }
            }
            is RelayServerFrame.GroupMessageChanged -> {
                val ev = GroupRelayPushEvent.MessageChanged(frame.groupId, frame.message)
                if (!_groupPushEvents.tryEmit(ev)) {
                    scope.launch { _groupPushEvents.emit(ev) }
                }
            }
            is RelayServerFrame.GroupReplyChanged -> {
                val ev = GroupRelayPushEvent.ReplyChanged(frame.groupId, frame.messageId, frame.reply)
                if (!_groupPushEvents.tryEmit(ev)) {
                    scope.launch { _groupPushEvents.emit(ev) }
                }
            }
            is RelayServerFrame.SyncEvent -> {
                if (frame.busy != null || frame.lastMessagePreview != null || frame.lastMessageAt != null) {
                    val incomingBusy = frame.busy
                    val incomingPreview = frame.lastMessagePreview
                    val incomingTs = frame.lastMessageAt
                    devicesMutex.withLock {
                        val updated = _devices.value.map { device ->
                            if (device.deviceId != frame.deviceId) {
                                device
                            } else {
                                device.copy(
                                    bots = device.bots.map { bot ->
                                        if (bot.id != frame.botId) {
                                            bot
                                        } else {
                                            bot.copy(
                                                busy = incomingBusy ?: bot.busy,
                                                lastMessagePreview = incomingPreview ?: bot.lastMessagePreview,
                                                lastMessageAt = incomingTs ?: bot.lastMessageAt,
                                            )
                                        }
                                    },
                                )
                            }
                        }
                        _devices.value = updated
                    }
                }
                val syncEvent = frame.toEvent()
                if (!_syncEvents.tryEmit(syncEvent)) {
                    scope.launch { _syncEvents.emit(syncEvent) }
                }
            }
            is RelayServerFrame.Route -> if (!_allowRemote.value) {
                val code = if (frame.method.startsWith("super.") ||
                    frame.method.startsWith("file.") ||
                    frame.method.startsWith("fs.") ||
                    frame.method.startsWith("group.") ||
                    frame.method == "bot.dispatch" ||
                    frame.method == "bot.archive_reset" ||
                    frame.method == "bot.archives" ||
                    frame.method == "bot.archive_history" ||
                    frame.method == "bot.rewind" ||
                    frame.method == "bot.compact" ||
                    frame.method == "bot.retry" ||
                    frame.method == "bot.create" ||
                    frame.method == "bot.update" ||
                    frame.method == "bot.delete" ||
                    frame.method == "bot.models" ||
                    frame.method == "bot.set_model" ||
                    frame.method == "bot.set_thinking" ||
                    frame.method == "bot.commands" ||
                    frame.method == "bot.instructions.get" ||
                    frame.method == "bot.instructions.set" ||
                    frame.method == "bot.capabilities.get" ||
                    frame.method == "bot.capabilities.set" ||
                    frame.method.startsWith("bot.timers.") ||
                    frame.method.startsWith("terminal.") ||
                    frame.method == "artifact.read_chunk" ||
                    frame.method == "bot.reload"
                ) {
                    "permission_denied"
                } else {
                    "bot_not_found"
                }
                send(RelayFrames.routeError(frame.id, code, "remote use is disabled on this device"))
            } else if (frame.method.startsWith("super.")) {
                val handler = superServer
                if (handler != null) {
                    scope.launch(io) { handler.handle(frame) }
                } else {
                    send(RelayFrames.routeError(frame.id, "not_found", "super host is not available on this device"))
                }
            } else if (frame.method.startsWith("terminal.")) {
                val handler = terminalHandler
                if (handler != null) {
                    scope.launch(io) { handler.handle(frame) }
                } else {
                    send(RelayFrames.routeError(frame.id, "not_found", "remote terminal is not available on this device"))
                }
            } else {
                scope.launch(io) { server.handle(frame) }
            }
            is RelayServerFrame.RouteOk -> calls.settle(frame.id, RemoteCallOutcome.Ok(frame.result))
            is RelayServerFrame.RouteError -> {
                server.onRouteRejected(frame.id)
                superServer?.onRouteRejected(frame.id)
                terminalHandler?.onRouteRejected(frame.id)
                _streamClosures.tryEmit(RemoteStreamClosed.RouteRejected(frame.id, frame.code, frame.message))
                calls.settle(
                    frame.id,
                    RemoteCallOutcome.Failed(RemoteCallError(frame.code, frame.message)),
                )
            }

            is RelayServerFrame.RouteEvent -> {
                val event = RemoteEvent(routeId = frame.id, seq = frame.seq, event = frame.event)
                if (!_remoteEvents.tryEmit(event)) {
                    scope.launch { _remoteEvents.emit(event) }
                }
            }

            else -> Unit
        }
    }

    private companion object {
        private const val CALL_TIMEOUT_MILLIS = 15_000L
        private const val IDEMPOTENT_RECONNECT_WAIT_MILLIS = 20_000L
        private const val REMOTE_EVENT_BUFFER = 2_048
        private const val SYNC_EVENT_BUFFER = 256
        private const val CAPABILITY_SYNC_EVENTS = "sync-events"
        private val LEGACY_CAPABILITIES = setOf("remote-bot", "bot-images", "bot-approval")
        private const val BOT_HISTORY = "bot.history"
    }
}
