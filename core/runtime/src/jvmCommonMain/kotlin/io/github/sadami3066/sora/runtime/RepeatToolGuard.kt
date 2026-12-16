package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.TextContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Guards against stuck agent loops repeating identical `(toolName, args)` invocations.
 * Emits notices at 3 and 5 consecutive identical calls, and blocks the call at 8.
 */
internal class RepeatToolGuard(
    private val warnAt: Int = DEFAULT_WARN_AT,
    private val strongWarnAt: Int = DEFAULT_STRONG_WARN_AT,
    private val blockAt: Int = DEFAULT_BLOCK_AT,
) : ToolExecutionHooks {
    private val lock = Any()
    private var lastSignature: String? = null
    private var consecutiveCount: Int = 0
    private val countsByCallId = LinkedHashMap<String, Int>()

    fun reset() {
        synchronized(lock) {
            lastSignature = null
            consecutiveCount = 0
            countsByCallId.clear()
        }
    }

    override suspend fun beforeToolCall(context: ToolCallContext): ToolCallDecision {
        if (isExempt(context.toolName, context.args)) {
            synchronized(lock) {
                lastSignature = null
                consecutiveCount = 0
            }
            return ToolCallDecision.Continue
        }
        val signature = "${context.toolName}:${canonicalizeJson(context.args)}"
        val count = synchronized(lock) {
            if (signature == lastSignature) {
                consecutiveCount += 1
            } else {
                lastSignature = signature
                consecutiveCount = 1
            }
            if (consecutiveCount < blockAt) {
                countsByCallId[context.callId] = consecutiveCount
                if (countsByCallId.size > MAX_TRACKED_CALLS) {
                    val oldest = countsByCallId.entries.firstOrNull()?.key
                    if (oldest != null) countsByCallId.remove(oldest)
                }
            }
            consecutiveCount
        }
        return if (count >= blockAt) {
            ToolCallDecision.Block(
                "Blocked repeated identical call to '${context.toolName}' ($count consecutive times). " +
                    "Change arguments, inspect earlier results, or take a different approach.",
            )
        } else {
            ToolCallDecision.Continue
        }
    }

    override suspend fun afterToolResult(context: ToolResultContext): ToolResultDecision {
        val count = synchronized(lock) { countsByCallId.remove(context.callId) } ?: return ToolResultDecision.Keep
        val notice = when {
            count >= strongWarnAt ->
                "[Warning: '${context.toolName}' has been called $count consecutive times with identical arguments. Identical repetition will be blocked at $blockAt.]"
            count >= warnAt ->
                "[Notice: '${context.toolName}' has been called $count consecutive times with identical arguments. Review previous outputs or change your approach.]"
            else -> null
        } ?: return ToolResultDecision.Keep

        val existing = context.result.content
        val updatedContent = if (existing.isEmpty()) {
            listOf(TextContent(notice))
        } else {
            val lastIdx = existing.indexOfLast { it is TextContent }
            if (lastIdx >= 0) {
                existing.mapIndexed { idx, block ->
                    if (idx == lastIdx) {
                        val text = (block as TextContent).text
                        TextContent(if (text.isEmpty()) notice else "$text\n\n$notice")
                    } else {
                        block
                    }
                }
            } else {
                existing + TextContent(notice)
            }
        }
        return ToolResultDecision.Replace(
            AgentToolResult(
                content = updatedContent,
                details = context.result.details,
                structuredContent = context.result.structuredContent,
                usage = context.result.usage,
                isError = context.result.isError,
                terminate = context.result.terminate,
            ),
        )
    }

    private fun isExempt(toolName: String, args: JsonObject): Boolean {
        val action = (args["action"] as? JsonPrimitive)?.contentOrNull?.lowercase()
        return when (toolName) {
            "job" -> action == "output" || action == "list"
            "goal" -> action == "get"
            else -> false
        }
    }

    private fun canonicalizeJson(element: JsonElement): String = when (element) {
        is JsonObject -> element.entries
            .sortedBy { it.key }
            .joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
                "${JsonPrimitive(k)}:${canonicalizeJson(v)}"
            }
        is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") { canonicalizeJson(it) }
        else -> element.toString()
    }

    companion object {
        const val DEFAULT_WARN_AT = 3
        const val DEFAULT_STRONG_WARN_AT = 5
        const val DEFAULT_BLOCK_AT = 8
        private const val MAX_TRACKED_CALLS = 128
    }
}
