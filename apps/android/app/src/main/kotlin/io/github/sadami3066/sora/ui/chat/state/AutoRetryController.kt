package io.github.sadami3066.sora.ui.chat.state

import io.github.sadami3066.sora.conversation.ConversationState
import io.github.sadami3066.sora.conversation.ConversationStore
import io.github.sadami3066.sora.conversation.ConversationStrings
import io.github.sadami3066.sora.conversation.cancelRetry
import io.github.sadami3066.sora.conversation.finishWithError
import io.github.sadami3066.sora.conversation.markRetryScheduled
import io.github.sadami3066.sora.conversation.markRetryingTail
import io.github.sadami3066.sora.runtime.AgentRuntime
import io.github.sadami3066.sora.runtime.AssistantRole
import io.github.sadami3066.sora.runtime.MessageStatus
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SessionModelSnapshot
import io.github.sadami3066.sora.ui.common.chat.ChatUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch



internal class AutoRetryController(
    private val scope: CoroutineScope,
    private val store: ConversationStore,
    private val isActive: (String) -> Boolean,
    private val runtime: AgentRuntime,
    enabledFlow: Flow<Boolean>,
    private val canRetry: (String) -> Boolean,
    private val awaitSession: suspend (String) -> Unit,
    private val onBegin: (String) -> Unit = {},
    private val onActiveError: (String, ConversationState, String?) -> Unit = { _, _, _ -> },
    private val onFailure: (String, String?) -> Unit = { _, _ -> },
    private val now: () -> Long = System::currentTimeMillis,
    private val delayMillis: Long = 2_000L,
    private val maxAttempts: Int = 3,
) {
    private data class RetryState(
        val attempts: Int,
        val token: Any?,
        val retiredRunId: String?,
        val job: Job?,
    )

    private val states = mutableMapOf<String, RetryState>()
    private var enabled = false

    init {
        scope.launch { enabledFlow.collect { enabled = it } }
    }

    fun attempts(sessionId: String): Int = states[sessionId]?.attempts ?: 0

    fun isRetrying(sessionId: String): Boolean = states[sessionId]?.job?.isActive == true

    fun onActivityChanged(runId: String): Boolean = states.values.any { it.retiredRunId == runId }

    fun onRunFailed(sessionId: String, runId: String, error: String): Boolean {
        if (!enabled || !canRetry(error)) return false
        val previous = states[sessionId]
        val attempt = (previous?.attempts ?: 0) + 1
        if (attempt > maxAttempts) {
            clear(sessionId)
            return false
        }
        previous?.job?.cancel()
        val token = Any()
        val job = scope.launch {
            store.updateIfPresent(sessionId) { it.markRetryScheduled(attempt, now()) }
            val backoffMs = (delayMillis * (1L shl (attempt - 1).coerceAtMost(3))).coerceAtLeast(1L)
            delay(backoffMs)
            if (states[sessionId]?.token !== token) return@launch
            if (!awaitIdle(sessionId, token)) {
                if (states[sessionId]?.token !== token) return@launch
                store.updateIfPresent(sessionId) { it.cancelRetry(now()) }
                states[sessionId] = RetryState(attempts = attempt, token = null, retiredRunId = null, job = null)
                onFailure(sessionId, null)
                return@launch
            }
            states[sessionId] = RetryState(attempts = attempt, token = null, retiredRunId = null, job = null)
            begin(sessionId)
        }
        states[sessionId] = RetryState(attempts = attempt, token = token, retiredRunId = runId, job = job)
        return true
    }

    fun onRunSucceeded(sessionId: String) = clear(sessionId)

    fun onStop(sessionId: String) = clear(sessionId)

    fun onRetryEvent(sessionId: String, event: RuntimeEvent) {
        when (event) {
            is RuntimeEvent.RunFailed -> onRunFailed(sessionId, event.runId, event.message)
            is RuntimeEvent.RunFinished -> if (event.status != io.github.sadami3066.sora.runtime.RunStatus.FAILED) {
                onRunSucceeded(sessionId)
            }

            else -> Unit
        }
    }

    fun manualRetry(state: ChatUiState, messageId: Long) {
        if (!state.ready || !state.historyLoaded || state.sending || state.switchingConversation) return
        val sessionId = state.conversationId ?: return
        val index = state.messages.indexOfLast { it.id == messageId }
        if (index < 0 || index != state.messages.lastIndex) return
        val failed = state.messages[index]
        if (failed.role != AssistantRole.ASSISTANT || failed.status != MessageStatus.FAILED) return
        clear(sessionId)
        begin(sessionId)
    }

    fun finishRunError(sessionId: String, message: String?, strings: ConversationStrings) {
        store.update(sessionId) { it.finishWithError("", message, strings) }
        val reduced = store.peek(sessionId) ?: return
        if (!isActive(sessionId)) return
        val hasFailure = reduced.messages.any { it.status == MessageStatus.FAILED && it.error != null }
        onActiveError(sessionId, reduced, if (hasFailure) null else strings.runError(message))
    }

    fun clear(sessionId: String) {
        states.remove(sessionId)?.job?.cancel()
    }

    private suspend fun awaitIdle(sessionId: String, token: Any): Boolean {
        var remaining = BUSY_WAIT_ATTEMPTS
        while (runtime.busySessionIds.value.contains(sessionId)) {
            if (states[sessionId]?.token !== token) return false
            if (remaining <= 0) return false
            delay(BUSY_POLL_INTERVAL_MS)
            remaining -= 1
        }
        return states[sessionId]?.token === token
    }

    private fun begin(sessionId: String) {
        val at = now()
        val applied = store.updateIfPresent(sessionId) { state -> state.markRetryingTail(at) }
        if (!applied) return
        onBegin(sessionId)
        scope.launch {
            try {
                awaitSession(sessionId)
                runtime.retryLastTurn(sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onFailure(sessionId, error.message)
                store.updateIfPresent(sessionId) { state ->
                    if (state.sending || state.messages.any { it.retrying }) {
                        state.cancelRetry(now())
                    } else {
                        state
                    }
                }
            }
        }
    }

    private companion object {
        const val BUSY_POLL_INTERVAL_MS = 500L
        const val BUSY_WAIT_ATTEMPTS = 40
    }
}

internal fun ChatUiState.sessionModel(): SessionModelSnapshot? =
    providerId.takeIf { it.isNotBlank() }
        ?.let { provider -> SessionModelSnapshot(provider, modelId, thinkingLevel) }
