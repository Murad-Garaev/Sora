package io.github.sadami3066.sora.runtime

import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

sealed interface GoalMutationResult {
    data class Ok(val view: GoalView) : GoalMutationResult

    data class Error(val message: String) : GoalMutationResult
}

class GoalService(
    private val directory: File? = null,
) : GoalController, GoalDriver {
    private data class StallTracker(
        val lastDigest: String? = null,
        val streak: Int = 0,
    )

    private val mutex = Mutex()
    private val persisted: MutableMap<String, Goal> = mutableMapOf()
    private val armedSessions = mutableSetOf<String>()
    private val turnSources = ConcurrentHashMap<String, TurnSource>()
    private val consecutiveFailures = mutableMapOf<String, Int>()
    private val stallTrackers = mutableMapOf<String, StallTracker>()
    private val stateFile: File? = directory?.let { File(it, FILE_NAME) }
    private val goalsState = MutableStateFlow<Map<String, GoalView>>(emptyMap())
    private val terminalEventsBuffer = MutableSharedFlow<GoalTerminalEvent>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val goals: StateFlow<Map<String, GoalView>> = goalsState.asStateFlow()
    override val terminalEvents: SharedFlow<GoalTerminalEvent> = terminalEventsBuffer.asSharedFlow()

    init {
        loadFromDisk()
        goalsState.value = views()
    }

    override suspend fun create(sessionId: String, objective: String, maxRounds: Int?): GoalView? = mutex.withLock {
        val trimmed = objective.trim()
        if (trimmed.isEmpty()) return@withLock null
        val now = System.currentTimeMillis()
        persisted[sessionId] = Goal(
            id = newGoalId(),
            revision = 1,
            objective = trimmed,
            phase = GoalPhase.ACTIVE,
            roundsStarted = 0,
            maxRounds = normalizeMaxRounds(maxRounds),
            createdAt = now,
            updatedAt = now,
        )
        armedSessions += sessionId
        consecutiveFailures.remove(sessionId)
        stallTrackers.remove(sessionId)
        persistLocked()
        goalsState.value = views()
        goalsState.value[sessionId]
    }

    override suspend fun edit(sessionId: String, objective: String): GoalView? =
        edit(sessionId, objective, null)

    suspend fun edit(sessionId: String, objective: String?, maxRounds: Int?): GoalView? = mutex.withLock {
        val goal = persisted[sessionId] ?: return@withLock null
        editLocked(sessionId, goal, objective, maxRounds)
    }

    suspend fun editChecked(
        sessionId: String,
        expectedGoalId: String,
        expectedRevision: Int,
        objective: String?,
        maxRounds: Int?,
    ): GoalMutationResult = mutex.withLock {
        val goal = verifyCasLocked(sessionId, expectedGoalId, expectedRevision)
            ?: return@withLock casErrorLocked(sessionId, expectedGoalId, expectedRevision)
        val updated = editLocked(sessionId, goal, objective, maxRounds)
            ?: return@withLock GoalMutationResult.Error("The goal could not be edited. The objective must not be blank.")
        GoalMutationResult.Ok(updated)
    }

    private fun editLocked(sessionId: String, goal: Goal, objective: String?, maxRounds: Int?): GoalView? {
        val trimmed = objective?.trim()
        if (objective != null && trimmed.isNullOrEmpty()) return null
        if (trimmed == null && maxRounds == null) return null
        return updateGoal(
            sessionId,
            goal.copy(
                objective = trimmed ?: goal.objective,
                maxRounds = maxRounds?.let(::normalizeMaxRounds) ?: goal.maxRounds,
                revision = goal.revision + 1,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    override suspend fun pause(sessionId: String): GoalView? = mutex.withLock {
        val goal = persisted[sessionId] ?: return@withLock null
        pauseLocked(sessionId, goal)
    }

    suspend fun pauseChecked(
        sessionId: String,
        expectedGoalId: String,
        expectedRevision: Int,
    ): GoalMutationResult = mutex.withLock {
        val goal = verifyCasLocked(sessionId, expectedGoalId, expectedRevision)
            ?: return@withLock casErrorLocked(sessionId, expectedGoalId, expectedRevision)
        GoalMutationResult.Ok(pauseLocked(sessionId, goal))
    }

    private fun pauseLocked(sessionId: String, goal: Goal): GoalView {
        armedSessions -= sessionId
        consecutiveFailures.remove(sessionId)
        return updateGoal(
            sessionId,
            goal.copy(
                phase = GoalPhase.PAUSED,
                revision = goal.revision + 1,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    override suspend fun resume(sessionId: String): GoalView? = resume(sessionId, 0)

    override suspend fun resume(sessionId: String, extraRounds: Int): GoalView? = mutex.withLock {
        val goal = persisted[sessionId] ?: return@withLock null
        resumeLocked(sessionId, goal, extraRounds).let { (it as? GoalMutationResult.Ok)?.view }
    }

    override suspend fun resumeGoal(sessionId: String, extraRounds: Int?): GoalView? =
        resume(sessionId, extraRounds ?: 0)

    suspend fun resumeChecked(
        sessionId: String,
        expectedGoalId: String,
        expectedRevision: Int,
        extraRounds: Int = 0,
    ): GoalMutationResult = mutex.withLock {
        val goal = verifyCasLocked(sessionId, expectedGoalId, expectedRevision)
            ?: return@withLock casErrorLocked(sessionId, expectedGoalId, expectedRevision)
        resumeLocked(sessionId, goal, extraRounds)
    }

    private fun resumeLocked(sessionId: String, goal: Goal, extraRounds: Int): GoalMutationResult {
        if (goal.phase == GoalPhase.COMPLETE) {
            return GoalMutationResult.Error("The goal is already complete.")
        }
        if (goal.phase == GoalPhase.ACTIVE && sessionId in armedSessions) {
            return GoalMutationResult.Error("The goal is already active. Use goal(action=get) to read its state.")
        }
        val nextMaxRounds = if (extraRounds > 0) {
            val base = maxOf(goal.maxRounds, goal.roundsStarted)
            (base + extraRounds).coerceAtMost(MAX_MAX_ROUNDS)
        } else {
            goal.maxRounds
        }
        if (nextMaxRounds > 0 && goal.roundsStarted >= nextMaxRounds) {
            return GoalMutationResult.Error(
                "The goal has no rounds left (${goal.roundsStarted} of $nextMaxRounds used). Raise maxRounds or pass extraRounds before resuming.",
            )
        }
        armedSessions += sessionId
        consecutiveFailures.remove(sessionId)
        stallTrackers.remove(sessionId)
        val view = updateGoal(
            sessionId,
            goal.copy(
                phase = GoalPhase.ACTIVE,
                maxRounds = nextMaxRounds,
                blockedReason = null,
                revision = goal.revision + 1,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        return GoalMutationResult.Ok(view)
    }

    override suspend fun complete(sessionId: String): GoalView? = mutex.withLock {
        val goal = persisted[sessionId] ?: return@withLock null
        completeLocked(sessionId, goal, null).let { (it as? GoalMutationResult.Ok)?.view }
    }

    suspend fun completeChecked(
        sessionId: String,
        expectedGoalId: String,
        expectedRevision: Int,
        summary: String? = null,
    ): GoalMutationResult = mutex.withLock {
        val goal = verifyCasLocked(sessionId, expectedGoalId, expectedRevision)
            ?: return@withLock casErrorLocked(sessionId, expectedGoalId, expectedRevision)
        completeLocked(sessionId, goal, summary)
    }

    private fun completeLocked(sessionId: String, goal: Goal, summary: String? = null): GoalMutationResult {
        if (goal.phase == GoalPhase.COMPLETE) {
            return GoalMutationResult.Error("The goal is already complete.")
        }
        armedSessions -= sessionId
        consecutiveFailures.remove(sessionId)
        stallTrackers.remove(sessionId)
        val cleanSummary = summary?.trim()?.takeIf { it.isNotEmpty() }
        val updated = goal.copy(
            phase = GoalPhase.COMPLETE,
            blockedReason = null,
            completionSummary = cleanSummary,
            revision = goal.revision + 1,
            updatedAt = System.currentTimeMillis(),
        )
        val view = updateGoal(sessionId, updated)
        terminalEventsBuffer.tryEmit(
            GoalTerminalEvent(
                sessionId = sessionId,
                objective = updated.objective,
                completed = true,
                summary = updated.completionSummary,
            ),
        )
        return GoalMutationResult.Ok(view)
    }

    override suspend fun clear(sessionId: String) = mutex.withLock {
        val armedRemoved = armedSessions.remove(sessionId)
        consecutiveFailures.remove(sessionId)
        stallTrackers.remove(sessionId)
        val removed = persisted.remove(sessionId) != null
        if (armedRemoved || removed) {
            persistLocked()
            goalsState.value = views()
        }
    }

    suspend fun block(sessionId: String, reason: String): GoalView? = mutex.withLock {
        val goal = persisted[sessionId] ?: return@withLock null
        blockLocked(sessionId, goal, reason).let { (it as? GoalMutationResult.Ok)?.view }
    }

    suspend fun blockChecked(
        sessionId: String,
        expectedGoalId: String,
        expectedRevision: Int,
        reason: String,
    ): GoalMutationResult = mutex.withLock {
        val goal = verifyCasLocked(sessionId, expectedGoalId, expectedRevision)
            ?: return@withLock casErrorLocked(sessionId, expectedGoalId, expectedRevision)
        blockLocked(sessionId, goal, reason)
    }

    private fun blockLocked(sessionId: String, goal: Goal, reason: String): GoalMutationResult {
        if (goal.phase != GoalPhase.ACTIVE) {
            return GoalMutationResult.Error("The goal is not active (current phase: ${goal.phase.name}).")
        }
        val trimmed = reason.trim()
        if (trimmed.isEmpty()) {
            return GoalMutationResult.Error("blockedReason must not be blank.")
        }
        armedSessions -= sessionId
        consecutiveFailures.remove(sessionId)
        stallTrackers.remove(sessionId)
        val updated = goal.copy(
            phase = GoalPhase.BLOCKED,
            blockedReason = trimmed,
            revision = goal.revision + 1,
            updatedAt = System.currentTimeMillis(),
        )
        val view = updateGoal(sessionId, updated)
        terminalEventsBuffer.tryEmit(
            GoalTerminalEvent(
                sessionId = sessionId,
                objective = updated.objective,
                completed = false,
                blockedReason = trimmed,
            ),
        )
        return GoalMutationResult.Ok(view)
    }

    override suspend fun noteTurn(sessionId: String, source: TurnSource) {
        turnSources[sessionId] = source
    }

    override fun noteTurnSync(sessionId: String, source: TurnSource) {
        turnSources[sessionId] = source
    }

    fun currentTurnSource(sessionId: String): TurnSource? = turnSources[sessionId]

    override suspend fun nextRound(sessionId: String, source: TurnSource, succeeded: Boolean): GoalRound? =
        nextRound(
            sessionId = sessionId,
            source = source,
            succeeded = succeeded,
            retryableFailure = false,
            hadToolCalls = true,
            responseDigest = null,
        )

    override suspend fun nextRound(
        sessionId: String,
        source: TurnSource,
        succeeded: Boolean,
        retryableFailure: Boolean,
        hadToolCalls: Boolean,
        responseDigest: String?,
    ): GoalRound? = mutex.withLock {
        val goal = persisted[sessionId] ?: return@withLock null
        if (goal.phase != GoalPhase.ACTIVE || sessionId !in armedSessions) return@withLock null
        if (!succeeded) {
            if (source == TurnSource.GOAL || source == TurnSource.RETRY) {
                val failures = (consecutiveFailures[sessionId] ?: 0) + 1
                if (retryableFailure && failures < MAX_CONSECUTIVE_TRANSIENT_FAILURES) {
                    consecutiveFailures[sessionId] = failures
                    return@withLock null
                }
                consecutiveFailures.remove(sessionId)
                armedSessions -= sessionId
                updateGoal(
                    sessionId,
                    goal.copy(
                        phase = GoalPhase.PAUSED,
                        revision = goal.revision + 1,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            return@withLock null
        }
        consecutiveFailures.remove(sessionId)
        if (goal.maxRounds > 0 && goal.roundsStarted >= goal.maxRounds) {
            blockOnRoundLimit(sessionId, goal)
            return@withLock null
        }
        val stallNudge = if (source == TurnSource.GOAL) {
            val prev = stallTrackers[sessionId] ?: StallTracker()
            val normalizedDigest = responseDigest?.trim()?.take(240)?.takeIf { it.isNotEmpty() }
            val stalledThisRound = !hadToolCalls || (normalizedDigest != null && normalizedDigest == prev.lastDigest)
            val nextStreak = if (stalledThisRound) prev.streak + 1 else 0
            stallTrackers[sessionId] = StallTracker(lastDigest = normalizedDigest, streak = nextStreak)
            nextStreak >= STALL_NUDGE_THRESHOLD
        } else {
            stallTrackers.remove(sessionId)
            false
        }
        proposal(goal, stallNudge = stallNudge)
    }

    override suspend fun commitRound(sessionId: String, goalId: String, revision: Long): GoalRound? =
        mutex.withLock {
            val goal = persisted[sessionId] ?: return@withLock null
            if (goal.id != goalId || goal.revision.toLong() != revision) return@withLock null
            if (goal.phase != GoalPhase.ACTIVE) return@withLock null
            if (goal.maxRounds > 0 && goal.roundsStarted >= goal.maxRounds) {
                blockOnRoundLimit(sessionId, goal)
                return@withLock null
            }
            val round = goal.roundsStarted + 1
            val updated = goal.copy(
                roundsStarted = round,
                revision = goal.revision + 1,
                updatedAt = System.currentTimeMillis(),
            )
            updateGoal(sessionId, updated)
            val stallNudge = (stallTrackers[sessionId]?.streak ?: 0) >= STALL_NUDGE_THRESHOLD
            GoalRound(
                round = round,
                maxRounds = updated.maxRounds,
                prompt = roundPrompt(updated.objective, round, updated.maxRounds, stallNudge),
                objective = updated.objective,
                goalId = updated.id,
                revision = updated.revision.toLong(),
            )
        }

    private fun proposal(goal: Goal, stallNudge: Boolean = false): GoalRound {
        val round = goal.roundsStarted + 1
        return GoalRound(
            round = round,
            maxRounds = goal.maxRounds,
            prompt = roundPrompt(goal.objective, round, goal.maxRounds, stallNudge),
            objective = goal.objective,
            goalId = goal.id,
            revision = goal.revision.toLong(),
        )
    }

    private fun blockOnRoundLimit(sessionId: String, goal: Goal) {
        armedSessions -= sessionId
        consecutiveFailures.remove(sessionId)
        stallTrackers.remove(sessionId)
        val updated = goal.copy(
            phase = GoalPhase.BLOCKED,
            blockedReason = ROUND_LIMIT_REASON,
            revision = goal.revision + 1,
            updatedAt = System.currentTimeMillis(),
        )
        updateGoal(sessionId, updated)
        terminalEventsBuffer.tryEmit(
            GoalTerminalEvent(
                sessionId = sessionId,
                objective = updated.objective,
                completed = false,
                blockedReason = ROUND_LIMIT_REASON,
            ),
        )
    }

    override suspend fun pauseOnStop(sessionId: String) {
        mutex.withLock {
            val goal = persisted[sessionId] ?: return@withLock
            if (goal.phase != GoalPhase.ACTIVE) return@withLock
            pauseLocked(sessionId, goal)
        }
    }

    override suspend fun pauseSessions(sessionIds: Collection<String>) {
        if (sessionIds.isEmpty()) return
        mutex.withLock {
            var changed = false
            val now = System.currentTimeMillis()
            for (sessionId in sessionIds) {
                val goal = persisted[sessionId] ?: continue
                if (goal.phase != GoalPhase.ACTIVE && sessionId !in armedSessions) continue
                armedSessions -= sessionId
                consecutiveFailures.remove(sessionId)
                persisted[sessionId] = goal.copy(
                    phase = if (goal.phase == GoalPhase.ACTIVE) GoalPhase.PAUSED else goal.phase,
                    revision = goal.revision + 1,
                    updatedAt = now,
                )
                changed = true
            }
            if (changed) {
                persistLocked()
                goalsState.value = views()
            }
        }
    }

    override suspend fun clearSession(sessionId: String) {
        mutex.withLock {
            val armedRemoved = armedSessions.remove(sessionId)
            turnSources.remove(sessionId)
            consecutiveFailures.remove(sessionId)
            stallTrackers.remove(sessionId)
            val removed = persisted.remove(sessionId) != null
            if (armedRemoved || removed) {
                persistLocked()
                goalsState.value = views()
            }
        }
    }

    override suspend fun armedActiveSessionIds(): List<String> = mutex.withLock {
        persisted.entries
            .filter { (sid, goal) -> goal.phase == GoalPhase.ACTIVE && sid in armedSessions }
            .sortedBy { it.value.updatedAt }
            .map { it.key }
    }

    fun hasActiveArmedGoals(): Boolean =
        goalsState.value.values.any { it.goal.phase == GoalPhase.ACTIVE && it.armed }

    /**
     * Compact prompt anchor injected into every turn of a session with a non-complete goal so
     * context compaction never loses track of the current objective or round budget.
     */
    fun formatActiveGoalAnchor(sessionId: String): String? {
        val view = goalsState.value[sessionId] ?: return null
        val goal = view.goal
        if (goal.phase == GoalPhase.COMPLETE) return null
        return buildString {
            appendLine("Objective: ${goal.objective}")
            val phaseLabel = if (goal.phase == GoalPhase.ACTIVE && !view.armed) "PAUSED" else goal.phase.name
            appendLine("Phase: $phaseLabel | goalId: ${goal.id}")
            goal.blockedReason?.takeIf { it.isNotBlank() }?.let { appendLine("Blocked reason: $it") }
            if (goal.phase == GoalPhase.ACTIVE && view.armed) {
                append("Call goal(action=complete) once the objective is genuinely achieved, or goal(action=blocked) with a concrete reason if an external blocker prevents progress.")
            }
        }.trimEnd()
    }

    private fun verifyCasLocked(sessionId: String, expectedGoalId: String, expectedRevision: Int): Goal? {
        val goal = persisted[sessionId] ?: return null
        if (goal.id != expectedGoalId || goal.revision != expectedRevision) return null
        return goal
    }

    private fun casErrorLocked(sessionId: String, expectedGoalId: String, expectedRevision: Int): GoalMutationResult.Error {
        val goal = persisted[sessionId]
            ?: return GoalMutationResult.Error("No goal exists for this session. Use goal with action=create first.")
        if (goal.id != expectedGoalId) {
            return GoalMutationResult.Error("goalId does not match the current goal (${goal.id}).")
        }
        return GoalMutationResult.Error(
            "revision does not match the current goal revision (${goal.revision}). Call goal with action=get again.",
        )
    }

    private fun updateGoal(sessionId: String, goal: Goal): GoalView {
        persisted[sessionId] = goal
        persistLocked()
        goalsState.value = views()
        return goalsState.value.getValue(sessionId)
    }

    private fun views(): Map<String, GoalView> = persisted.entries.associate { (sessionId, goal) ->
        sessionId to GoalView(goal, sessionId in armedSessions)
    }

    private fun persistLocked() {
        val target = stateFile ?: return
        val root = buildJsonObject {
            put("schemaVersion", SCHEMA_VERSION)
            putJsonArray("entries") {
                persisted.forEach { (sessionId, goal) ->
                    add(
                        buildJsonObject {
                            put("sessionId", sessionId)
                            put("armed", sessionId in armedSessions)
                            put("id", goal.id)
                            put("revision", goal.revision)
                            put("objective", goal.objective)
                            put("phase", goal.phase.name)
                            put("roundsStarted", goal.roundsStarted)
                            put("maxRounds", goal.maxRounds)
                            goal.blockedReason?.let { put("blockedReason", it) }
                            goal.completionSummary?.let { put("completionSummary", it) }
                            put("createdAt", goal.createdAt)
                            put("updatedAt", goal.updatedAt)
                        },
                    )
                }
            }
        }
        runCatching { AtomicFileIo.writeTextAtomicallySync(target, root.toString()) }
            .onFailure { logWarn(TAG, "failed to persist goals", it) }
    }

    private fun loadFromDisk() {
        val target = stateFile ?: return
        if (!target.isFile) return
        val text = runCatching { target.readText() }.getOrNull() ?: return
        if (text.isBlank()) return
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: run {
            AtomicFileIo.quarantineCorruptFile(target)
            return
        }
        val version = (root["schemaVersion"] as? JsonPrimitive)?.intOrNull
        val entries = root["entries"] as? JsonArray
        if (version != SCHEMA_VERSION || entries == null) {
            AtomicFileIo.quarantineCorruptFile(target)
            return
        }
        entries.forEach { element ->
            val obj = element as? JsonObject ?: return@forEach
            val sessionId = (obj["sessionId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@forEach
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@forEach
            val objective = (obj["objective"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@forEach
            val phaseName = (obj["phase"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
            val phase = runCatching { GoalPhase.valueOf(phaseName) }.getOrNull() ?: return@forEach
            val goal = Goal(
                id = id,
                revision = (obj["revision"] as? JsonPrimitive)?.intOrNull ?: 1,
                objective = objective,
                phase = phase,
                roundsStarted = (obj["roundsStarted"] as? JsonPrimitive)?.intOrNull ?: 0,
                maxRounds = normalizeMaxRounds((obj["maxRounds"] as? JsonPrimitive)?.intOrNull),
                blockedReason = (obj["blockedReason"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
                completionSummary = (obj["completionSummary"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
                createdAt = (obj["createdAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
                updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
            )
            persisted[sessionId] = goal
            val armed = (obj["armed"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() == true
            if (armed && phase == GoalPhase.ACTIVE) {
                armedSessions += sessionId
            }
        }
    }

    companion object {
        private const val TAG = "GoalService"
        private const val SCHEMA_VERSION = 1
        private const val FILE_NAME = "goals.json"
        const val DEFAULT_MAX_ROUNDS = 20
        const val MIN_MAX_ROUNDS = 1
        const val MAX_MAX_ROUNDS = 100
        const val MAX_CONSECUTIVE_TRANSIENT_FAILURES = 3
        const val STALL_NUDGE_THRESHOLD = 2
        const val ROUND_LIMIT_REASON = "round-limit"

        private fun normalizeMaxRounds(maxRounds: Int?): Int = when {
            maxRounds == null || maxRounds <= 0 -> DEFAULT_MAX_ROUNDS
            else -> maxRounds.coerceIn(MIN_MAX_ROUNDS, MAX_MAX_ROUNDS)
        }

        private fun newGoalId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

        private fun roundPrompt(objective: String, round: Int, maxRounds: Int, stallNudge: Boolean = false): String =
            buildString {
                appendLine("<goal_round>")
                appendLine("Objective: $objective")
                appendLine(if (maxRounds > 0) "Round: $round/$maxRounds" else "Round: $round")
                append("Continue working toward the objective. Call goal with action=complete when it is achieved, or action=blocked with a concrete reason if an external blocker prevents further progress.")
                if (stallNudge) {
                    appendLine()
                    append("Notice: the last $STALL_NUDGE_THRESHOLD rounds showed little observable progress. Change strategy, call goal(action=complete) if done, or call goal(action=blocked) with the concrete blocker.")
                }
                appendLine()
                append("</goal_round>")
            }
    }
}
