package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.ai.RequestAbortedException
import io.github.sadami3066.sora.sdk.ai.RunSignal
import java.io.BufferedWriter
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class ForegroundOrPromotedResult(
    val promoted: Boolean,
    val jobId: String? = null,
    val output: String = "",
    val exitCode: Int? = null,
    val timedOut: Boolean = false,
    val truncated: Boolean = false,
    val logPath: String? = null,
    val startError: String? = null,
)

class JobRegistry(
    private val scope: CoroutineScope,
    private val runner: BackgroundCommandRunner? = null,
    private val notifier: suspend (sessionId: String, notice: TurnNotice, prompt: String) -> Unit,
    private val wakeEnabled: () -> Boolean = { true },
    private val runnerFactory: ((String?) -> BackgroundCommandRunner)? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxRunningPerSession: () -> Int = { MAX_RUNNING_PER_SESSION },
    private val directory: File? = null,
) : JobController {
    private val lock = Any()
    private val persistLock = Any()
    private val records = LinkedHashMap<String, Record>()
    private val jobsState = MutableStateFlow<List<JobSnapshot>>(emptyList())
    private val stateFile: File? = directory?.let { File(it, JOBS_FILE_NAME) }
    private val logsDir: File? = directory?.let { File(it, JOB_LOGS_DIR_NAME) }
    private var sequence = 0L
    private val publishLock = Any()
    private var lastPublishAt = 0L
    private var pendingPublish: Job? = null

    override val jobs: StateFlow<List<JobSnapshot>> = jobsState.asStateFlow()

    init {
        loadAndReconcileOnStartup()
    }

    fun hasRunner(): Boolean = runnerFactory != null || runner != null

    override fun start(sessionId: String, command: String, label: String): JobStart =
        start(sessionId, command, label, null)

    fun start(sessionId: String, command: String, label: String, cwd: String?): JobStart =
        startInternal(sessionId, command, label, cwd, ephemeralForeground = false).first

    private fun startInternal(
        sessionId: String,
        command: String,
        label: String,
        cwd: String?,
        ephemeralForeground: Boolean,
    ): Pair<JobStart, Record?> {
        val trimmedCommand = command.trim()
        if (trimmedCommand.isEmpty()) return JobStart(null, "command is required") to null
        if (sessionId.isBlank()) return JobStart(null, "session is required") to null
        if (!hasRunner()) return JobStart(null, "no background command runner configured") to null
        val activeRunner = runnerFor(cwd)
        val record = synchronized(lock) {
            val running = records.values.count { it.sessionId == sessionId && it.isRunning() && !it.hidden }
            val limit = maxRunningPerSession()
            if (running >= limit) {
                return JobStart(null, "too many running jobs for this session (max $limit)") to null
            }
            val id = newIdLocked()
            val logFile = if (ephemeralForeground) null else createLogFile(id)
            val created = Record(
                id = id,
                sequence = ++sequence,
                sessionId = sessionId,
                label = label.trim().ifEmpty { commandPreview(trimmedCommand) },
                command = trimmedCommand,
                startedAt = now(),
                runner = activeRunner,
                logFile = logFile,
            ).apply {
                hidden = ephemeralForeground
                if (ephemeralForeground) {
                    // Reserve wait before starting coroutine so fast commands cannot trigger notifier.
                    awaiters = 1
                }
            }
            // Attach coroutine BEFORE exposing record to prevent publish-before-attach kill race.
            val coroutine = scope.launch(start = CoroutineStart.LAZY) { execute(created) }
            created.coroutine = coroutine
            records[created.id] = created
            pruneSettledLocked()
            created
        }
        if (!ephemeralForeground) {
            publish(persist = true)
        }
        record.coroutine?.start()
        return JobStart(id = record.id, logPath = record.logFile?.absolutePath) to record
    }

    fun hasRunningWakeableJobs(sessionId: String): Boolean {
        if (!wakeEnabled()) return false
        return synchronized(lock) {
            records.values.any { it.sessionId == sessionId && it.isRunning() && !it.hidden && !it.killRequested }
        }
    }

    fun runningSnapshots(sessionId: String): List<JobSnapshot> = synchronized(lock) {
        records.values
            .filter { it.sessionId == sessionId && it.isRunning() && !it.hidden }
            .sortedWith(compareBy({ it.startedAt }, { it.sequence }))
            .map { it.snapshot() }
    }

    /**
     * Compact prompt anchor listing currently running background jobs in this session
     * so context compaction never causes the agent to lose track of live jobs.
     */
    fun formatRunningJobsAnchor(sessionId: String): String? {
        val running = runningSnapshots(sessionId)
        if (running.isEmpty()) return null
        return buildString {
            appendLine("Running background jobs in this session:")
            running.forEach { snap ->
                val logNote = snap.logPath?.let { " | log: $it" }.orEmpty()
                appendLine("- ${snap.id} (${snap.label})$logNote")
            }
            append("Inspect them with job(action=output, jobId=...) or cancel with job(action=kill, jobId=...).")
        }.trimEnd()
    }

    fun readIncremental(jobId: String): JobRead = find(jobId).readIncremental()

    fun remove(jobId: String) {
        val removed = synchronized(lock) {
            val record = records[jobId] ?: return
            if (record.isRunning()) return
            records.remove(jobId)
        }
        removed?.closeLog()
        publish(persist = true)
    }

    suspend fun runForegroundOrPromote(
        sessionId: String,
        command: String,
        label: String,
        workdir: String?,
        timeoutMs: Long,
        signal: RunSignal? = null,
    ): ForegroundOrPromotedResult {
        signal?.throwIfAborted()
        val (started, record) = startInternal(sessionId, command, label, workdir, ephemeralForeground = true)
        val jobId = started.id
        if (jobId == null || record == null) {
            return ForegroundOrPromotedResult(
                promoted = false,
                startError = started.error ?: "Failed to start command",
            )
        }
        val limit = timeoutMs.coerceAtLeast(1L)
        var waitReleased = false
        try {
            val finishedRead = try {
                coroutineScope {
                    val waiterJob = coroutineContext[Job]
                    val unsubscribe = signal?.onAbort {
                        record.change.trySend(Unit)
                        waiterJob?.cancel()
                    }
                    try {
                        withTimeoutOrNull(limit) {
                            while (record.isRunning()) {
                                signal?.throwIfAborted()
                                record.change.receive()
                            }
                            signal?.throwIfAborted()
                            record.readIncremental()
                        }
                    } finally {
                        unsubscribe?.invoke()
                    }
                }
            } catch (cancelled: CancellationException) {
                if (signal?.isAborted == true) {
                    abortEphemeralForeground(jobId, record)
                    waitReleased = true
                    throw RequestAbortedException("Operation aborted")
                }
                throw cancelled
            }
            if (signal?.isAborted == true) {
                abortEphemeralForeground(jobId, record)
                waitReleased = true
                throw RequestAbortedException("Operation aborted")
            }
            if (finishedRead != null) {
                record.endWait()
                waitReleased = true
                removeEphemeralSettled(jobId, record)
                return ForegroundOrPromotedResult(
                    promoted = false,
                    output = finishedRead.output,
                    exitCode = finishedRead.exitCode,
                    timedOut = false,
                    truncated = finishedRead.dropped,
                    logPath = finishedRead.logPath,
                )
            }
            // Allocate durable log outside record.lock to preserve lock order (Registry.lock -> Record.lock).
            val allocatedLog = createLogFile(jobId)
            var unusedAllocatedLog = false
            val (stillRunning, currentRead) = synchronized(record.lock) {
                if (record.status != JobStatus.RUNNING) {
                    record.awaited = true
                    if (record.awaiters > 0) record.awaiters -= 1
                    unusedAllocatedLog = true
                    false to record.readIncrementalLockedForPromotion()
                } else {
                    if (allocatedLog != null) record.flushRingToLogLocked(allocatedLog)
                    record.hidden = false
                    if (record.awaiters > 0) record.awaiters -= 1
                    true to record.readIncrementalLockedForPromotion()
                }
            }
            waitReleased = true
            if (unusedAllocatedLog) {
                runCatching { allocatedLog?.delete() }
            }
            if (!stillRunning || currentRead.status != JobStatus.RUNNING) {
                removeEphemeralSettled(jobId, record)
                return ForegroundOrPromotedResult(
                    promoted = false,
                    output = currentRead.output,
                    exitCode = currentRead.exitCode,
                    timedOut = false,
                    truncated = currentRead.dropped,
                    logPath = currentRead.logPath,
                )
            }
            publish(persist = true)
            return ForegroundOrPromotedResult(
                promoted = true,
                jobId = jobId,
                output = currentRead.output,
                exitCode = null,
                timedOut = true,
                truncated = currentRead.dropped,
                logPath = currentRead.logPath,
            )
        } finally {
            if (!waitReleased) {
                record.endWait()
            }
        }
    }

    private suspend fun abortEphemeralForeground(jobId: String, record: Record) {
        synchronized(record.lock) {
            record.awaited = true
            if (record.awaiters > 0) record.awaiters -= 1
        }
        kill(jobId, "Aborted by user")
        val removed = synchronized(lock) {
            val current = records[jobId]
            if (current === record && current.hidden) {
                records.remove(jobId)
            } else {
                null
            }
        }
        removed?.closeLog()
    }

    private fun removeEphemeralSettled(jobId: String, record: Record) {
        val (removed, wasHidden) = synchronized(lock) {
            val current = records[jobId]
            if (current === record && !current.isRunning()) {
                val hiddenNow = current.hidden
                records.remove(jobId) to hiddenNow
            } else {
                null to true
            }
        }
        if (removed != null) {
            removed.closeLog()
            if (!wasHidden) publish(persist = true)
        }
    }

    suspend fun awaitRead(
        jobId: String,
        wait: Boolean,
        timeoutMs: Long = DEFAULT_WAIT_MS,
        waitForExit: Boolean = false,
        signal: RunSignal? = null,
    ): JobRead {
        signal?.throwIfAborted()
        val record = find(jobId)
        if (!wait) return record.readIncremental()
        val limit = timeoutMs.coerceIn(MIN_WAIT_MS, MAX_WAIT_MS)
        val immediate = record.beginWait(waitForExit = waitForExit)
        if (immediate != null) return immediate
        val deadline = now() + limit
        try {
            val read = coroutineScope {
                val waiterJob = coroutineContext[Job]
                val unsubscribe = signal?.onAbort {
                    record.change.trySend(Unit)
                    waiterJob?.cancel()
                }
                try {
                    withTimeoutOrNull(limit) {
                        if (waitForExit) {
                            while (record.isRunning()) {
                                signal?.throwIfAborted()
                                record.change.receive()
                            }
                            signal?.throwIfAborted()
                            record.readIncremental()
                        } else {
                            var current = record.readIncremental()
                            while (current.output.isEmpty() && current.status == JobStatus.RUNNING) {
                                signal?.throwIfAborted()
                                record.change.receive()
                                signal?.throwIfAborted()
                                current = record.readIncremental()
                            }
                            if (current.status == JobStatus.RUNNING && current.output.isNotEmpty()) {
                                val remaining = (deadline - now()).coerceAtLeast(0L)
                                val debounce = minOf(OUTPUT_COALESCE_MS, remaining)
                                if (debounce > 0L) {
                                    val extra = StringBuilder(current.output)
                                    var dropped = current.dropped
                                    var latestStatus = current.status
                                    withTimeoutOrNull(debounce) {
                                        while (latestStatus == JobStatus.RUNNING) {
                                            signal?.throwIfAborted()
                                            record.change.receive()
                                            val more = record.readIncremental()
                                            if (more.output.isNotEmpty()) extra.append(more.output)
                                            dropped = dropped || more.dropped
                                            latestStatus = more.status
                                        }
                                    }
                                    val tail = record.readIncremental()
                                    if (tail.output.isNotEmpty()) extra.append(tail.output)
                                    current = JobRead(
                                        output = extra.toString(),
                                        status = tail.status,
                                        exitCode = tail.exitCode,
                                        dropped = dropped || tail.dropped,
                                        logPath = tail.logPath ?: current.logPath,
                                    )
                                }
                            }
                            current
                        }
                    }
                } finally {
                    unsubscribe?.invoke()
                }
            }
            signal?.throwIfAborted()
            return read ?: record.readIncremental()
        } catch (cancelled: CancellationException) {
            signal?.throwIfAborted()
            throw cancelled
        } finally {
            record.endWait()
        }
    }

    override suspend fun read(jobId: String): JobRead = find(jobId).readTail()

    override suspend fun kill(jobId: String, reason: String?): Boolean {
        val record = synchronized(lock) { records[jobId] } ?: return false
        val coroutine = synchronized(record.lock) {
            if (record.status != JobStatus.RUNNING) return false
            record.killRequested = true
            if (!reason.isNullOrBlank()) record.detail = reason.trim()
            record.coroutine
        }
        coroutine?.cancel()
        publish(persist = true)
        return true
    }

    override fun clearSettled() {
        clearSettled(sessionId = null)
    }

    override fun clearSettled(sessionId: String?) {
        val removed = synchronized(lock) {
            val matches = records.values.filter {
                !it.isRunning() && (sessionId == null || it.sessionId == sessionId)
            }
            matches.forEach { records.remove(it.id) }
            matches
        }
        removed.forEach { it.closeLog() }
        if (removed.isNotEmpty()) {
            publish(persist = true)
        }
    }

    override fun clearSession(sessionId: String) {
        cancelSession(sessionId)
    }

    suspend fun finishSession(sessionId: String) {
        cancelSession(sessionId).joinAll()
    }

    /**
     * Cancels only currently running jobs across all sessions during host shutdown,
     * preserving settled job history on disk.
     */
    suspend fun stopAllRunning() {
        val running = synchronized(lock) {
            records.values.filter { it.isRunning() }
        }
        val jobsToJoin = running.mapNotNull { record ->
            synchronized(record.lock) {
                record.killRequested = true
                record.awaited = true
                if (record.detail.isNullOrBlank()) record.detail = "Stopped on shutdown"
            }
            record.change.trySend(Unit)
            record.coroutine?.also { it.cancel() }
        }
        jobsToJoin.joinAll()
        publish(persist = true)
    }

    private fun cancelSession(sessionId: String): List<Job> {
        val removed = synchronized(lock) {
            val matches = records.values.filter { it.sessionId == sessionId }
            matches.forEach { records.remove(it.id) }
            matches
        }
        val running = removed.mapNotNull { record ->
            synchronized(record.lock) {
                record.killRequested = true
                record.awaited = true
            }
            record.closeLog()
            record.change.trySend(Unit)
            record.coroutine?.also { it.cancel() }
        }
        if (removed.isNotEmpty()) {
            publish(persist = true)
        }
        return running
    }

    private fun runnerFor(cwd: String?): BackgroundCommandRunner =
        runnerFactory?.invoke(cwd)
            ?: runner
            ?: error("no background command runner configured")

    private fun find(jobId: String): Record =
        synchronized(lock) { records[jobId] }
            ?: throw IllegalArgumentException("job not found: $jobId")

    private fun newIdLocked(): String {
        while (true) {
            val id = "job-" + UUID.randomUUID().toString().replace("-", "").take(8)
            if (!records.containsKey(id)) return id
        }
    }

    private fun createLogFile(jobId: String): File? {
        val dir = logsDir ?: return null
        return runCatching {
            if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) return null
            pruneLogsDirectory(dir)
            File(dir, "$jobId.log")
        }.getOrNull()
    }

    private fun pruneLogsDirectory(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        val activeNames = synchronized(lock) {
            records.values.mapNotNull { it.logFile?.name }.toSet()
        }
        var totalBytes = 0L
        var kept = 0
        for (file in files) {
            if (file.name in activeNames) {
                totalBytes += file.length()
                kept++
                continue
            }
            totalBytes += file.length()
            kept++
            if (kept > MAX_JOB_LOG_FILES || totalBytes > MAX_JOB_LOG_DIR_BYTES) {
                runCatching { file.delete() }
            }
        }
    }

    private suspend fun execute(record: Record) {
        val runner = record.runner ?: return
        val killedBeforeStart = synchronized(record.lock) { record.killRequested }
        if (killedBeforeStart) {
            settle(record, null, null, cancelled = true)
            return
        }
        try {
            val exitCode = runner.run(record.command) { chunk ->
                record.append(chunk)
                if (!record.hidden) publishOutput()
            }
            settle(record, exitCode, null, false)
        } catch (cancelled: CancellationException) {
            settle(record, null, null, true)
            throw cancelled
        } catch (error: Exception) {
            settle(record, null, error.message ?: error.toString(), false)
        }
    }

    private suspend fun settle(record: Record, exitCode: Int?, detail: String?, cancelled: Boolean) {
        val wake = wakeEnabled()
        var notify = false
        var snapshot: JobSnapshot? = null
        synchronized(record.lock) {
            if (record.status != JobStatus.RUNNING) return
            record.status = when {
                record.killRequested || cancelled -> JobStatus.KILLED
                detail != null -> JobStatus.FAILED
                exitCode == 0 -> JobStatus.DONE
                else -> JobStatus.FAILED
            }
            record.finishedAt = now()
            record.exitCode = exitCode
            if (detail != null) record.detail = detail
            record.ring.seal(SETTLED_LIMIT)
            record.closeLogLocked()
            if (record.awaiters > 0) record.awaited = true
            notify = !record.awaited && !record.killRequested && !cancelled && wake
            snapshot = record.snapshot()
            record.change.trySend(Unit)
        }
        record.coroutine = null
        val registered = synchronized(lock) {
            val present = records[record.id] === record
            if (present) pruneSettledLocked()
            present
        }
        if (!registered) return
        if (!record.hidden) {
            publish(persist = true)
        }
        if (notify) {
            val finished = snapshot ?: return
            try {
                notifier(
                    record.sessionId,
                    TurnNotice.JobFinished(record.label, finished.status == JobStatus.FAILED),
                    finishPrompt(finished),
                )
            } catch (cancelledError: CancellationException) {
                throw cancelledError
            } catch (_: Exception) {
            }
        }
    }

    private fun pruneSettledLocked() {
        val settled = records.values.filter { !it.isRunning() }
        if (settled.size <= MAX_SETTLED_RECORDS) return
        settled.sortedBy { it.sequence }
            .take(settled.size - MAX_SETTLED_RECORDS)
            .forEach { record ->
                records.remove(record.id)
                record.closeLog()
            }
    }

    private fun publish(persist: Boolean) {
        synchronized(publishLock) {
            pendingPublish?.cancel()
            pendingPublish = null
            lastPublishAt = now()
        }
        val snapshots = currentSnapshots()
        jobsState.value = snapshots
        if (persist) {
            persistLatestSnapshots()
        }
    }

    private fun currentSnapshots(): List<JobSnapshot> = synchronized(lock) {
        records.values
            .filter { !it.hidden }
            .sortedWith(compareBy({ it.startedAt }, { it.sequence }))
            .map { it.snapshot() }
    }

    private fun persistLatestSnapshots() {
        val target = stateFile ?: return
        synchronized(persistLock) {
            val snapshots = currentSnapshots()
            val running = snapshots.filter { it.status == JobStatus.RUNNING }
            val settled = snapshots.filter { it.status != JobStatus.RUNNING }.takeLast(MAX_SETTLED_RECORDS)
            val ordered = (running + settled).sortedBy { it.startedAt }
            val root = buildJsonObject {
                put("schemaVersion", JOBS_SCHEMA_VERSION)
                putJsonArray("jobs") {
                    ordered.forEach { snap ->
                        add(
                            buildJsonObject {
                                put("id", snap.id)
                                put("sessionId", snap.sessionId)
                                put("label", snap.label)
                                put("command", snap.command)
                                put("status", snap.status.name)
                                put("startedAt", snap.startedAt)
                                snap.finishedAt?.let { put("finishedAt", it) }
                                snap.exitCode?.let { put("exitCode", it) }
                                snap.detail?.let { put("detail", it) }
                                put("outputBytes", snap.outputBytes)
                                snap.logPath?.let { put("logPath", it) }
                            },
                        )
                    }
                }
            }
            runCatching { AtomicFileIo.writeTextAtomicallySync(target, root.toString()) }
                .onFailure { logWarn(JOBS_TAG, "failed to persist jobs", it) }
        }
    }

    private fun loadAndReconcileOnStartup() {
        val target = stateFile ?: return
        if (!target.isFile) return
        val text = runCatching { target.readText() }.getOrNull() ?: return
        if (text.isBlank()) return
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: run {
            AtomicFileIo.quarantineCorruptFile(target)
            return
        }
        val version = (root["schemaVersion"] as? JsonPrimitive)?.intOrNull
        val items = root["jobs"] as? JsonArray
        if (version != JOBS_SCHEMA_VERSION || items == null) {
            AtomicFileIo.quarantineCorruptFile(target)
            return
        }
        val reconciledAt = now()
        var dirty = false
        synchronized(lock) {
            items.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@forEach
                val sessionId = (obj["sessionId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@forEach
                val label = (obj["label"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val command = (obj["command"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val rawStatus = (obj["status"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val parsedStatus = runCatching { JobStatus.valueOf(rawStatus) }.getOrNull() ?: return@forEach
                val startedAt = (obj["startedAt"] as? JsonPrimitive)?.longOrNull ?: reconciledAt
                val persistedBytes = (obj["outputBytes"] as? JsonPrimitive)?.longOrNull ?: 0L
                val persistedLogPath = (obj["logPath"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                val wasRunning = parsedStatus == JobStatus.RUNNING
                if (wasRunning) dirty = true
                val rec = Record(
                    id = id,
                    sequence = ++sequence,
                    sessionId = sessionId,
                    label = label.ifBlank { commandPreview(command) },
                    command = command,
                    startedAt = startedAt,
                    runner = null,
                    logFile = persistedLogPath?.let { File(it) },
                    initialOutputBytes = persistedBytes,
                )
                rec.status = if (wasRunning) JobStatus.INTERRUPTED else parsedStatus
                rec.finishedAt = (obj["finishedAt"] as? JsonPrimitive)?.longOrNull ?: if (wasRunning) reconciledAt else null
                rec.exitCode = (obj["exitCode"] as? JsonPrimitive)?.intOrNull
                rec.detail = (obj["detail"] as? JsonPrimitive)?.contentOrNull
                    ?: if (wasRunning) "Interrupted on restart" else null
                rec.awaited = true
                records[id] = rec
            }
            pruneSettledLocked()
            jobsState.value = records.values
                .sortedWith(compareBy({ it.startedAt }, { it.sequence }))
                .map { it.snapshot() }
        }
        if (dirty) {
            persistLatestSnapshots()
        }
    }

    private fun publishOutput() {
        var scheduled: Job? = null
        synchronized(publishLock) {
            if (pendingPublish != null) return
            val wait = (PUBLISH_INTERVAL_MS - (now() - lastPublishAt)).coerceAtLeast(0L)
            val job = scope.launch(start = CoroutineStart.LAZY) {
                delay(wait)
                synchronized(publishLock) {
                    pendingPublish = null
                    lastPublishAt = now()
                }
                // Output ticks update in-memory UI state only — never trigger disk fsync!
                publish(persist = false)
            }
            pendingPublish = job
            scheduled = job
        }
        scheduled?.start()
    }

    private class Record(
        val id: String,
        val sequence: Long,
        val sessionId: String,
        val label: String,
        val command: String,
        val startedAt: Long,
        val runner: BackgroundCommandRunner?,
        var logFile: File? = null,
        private val initialOutputBytes: Long = 0L,
    ) {
        val lock = Any()
        val ring = OutputRing(initialBytes = initialOutputBytes)
        val change = Channel<Unit>(Channel.CONFLATED)
        var status = JobStatus.RUNNING
        var finishedAt: Long? = null
        var exitCode: Int? = null
        var detail: String? = null
        var cursor = 0L
        var awaiters = 0
        var awaited = false
        var killRequested = false
        @Volatile
        var hidden = false
        private var logWriter: BufferedWriter? = null
        private var logBytesWritten = 0L
        private var logTruncated = false

        @Volatile
        var coroutine: Job? = null

        fun append(chunk: String) {
            synchronized(lock) {
                ring.append(chunk)
                appendToLogLocked(chunk)
            }
            change.trySend(Unit)
        }

        fun flushRingToLogLocked(file: File) {
            if (logFile == null) {
                logFile = file
            }
            val (buffered, _) = ring.snapshot()
            if (buffered.isNotEmpty()) {
                appendToLogLocked(buffered)
            }
        }

        fun readIncrementalLockedForPromotion(): JobRead = readIncrementalLocked()

        private fun appendToLogLocked(chunk: String) {
            val file = logFile ?: return
            if (chunk.isEmpty() || logTruncated) return
            val bytes = chunk.toByteArray(Charsets.UTF_8).size
            if (logBytesWritten + bytes > MAX_JOB_LOG_BYTES) {
                runCatching {
                    ensureLogWriterLocked(file)?.let { writer ->
                        writer.write("\n[job log capped at ${MAX_JOB_LOG_BYTES / (1024 * 1024)}MB]\n")
                        writer.flush()
                    }
                }
                logTruncated = true
                return
            }
            runCatching {
                ensureLogWriterLocked(file)?.let { writer ->
                    writer.write(chunk)
                    writer.flush()
                    logBytesWritten += bytes
                }
            }
        }

        private fun ensureLogWriterLocked(file: File): BufferedWriter? {
            logWriter?.let { return it }
            return runCatching {
                file.parentFile?.mkdirs()
                file.bufferedWriter(Charsets.UTF_8).also { logWriter = it }
            }.getOrNull()
        }

        fun closeLog() {
            synchronized(lock) { closeLogLocked() }
        }

        fun closeLogLocked() {
            runCatching { logWriter?.close() }
            logWriter = null
        }

        fun isRunning(): Boolean = synchronized(lock) { status == JobStatus.RUNNING }

        fun readIncremental(): JobRead = synchronized(lock) { readIncrementalLocked() }

        fun readTail(): JobRead = synchronized(lock) {
            val (ringOutput, dropped) = ring.snapshot()
            val file = logFile
            val output = if (ringOutput.isEmpty() && file?.isFile == true && status != JobStatus.RUNNING) {
                readTailFromFile(file, SETTLED_LIMIT)
            } else {
                ringOutput
            }
            JobRead(
                output = output,
                status = status,
                exitCode = exitCode,
                dropped = dropped || logTruncated,
                logPath = logFile?.takeIf { it.isFile }?.absolutePath,
            )
        }

        fun beginWait(waitForExit: Boolean): JobRead? = synchronized(lock) {
            if (waitForExit) {
                if (status != JobStatus.RUNNING) {
                    awaited = true
                    return readIncrementalLocked()
                }
                awaiters += 1
                return null
            }
            val read = readIncrementalLocked()
            if (read.status != JobStatus.RUNNING) {
                awaited = true
                return read
            }
            if (read.output.isNotEmpty()) return read
            awaiters += 1
            null
        }

        fun endWait() {
            synchronized(lock) {
                if (awaiters > 0) awaiters -= 1
            }
        }

        fun snapshot(): JobSnapshot = synchronized(lock) {
            JobSnapshot(
                id = id,
                sessionId = sessionId,
                label = label,
                command = command,
                status = status,
                startedAt = startedAt,
                finishedAt = finishedAt,
                exitCode = exitCode,
                detail = detail,
                outputBytes = ring.totalBytes(),
                logPath = logFile?.takeIf { it.isFile }?.absolutePath,
            )
        }

        private fun readIncrementalLocked(): JobRead {
            val (output, offset, dropped) = ring.drain(cursor)
            cursor = offset
            if (status != JobStatus.RUNNING) {
                awaited = true
            }
            return JobRead(
                output = output,
                status = status,
                exitCode = exitCode,
                dropped = dropped,
                logPath = logFile?.takeIf { it.isFile }?.absolutePath,
            )
        }
    }

    private class OutputRing(initialBytes: Long = 0L) {
        private val lock = Any()
        private var buffer = if (initialBytes > 0L) ByteArray(0) else ByteArray(LIVE_LIMIT)
        private var head = 0
        private var size = 0
        private var startOffset = initialBytes
        private var endOffset = initialBytes
        private var dropped = false
        private var sealed = initialBytes > 0L

        fun append(chunk: String) {
            if (chunk.isEmpty()) return
            val bytes = chunk.toByteArray(Charsets.UTF_8)
            synchronized(lock) {
                if (sealed || buffer.isEmpty()) return
                val count = bytes.size
                val total = size + count
                if (total <= buffer.size) {
                    write(bytes, 0, count)
                } else {
                    val overflow = total - buffer.size
                    dropped = true
                    startOffset += overflow
                    if (count >= buffer.size) {
                        head = 0
                        size = 0
                        write(bytes, count - buffer.size, buffer.size)
                    } else {
                        head = (head + overflow) % buffer.size
                        size -= overflow
                        write(bytes, 0, count)
                    }
                }
                endOffset += count
            }
        }

        fun seal(limit: Int) {
            synchronized(lock) {
                sealed = true
                if (size > limit) {
                    val drop = size - limit
                    head = (head + drop) % buffer.size
                    size = limit
                    startOffset += drop
                    dropped = true
                }
                // Compact backing array to release the 256KB live ring buffer on settled jobs.
                if (buffer.size > limit) {
                    val compacted = ByteArray(size)
                    if (size > 0) {
                        val first = minOf(size, buffer.size - head)
                        System.arraycopy(buffer, head, compacted, 0, first)
                        if (size > first) System.arraycopy(buffer, 0, compacted, first, size - first)
                    }
                    buffer = compacted
                    head = 0
                }
            }
        }

        fun drain(offset: Long): Triple<String, Long, Boolean> = synchronized(lock) {
            val from = offset.coerceIn(startOffset, endOffset)
            val lost = offset < startOffset
            val count = (endOffset - from).toInt()
            val next = endOffset
            Triple(readAt(from, count), next, lost)
        }

        fun snapshot(): Pair<String, Boolean> = synchronized(lock) {
            readAt(startOffset, size) to dropped
        }

        fun totalBytes(): Long = synchronized(lock) { endOffset }

        private fun write(bytes: ByteArray, offset: Int, count: Int) {
            val tail = (head + size) % buffer.size
            val first = minOf(count, buffer.size - tail)
            System.arraycopy(bytes, offset, buffer, tail, first)
            if (count > first) System.arraycopy(bytes, offset + first, buffer, 0, count - first)
            size += count
        }

        private fun readAt(offset: Long, count: Int): String {
            if (count <= 0 || buffer.isEmpty()) return ""
            val bytes = ByteArray(count)
            val index = ((head + (offset - startOffset)) % buffer.size).toInt()
            val first = minOf(count, buffer.size - index)
            System.arraycopy(buffer, index, bytes, 0, first)
            if (count > first) System.arraycopy(buffer, 0, bytes, first, count - first)
            return decodeUtf8Clean(bytes)
        }
    }
}

private fun decodeUtf8Clean(bytes: ByteArray): String {
    var start = 0
    while (start < bytes.size && (bytes[start].toInt() and 0xC0) == 0x80) start++
    var end = bytes.size
    if (end > start) {
        // Strip truncated trailing multi-byte UTF-8 sequence if present.
        var lookback = end - 1
        while (lookback >= start && end - lookback <= 3 && (bytes[lookback].toInt() and 0xC0) == 0x80) {
            lookback--
        }
        if (lookback >= start) {
            val lead = bytes[lookback].toInt() and 0xFF
            val expectedLen = when {
                (lead and 0x80) == 0 -> 1
                (lead and 0xE0) == 0xC0 -> 2
                (lead and 0xF0) == 0xE0 -> 3
                (lead and 0xF8) == 0xF0 -> 4
                else -> 1
            }
            if (end - lookback < expectedLen) {
                end = lookback
            }
        }
    }
    if (end <= start) return ""
    return String(bytes, start, end - start, Charsets.UTF_8)
}

private fun readTailFromFile(file: File, maxBytes: Int): String = runCatching {
    val len = file.length()
    if (len <= 0L) return@runCatching ""
    val toRead = minOf(len, maxBytes.toLong()).toInt()
    java.io.RandomAccessFile(file, "r").use { raf ->
        raf.seek(len - toRead)
        val bytes = ByteArray(toRead)
        raf.readFully(bytes)
        decodeUtf8Clean(bytes)
    }
}.getOrDefault("")

private const val JOBS_TAG = "JobRegistry"
private const val JOBS_SCHEMA_VERSION = 1
private const val JOBS_FILE_NAME = "jobs.json"
private const val JOB_LOGS_DIR_NAME = "logs"
private const val MAX_RUNNING_PER_SESSION = 10
private const val MAX_SETTLED_RECORDS = 50
private const val LIVE_LIMIT = 256 * 1024
private const val SETTLED_LIMIT = 16 * 1024
private const val MAX_JOB_LOG_BYTES = 8L * 1024 * 1024
private const val MAX_JOB_LOG_FILES = 50
private const val MAX_JOB_LOG_DIR_BYTES = 64L * 1024 * 1024
private const val MIN_WAIT_MS = 1L
private const val DEFAULT_WAIT_MS = 30_000L
private const val MAX_WAIT_MS = 600_000L
private const val OUTPUT_COALESCE_MS = 350L
private const val PUBLISH_INTERVAL_MS = 100L

internal fun jobStatusText(status: JobStatus, exitCode: Int?): String = when (status) {
    JobStatus.RUNNING -> "running"
    JobStatus.DONE -> "done exit=${exitCode ?: 0}"
    JobStatus.FAILED -> exitCode?.let { "failed exit=$it" } ?: "failed"
    JobStatus.KILLED -> "killed"
    JobStatus.INTERRUPTED -> "interrupted unknown"
}

private fun finishPrompt(snapshot: JobSnapshot): String =
    "background job ${snapshot.id} (${snapshot.label}) finished " +
        "[status: ${jobStatusText(snapshot.status, snapshot.exitCode)}]; " +
        "read its output with job (action=output)." +
        (snapshot.logPath?.let { " Full log: $it" } ?: "")

private fun commandPreview(command: String): String {
    val line = command.lineSequence().firstOrNull().orEmpty().trim()
    return if (line.length <= 48) line else line.take(48)
}
