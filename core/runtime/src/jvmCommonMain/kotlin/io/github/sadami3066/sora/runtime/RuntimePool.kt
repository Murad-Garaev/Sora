package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.ai.Provider
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class RuntimePool(
    private val mutex: Mutex,
    private val handles: ConcurrentHashMap<String, RuntimeHandle>,
    private val botSessionIds: ConcurrentHashMap<String, String>,
    private val commands: SessionCommandPlane,
    private val workspaceOrNull: suspend (String) -> RuntimeWorkspace?,
    private val botSessionFileFor: (String) -> File,
    private val botArchiveDirFor: (String) -> File,
    private val engineFactory: suspend (File, String?) -> SessionEngine,
    private val modelSettings: ModelSettings,
    private val keepHandleAlive: (String) -> Boolean,
    private val translator: RuntimeEventTranslator,
    private val mcp: RuntimeMcp,
    private val publishBusy: () -> Unit,
    private val publishActiveRun: (RuntimeHandle) -> Unit,
    private val clearActiveRun: (String) -> Unit,
    private val emitListChanged: suspend () -> Unit,
    private val emitBotReset: suspend (String, String) -> Unit,
    private val onSessionClosed: (String, SessionCloseReason) -> Unit,
    private val onSessionArchived: ((String) -> Unit)? = null,
    private val onBeforeRewind: ((String) -> Unit)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val resolveDefaultModel: suspend (String?, String) -> ModelConfig = { _, _ -> modelSettings.read() },
    private val pendingInputsStore: PendingInputsStore? = null,
    private val providers: ProviderDirectory? = null,
    private val configuredProviderIds: (() -> Set<String>)? = null,
    private val resolveWorkingDir: suspend (RuntimeWorkspace) -> String = { it.defaultWorkingDir() },
    private val onBotPreviewUpdated: (String, BotMessagePreview?) -> Unit = { _, _ -> },
) {
    private val closingSessions = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val closingFiles = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val maintenanceSessions = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val sessionIdToBotId = ConcurrentHashMap<String, String>()
    private var lastOpenedSessionId: String? = null

    @Volatile
    private var lastCustomProviderIds: Set<String> = emptySet()

    fun botSessionId(botId: String): String? = botSessionIds[botId]

    fun botIdForSession(sessionId: String): String? {
        handles[sessionId]?.botId?.let { return it }
        sessionIdToBotId[sessionId]?.let { return it }
        return botSessionIds.entries.firstOrNull { it.value == sessionId }?.key
    }

    suspend fun openBotSession(botId: String): OpenedSession {
        val workspace = workspaceOrNull(botId)
            ?: throw NoSuchElementException("Bot not found: $botId")
        var reconfigureSessionId: String? = null
        val opened = mutex.withLock {
            val existingId = botSessionIds[workspace.id]
            val existingHandle = existingId?.let { handles[it] }
            if (existingHandle != null) {
                val desiredCwd = if (workspace.remote == null) resolveWorkingDir(workspace) else workspace.cwd
                if (existingHandle.cwd != desiredCwd) {
                    reconfigureSessionId = existingHandle.session.sessionId
                    return@withLock null
                }
                existingHandle.touch(clock())
                lastOpenedSessionId = existingHandle.session.sessionId
                return@withLock OpenedSession(
                    sessionId = existingHandle.session.sessionId,
                    filePath = existingHandle.session.sessionFile,
                    cwd = existingHandle.cwd,
                    botId = workspace.id,
                )
            }
            val effectiveCwd = if (workspace.remote == null) resolveWorkingDir(workspace) else workspace.cwd
            val file = if (workspace.remote == null) {
                File(effectiveCwd).mkdirs()
                botSessionFileFor(workspace.id)
            } else {
                File(workspace.cwd).mkdirs()
                File(workspace.cwd, "session.jsonl")
            }
            file.parentFile?.mkdirs()
            closingFiles[file.absolutePath]?.await()
            val sessionFile = file.absolutePath
            val handle = attach(effectiveCwd, sessionFile, workspace.id)
            handle.touch(clock())
            lastOpenedSessionId = handle.session.sessionId
            OpenedSession(
                sessionId = handle.session.sessionId,
                filePath = handle.session.sessionFile,
                cwd = handle.cwd,
                botId = workspace.id,
            )
        }
        val targetReconfigureId = reconfigureSessionId
        if (targetReconfigureId != null) {
            reconfigureSession(targetReconfigureId)
            val refreshed = mutex.withLock {
                val handle = handles[targetReconfigureId]
                if (handle != null) {
                    handle.touch(clock())
                    lastOpenedSessionId = handle.session.sessionId
                    OpenedSession(
                        sessionId = handle.session.sessionId,
                        filePath = handle.session.sessionFile,
                        cwd = handle.cwd,
                        botId = workspace.id,
                    )
                } else {
                    null
                }
            }
            if (refreshed != null) {
                sweepIdleHandles()
                return refreshed
            }
            return openBotSession(botId)
        }
        sweepIdleHandles()
        return opened ?: error("Bot session open failed: $botId")
    }

    suspend fun openAdhocDirectorySession(cwd: File, sessionFile: File? = null): OpenedSession {
        val path = cwd.absolutePath
        val opened = mutex.withLock {
            sessionFile?.let { closingFiles[it.absolutePath]?.await() }
            val handle = attach(path, sessionFile?.absolutePath, botId = null)
            handle.touch(clock())
            lastOpenedSessionId = handle.session.sessionId
            OpenedSession(
                sessionId = handle.session.sessionId,
                filePath = handle.session.sessionFile,
                cwd = handle.cwd,
                botId = null,
            )
        }
        sweepIdleHandles()
        return opened
    }

    suspend fun archiveAndResetBot(botId: String): OpenedSession {
        val workspace = workspaceOrNull(botId)
            ?: throw NoSuchElementException("Bot not found: $botId")
        if (workspace.remote != null) {
            throw UnsupportedOperationException("Archive and reset must be invoked on the bot's host device")
        }
        val activeSessionId = botSessionIds[workspace.id]
        if (activeSessionId != null) {
            awaitLifecycle(activeSessionId)
            val token = commands.claimMaintenance(activeSessionId)
            if (token == 0L) {
                val resident = mutex.withLock { handles[activeSessionId] }
                if (resident != null && resident.state.busy) {
                    throw IllegalStateException("Cannot archive and reset while bot is busy")
                }
            }
            try {
                mutex.withLock {
                    val handle = handles[activeSessionId]
                    if (handle != null) {
                        check(!handle.state.busy) { "Cannot archive and reset while bot is busy" }
                        detach(activeSessionId, forget = true, reason = SessionCloseReason.Closed, captureMemory = true)
                    }
                }
                onSessionArchived?.invoke(activeSessionId)
                pendingInputsStore?.consume(activeSessionId)
            } finally {
                if (token != 0L) commands.releaseMaintenance(activeSessionId, token)
            }
        }
        withContext(Dispatchers.IO) {
            val currentFile = botSessionFileFor(workspace.id)
            if (currentFile.isFile && currentFile.length() > 0L) {
                val archiveDir = botArchiveDirFor(workspace.id).apply { mkdirs() }
                val suffix = (activeSessionId ?: "session").replace(Regex("[^A-Za-z0-9_-]"), "_")
                val target = File(archiveDir, "${clock()}-$suffix.jsonl")
                if (!currentFile.renameTo(target)) {
                    currentFile.copyTo(target, overwrite = true)
                    currentFile.delete()
                }
            } else if (currentFile.exists()) {
                currentFile.delete()
            }
        }
        onBotPreviewUpdated(workspace.id, null)
        val opened = openBotSession(workspace.id)
        emitBotReset(workspace.id, opened.sessionId)
        emitListChanged()
        return opened
    }

    suspend fun resetRemoteMirror(botId: String): OpenedSession {
        val workspace = workspaceOrNull(botId)
            ?: throw NoSuchElementException("Bot not found: $botId")
        require(workspace.remote != null) { "resetRemoteMirror is only valid for remote bots" }
        val mirrorFile = File(File(workspace.cwd), "session.jsonl")
        val activeSessionId = botSessionIds[workspace.id]
        if (activeSessionId != null) {
            awaitLifecycle(activeSessionId)
            val token = commands.claimMaintenance(activeSessionId)
            try {
                mutex.withLock {
                    val handle = handles[activeSessionId]
                    if (handle != null) {
                        detach(activeSessionId, forget = true, reason = SessionCloseReason.Closed, captureMemory = false)
                    } else {
                        botSessionIds.remove(workspace.id, activeSessionId)
                        sessionIdToBotId.remove(activeSessionId)
                    }
                }
                pendingInputsStore?.consume(activeSessionId)
            } finally {
                if (token != 0L) commands.releaseMaintenance(activeSessionId, token)
            }
        }
        closingFiles[mirrorFile.absolutePath]?.await()
        withContext(Dispatchers.IO) {
            if (mirrorFile.exists()) mirrorFile.delete()
        }
        val opened = openBotSession(workspace.id)
        emitBotReset(workspace.id, opened.sessionId)
        emitListChanged()
        return opened
    }

    suspend fun rewindBotSession(botId: String, beforeUserTurnIndex: Int) {
        val workspace = workspaceOrNull(botId)
            ?: throw NoSuchElementException("Bot not found: $botId")
        if (workspace.remote != null) {
            throw UnsupportedOperationException("Rewind must be invoked on the bot's host device")
        }
        val sessionFile = botSessionFileFor(workspace.id)
        if (!sessionFile.isFile || !SessionJsonlHistoryOps.hasUserTurnAtIndex(sessionFile, beforeUserTurnIndex)) {
            throw IllegalArgumentException("User turn $beforeUserTurnIndex was not found")
        }
        val activeSessionId = botSessionIds[workspace.id]
        if (activeSessionId != null) {
            awaitLifecycle(activeSessionId)
            val token = commands.claimMaintenance(activeSessionId)
            if (token == 0L) {
                val resident = mutex.withLock { handles[activeSessionId] }
                if (resident != null && resident.state.busy) {
                    throw IllegalStateException("Cannot rewind while bot is busy")
                }
            }
            try {
                mutex.withLock {
                    val handle = handles[activeSessionId]
                    if (handle != null) {
                        check(!handle.state.busy) { "Cannot rewind while bot is busy" }
                        detach(activeSessionId, forget = true, reason = SessionCloseReason.Reload, captureMemory = false)
                    }
                }
                onBeforeRewind?.invoke(activeSessionId)
                pendingInputsStore?.consume(activeSessionId)
            } finally {
                if (token != 0L) commands.releaseMaintenance(activeSessionId, token)
            }
        }
        val (truncated, updatedPreview) = withContext(Dispatchers.IO) {
            val ok = SessionJsonlHistoryOps.truncateBeforeUserTurn(sessionFile, beforeUserTurnIndex)
            val preview = if (ok) SessionJsonlHistoryOps.readLastMessagePreview(sessionFile) else null
            ok to preview
        }
        if (!truncated) {
            throw IllegalArgumentException("User turn $beforeUserTurnIndex was not found")
        }
        onBotPreviewUpdated(workspace.id, updatedPreview)
        openBotSession(workspace.id)
        emitListChanged()
    }

    suspend fun close(sessionId: String, captureMemory: Boolean = true) {
        mutex.withLock {
            detach(
                sessionId = sessionId,
                reason = SessionCloseReason.Closed,
                captureMemory = captureMemory,
            )
        }
    }

    suspend fun detachBot(botId: String): String? = mutex.withLock {
        val sessionId = botSessionIds.remove(botId)
            ?: handles.values.firstOrNull { it.botId == botId }?.session?.sessionId
            ?: return@withLock null
        detach(sessionId, forget = true, reason = SessionCloseReason.Deleted, captureMemory = false)
        sessionId
    }

    suspend fun detachForget(sessionId: String) {
        mutex.withLock { detach(sessionId, forget = true, reason = SessionCloseReason.Deleted) }
    }

    suspend fun reload(sessionId: String): String {
        while (true) {
            awaitLifecycle(sessionId)
            val gate = CompletableDeferred<Unit>()
            if (maintenanceSessions.putIfAbsent(sessionId, gate) != null) continue
            try {
                val resident = mutex.withLock { handles[sessionId] }
                if (resident == null) {
                    val reconnected = reconnect(sessionId) ?: error("Agent session is not ready")
                    return reconnected.session.sessionId
                }
                if (!isPersistedSession(resident)) return resident.session.sessionId
                val token = commands.claimMaintenance(sessionId)
                if (token == 0L) error("Agent session is busy")
                try {
                    val reopenedId = mutex.withLock {
                        val handle = handles[sessionId] ?: error("Agent session is not ready")
                        check(!handle.state.busy) { "Agent session is busy" }
                        val file = handle.session.sessionFile ?: return handle.session.sessionId
                        val cwd = handle.cwd
                        val botId = handle.botId
                        val selected = lastOpenedSessionId == sessionId
                        val lastActiveAt = handle.lastActiveAt
                        detach(sessionId, reason = SessionCloseReason.Reload)
                        val reopened = attach(cwd, file, botId)
                        reopened.lastActiveAt = lastActiveAt
                        if (selected) lastOpenedSessionId = reopened.session.sessionId
                        emitListChanged()
                        reopened.session.sessionId
                    }
                    sweepIdleHandles()
                    return reopenedId
                } finally {
                    commands.releaseMaintenance(sessionId, token)
                }
            } finally {
                maintenanceSessions.remove(sessionId, gate)
                gate.complete(Unit)
            }
        }
    }

    suspend fun handleFor(sessionId: String): RuntimeHandle {
        repeat(3) {
            awaitLifecycle(sessionId)
            val handle = residentHandle(sessionId) ?: reconnect(sessionId)
                ?: error("Agent session is not ready")
            awaitLifecycle(sessionId)
            if (isCurrentHandle(sessionId, handle)) {
                handle.touch(clock())
                return handle
            }
        }
        error("Agent session could not stabilize: $sessionId")
    }

    internal suspend fun awaitSessionReady(sessionId: String) {
        awaitLifecycle(sessionId)
    }

    internal fun isCurrentHandle(sessionId: String, handle: RuntimeHandle): Boolean =
        handles[sessionId] === handle

    suspend fun reconfigureSession(sessionId: String, forceReattach: Boolean = false) {
        while (true) {
            awaitLifecycle(sessionId)
            val gate = CompletableDeferred<Unit>()
            if (maintenanceSessions.putIfAbsent(sessionId, gate) != null) continue
            var again = false
            var reattached = false
            try {
                val token = commands.claimReconfigure(sessionId)
                if (token == 0L) return
                try {
                    var draftHandleToRefresh: RuntimeHandle? = null
                    mutex.withLock {
                        if (!commands.ownsReconfigure(sessionId, token)) return@withLock
                        val handle = handles[sessionId] ?: return@withLock
                        val workspace = handle.botId?.let { workspaceOrNull(it) }
                        val desiredCwd = if (workspace != null && workspace.remote == null) {
                            resolveWorkingDir(workspace)
                        } else {
                            handle.cwd
                        }
                        if (!forceReattach && !isPersistedSession(handle) && handle.cwd == desiredCwd) {
                            draftHandleToRefresh = handle
                            return@withLock
                        }
                        val cwd = desiredCwd
                        val file = handle.session.sessionFile
                        val botId = handle.botId
                        val selected = lastOpenedSessionId == sessionId
                        val lastActiveAt = handle.lastActiveAt
                        detach(sessionId, keepReconfigure = true, reason = SessionCloseReason.Reconfigure)
                        val reopened = attach(cwd, file, botId)
                        reopened.lastActiveAt = lastActiveAt
                        if (selected) lastOpenedSessionId = reopened.session.sessionId
                        reattached = true
                    }
                    draftHandleToRefresh?.let { draft ->
                        runCatching { syncHandleModel(draft, forceDefaultForDraft = true) }
                        runCatching { draft.session.refreshTools() }
                        runCatching { mcp.reloadHandle(draft) }
                    }
                } finally {
                    again = commands.releaseReconfigure(sessionId, token)
                }
            } finally {
                maintenanceSessions.remove(sessionId, gate)
                gate.complete(Unit)
            }
            if (reattached) sweepIdleHandles()
            if (!again) return
        }
    }

    suspend fun reconfigureAll() = withContext(Dispatchers.IO) {
        val sessionIds = mutex.withLock { handles.keys.toList() }
        for (sessionId in sessionIds) {
            runCatching { reconfigureSession(sessionId) }
                .onFailure { logError(TAG, "reconfigure failed session=$sessionId", it) }
        }
        emitListChanged()
    }

    suspend fun reconfigureBot(botId: String) = withContext(Dispatchers.IO) {
        val sessionId = mutex.withLock {
            botSessionIds[botId] ?: handles.values.firstOrNull { it.botId == botId }?.session?.sessionId
        } ?: return@withContext
        runCatching { reconfigureSession(sessionId) }
            .onFailure { logError(TAG, "reconfigureBot failed bot=$botId session=$sessionId", it) }
        emitListChanged()
    }

    suspend fun syncCustomProviders(providers: List<Provider>) = withContext(Dispatchers.IO) {
        val nextIds = providers.mapTo(mutableSetOf()) { it.id }
        val removed = lastCustomProviderIds - nextIds
        lastCustomProviderIds = nextIds
        if (providers.isNotEmpty()) {
            val snapshot = mutex.withLock { handles.values.toList() }
            for (handle in snapshot) {
                for (provider in providers) handle.session.registerProvider(provider)
            }
        }
        if (removed.isNotEmpty()) {
            reconfigureAll()
        }
    }

    private suspend fun awaitLifecycle(sessionId: String) {
        while (true) {
            val closing = closingSessions[sessionId]
            val maintaining = maintenanceSessions[sessionId]
            if (closing == null && maintaining == null) return
            closing?.await()
            maintaining?.await()
        }
    }

    private suspend fun residentHandle(sessionId: String): RuntimeHandle? =
        mutex.withLock { handles[sessionId] }

    private suspend fun reconnect(sessionId: String): RuntimeHandle? {
        val targetBotId = botIdForSession(sessionId)
            ?: AgentRuntime.parseBotSessionId(sessionId)
            ?: return null
        val opened = runCatching { openBotSession(targetBotId) }.getOrNull() ?: return null
        if (opened.sessionId != sessionId) return null
        return mutex.withLock { handles[opened.sessionId] }
    }

    internal suspend fun sweepIdleHandles() {
        val victims = mutex.withLock { evictionVictimsLocked() }
        for (sessionId in victims) {
            val gate = CompletableDeferred<Unit>()
            val handle = mutex.withLock {
                val current = handles[sessionId] ?: return@withLock null
                if (!evictableLocked(sessionId, current)) return@withLock null
                val removed = detachLocked(sessionId) ?: return@withLock null
                closingSessions[sessionId] = gate
                removed.session.sessionFile?.let { closingFiles[it] = gate }
                removed
            } ?: continue
            val file = handle.session.sessionFile
            try {
                closeHandle(handle, SessionCloseReason.Idle)
            } finally {
                closingSessions.remove(sessionId)
                if (file != null) closingFiles.remove(file)
                gate.complete(Unit)
                publishBusy()
                clearActiveRun(sessionId)
            }
        }
    }

    private suspend fun attach(cwd: String, file: String?, botId: String?): RuntimeHandle {
        if (botId != null) {
            botSessionIds[botId]?.let { existingId ->
                handles[existingId]?.let { return it }
            }
        }
        val existing = if (file != null) {
            handles.values.firstOrNull { it.cwd == cwd && it.session.sessionFile == file }
        } else {
            null
        }
        if (existing != null) return existing

        val engine = engineFactory(File(cwd), botId)
        val config = resolveDefaultModel(botId, cwd)
        val session = engine.create(file, config)
        val sessionId = session.sessionId
        val handle = RuntimeHandle(
            engine = engine,
            session = session,
            cwd = cwd,
            state = commands.attach(sessionId),
            botId = botId,
            onPendingChange = pendingInputsStore?.let { store -> { snap -> store.save(sessionId, snap) } },
        )
        runCatching { syncHandleModel(handle, forceDefaultForDraft = false) }
        pendingInputsStore?.get(sessionId)?.let { restored ->
            handle.pending.restore(restored)
        }
        handles[sessionId] = handle
        if (botId != null) {
            sessionIdToBotId.entries.removeIf { it.value == botId && it.key != sessionId }
            botSessionIds[botId] = sessionId
            sessionIdToBotId[sessionId] = botId
        }
        handle.unsubscribe = session.subscribe { event -> translator.onSessionEvent(handle, event) }
        mcp.logState(handle, "attach")
        return handle
    }

    private suspend fun detach(
        sessionId: String,
        forget: Boolean = false,
        keepReconfigure: Boolean = false,
        reason: SessionCloseReason = SessionCloseReason.Closed,
        captureMemory: Boolean = true,
    ): RuntimeHandle? {
        val handle = detachLocked(sessionId, forget, keepReconfigure) ?: return null
        closeHandle(handle, reason, captureMemory)
        publishBusy()
        clearActiveRun(sessionId)
        return handle
    }

    internal suspend fun syncHandleModel(handle: RuntimeHandle, forceDefaultForDraft: Boolean) {
        if (handle.session.model.provider.equals("remote", ignoreCase = true)) return
        val botId = handle.botId
        if (botId != null && workspaceOrNull(botId)?.remote != null) return
        val dir = providers ?: return
        val configured = configuredProviderIds?.invoke()
        if (forceDefaultForDraft) {
            if (configured != null && configured.isEmpty()) return
        } else {
            if (configured == null || configured.isEmpty()) return
            if (handle.session.model.provider in configured) return
        }
        var desired = resolveDefaultModel(botId, handle.cwd)
        if (configured != null && desired.providerId !in configured) {
            val fallbackSummary = dir.summaries.firstOrNull {
                it.id in configured && dir.models(it.id).isNotEmpty()
            } ?: return
            val fallbackOption = dir.models(fallbackSummary.id).firstOrNull() ?: return
            desired = ModelConfig(
                providerId = fallbackSummary.id,
                modelId = fallbackOption.id,
                thinkingLevel = fallbackOption.thinkingLevels.resolveThinkingLevel(ThinkingLevel.OFF),
            )
        }
        val resolved = dir.resolveConfig(desired)
        val sdkModel = dir.sdkModel(resolved.providerId, resolved.modelId) ?: return
        if (handle.session.model.provider != resolved.providerId ||
            handle.session.model.id != resolved.modelId ||
            thinkingLevelOf(handle.session.thinkingLevel) != resolved.thinkingLevel
        ) {
            handle.session.setModel(sdkModel, resolved.thinkingLevel.runtimeValue())
        }
    }

    private fun detachLocked(
        sessionId: String,
        forget: Boolean = false,
        keepReconfigure: Boolean = false,
    ): RuntimeHandle? {
        if (lastOpenedSessionId == sessionId) lastOpenedSessionId = null
        val handle = handles.remove(sessionId)
        if (forget) {
            if (handle?.botId != null) {
                botSessionIds.remove(handle.botId, sessionId)
            }
            sessionIdToBotId.remove(sessionId)
        }
        commands.detach(sessionId, keepReconfigure)
        if (forget) commands.forget(sessionId)
        return handle
    }

    private suspend fun closeHandle(
        handle: RuntimeHandle,
        reason: SessionCloseReason,
        captureMemory: Boolean = true,
    ) {
        handle.unsubscribe?.invoke()
        handle.unsubscribe = null
        val sessionId = handle.session.sessionId
        if (captureMemory) {
            handle.session.close()
        } else {
            handle.session.closeWithoutMemory()
        }
        runCatching { onSessionClosed(sessionId, reason) }
    }

    private fun isPersistedSession(handle: RuntimeHandle): Boolean {
        val path = handle.session.sessionFile ?: return false
        val file = File(path)
        return file.isFile && file.length() > 0L
    }

    private fun evictionVictimsLocked(): List<String> {
        val now = clock()
        val entries = handles.map { (sessionId, handle) -> budgetEntryLocked(sessionId, handle, now) }
        return HandleBudget.decideEvictions(entries, now)
    }

    private fun evictableLocked(sessionId: String, handle: RuntimeHandle): Boolean {
        val now = clock()
        val entry = budgetEntryLocked(sessionId, handle, now)
        if (entry.busy || entry.reconfiguring || entry.keepAlive || entry.selected) return false
        return now - handle.lastActiveAt > HandleBudget.IDLE_TTL_MS
    }

    private fun budgetEntryLocked(sessionId: String, handle: RuntimeHandle, now: Long): HandleBudget.Entry {
        val snapshot = commands.snapshot(sessionId)
        return HandleBudget.Entry(
            sessionId = sessionId,
            lastActiveAt = handle.lastActiveAt,
            busy = snapshot?.busy == true || snapshot?.runId != null,
            reconfiguring = snapshot?.reconfiguring == true || maintenanceSessions.containsKey(sessionId),
            keepAlive = !isPersistedSession(handle) || keepAliveSafely(sessionId),
            selected = sessionId == lastOpenedSessionId,
        )
    }

    private fun keepAliveSafely(sessionId: String): Boolean =
        try {
            keepHandleAlive(sessionId)
        } catch (_: Exception) {
            true
        }
}
