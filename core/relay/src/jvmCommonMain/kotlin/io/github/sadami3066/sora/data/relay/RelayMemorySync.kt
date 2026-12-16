package io.github.sadami3066.sora.data.relay

import io.github.sadami3066.sora.runtime.logWarn
import io.github.sadami3066.sora.runtime.memory.ConsolidationLeaseResult
import io.github.sadami3066.sora.runtime.memory.MemoryAccountSwitchMode
import io.github.sadami3066.sora.runtime.memory.MemoryConsolidationCoordinator
import io.github.sadami3066.sora.runtime.memory.MemoryRemotePullEntry
import io.github.sadami3066.sora.runtime.memory.MemoryStore
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class RelayMemorySyncStatus {
    Idle,
    Syncing,
    Synced,
    Error,
    AwaitingAccountSwitch,
    Unsupported,
}

data class RelayMemoryAccountSwitchPrompt(
    val accountKey: String,
    val accountIdentity: String,
    val localRecordCount: Int,
)

data class RelayMemorySyncUiState(
    val status: RelayMemorySyncStatus = RelayMemorySyncStatus.Idle,
    val lastSyncedAt: Long? = null,
    val lastErrorCode: String? = null,
    val accountSwitchPrompt: RelayMemoryAccountSwitchPrompt? = null,
)

class RelayMemorySync(
    private val scope: CoroutineScope,
    private val accounts: RelayAccountStore,
    private val memory: MemoryStore,
    private val client: RelayMemoryClient,
    private val relayCapabilities: () -> Set<String> = { emptySet() },
    private val onConsolidationTrigger: () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val localChangeDebounceMs: Long = 1_500L,
) : MemoryConsolidationCoordinator {
    private val _state = MutableStateFlow(RelayMemorySyncUiState())
    val state: StateFlow<RelayMemorySyncUiState> = _state.asStateFlow()

    private val syncMutex = Mutex()
    private val started = AtomicBoolean(false)
    private val completedLeases = ConcurrentHashMap.newKeySet<String>()
    private val leaseAccounts = ConcurrentHashMap<String, Pair<String, RelayAccount>>()
    private val lastSettledChangeVersion = AtomicLong(-1L)

    @Volatile
    private var accountWatchJob: Job? = null

    @Volatile
    private var memoryWatchJob: Job? = null

    @Volatile
    private var activeAccountKey: String? = null

    @OptIn(FlowPreview::class)
    fun start() {
        if (!started.compareAndSet(false, true)) return
        accountWatchJob = scope.launch(ioDispatcher) {
            accounts.account.collect { account ->
                if (account == null) {
                    activeAccountKey = null
                    lastSettledChangeVersion.set(-1L)
                    _state.value = RelayMemorySyncUiState()
                } else {
                    val key = accountKey(account)
                    if (activeAccountKey != key) {
                        activeAccountKey = key
                        lastSettledChangeVersion.set(-1L)
                    }
                    syncNow(manual = false)
                }
            }
        }
        memoryWatchJob = scope.launch(ioDispatcher) {
            memory.changes
                .drop(1)
                .debounce(localChangeDebounceMs)
                .collect { version ->
                    if (version == lastSettledChangeVersion.get()) return@collect
                    if (accounts.read() != null) {
                        syncNow(manual = false)
                    }
                }
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        accountWatchJob?.cancel()
        accountWatchJob = null
        memoryWatchJob?.cancel()
        memoryWatchJob = null
    }

    fun onRemoteVersionHint(version: Long) {
        if (version < 0L) return
        scope.launch(ioDispatcher) {
            syncNow(manual = false)
        }
    }

    fun triggerSyncNow() {
        scope.launch(ioDispatcher) {
            syncNow(manual = true)
        }
    }

    fun triggerResolveAccountSwitch(mode: MemoryAccountSwitchMode) {
        scope.launch(ioDispatcher) {
            resolveAccountSwitch(mode)
        }
    }

    suspend fun syncNow(manual: Boolean = false): Boolean {
        var triggerOverlapConsolidation = false
        var scheduleContinuation = false
        val synced = syncMutex.withLock {
            val account = accounts.read() ?: run {
                _state.value = RelayMemorySyncUiState()
                return@withLock false
            }
            val caps = relayCapabilities()
            if (caps.isNotEmpty() && CAPABILITY_MEMORY_V3 !in caps) {
                _state.value = _state.value.copy(
                    status = RelayMemorySyncStatus.Unsupported,
                    lastErrorCode = null,
                    accountSwitchPrompt = null,
                )
                return@withLock false
            }
            val key = accountKey(account)
            val check = memory.inspectAccountSwitch(key)
            if (check.requiresPrompt) {
                _state.value = _state.value.copy(
                    status = RelayMemorySyncStatus.AwaitingAccountSwitch,
                    lastErrorCode = null,
                    accountSwitchPrompt = RelayMemoryAccountSwitchPrompt(
                        accountKey = key,
                        accountIdentity = key,
                        localRecordCount = check.localRecordCount,
                    ),
                )
                return@withLock false
            }

            _state.value = _state.value.copy(
                status = RelayMemorySyncStatus.Syncing,
                lastErrorCode = null,
                accountSwitchPrompt = null,
            )

            val pullOutcome = pullCycleLocked(account, key)
            if (!pullOutcome.ok) {
                return@withLock false
            }
            triggerOverlapConsolidation = pullOutcome.hadOverlap

            val pushOutcome = pushCycleLocked(account, key, consolidationCompletedAt = null)
            if (!pushOutcome.ok) {
                return@withLock false
            }

            scheduleContinuation = pullOutcome.hasMore || pushOutcome.hasMore
            if (!scheduleContinuation) {
                pushOutcome.settledChangeVersion?.let { lastSettledChangeVersion.set(it) }
                _state.value = RelayMemorySyncUiState(
                    status = RelayMemorySyncStatus.Synced,
                    lastSyncedAt = clock(),
                    lastErrorCode = null,
                    accountSwitchPrompt = null,
                )
            }
            true
        }
        if (synced && triggerOverlapConsolidation) {
            onConsolidationTrigger()
        }
        if (synced && scheduleContinuation && started.get()) {
            scope.launch(ioDispatcher) {
                syncNow(manual = false)
            }
        }
        return synced
    }

    suspend fun resolveAccountSwitch(mode: MemoryAccountSwitchMode) {
        syncMutex.withLock {
            val account = accounts.read() ?: return
            val key = accountKey(account)
            memory.resolveAccountSwitch(key, key, mode)
            _state.value = _state.value.copy(
                status = RelayMemorySyncStatus.Idle,
                lastErrorCode = null,
                accountSwitchPrompt = null,
            )
        }
        syncNow(manual = true)
    }

    override suspend fun prepareForConsolidation(
        forceManual: Boolean,
        minIntervalMs: Long,
    ): ConsolidationLeaseResult = syncMutex.withLock {
        val account = accounts.read() ?: return@withLock ConsolidationLeaseResult.Acquired(null)
        val caps = relayCapabilities()
        if (caps.isNotEmpty() && CAPABILITY_MEMORY_V3 !in caps) {
            return@withLock if (forceManual) {
                ConsolidationLeaseResult.Acquired(null)
            } else {
                ConsolidationLeaseResult.Blocked("unsupported")
            }
        }
        val key = accountKey(account)
        val check = memory.inspectAccountSwitch(key)
        if (check.requiresPrompt) {
            _state.value = _state.value.copy(
                status = RelayMemorySyncStatus.AwaitingAccountSwitch,
                accountSwitchPrompt = RelayMemoryAccountSwitchPrompt(
                    accountKey = key,
                    accountIdentity = key,
                    localRecordCount = check.localRecordCount,
                ),
            )
            return@withLock ConsolidationLeaseResult.Blocked("account_switch_pending")
        }

        when (val pull = pullCycleForLeaseLocked(account, key)) {
            is LeasePullStep.Failed -> return@withLock pull.result
            LeasePullStep.Ok -> Unit
        }

        when (val res = client.acquireConsolidationLease(account, minIntervalMs, forceManual)) {
            is RelayMemoryOutcome.Ok -> {
                val value = res.value
                if (value.acquired) {
                    value.leaseId?.let { id -> leaseAccounts[id] = key to account }
                    ConsolidationLeaseResult.Acquired(value.leaseId)
                } else if (value.holderDeviceId != null) {
                    ConsolidationLeaseResult.Blocked("busy")
                } else {
                    value.lastConsolidationAt?.let { ts ->
                        memory.recordRemoteConsolidationAt(key, ts)
                    }
                    ConsolidationLeaseResult.Blocked("cooldown")
                }
            }

            RelayMemoryOutcome.Offline -> ConsolidationLeaseResult.Offline
            RelayMemoryOutcome.Unauthorized -> {
                _state.value = _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = "unauthorized")
                ConsolidationLeaseResult.Unauthorized
            }

            is RelayMemoryOutcome.Rejected -> {
                if (res.code == "not_found") {
                    _state.value = _state.value.copy(status = RelayMemorySyncStatus.Unsupported, lastErrorCode = null)
                    if (forceManual) {
                        ConsolidationLeaseResult.Acquired(null)
                    } else {
                        ConsolidationLeaseResult.Blocked("unsupported")
                    }
                } else {
                    ConsolidationLeaseResult.Rejected
                }
            }
        }
    }

    override suspend fun onConsolidationCompleted(leaseId: String?, finishedAt: Long) {
        var scheduleContinuation = false
        syncMutex.withLock {
            val leased = leaseId?.let { leaseAccounts[it] }
            val currentAccount = accounts.read()
            val targetAccount = leased?.second ?: currentAccount ?: return@withLock
            val targetKey = leased?.first ?: accountKey(targetAccount)
            val accountMatches = currentAccount != null && accountKey(currentAccount) == targetKey
            val check = if (accountMatches) memory.inspectAccountSwitch(targetKey) else null
            val pushOutcome = if (accountMatches && check != null && !check.requiresPrompt) {
                pushCycleLocked(targetAccount, targetKey, consolidationCompletedAt = finishedAt)
            } else {
                PushCycleOutcome(ok = false)
            }
            if (pushOutcome.ok && !pushOutcome.hasMore) {
                pushOutcome.settledChangeVersion?.let { lastSettledChangeVersion.set(it) }
                memory.recordRemoteConsolidationAt(targetKey, finishedAt)
                _state.value = _state.value.copy(
                    status = RelayMemorySyncStatus.Synced,
                    lastSyncedAt = clock(),
                    lastErrorCode = null,
                )
            } else if (pushOutcome.ok && pushOutcome.hasMore) {
                scheduleContinuation = true
            }
            if (leaseId != null) {
                val released = client.releaseConsolidationLease(targetAccount, leaseId)
                if (released is RelayMemoryOutcome.Ok) {
                    completedLeases += leaseId
                    leaseAccounts.remove(leaseId)
                }
            }
        }
        if (scheduleContinuation && started.get()) {
            scope.launch(ioDispatcher) {
                syncNow(manual = false)
            }
        }
    }

    override suspend fun onConsolidationFinished(leaseId: String?) {
        if (leaseId == null) return
        val leased = leaseAccounts.remove(leaseId)
        if (completedLeases.remove(leaseId)) return
        val account = leased?.second ?: accounts.read() ?: return
        client.releaseConsolidationLease(account, leaseId)
    }

    private suspend fun pullCycleLocked(account: RelayAccount, accountKey: String): PullCycleOutcome =
        when (val result = pullPagesLocked(account, accountKey)) {
            is InternalPullResult.Ok -> PullCycleOutcome(
                ok = true,
                hadOverlap = result.hadOverlap,
                hasMore = result.hasMore,
            )
            InternalPullResult.Offline -> {
                _state.value = _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = "offline")
                PullCycleOutcome(ok = false, hadOverlap = false)
            }

            InternalPullResult.Unauthorized -> {
                _state.value = _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = "unauthorized")
                PullCycleOutcome(ok = false, hadOverlap = false)
            }

            is InternalPullResult.Rejected -> {
                _state.value = if (result.code == "not_found") {
                    _state.value.copy(status = RelayMemorySyncStatus.Unsupported, lastErrorCode = null)
                } else {
                    _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = result.code)
                }
                PullCycleOutcome(ok = false, hadOverlap = false)
            }
        }

    private suspend fun pullCycleForLeaseLocked(account: RelayAccount, accountKey: String): LeasePullStep =
        when (val result = pullPagesLocked(account, accountKey)) {
            is InternalPullResult.Ok -> LeasePullStep.Ok
            InternalPullResult.Offline -> LeasePullStep.Failed(ConsolidationLeaseResult.Offline)
            InternalPullResult.Unauthorized -> {
                _state.value = _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = "unauthorized")
                LeasePullStep.Failed(ConsolidationLeaseResult.Unauthorized)
            }

            is InternalPullResult.Rejected -> {
                if (result.code == "not_found") {
                    _state.value = _state.value.copy(status = RelayMemorySyncStatus.Unsupported, lastErrorCode = null)
                }
                LeasePullStep.Failed(ConsolidationLeaseResult.Rejected)
            }
        }

    private suspend fun pullPagesLocked(account: RelayAccount, accountKey: String): InternalPullResult {
        var startCursor = memory.readPullCursor(accountKey)
        var cursor = startCursor
        var safeCursor = startCursor
        var latestRemoteConsolidationAt: Long? = null
        var hadOverlap = false
        var paginationCompleted = false
        var lastProgressed = false
        var resetRetried = false
        val deferred = ArrayList<MemoryRemotePullEntry>()
        for (pageIndex in 0 until MAX_PULL_PAGES) {
            when (val res = client.pull(account, since = cursor, limit = PULL_PAGE_LIMIT)) {
                is RelayMemoryOutcome.Ok -> {
                    val page = res.value
                    if (cursor > 0L && page.serverSeq < cursor && !resetRetried) {
                        memory.resetPullCursor(accountKey)
                        startCursor = 0L
                        cursor = 0L
                        safeCursor = 0L
                        latestRemoteConsolidationAt = null
                        hadOverlap = false
                        deferred.clear()
                        resetRetried = true
                        lastProgressed = true
                        continue
                    }
                    page.lastConsolidationAt?.takeIf { it > 0L }?.let { latestRemoteConsolidationAt = it }
                    val applied = memory.applyRemotePullBatch(
                        accountKey = accountKey,
                        selfDeviceId = account.deviceId,
                        entries = page.entries,
                        nextSince = page.nextSince,
                        remoteLastConsolidationAt = null,
                        advanceCursor = false,
                    )
                    if (applied.hadLocalAndRemoteOverlap) hadOverlap = true
                    if (applied.deferredEntries.isNotEmpty()) deferred += applied.deferredEntries
                    val progressed = page.nextSince > cursor
                    lastProgressed = progressed
                    if (progressed) {
                        cursor = page.nextSince
                    }
                    if (deferred.isEmpty() && cursor > safeCursor) {
                        safeCursor = cursor
                    }
                    if (!page.hasMore) {
                        paginationCompleted = true
                        break
                    }
                    if (!progressed) break
                }

                RelayMemoryOutcome.Offline -> {
                    if (safeCursor > startCursor || latestRemoteConsolidationAt != null) {
                        memory.commitPullCursor(accountKey, safeCursor, latestRemoteConsolidationAt)
                    }
                    return InternalPullResult.Offline
                }

                RelayMemoryOutcome.Unauthorized -> {
                    if (safeCursor > startCursor || latestRemoteConsolidationAt != null) {
                        memory.commitPullCursor(accountKey, safeCursor, latestRemoteConsolidationAt)
                    }
                    return InternalPullResult.Unauthorized
                }

                is RelayMemoryOutcome.Rejected -> {
                    if (safeCursor > startCursor || latestRemoteConsolidationAt != null) {
                        memory.commitPullCursor(accountKey, safeCursor, latestRemoteConsolidationAt)
                    }
                    return InternalPullResult.Rejected(res.code)
                }
            }
        }
        var unresolvedDeferred = false
        if (deferred.isNotEmpty()) {
            val replay = memory.applyRemotePullBatch(
                accountKey = accountKey,
                selfDeviceId = account.deviceId,
                entries = deferred,
                nextSince = 0L,
                remoteLastConsolidationAt = null,
                advanceCursor = false,
            )
            if (replay.hadLocalAndRemoteOverlap) hadOverlap = true
            unresolvedDeferred = replay.deferredEntries.isNotEmpty()
        }
        val finalCursor = if (!paginationCompleted && unresolvedDeferred) safeCursor else cursor
        if (finalCursor > startCursor || latestRemoteConsolidationAt != null) {
            memory.commitPullCursor(accountKey, finalCursor, latestRemoteConsolidationAt)
        }
        return InternalPullResult.Ok(
            hadOverlap = hadOverlap,
            hasMore = !paginationCompleted && lastProgressed,
        )
    }

    private suspend fun pushCycleLocked(
        account: RelayAccount,
        accountKey: String,
        consolidationCompletedAt: Long?,
    ): PushCycleOutcome {
        var pendingCompletionAt = consolidationCompletedAt
        var hadRejected = false
        var firstRejectedReason: String? = null
        var latestSettledVersion: Long? = null
        for (batchIndex in 0 until MAX_PUSH_BATCHES) {
            val versionBeforeCollect = memory.changes.value
            val batch = memory.collectPendingPushBatch(accountKey, account.deviceId, limit = PUSH_BATCH_LIMIT)
            if (batch.isEmpty()) {
                val stamp = if (hadRejected) null else pendingCompletionAt
                if (stamp == null) {
                    if (!hadRejected) {
                        latestSettledVersion = versionBeforeCollect
                    }
                    break
                }
                pendingCompletionAt = null
                when (val res = client.push(account, emptyList(), consolidationCompletedAt = stamp)) {
                    is RelayMemoryOutcome.Ok -> {
                        memory.markPushAcked(accountKey, emptyList(), res.value.lastConsolidationAt)
                        latestSettledVersion = versionBeforeCollect
                        break
                    }

                    RelayMemoryOutcome.Offline -> {
                        _state.value = _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = "offline")
                        return PushCycleOutcome(ok = false)
                    }

                    RelayMemoryOutcome.Unauthorized -> {
                        _state.value = _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = "unauthorized")
                        return PushCycleOutcome(ok = false)
                    }

                    is RelayMemoryOutcome.Rejected -> {
                        _state.value = if (res.code == "not_found") {
                            _state.value.copy(status = RelayMemorySyncStatus.Unsupported, lastErrorCode = null)
                        } else {
                            _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = res.code)
                        }
                        return PushCycleOutcome(ok = false)
                    }
                }
            }
            val stamp = if (batch.size < PUSH_BATCH_LIMIT && !hadRejected) pendingCompletionAt else null
            when (val res = client.push(account, batch, consolidationCompletedAt = stamp)) {
                is RelayMemoryOutcome.Ok -> {
                    val result = res.value
                    val retryableIds = HashSet<String>()
                    val permanentReasons = ArrayList<String>()
                    result.rejected.forEach { item ->
                        if (isRetryableRejectionReason(item.reason)) {
                            retryableIds += item.opId
                        } else {
                            permanentReasons += "${item.opId}:${item.reason}"
                        }
                    }
                    if (permanentReasons.isNotEmpty()) {
                        logWarn(TAG, "dropping permanently rejected memory sync ops: ${permanentReasons.joinToString(", ")}")
                    }
                    val ackedBatch = if (retryableIds.isEmpty()) {
                        batch
                    } else {
                        batch.filterNot { it.opId in retryableIds }
                    }
                    if (stamp != null && result.rejected.isEmpty()) {
                        pendingCompletionAt = null
                    }
                    if (ackedBatch.isNotEmpty() || result.lastConsolidationAt != null) {
                        memory.markPushAcked(accountKey, ackedBatch, result.lastConsolidationAt)
                    }
                    if (result.rejected.isNotEmpty()) {
                        hadRejected = true
                        if (firstRejectedReason == null) {
                            firstRejectedReason = result.rejected.firstOrNull()?.reason
                        }
                        if (retryableIds.isNotEmpty()) break
                    } else {
                        latestSettledVersion = versionBeforeCollect
                    }
                }

                RelayMemoryOutcome.Offline -> {
                    _state.value = _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = "offline")
                    return PushCycleOutcome(ok = false)
                }

                RelayMemoryOutcome.Unauthorized -> {
                    _state.value = _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = "unauthorized")
                    return PushCycleOutcome(ok = false)
                }

                is RelayMemoryOutcome.Rejected -> {
                    _state.value = if (res.code == "not_found") {
                        _state.value.copy(status = RelayMemorySyncStatus.Unsupported, lastErrorCode = null)
                    } else {
                        _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = res.code)
                    }
                    return PushCycleOutcome(ok = false)
                }
            }
        }
        if (hadRejected) {
            _state.value = _state.value.copy(
                status = RelayMemorySyncStatus.Error,
                lastErrorCode = firstRejectedReason ?: "push_rejected",
            )
            return PushCycleOutcome(ok = false)
        }
        if (pendingCompletionAt != null) {
            val versionBeforeFinal = memory.changes.value
            when (val res = client.push(account, emptyList(), consolidationCompletedAt = pendingCompletionAt)) {
                is RelayMemoryOutcome.Ok -> {
                    memory.markPushAcked(accountKey, emptyList(), res.value.lastConsolidationAt)
                    latestSettledVersion = versionBeforeFinal
                }

                RelayMemoryOutcome.Offline -> {
                    _state.value = _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = "offline")
                    return PushCycleOutcome(ok = false)
                }

                RelayMemoryOutcome.Unauthorized -> {
                    _state.value = _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = "unauthorized")
                    return PushCycleOutcome(ok = false)
                }

                is RelayMemoryOutcome.Rejected -> {
                    _state.value = if (res.code == "not_found") {
                        _state.value.copy(status = RelayMemorySyncStatus.Unsupported, lastErrorCode = null)
                    } else {
                        _state.value.copy(status = RelayMemorySyncStatus.Error, lastErrorCode = res.code)
                    }
                    return PushCycleOutcome(ok = false)
                }
            }
        }
        val hasMorePending = memory.collectPendingPushBatch(accountKey, account.deviceId, limit = 1).isNotEmpty()
        return PushCycleOutcome(
            ok = true,
            settledChangeVersion = latestSettledVersion,
            hasMore = hasMorePending,
        )
    }

    private fun isRetryableRejectionReason(reason: String): Boolean {
        val clean = reason.trim().lowercase()
        if (clean.isEmpty()) return false
        return clean.contains("timeout") ||
            clean.contains("rate_limit") ||
            clean.contains("too_many_requests") ||
            clean.contains("busy") ||
            clean.contains("unavailable") ||
            clean.contains("temporary") ||
            clean.contains("retry") ||
            clean.contains("conflict") ||
            clean.contains("server_error") ||
            clean.contains("internal") ||
            clean.contains("storage")
    }

    private fun accountKey(account: RelayAccount): String {
        val raw = account.origin.trimEnd('/')
        val normalized = runCatching { URI(raw).normalize().toString().trimEnd('/') }.getOrDefault(raw)
        return "$normalized|${account.accountId}"
    }

    private data class PullCycleOutcome(
        val ok: Boolean,
        val hadOverlap: Boolean,
        val hasMore: Boolean = false,
    )

    private data class PushCycleOutcome(
        val ok: Boolean,
        val settledChangeVersion: Long? = null,
        val hasMore: Boolean = false,
    )

    private sealed interface InternalPullResult {
        data class Ok(val hadOverlap: Boolean, val hasMore: Boolean = false) : InternalPullResult
        data object Offline : InternalPullResult
        data object Unauthorized : InternalPullResult
        data class Rejected(val code: String) : InternalPullResult
    }

    private sealed interface LeasePullStep {
        data object Ok : LeasePullStep
        data class Failed(val result: ConsolidationLeaseResult) : LeasePullStep
    }

    companion object {
        private const val TAG = "RelayMemorySync"
        private const val CAPABILITY_MEMORY_V3 = "memory-v3"
        private const val PULL_PAGE_LIMIT = 200
        private const val MAX_PULL_PAGES = 100
        private const val PUSH_BATCH_LIMIT = 100
        private const val MAX_PUSH_BATCHES = 100
    }
}
