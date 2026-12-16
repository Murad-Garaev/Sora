package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RepeatToolGuardTest {
    @Test
    fun warnsAt3And5BlocksAt8AndResetsOnNewArgsOrReset() = runBlocking {
        val guard = RepeatToolGuard(warnAt = 3, strongWarnAt = 5, blockAt = 8)
        val argsA = buildJsonObject { put("b", 2); put("a", 1) }
        val argsAReordered = buildJsonObject { put("a", 1); put("b", 2) }

        suspend fun runCall(id: String, args: JsonObject): Pair<ToolCallDecision, ToolResultDecision?> {
            val call = guard.beforeToolCall(ToolCallContext("read", id, args))
            if (call is ToolCallDecision.Block) return call to null
            val res = guard.afterToolResult(ToolResultContext("read", id, args, AgentToolResult(listOf(TextContent("ok")))))
            return call to res
        }

        val (c1, r1) = runCall("c1", argsA)
        assertSame(ToolCallDecision.Continue, c1)
        assertSame(ToolResultDecision.Keep, r1)

        val (c2, r2) = runCall("c2", argsAReordered)
        assertSame(ToolCallDecision.Continue, c2)
        assertSame(ToolResultDecision.Keep, r2)

        val (c3, r3) = runCall("c3", argsA)
        assertSame(ToolCallDecision.Continue, c3)
        assertTrue(((r3 as ToolResultDecision.Replace).result.content.single() as TextContent).text.contains("[Notice: 'read' has been called 3"))

        runCall("c4", argsA)
        val (c5, r5) = runCall("c5", argsA)
        assertSame(ToolCallDecision.Continue, c5)
        assertTrue(((r5 as ToolResultDecision.Replace).result.content.single() as TextContent).text.contains("[Warning: 'read' has been called 5"))

        runCall("c6", argsA)
        runCall("c7", argsA)
        val (c8, _) = runCall("c8", argsA)
        assertTrue(c8 is ToolCallDecision.Block)
        assertTrue((c8 as ToolCallDecision.Block).reason.contains("Blocked repeated identical call"))

        val (cDiff, _) = runCall("c9", buildJsonObject { put("a", 2) })
        assertSame(ToolCallDecision.Continue, cDiff)

        repeat(7) { runCall("pre-$it", argsA) }
        guard.reset()
        val (afterReset, resAfterReset) = runCall("post-reset", argsA)
        assertSame(ToolCallDecision.Continue, afterReset)
        assertSame(ToolResultDecision.Keep, resAfterReset)
    }

    @Test
    fun exemptsJobOutputAndListPollingCalls() = runBlocking {
        val guard = RepeatToolGuard()
        val pollArgs = buildJsonObject { put("action", "output"); put("jobId", "job-1") }
        repeat(10) { idx ->
            val decision = guard.beforeToolCall(ToolCallContext("job", "j-$idx", pollArgs))
            assertSame(ToolCallDecision.Continue, decision)
        }
        val listArgs = buildJsonObject { put("action", "list") }
        repeat(10) { idx ->
            val decision = guard.beforeToolCall(ToolCallContext("job", "jl-$idx", listArgs))
            assertSame(ToolCallDecision.Continue, decision)
        }
    }
}
