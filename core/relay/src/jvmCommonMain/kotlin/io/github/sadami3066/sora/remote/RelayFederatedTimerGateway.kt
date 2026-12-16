package io.github.sadami3066.sora.remote

import io.github.sadami3066.sora.data.relay.RemoteCallCodes
import io.github.sadami3066.sora.data.relay.RelayDevice
import io.github.sadami3066.sora.data.relay.RemoteBot
import io.github.sadami3066.sora.runtime.FederatedTimerEntry
import io.github.sadami3066.sora.runtime.FederatedTimerException
import io.github.sadami3066.sora.runtime.FederatedTimerGateway
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperTimerItem
import io.github.sadami3066.sora.runtime.SuperTimerSaveRequest
import io.github.sadami3066.sora.runtime.TimerPatch
import io.github.sadami3066.sora.runtime.TimerService
import io.github.sadami3066.sora.runtime.TimerTrigger
import io.github.sadami3066.sora.runtime.logWarn
import io.github.sadami3066.sora.runtime.toSuperTimerItem
import io.github.sadami3066.sora.runtime.toSuperTimerSaveRequest
import io.github.sadami3066.sora.runtime.toTimerTrigger
import io.github.sadami3066.sora.runtime.validationError
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shared cross-device timer aggregator & router over:
 * - Sora timers (active Super Host: local or REMOTE_CLIENT)
 * - Local bot timers (`TimerService`)
 * - Paired remote devices advertising `bot-timers` (`RemoteBotTimerClient`)
 */
class RelayFederatedTimerGateway(
    private val timerService: () -> TimerService,
    private val superRuntime: () -> SuperRuntime?,
    private val remoteBotTimerClient: () -> RemoteBotTimerClient,
    private val devicesProvider: () -> List<RelayDevice>,
    private val remoteBotsProvider: () -> List<RemoteBot>,
    private val localBotExists: suspend (String) -> Boolean,
    private val localDeviceIdProvider: () -> String,
    private val localDeviceNameProvider: () -> String,
    private val groupExists: (suspend (String) -> Boolean)? = null,
) : FederatedTimerGateway {

    private sealed interface TimerSource {
        data object Local : TimerSource
        data object RemoteSuper : TimerSource
        data class RemoteBotDevice(val deviceId: String) : TimerSource
    }

    private fun localDeviceId(): String =
        localDeviceIdProvider().trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }

    private fun localDeviceName(): String =
        localDeviceNameProvider().trim().ifEmpty { "This device" }

    private fun superMode(): SuperHostMode =
        superRuntime()?.hostStatus?.value?.mode ?: SuperHostMode.LOCAL_STANDALONE

    private fun isRemoteSuperMode(mode: SuperHostMode = superMode()): Boolean =
        mode == SuperHostMode.REMOTE_CLIENT ||
            mode == SuperHostMode.REMOTE_OFFLINE ||
            mode == SuperHostMode.HANDOVER_SWITCHING

    private fun isSoraRef(raw: String?): Boolean {
        val clean = raw?.trim().orEmpty()
        return clean.equals(SuperRuntime.SORA_TIMER_TARGET, ignoreCase = true) ||
            clean.equals("super", ignoreCase = true) ||
            clean == SuperRuntime.SUPER_THREAD_SESSION_ID
    }

    private fun isSuperManagedRef(raw: String?): Boolean {
        val clean = raw?.trim().orEmpty()
        return isSoraRef(clean) || SuperRuntime.isGroupTimerTarget(clean)
    }

    private fun resolveTarget(targetBotRef: String?): Pair<String, String?> {
        val clean = targetBotRef?.trim()?.takeIf { it.isNotEmpty() }
            ?: return SuperRuntime.SORA_TIMER_TARGET to null
        if (isSoraRef(clean)) return SuperRuntime.SORA_TIMER_TARGET to null
        if (SuperRuntime.isGroupTimerTarget(clean)) {
            val groupId = SuperRuntime.groupIdFromTimerTarget(clean)
                ?: throw FederatedTimerException("bad_request", "Invalid group target: $clean")
            return SuperRuntime.groupTimerTarget(groupId) to null
        }
        val selfId = localDeviceId()
        val parsed = SuperRuntime.parseAnyBotRef(clean, selfId)
            ?: return selfId to clean
        return parsed.first to parsed.second
    }

    private fun entryForLocal(item: SuperTimerItem): FederatedTimerEntry {
        val selfId = localDeviceId()
        val selfName = localDeviceName()
        val isSuper = SuperRuntime.isSuperManagedTimerTarget(item.targetBotId)
        return FederatedTimerEntry(
            timer = item,
            deviceId = selfId,
            deviceName = selfName,
            isRemote = false,
            targetBotRef = if (isSuper) {
                item.targetBotId
            } else {
                SuperRuntime.canonicalBotRef(selfId, item.targetBotId)
            },
        )
    }

    private fun entryForRemoteSuper(item: SuperTimerItem): FederatedTimerEntry {
        val status = superRuntime()?.hostStatus?.value
        val superRef = if (SuperRuntime.isGroupTimerTarget(item.targetBotId)) {
            item.targetBotId
        } else {
            SuperRuntime.SORA_TIMER_TARGET
        }
        return FederatedTimerEntry(
            timer = item,
            deviceId = status?.hostDeviceId,
            deviceName = status?.hostDeviceName ?: "Sora Host",
            isRemote = true,
            targetBotRef = superRef,
        )
    }

    private fun entryForRemoteBot(
        device: RelayDevice,
        item: SuperTimerItem,
    ): FederatedTimerEntry = FederatedTimerEntry(
        timer = item,
        deviceId = device.deviceId,
        deviceName = device.name,
        isRemote = true,
        targetBotRef = SuperRuntime.canonicalBotRef(device.deviceId, item.targetBotId),
    )

    override suspend fun listTimers(): List<FederatedTimerEntry> = coroutineScope {
        val mode = superMode()
        val remoteSuper = isRemoteSuperMode(mode)
        val localItems = timerService().list()
            .filter { !remoteSuper || !isSuperManagedRef(it.targetBotId) }
            .map { entryForLocal(it.toSuperTimerItem()) }

        val superDeferred = if (mode == SuperHostMode.REMOTE_CLIENT) {
            async {
                runCatching {
                    withTimeoutOrNull(PEER_TIMEOUT_MS) {
                        superRuntime()?.listSuperTimers().orEmpty().map(::entryForRemoteSuper)
                    }.orEmpty()
                }.getOrDefault(emptyList())
            }
        } else {
            null
        }

        val selfId = localDeviceId()
        val peers = devicesProvider().filter { device ->
            device.online &&
                device.deviceId != selfId &&
                RemoteBotTimerClient.CAP_BOT_TIMERS in device.capabilities
        }
        val peerDeferreds = peers.map { peer ->
            async {
                val res = withTimeoutOrNull(PEER_TIMEOUT_MS) {
                    remoteBotTimerClient().list(peer.deviceId)
                }
                when (res) {
                    is RemoteControlResult.Ok -> res.value
                        .filter { !SuperRuntime.isSuperManagedTimerTarget(it.targetBotId) }
                        .map { entryForRemoteBot(peer, it) }
                    else -> emptyList()
                }
            }
        }

        val remoteSuperItems = superDeferred?.await().orEmpty()
        val peerItems = peerDeferreds.awaitAll().flatten()
        localItems + remoteSuperItems + peerItems
    }

    suspend fun listLocalBotTimersOnly(): List<FederatedTimerEntry> =
        timerService().list()
            .filter { !isSuperManagedRef(it.targetBotId) }
            .map { entryForLocal(it.toSuperTimerItem()) }

    suspend fun listSoraTimersStrict(): List<FederatedTimerEntry> {
        val mode = superMode()
        if (isRemoteSuperMode(mode)) {
            if (mode != SuperHostMode.REMOTE_CLIENT) {
                throw FederatedTimerException("conflict", "Super host is offline or switching")
            }
            val sr = superRuntime()
                ?: throw FederatedTimerException("conflict", "Super host unavailable")
            return sr.listSuperTimers().map(::entryForRemoteSuper)
        }
        return timerService().list()
            .filter { isSuperManagedRef(it.targetBotId) }
            .map { entryForLocal(it.toSuperTimerItem()) }
    }

    override suspend fun createTimer(
        targetBotRef: String?,
        name: String,
        prompt: String,
        trigger: TimerTrigger,
        enabled: Boolean,
        targetMemberBotRefs: List<String>,
    ): FederatedTimerEntry {
        val cleanName = name.trim().ifEmpty {
            throw FederatedTimerException("bad_request", "Timer name is required")
        }
        val cleanPrompt = prompt.trim().ifEmpty {
            throw FederatedTimerException("bad_request", "Timer prompt is required")
        }
        if (enabled) {
            trigger.validationError(ZonedDateTime.now())?.let { err ->
                throw FederatedTimerException("bad_request", err)
            }
        }
        val (first, second) = resolveTarget(targetBotRef)
        if (second == null) {
            val cleanSuperTarget = first
            val isGroup = SuperRuntime.isGroupTimerTarget(cleanSuperTarget)
            if (isGroup) {
                val gid = SuperRuntime.groupIdFromTimerTarget(cleanSuperTarget)
                if (gid == null || (groupExists != null && !groupExists(gid))) {
                    throw FederatedTimerException("bad_request", "Target team not found: ${gid ?: cleanSuperTarget}")
                }
            }
            val cleanMembers = if (isGroup) {
                targetMemberBotRefs.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            } else {
                emptyList()
            }
            val mode = superMode()
            if (isRemoteSuperMode(mode)) {
                if (mode != SuperHostMode.REMOTE_CLIENT) {
                    throw FederatedTimerException("conflict", "Super host is offline or switching")
                }
                val sr = superRuntime()
                    ?: throw FederatedTimerException("conflict", "Super host unavailable")
                val saved = sr.saveSuperTimer(
                    id = null,
                    request = trigger.toSuperTimerSaveRequest(
                        name = cleanName,
                        prompt = cleanPrompt,
                        enabled = enabled,
                        targetBotId = cleanSuperTarget,
                        targetMemberBotRefs = cleanMembers,
                    ),
                ) ?: throw FederatedTimerException("bad_request", "Target Sora session not found")
                return entryForRemoteSuper(saved)
            }
            if (mode == SuperHostMode.LOCAL_HOST) {
                val sr = superRuntime()
                if (sr != null) {
                    val saved = sr.saveSuperTimer(
                        id = null,
                        request = trigger.toSuperTimerSaveRequest(
                            name = cleanName,
                            prompt = cleanPrompt,
                            enabled = enabled,
                            targetBotId = cleanSuperTarget,
                            targetMemberBotRefs = cleanMembers,
                        ),
                    ) ?: throw FederatedTimerException("bad_request", "Target Sora session not found")
                    return entryForLocal(saved)
                }
            }
            val created = timerService().create(
                name = cleanName,
                prompt = cleanPrompt,
                trigger = trigger,
                enabled = enabled,
                targetBotId = cleanSuperTarget,
                targetMemberBotRefs = cleanMembers,
            )
            return entryForLocal(created.toSuperTimerItem())
        }

        val selfId = localDeviceId()
        if (first == selfId) {
            if (!localBotExists(second)) {
                throw FederatedTimerException("bad_request", "Target bot not found: $second")
            }
            val created = timerService().create(
                name = cleanName,
                prompt = cleanPrompt,
                trigger = trigger,
                enabled = enabled,
                targetBotId = second,
            )
            return entryForLocal(created.toSuperTimerItem())
        }

        val peer = findPeerForTarget(first)
        if (!remoteBotsProvider().any { it.deviceId == first && it.botId == second }) {
            throw FederatedTimerException("bad_request", "Target bot not found: ${SuperRuntime.canonicalBotRef(first, second)}")
        }
        val req = trigger.toSuperTimerSaveRequest(
            name = cleanName,
            prompt = cleanPrompt,
            enabled = enabled,
            targetBotId = second,
        )
        val saved = unwrapRemoteResult(remoteBotTimerClient().save(first, id = null, request = req))
        return entryForRemoteBot(peer, saved)
    }

    override suspend fun updateTimer(
        id: String,
        sourceDeviceId: String?,
        targetBotRef: String?,
        name: String?,
        prompt: String?,
        trigger: TimerTrigger?,
        enabled: Boolean?,
        targetMemberBotRefs: List<String>?,
    ): FederatedTimerEntry? {
        val found = findTimerSource(id, sourceDeviceId) ?: return null
        val (existing, source) = found
        val mergedName = name?.trim()?.takeIf { it.isNotEmpty() } ?: existing.timer.name
        val mergedPrompt = prompt?.trim()?.takeIf { it.isNotEmpty() } ?: existing.timer.prompt
        val mergedTrigger = trigger ?: existing.timer.toTimerTrigger()
        val mergedEnabled = enabled ?: existing.timer.enabled
        if (mergedEnabled) {
            mergedTrigger.validationError(ZonedDateTime.now())?.let { err ->
                throw FederatedTimerException("bad_request", err)
            }
        }

        val effectiveTargetRef = targetBotRef?.trim()?.takeIf { it.isNotEmpty() }
            ?: existing.targetBotRef
            ?: existing.timer.targetBotId
        val (destFirst, destSecond) = resolveTarget(effectiveTargetRef)
        val mergedMemberRefs = if (destSecond == null && SuperRuntime.isGroupTimerTarget(destFirst)) {
            (targetMemberBotRefs ?: existing.timer.targetMemberBotRefs)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        } else {
            emptyList()
        }
        val destSource: TimerSource = when {
            destSecond == null -> if (isRemoteSuperMode()) TimerSource.RemoteSuper else TimerSource.Local
            destFirst == localDeviceId() -> TimerSource.Local
            else -> TimerSource.RemoteBotDevice(destFirst)
        }

        if (source == destSource) {
            return when (source) {
                is TimerSource.Local -> {
                    val destTargetBotId = destSecond ?: destFirst
                    if (destSecond != null && !localBotExists(destTargetBotId)) {
                        throw FederatedTimerException("bad_request", "Target bot not found: $destTargetBotId")
                    }
                    if (destSecond == null && SuperRuntime.isGroupTimerTarget(destTargetBotId)) {
                        val gid = SuperRuntime.groupIdFromTimerTarget(destTargetBotId)
                        if (gid == null || (groupExists != null && !groupExists(gid))) {
                            throw FederatedTimerException("bad_request", "Target team not found: ${gid ?: destTargetBotId}")
                        }
                    }
                    if (destSecond == null && superMode() == SuperHostMode.LOCAL_HOST) {
                        val sr = superRuntime()
                        if (sr != null) {
                            val saved = sr.saveSuperTimer(
                                id = id,
                                request = mergedTrigger.toSuperTimerSaveRequest(
                                    name = mergedName,
                                    prompt = mergedPrompt,
                                    enabled = mergedEnabled,
                                    targetBotId = destTargetBotId,
                                    targetMemberBotRefs = mergedMemberRefs,
                                ),
                            ) ?: return null
                            return entryForLocal(saved)
                        }
                    }
                    val updated = timerService().update(
                        id,
                        TimerPatch(
                            name = mergedName,
                            prompt = mergedPrompt,
                            trigger = mergedTrigger,
                            enabled = mergedEnabled,
                            targetBotId = destTargetBotId,
                            targetMemberBotRefs = mergedMemberRefs,
                        ),
                    ) ?: return null
                    entryForLocal(updated.toSuperTimerItem())
                }
                is TimerSource.RemoteSuper -> {
                    if (superMode() != SuperHostMode.REMOTE_CLIENT) {
                        throw FederatedTimerException("conflict", "Super host is offline or switching")
                    }
                    val sr = superRuntime()
                        ?: throw FederatedTimerException("conflict", "Super host unavailable")
                    val saved = sr.saveSuperTimer(
                        id = id,
                        request = mergedTrigger.toSuperTimerSaveRequest(
                            name = mergedName,
                            prompt = mergedPrompt,
                            enabled = mergedEnabled,
                            targetBotId = destFirst,
                            targetMemberBotRefs = mergedMemberRefs,
                        ),
                    ) ?: return null
                    entryForRemoteSuper(saved)
                }
                is TimerSource.RemoteBotDevice -> {
                    val peer = findPeerForTarget(source.deviceId)
                    val destBotId = destSecond
                        ?: throw FederatedTimerException("bad_request", "Remote bot target required")
                    if (!remoteBotsProvider().any { it.deviceId == source.deviceId && it.botId == destBotId }) {
                        throw FederatedTimerException("bad_request", "Target bot not found: ${SuperRuntime.canonicalBotRef(source.deviceId, destBotId)}")
                    }
                    val saved = unwrapRemoteResult(
                        remoteBotTimerClient().save(
                            deviceId = source.deviceId,
                            id = id,
                            request = mergedTrigger.toSuperTimerSaveRequest(
                                name = mergedName,
                                prompt = mergedPrompt,
                                enabled = mergedEnabled,
                                targetBotId = destBotId,
                            ),
                        ),
                    )
                    entryForRemoteBot(peer, saved)
                }
            }
        }

        // Cross-device / cross-host migration: create on destination FIRST, then delete source.
        val created = createTimer(
            targetBotRef = effectiveTargetRef,
            name = mergedName,
            prompt = mergedPrompt,
            trigger = mergedTrigger,
            enabled = mergedEnabled,
            targetMemberBotRefs = mergedMemberRefs,
        )
        runCatching { deleteFromSource(id, source) }.onFailure { err ->
            if (err is CancellationException) throw err
            logWarn(TAG, "Cross-device timer migration created ${created.timer.id} but failed to remove source timer $id: ${err.message}")
        }
        return created
    }

    override suspend fun toggleTimer(
        id: String,
        enabled: Boolean,
        sourceDeviceId: String?,
    ): FederatedTimerEntry? {
        val found = findTimerSource(id, sourceDeviceId) ?: return null
        return when (val src = found.second) {
            is TimerSource.Local -> {
                if (superMode() == SuperHostMode.LOCAL_HOST && isSuperManagedRef(found.first.timer.targetBotId)) {
                    val updated = superRuntime()?.toggleSuperTimer(id, enabled) ?: return null
                    entryForLocal(updated)
                } else {
                    val updated = timerService().update(id, TimerPatch(enabled = enabled)) ?: return null
                    entryForLocal(updated.toSuperTimerItem())
                }
            }
            is TimerSource.RemoteSuper -> {
                if (superMode() != SuperHostMode.REMOTE_CLIENT) {
                    throw FederatedTimerException("conflict", "Super host is offline or switching")
                }
                val sr = superRuntime()
                    ?: throw FederatedTimerException("conflict", "Super host unavailable")
                val updated = sr.toggleSuperTimer(id, enabled) ?: return null
                entryForRemoteSuper(updated)
            }
            is TimerSource.RemoteBotDevice -> {
                val peer = findPeerForTarget(src.deviceId)
                val updated = unwrapRemoteResult(remoteBotTimerClient().toggle(src.deviceId, id, enabled))
                entryForRemoteBot(peer, updated)
            }
        }
    }

    override suspend fun deleteTimer(
        id: String,
        sourceDeviceId: String?,
    ): Boolean {
        val found = findTimerSource(id, sourceDeviceId) ?: return false
        return deleteFromSource(id, found.second, found.first.timer.targetBotId)
    }

    override suspend fun runTimerNow(
        id: String,
        sourceDeviceId: String?,
    ): Boolean {
        val found = findTimerSource(id, sourceDeviceId) ?: return false
        return when (val src = found.second) {
            is TimerSource.Local -> {
                val res = timerService().runNow(id)
                res.onFailure { err ->
                    throw FederatedTimerException("bad_request", err.message ?: "Timer run failed")
                }
                true
            }
            is TimerSource.RemoteSuper -> {
                if (superMode() != SuperHostMode.REMOTE_CLIENT) {
                    throw FederatedTimerException("conflict", "Super host is offline or switching")
                }
                val sr = superRuntime()
                    ?: throw FederatedTimerException("conflict", "Super host unavailable")
                sr.runSuperTimerNow(id)
            }
            is TimerSource.RemoteBotDevice -> {
                findPeerForTarget(src.deviceId)
                unwrapRemoteResult(remoteBotTimerClient().runNow(src.deviceId, id))
                true
            }
        }
    }

    private suspend fun deleteFromSource(id: String, source: TimerSource, targetBotId: String = ""): Boolean = when (source) {
        is TimerSource.Local -> {
            if (superMode() == SuperHostMode.LOCAL_HOST && isSuperManagedRef(targetBotId)) {
                superRuntime()?.deleteSuperTimer(id) ?: false
            } else {
                timerService().delete(id)
            }
        }
        is TimerSource.RemoteSuper -> {
            if (superMode() != SuperHostMode.REMOTE_CLIENT) {
                throw FederatedTimerException("conflict", "Super host is offline or switching")
            }
            superRuntime()?.deleteSuperTimer(id) ?: false
        }
        is TimerSource.RemoteBotDevice -> {
            findPeerForTarget(source.deviceId)
            unwrapRemoteResult(remoteBotTimerClient().delete(source.deviceId, id))
        }
    }

    private suspend fun findTimerSource(
        id: String,
        sourceDeviceId: String?,
    ): Pair<FederatedTimerEntry, TimerSource>? {
        val selfId = localDeviceId()
        val remoteSuper = isRemoteSuperMode()
        val explicit = sourceDeviceId?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) {
            if (explicit == selfId) {
                val local = timerService().list().firstOrNull {
                    it.id == id && (!remoteSuper || !isSuperManagedRef(it.targetBotId))
                } ?: return null
                return entryForLocal(local.toSuperTimerItem()) to TimerSource.Local
            }
            val srStatus = superRuntime()?.hostStatus?.value
            if (remoteSuper && srStatus?.hostDeviceId == explicit) {
                val superMatch = listSoraTimersStrict().firstOrNull { it.timer.id == id }
                if (superMatch != null) return superMatch to TimerSource.RemoteSuper
            }
            val peer = findPeerForTarget(explicit)
            val peerList = unwrapRemoteResult(remoteBotTimerClient().list(explicit))
            val match = peerList.firstOrNull { it.id == id } ?: return null
            return entryForRemoteBot(peer, match) to TimerSource.RemoteBotDevice(explicit)
        }

        // Fallback lookup: local -> active remote Super Host -> online peers supporting bot-timers
        timerService().list().firstOrNull {
            it.id == id && (!remoteSuper || !isSuperManagedRef(it.targetBotId))
        }?.let { local ->
            return entryForLocal(local.toSuperTimerItem()) to TimerSource.Local
        }
        if (superMode() == SuperHostMode.REMOTE_CLIENT) {
            val sr = superRuntime()
            val superMatch = runCatching { sr?.listSuperTimers().orEmpty() }.getOrDefault(emptyList())
                .firstOrNull { it.id == id }
            if (superMatch != null) {
                return entryForRemoteSuper(superMatch) to TimerSource.RemoteSuper
            }
        }
        val peers = devicesProvider().filter {
            it.online && it.deviceId != selfId && RemoteBotTimerClient.CAP_BOT_TIMERS in it.capabilities
        }
        for (peer in peers) {
            val res = withTimeoutOrNull(PEER_TIMEOUT_MS) { remoteBotTimerClient().list(peer.deviceId) }
            if (res is RemoteControlResult.Ok) {
                val match = res.value.firstOrNull { it.id == id }
                if (match != null) {
                    return entryForRemoteBot(peer, match) to TimerSource.RemoteBotDevice(peer.deviceId)
                }
            }
        }
        return null
    }

    private fun findPeerForTarget(deviceId: String): RelayDevice {
        val device = devicesProvider().firstOrNull { it.deviceId == deviceId }
        if (device == null || !device.online) {
            throw FederatedTimerException("offline", "Target device is offline: $deviceId")
        }
        if (RemoteBotTimerClient.CAP_BOT_TIMERS !in device.capabilities) {
            throw FederatedTimerException("capability_unavailable", "Target device '${device.name}' requires upgrade to manage timers")
        }
        return device
    }

    private fun <T> unwrapRemoteResult(result: RemoteControlResult<T>): T = when (result) {
        is RemoteControlResult.Ok -> result.value
        is RemoteControlResult.Error -> when (result.code) {
            RemoteBotControlClient.CAPABILITY_UNAVAILABLE ->
                throw FederatedTimerException("capability_unavailable", "Target device requires upgrade for remote timers")
            RemoteCallCodes.NOT_CONNECTED ->
                throw FederatedTimerException("offline", result.message)
            "bad_request", "bot_not_found" ->
                throw FederatedTimerException("bad_request", result.message)
            "not_found" ->
                throw FederatedTimerException("not_found", result.message)
            else ->
                throw FederatedTimerException("internal", result.message)
        }
    }

    companion object {
        private const val TAG = "RelayFederatedTimer"
        private const val PEER_TIMEOUT_MS = 4_000L
    }
}
