package io.github.sadami3066.sora.runtime

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class GoalPhase {
    ACTIVE,
    PAUSED,
    BLOCKED,
    COMPLETE,
}

data class Goal(
    val id: String,
    val revision: Int,
    val objective: String,
    val phase: GoalPhase,
    val roundsStarted: Int,
    val maxRounds: Int,
    val blockedReason: String? = null,
    val completionSummary: String? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

data class GoalView(
    val goal: Goal,
    val armed: Boolean,
)

data class GoalRound(
    val round: Int,
    val maxRounds: Int,
    val prompt: String,
    val objective: String = "",
    val goalId: String = "",
    val revision: Long = 0,
)

data class GoalTerminalEvent(
    val sessionId: String,
    val objective: String,
    val completed: Boolean,
    val blockedReason: String? = null,
    val summary: String? = null,
)

interface GoalController {
    val goals: StateFlow<Map<String, GoalView>>

    suspend fun create(sessionId: String, objective: String, maxRounds: Int? = null): GoalView?

    suspend fun edit(sessionId: String, objective: String): GoalView?

    suspend fun pause(sessionId: String): GoalView?

    suspend fun resume(sessionId: String): GoalView?

    suspend fun resume(sessionId: String, extraRounds: Int): GoalView? = resume(sessionId)

    suspend fun complete(sessionId: String): GoalView?

    suspend fun clear(sessionId: String)
}

interface GoalDriver {
    val terminalEvents: SharedFlow<GoalTerminalEvent>?
        get() = null

    suspend fun noteTurn(sessionId: String, source: TurnSource)

    fun noteTurnSync(sessionId: String, source: TurnSource) {}

    suspend fun nextRound(sessionId: String, source: TurnSource, succeeded: Boolean): GoalRound?

    suspend fun nextRound(
        sessionId: String,
        source: TurnSource,
        succeeded: Boolean,
        retryableFailure: Boolean,
        hadToolCalls: Boolean,
        responseDigest: String?,
    ): GoalRound? = nextRound(sessionId, source, succeeded)

    suspend fun commitRound(sessionId: String, goalId: String, revision: Long): GoalRound?

    suspend fun resumeGoal(sessionId: String, extraRounds: Int? = null): GoalView? = null

    suspend fun pauseOnStop(sessionId: String)

    suspend fun pauseSessions(sessionIds: Collection<String>) {}

    suspend fun clearSession(sessionId: String)

    suspend fun armedActiveSessionIds(): List<String> = emptyList()
}
