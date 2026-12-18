package io.github.sadami3066.sora.ui.timers

import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.data.relay.RelayDevice
import io.github.sadami3066.sora.data.relay.RemoteBot
import io.github.sadami3066.sora.remote.RelayFederatedTimerGateway
import io.github.sadami3066.sora.remote.RemoteBotTimerClient
import io.github.sadami3066.sora.runtime.ConversationQueries
import io.github.sadami3066.sora.runtime.FederatedTimerEntry
import io.github.sadami3066.sora.runtime.NewTimer
import io.github.sadami3066.sora.runtime.ProjectGroup
import io.github.sadami3066.sora.runtime.RuntimeWorkspace
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperTimerItem
import io.github.sadami3066.sora.runtime.Timer
import io.github.sadami3066.sora.runtime.TimerDeliveryException
import io.github.sadami3066.sora.runtime.TimerError
import io.github.sadami3066.sora.runtime.TimerPatch
import io.github.sadami3066.sora.runtime.TimerService
import io.github.sadami3066.sora.runtime.toSuperTimerSaveRequest
import io.github.sadami3066.sora.runtime.toTimerTrigger
import java.time.LocalTime
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class TimerTargetKind {
    SORA,
    GROUP,
    BOT,
}

internal enum class TimerScopeFilter {
    ALL,
    SORA,
    GROUPS,
    BOTS,
}

internal data class TimerTargetOption(
    val botId: String,
    val label: String,
    val isSora: Boolean = false,
    val kind: TimerTargetKind = if (isSora) TimerTargetKind.SORA else TimerTargetKind.BOT,
    val deviceName: String? = null,
    val isRemote: Boolean = false,
    val online: Boolean = true,
    val supportsTimers: Boolean = true,
    val targetRef: String = botId,
    val platform: String? = null,
    val workspace: RuntimeWorkspace? = null,
    val group: ProjectGroup? = null,
    val groupMembers: List<RuntimeWorkspace> = emptyList(),
)

internal data class TimersUiState(
    val loading: Boolean = true,
    val items: List<Timer> = emptyList(),
    val titles: Map<String, String?> = emptyMap(),
    val deviceNames: Map<String, String> = emptyMap(),
    val query: String = "",
    val scopeFilter: TimerScopeFilter = TimerScopeFilter.ALL,
    val editorOpen: Boolean = false,
    val editingId: String? = null,
    val editorDraft: TimerDraft = TimerDraft(),
    val busy: Boolean = false,
    val errorRes: Int? = null,
    val targets: List<TimerTargetOption> = emptyList(),
    val workspaces: List<RuntimeWorkspace> = emptyList(),
    val groups: List<ProjectGroup> = emptyList(),
) {
    val filtered: List<Timer>
        get() {
            val scoped = when (scopeFilter) {
                TimerScopeFilter.ALL -> items
                TimerScopeFilter.SORA -> items.filter { it.targetBotId == SuperRuntime.SORA_TIMER_TARGET }
                TimerScopeFilter.GROUPS -> items.filter { SuperRuntime.isGroupTimerTarget(it.targetBotId) }
                TimerScopeFilter.BOTS -> items.filter { !SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) }
            }
            return filterTimers(scoped, titles, query)
        }

    val active: List<Timer>
        get() = filtered.filter { it.enabled }
            .sortedWith(compareBy({ it.nextRunAt ?: Long.MAX_VALUE }, { it.name }))

    val inactive: List<Timer>
        get() = filtered.filterNot { it.enabled }.sortedByDescending { it.updatedAt }
}

internal interface TimersDataSource {
    val timers: Flow<List<Timer>>

    suspend fun list(): List<Timer>

    suspend fun create(newTimer: NewTimer): Timer

    suspend fun update(id: String, patch: TimerPatch): Timer?

    suspend fun delete(id: String): Boolean

    suspend fun runNow(id: String): Result<Unit>

    suspend fun targetTitle(targetBotId: String): String?

    suspend fun workspaces(): List<RuntimeWorkspace>

    suspend fun groups(): List<ProjectGroup> = emptyList()

    suspend fun targetOptions(): List<TimerTargetOption>? = null

    fun deviceNameFor(timerId: String): String? = null
}

internal class TimerServiceDataSource(
    private val service: TimerService,
    private val runtime: ConversationQueries,
    private val superRuntime: SuperRuntime? = null,
    private val federatedGateway: RelayFederatedTimerGateway? = null,
    private val devicesProvider: (() -> List<RelayDevice>)? = null,
    private val remoteBotsProvider: (() -> List<RemoteBot>)? = null,
    private val localDeviceNameProvider: (() -> String)? = null,
    private val localDeviceIdProvider: (() -> String)? = null,
    private val groupsProvider: (() -> List<ProjectGroup>)? = null,
    private val groupsRefresh: (suspend () -> List<ProjectGroup>)? = null,
) : TimersDataSource {
    private val remoteSoraTimers = MutableStateFlow<List<Timer>>(emptyList())
    private val federatedRemoteTimers = MutableStateFlow<List<Timer>>(emptyList())
    private val sourceDeviceByTimerId = ConcurrentHashMap<String, String>()
    private val deviceNameByTimerId = ConcurrentHashMap<String, String>()

    private fun isRemoteSuperHost(): Boolean {
        val mode = superRuntime?.hostStatus?.value?.mode ?: return false
        return mode != SuperHostMode.LOCAL_STANDALONE && mode != SuperHostMode.LOCAL_HOST
    }

    override val timers: Flow<List<Timer>> =
        combine(
            service.timers,
            remoteSoraTimers,
            federatedRemoteTimers,
            superRuntime?.hostStatus ?: kotlinx.coroutines.flow.flowOf(null),
        ) { local, remoteSora, federatedRemote, _ ->
            val remoteHost = isRemoteSuperHost()
            val filteredLocal = if (remoteHost) {
                local.filter { !SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) }
            } else {
                local
            }
            if (federatedGateway != null) {
                filteredLocal + federatedRemote
            } else if (remoteHost) {
                remoteSora + filteredLocal
            } else {
                local
            }
        }

    override suspend fun list(): List<Timer> {
        federatedGateway?.let { gateway ->
            remoteSoraTimers.value = emptyList()
            val workspaces = runtime.workspaces()
            val entries = gateway.listTimers()
            val mapped = entries.map { entry -> mapEntry(entry, workspaces) }
            federatedRemoteTimers.value = mapped.filterIndexed { idx, _ -> entries[idx].isRemote }
            return mapped
        }
        val local = service.list()
        if (!isRemoteSuperHost()) {
            remoteSoraTimers.value = emptyList()
            return local
        }
        val remote = superRuntime!!.listSuperTimers().map { it.toTimer() }
        remoteSoraTimers.value = remote
        return remote + local.filter { !SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) }
    }

    override suspend fun create(newTimer: NewTimer): Timer {
        federatedGateway?.let { gateway ->
            val workspaces = runtime.workspaces()
            val targetRef = resolveTargetRef(newTimer.targetBotId, workspaces)
            val created = gateway.createTimer(
                targetBotRef = targetRef,
                name = newTimer.name,
                prompt = newTimer.prompt,
                trigger = newTimer.trigger,
                enabled = newTimer.enabled,
                targetMemberBotRefs = newTimer.targetMemberBotRefs,
            )
            val timer = mapEntry(created, workspaces)
            if (created.isRemote) {
                federatedRemoteTimers.value = federatedRemoteTimers.value.filterNot { it.id == timer.id } + timer
            }
            return timer
        }
        val targetBotId = newTimer.targetBotId.ifBlank { SuperRuntime.SORA_TIMER_TARGET }
        if (isRemoteSuperHost() && SuperRuntime.isSuperManagedTimerTarget(targetBotId)) {
            val req = newTimer.trigger.toSuperTimerSaveRequest(
                name = newTimer.name,
                prompt = newTimer.prompt,
                enabled = newTimer.enabled,
                targetBotId = targetBotId,
                targetMemberBotRefs = newTimer.targetMemberBotRefs,
            )
            val saved = superRuntime!!.saveSuperTimer(null, req)
                ?: throw IllegalStateException("Failed to create Sora timer")
            val timer = saved.toTimer()
            remoteSoraTimers.value = (remoteSoraTimers.value.filterNot { it.id == timer.id } + timer)
            return timer
        }
        return service.create(newTimer.copy(targetBotId = targetBotId))
    }

    override suspend fun update(id: String, patch: TimerPatch): Timer? {
        federatedGateway?.let { gateway ->
            val workspaces = runtime.workspaces()
            val targetRef = patch.targetBotId?.let { resolveTargetRef(it, workspaces) }
            val updated = gateway.updateTimer(
                id = id,
                sourceDeviceId = sourceDeviceByTimerId[id],
                targetBotRef = targetRef,
                name = patch.name,
                prompt = patch.prompt,
                trigger = patch.trigger,
                enabled = patch.enabled,
                targetMemberBotRefs = patch.targetMemberBotRefs,
            ) ?: return null
            val timer = mapEntry(updated, workspaces)
            if (updated.timer.id != id) {
                sourceDeviceByTimerId.remove(id)
                deviceNameByTimerId.remove(id)
                federatedRemoteTimers.value = federatedRemoteTimers.value.filterNot { it.id == id }
            }
            if (updated.isRemote) {
                federatedRemoteTimers.value = federatedRemoteTimers.value.filterNot { it.id == timer.id } + timer
            } else {
                federatedRemoteTimers.value = federatedRemoteTimers.value.filterNot { it.id == timer.id }
            }
            return timer
        }
        val isRemoteTimer = isRemoteSuperHost() && remoteSoraTimers.value.any { it.id == id }
        if (!isRemoteTimer) return service.update(id, patch)
        val sr = superRuntime!!
        val saved = if (
            patch.name == null &&
            patch.prompt == null &&
            patch.trigger == null &&
            patch.targetMemberBotRefs == null &&
            patch.enabled != null
        ) {
            sr.toggleSuperTimer(id, patch.enabled!!)
        } else {
            val existing = remoteSoraTimers.value.firstOrNull { it.id == id }
                ?: runCatching { list().firstOrNull { it.id == id } }.getOrNull()
                ?: return null
            val mergedTrigger = patch.trigger ?: existing.trigger
            val req = mergedTrigger.toSuperTimerSaveRequest(
                name = patch.name ?: existing.name,
                prompt = patch.prompt ?: existing.prompt,
                enabled = patch.enabled ?: existing.enabled,
                targetBotId = patch.targetBotId ?: existing.targetBotId,
                targetMemberBotRefs = patch.targetMemberBotRefs ?: existing.targetMemberBotRefs,
            )
            sr.saveSuperTimer(id, req)
        } ?: return null
        val timer = saved.toTimer()
        remoteSoraTimers.value = remoteSoraTimers.value.map { if (it.id == id) timer else it }
        return timer
    }

    override suspend fun delete(id: String): Boolean {
        federatedGateway?.let { gateway ->
            val deleted = gateway.deleteTimer(id, sourceDeviceByTimerId[id])
            if (deleted) {
                sourceDeviceByTimerId.remove(id)
                deviceNameByTimerId.remove(id)
                federatedRemoteTimers.value = federatedRemoteTimers.value.filterNot { it.id == id }
            }
            return deleted
        }
        val isRemoteTimer = isRemoteSuperHost() && remoteSoraTimers.value.any { it.id == id }
        if (!isRemoteTimer) return service.delete(id)
        val deleted = superRuntime!!.deleteSuperTimer(id)
        if (deleted) {
            remoteSoraTimers.value = remoteSoraTimers.value.filterNot { it.id == id }
        }
        return deleted
    }

    override suspend fun runNow(id: String): Result<Unit> {
        federatedGateway?.let { gateway ->
            return runCatching {
                val ok = gateway.runTimerNow(id, sourceDeviceByTimerId[id])
                if (!ok) throw IllegalStateException("Timer run failed")
            }
        }
        val isRemoteTimer = isRemoteSuperHost() && remoteSoraTimers.value.any { it.id == id }
        if (!isRemoteTimer) return service.runNow(id)
        return runCatching {
            val ok = superRuntime!!.runSuperTimerNow(id)
            if (!ok) throw IllegalStateException("Sora timer run failed")
        }
    }

    override suspend fun targetTitle(targetBotId: String): String? {
        if (targetBotId == SuperRuntime.SORA_TIMER_TARGET) return "N&M"
        val groupId = SuperRuntime.groupIdFromTimerTarget(targetBotId)
        if (groupId != null) {
            groupsProvider?.invoke()?.firstOrNull { it.id == groupId }?.let { return it.name }
        }
        val workspaces = runtime.workspaces()
        workspaces.firstOrNull { it.id == targetBotId }?.let { return it.name }
        val parsed = SuperRuntime.parseCanonicalBotRef(targetBotId)
        if (parsed != null) {
            remoteBotsProvider?.invoke()
                ?.firstOrNull { it.deviceId == parsed.first && it.botId == parsed.second }
                ?.let { return it.botName }
        }
        return null
    }

    override suspend fun workspaces(): List<RuntimeWorkspace> = runtime.workspaces()

    override suspend fun groups(): List<ProjectGroup> =
        runCatching { groupsRefresh?.invoke() }.getOrNull() ?: groupsProvider?.invoke().orEmpty()

    override suspend fun targetOptions(): List<TimerTargetOption>? {
        if (federatedGateway == null) return null
        val workspaces = runtime.workspaces()
        val groups = groupsProvider?.invoke().orEmpty()
        val devices = devicesProvider?.invoke().orEmpty().associateBy { it.deviceId }
        val selfId = localDeviceIdProvider?.invoke()?.trim()?.ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
            ?: SuperRuntime.DEFAULT_LOCAL_DEVICE_ID
        val localDevName = localDeviceNameProvider?.invoke()?.trim()?.ifEmpty { null }
        return buildList {
            val srMode = superRuntime?.hostStatus?.value?.mode ?: SuperHostMode.LOCAL_STANDALONE
            val srDeviceName = if (srMode == SuperHostMode.REMOTE_CLIENT || srMode == SuperHostMode.REMOTE_OFFLINE) {
                superRuntime?.hostStatus?.value?.hostDeviceName
            } else {
                localDevName
            }
            add(
                TimerTargetOption(
                    botId = SuperRuntime.SORA_TIMER_TARGET,
                    label = "N&M",
                    kind = TimerTargetKind.SORA,
                    isSora = true,
                    deviceName = srDeviceName,
                    isRemote = srMode != SuperHostMode.LOCAL_STANDALONE && srMode != SuperHostMode.LOCAL_HOST,
                    online = srMode != SuperHostMode.REMOTE_OFFLINE && srMode != SuperHostMode.HANDOVER_SWITCHING,
                    supportsTimers = true,
                    targetRef = SuperRuntime.SORA_TIMER_TARGET,
                ),
            )
            groups.forEach { group ->
                val groupTarget = SuperRuntime.groupTimerTarget(group.id)
                add(
                    TimerTargetOption(
                        botId = groupTarget,
                        label = group.name,
                        kind = TimerTargetKind.GROUP,
                        isSora = false,
                        isRemote = false,
                        online = true,
                        supportsTimers = true,
                        targetRef = groupTarget,
                        group = group,
                        groupMembers = resolveGroupMembers(group, workspaces, selfId),
                    ),
                )
            }
            workspaces.filter { it.remote == null }.forEach { bot ->
                add(
                    TimerTargetOption(
                        botId = bot.id,
                        label = bot.name,
                        kind = TimerTargetKind.BOT,
                        deviceName = localDevName,
                        isRemote = false,
                        online = true,
                        supportsTimers = true,
                        targetRef = SuperRuntime.canonicalBotRef(selfId, bot.id),
                        platform = "android",
                        workspace = bot,
                    ),
                )
            }
            workspaces.filter { it.remote != null }.forEach { ws ->
                val remote = ws.remote!!
                val dev = devices[remote.deviceId]
                val online = dev?.online ?: false
                val supports = dev != null && RemoteBotTimerClient.CAP_BOT_TIMERS in dev.capabilities
                add(
                    TimerTargetOption(
                        botId = ws.id,
                        label = ws.name,
                        kind = TimerTargetKind.BOT,
                        deviceName = dev?.name ?: remote.deviceId,
                        isRemote = true,
                        online = online,
                        supportsTimers = supports,
                        targetRef = SuperRuntime.canonicalBotRef(remote.deviceId, remote.botId),
                        platform = dev?.platform,
                        workspace = ws,
                    ),
                )
            }
        }
    }

    override fun deviceNameFor(timerId: String): String? = deviceNameByTimerId[timerId]

    private fun resolveTargetRef(rawTarget: String, workspaces: List<RuntimeWorkspace>): String {
        val clean = rawTarget.trim().ifEmpty { SuperRuntime.SORA_TIMER_TARGET }
        if (clean == SuperRuntime.SORA_TIMER_TARGET || SuperRuntime.isGroupTimerTarget(clean)) {
            return clean
        }
        val ws = workspaces.firstOrNull { it.id == clean }
        val remote = ws?.remote
        if (remote != null) {
            return SuperRuntime.canonicalBotRef(remote.deviceId, remote.botId)
        }
        return clean
    }

    private fun resolveGroupMembers(
        group: ProjectGroup,
        workspaces: List<RuntimeWorkspace>,
        selfId: String,
    ): List<RuntimeWorkspace> {
        val byRef = workspaces.associateBy { ws ->
            val remote = ws.remote
            if (remote != null) {
                SuperRuntime.canonicalBotRef(remote.deviceId, remote.botId)
            } else {
                SuperRuntime.canonicalBotRef(selfId, ws.id)
            }
        }
        return group.memberBotRefs.map { ref ->
            byRef[ref] ?: run {
                val parsed = SuperRuntime.parseCanonicalBotRef(ref)
                RuntimeWorkspace(
                    id = ref,
                    name = parsed?.second ?: ref,
                    cwd = "",
                )
            }
        }
    }

    private fun mapEntry(entry: FederatedTimerEntry, workspaces: List<RuntimeWorkspace>): Timer {
        val item = entry.timer
        entry.deviceId?.takeIf { it.isNotBlank() }?.let { sourceDeviceByTimerId[item.id] = it }
        entry.deviceName?.takeIf { it.isNotBlank() }?.let { deviceNameByTimerId[item.id] = it }
        val localTargetBotId = if (
            entry.isRemote &&
            !SuperRuntime.isSuperManagedTimerTarget(item.targetBotId) &&
            entry.deviceId != null
        ) {
            workspaces.firstOrNull { ws ->
                ws.remote?.deviceId == entry.deviceId && ws.remote?.botId == item.targetBotId
            }?.id ?: entry.targetBotRef ?: item.targetBotId
        } else {
            item.targetBotId
        }
        return item.copy(targetBotId = localTargetBotId).toTimer()
    }
}

internal class TimersStateHolder(
    private val source: TimersDataSource,
    private val scope: CoroutineScope,
    private val initialTargetBotId: String? = null,
    private val readLastDelivery: () -> Pair<String, List<String>>? = { null },
    private val writeLastDelivery: (String, List<String>) -> Unit = { _, _ -> },
) {
    private val _state = MutableStateFlow(TimersUiState())
    val state: StateFlow<TimersUiState> = _state.asStateFlow()

    private val refreshLock = Mutex()
    private var observeJob: Job? = null

    fun start() {
        if (observeJob != null) return
        observeJob = scope.launch {
            source.timers.collect { items ->
                _state.update { it.copy(items = items) }
                resolveTitles()
            }
        }
    }

    suspend fun load() {
        start()
        _state.update { it.copy(loading = true, errorRes = null) }
        try {
            val loadedWorkspaces = source.workspaces()
            val loadedGroups = source.groups()
            val targets = source.targetOptions() ?: run {
                val localBots = loadedWorkspaces.filter { it.remote == null }
                buildList {
                    add(
                        TimerTargetOption(
                            botId = SuperRuntime.SORA_TIMER_TARGET,
                            label = "N&M",
                            kind = TimerTargetKind.SORA,
                            isSora = true,
                        ),
                    )
                    loadedGroups.forEach { group ->
                        val groupTarget = SuperRuntime.groupTimerTarget(group.id)
                        add(
                            TimerTargetOption(
                                botId = groupTarget,
                                label = group.name,
                                kind = TimerTargetKind.GROUP,
                                targetRef = groupTarget,
                                group = group,
                            ),
                        )
                    }
                    localBots.forEach { bot ->
                        add(
                            TimerTargetOption(
                                botId = bot.id,
                                label = bot.name,
                                kind = TimerTargetKind.BOT,
                                workspace = bot,
                            ),
                        )
                    }
                }
            }
            val items = source.list()
            val initialTitles = targets.associate { it.botId to it.label }
            val loadedDeviceNames = buildDeviceNamesMap(items, targets)
            _state.update {
                it.copy(
                    loading = false,
                    items = items,
                    targets = targets,
                    workspaces = loadedWorkspaces,
                    groups = loadedGroups,
                    titles = it.titles + initialTitles,
                    deviceNames = it.deviceNames + loadedDeviceNames,
                )
            }
            resolveTitles()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            _state.update { it.copy(loading = false, errorRes = R.string.chat_reload_failed) }
        }
    }

    suspend fun refresh() {
        if (!refreshLock.tryLock()) {
            refreshLock.withLock { }
            return
        }
        try {
            val loadedWorkspaces = runCatching { source.workspaces() }.getOrElse { _state.value.workspaces }
            val loadedGroups = runCatching { source.groups() }.getOrElse { _state.value.groups }
            val items = source.list()
            val targets = source.targetOptions() ?: _state.value.targets
            val loadedDeviceNames = buildDeviceNamesMap(items, targets)
            _state.update {
                it.copy(
                    items = items,
                    targets = targets,
                    workspaces = loadedWorkspaces,
                    groups = loadedGroups,
                    titles = it.titles + targets.associate { opt -> opt.botId to opt.label },
                    deviceNames = loadedDeviceNames,
                    errorRes = null,
                )
            }
            resolveTitles()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            _state.update { it.copy(errorRes = R.string.chat_reload_failed) }
        } finally {
            refreshLock.unlock()
        }
    }

    private fun buildDeviceNamesMap(
        items: List<Timer>,
        targets: List<TimerTargetOption>,
    ): Map<String, String> {
        val byTargetId = targets.mapNotNull { opt ->
            opt.deviceName?.takeIf { it.isNotBlank() }?.let { opt.botId to it }
        }.toMap()
        return buildMap {
            for (timer in items) {
                val resolved = source.deviceNameFor(timer.id) ?: byTargetId[timer.targetBotId]
                if (!resolved.isNullOrBlank()) put(timer.id, resolved)
            }
        }
    }

    suspend fun retry() {
        if (_state.value.loading || _state.value.items.isEmpty()) load() else refresh()
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
    }

    fun setScopeFilter(filter: TimerScopeFilter) {
        _state.update { it.copy(scopeFilter = filter) }
    }

    fun openNew() {
        val current = _state.value
        val remembered = readLastDelivery()
        val rememberedOption = remembered?.let { (targetId, _) ->
            current.targets.firstOrNull { it.botId == targetId && it.online && it.supportsTimers }
        }
        val preferred: String
        val label: String
        val memberRefs: List<String>
        if (rememberedOption != null) {
            preferred = rememberedOption.botId
            label = rememberedOption.label
            val allowedMembers = rememberedOption.group?.memberBotRefs?.toSet().orEmpty()
            memberRefs = if (rememberedOption.kind == TimerTargetKind.GROUP) {
                remembered!!.second.filter { it in allowedMembers }.distinct()
            } else {
                emptyList()
            }
        } else {
            preferred = initialTargetBotId
                ?.takeIf { id -> current.targets.any { it.botId == id } }
                ?: SuperRuntime.SORA_TIMER_TARGET
            label = current.targets.firstOrNull { it.botId == preferred }?.label
                ?: if (preferred == SuperRuntime.SORA_TIMER_TARGET) "N&M" else ""
            memberRefs = emptyList()
        }
        _state.update {
            it.copy(
                editorOpen = true,
                editingId = null,
                errorRes = null,
                editorDraft = TimerDraft(
                    targetBotId = preferred,
                    targetLabel = label,
                    targetMemberBotRefs = memberRefs,
                ),
            )
        }
    }

    suspend fun openExisting(timer: Timer) {
        val botId = timer.targetBotId
        val knownTitle = _state.value.titles[botId]
        val title = if (botId.isNotBlank() && knownTitle == null) {
            runCatching { source.targetTitle(botId) }.getOrNull()
        } else {
            knownTitle
        }
        if (botId.isNotBlank() && knownTitle == null) {
            _state.update { it.copy(titles = it.titles + (botId to title)) }
        }
        _state.update {
            it.copy(
                editorOpen = true,
                editingId = timer.id,
                errorRes = null,
                editorDraft = TimerDraft.from(timer, title.orEmpty()),
            )
        }
    }

    fun dismissEditor() {
        _state.update { it.copy(editorOpen = false, editingId = null, errorRes = null) }
    }

    suspend fun save(draft: TimerDraft) = mutate(R.string.timer_error_save_failed) {
        val trigger = draft.toTrigger()
        val isGroup = SuperRuntime.isGroupTimerTarget(draft.targetBotId)
        val matchedGroupOpt = if (isGroup) {
            _state.value.targets.firstOrNull { it.botId == draft.targetBotId }
        } else {
            null
        }
        val rawSelected = draft.targetMemberBotRefs.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val activeMembers = matchedGroupOpt?.group?.memberBotRefs
        val cleanSelected = if (activeMembers != null) {
            val activeSet = activeMembers.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            rawSelected.filter { it in activeSet }
        } else {
            rawSelected
        }
        val groupMemberCount = activeMembers?.size ?: 0
        val normalizedMembers = if (!isGroup) {
            emptyList()
        } else if (groupMemberCount > 0 && cleanSelected.size >= groupMemberCount) {
            emptyList()
        } else {
            cleanSelected
        }
        if (draft.id == null) {
            source.create(
                NewTimer(
                    name = draft.name,
                    prompt = draft.prompt,
                    trigger = trigger,
                    enabled = draft.enabled,
                    targetBotId = draft.targetBotId,
                    targetMemberBotRefs = normalizedMembers,
                ),
            )
        } else {
            source.update(
                draft.id,
                TimerPatch(
                    name = draft.name,
                    prompt = draft.prompt,
                    trigger = trigger,
                    enabled = draft.enabled,
                    targetBotId = draft.targetBotId,
                    targetMemberBotRefs = normalizedMembers,
                ),
            )
        }
        writeLastDelivery(draft.targetBotId, normalizedMembers)
        _state.update { it.copy(editorOpen = false, editingId = null) }
    }

    suspend fun remove(id: String) = mutate(R.string.timer_error_delete_failed) {
        source.delete(id)
        _state.update { it.copy(editorOpen = false, editingId = null) }
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        try {
            source.update(id, TimerPatch(enabled = enabled))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            _state.update { it.copy(errorRes = R.string.timer_error_save_failed) }
        }
    }

    suspend fun runNow(draft: TimerDraft): Boolean {
        val id = draft.id ?: return false
        _state.update { it.copy(busy = true, errorRes = null) }
        var succeeded = false
        try {
            val result = source.runNow(id)
            val error = result.exceptionOrNull()
            if (error == null) {
                succeeded = true
                _state.update { it.copy(editorOpen = false, editingId = null) }
            } else {
                _state.update {
                    it.copy(errorRes = deliveryErrorRes((error as? TimerDeliveryException)?.error))
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            _state.update { it.copy(errorRes = R.string.timer_error_run_failed) }
        } finally {
            _state.update { it.copy(busy = false) }
        }
        return succeeded
    }

    private suspend fun mutate(errorRes: Int, block: suspend () -> Unit) {
        _state.update { it.copy(busy = true, errorRes = null) }
        try {
            block()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            _state.update { it.copy(errorRes = errorRes) }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    private suspend fun resolveTitles() {
        val missing = _state.value.items.asSequence()
            .map { it.targetBotId }
            .filter { it.isNotBlank() }
            .toSet() - _state.value.titles.keys
        if (missing.isEmpty()) return
        val loaded = HashMap<String, String?>(missing.size)
        for (id in missing) loaded[id] = runCatching { source.targetTitle(id) }.getOrNull()
        _state.update { it.copy(titles = it.titles + loaded) }
    }
}

private fun SuperTimerItem.toTimer(): Timer {
    val parsedTrigger = runCatching { toTimerTrigger() }.getOrElse {
        io.github.sadami3066.sora.runtime.TimerTrigger.Daily(LocalTime.NOON)
    }
    return Timer(
        id = id,
        name = name,
        prompt = prompt,
        trigger = parsedTrigger,
        enabled = enabled,
        targetBotId = targetBotId,
        targetMemberBotRefs = targetMemberBotRefs,
        nextRunAt = nextRunAt,
        lastDeliveredAt = lastDeliveredAt,
        lastError = lastError?.let { raw -> runCatching { TimerError.valueOf(raw) }.getOrNull() },
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
}
