package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.ImageContent
import io.github.sadami3066.sora.sdk.ai.TextContent
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ToolOutputSpillGuardTest {
    private lateinit var spillDir: File

    @Before
    fun setUp() {
        spillDir = Files.createTempDirectory("spill-guard-test").toFile()
    }

    @After
    fun tearDown() {
        spillDir.deleteRecursively()
    }

    @Test
    fun leavesOutputsWithinBudgetUntouchedAndGrantsSelfBoundedAllowance() = runBlocking {
        val guard = ToolOutputSpillGuard(spillDir)
        val normalUnder = "x".repeat(49 * 1024)
        val decisionNormal = guard.afterToolResult(
            ToolResultContext("web_fetch", "c1", JsonObject(emptyMap()), AgentToolResult(listOf(TextContent(normalUnder)))),
        )
        assertSame(ToolResultDecision.Keep, decisionNormal)

        val selfBoundedText = "y".repeat(58 * 1024)
        val decisionSelf = guard.afterToolResult(
            ToolResultContext("read", "c2", JsonObject(emptyMap()), AgentToolResult(listOf(TextContent(selfBoundedText)))),
        )
        assertSame(ToolResultDecision.Keep, decisionSelf)
        assertTrue(spillDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun spillsOversizedTextAndPreservesNonTextBlocks() = runBlocking {
        val guard = ToolOutputSpillGuard(spillDir)
        val large = (1..2500).joinToString("\n") { idx -> "line-$idx-" + "a".repeat(30) }
        val img = ImageContent(data = "AQID", mimeType = "image/png")
        val decision = guard.afterToolResult(
            ToolResultContext(
                toolName = "group_dir_search",
                callId = "c-spill",
                args = JsonObject(emptyMap()),
                result = AgentToolResult(content = listOf(TextContent(large), img), isError = false),
            ),
        )
        val replaced = decision as ToolResultDecision.Replace
        val text = (replaced.result.content[0] as TextContent).text
        assertTrue(text.contains("Output truncated to"))
        assertTrue(text.contains("Full output saved to"))
        assertSame(img, replaced.result.content[1])
        assertEquals(false, replaced.result.isError)

        val path = replaced.result.details!!.jsonObject.getValue("fullOutputPath").jsonPrimitive.content
        val spilled = File(path)
        assertTrue(spilled.exists())
        assertEquals(large, spilled.readText(Charsets.UTF_8))
    }
}
