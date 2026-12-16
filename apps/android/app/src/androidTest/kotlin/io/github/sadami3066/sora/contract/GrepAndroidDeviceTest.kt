package io.github.sadami3066.sora.contract

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sadami3066.sora.runtime.soraGrepTool
import io.github.sadami3066.sora.sdk.ai.TextContent
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okio.FileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GrepAndroidDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun grepHandles200KbSingleLineJsonlAndRe2OnAndroidRuntime() = runBlocking {
        val dir = File(context.cacheDir, "grep-device-test-${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val sessionJsonl = File(dir, "session.jsonl").apply {
                writeText("{\"payload\":\"${"a".repeat(200_000)}\"}\n{\"tool\":\"read\",\"status\":\"ok\"}\n")
            }
            val tool = soraGrepTool(FileSystem.SYSTEM)

            val hitResult = tool.execute(
                "android-grep-1",
                buildJsonObject {
                    put("pattern", "\"tool\":\"read\"")
                    put("path", sessionJsonl.absolutePath)
                },
                null,
                null,
            )
            assertFalse(hitResult.isError == true)
            val hitText = hitResult.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
            assertTrue(hitText.contains("${sessionJsonl.absolutePath}:2:"))
            assertTrue(hitText.contains("1 line(s) skipped"))

            val noHit = tool.execute(
                "android-grep-2",
                buildJsonObject {
                    put("pattern", "((a|b|a)+)+c")
                    put("path", sessionJsonl.absolutePath)
                },
                null,
                null,
            )
            assertFalse(noHit.isError == true)
            val noHitText = noHit.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
            assertTrue(noHitText.startsWith("No matches found"))
            assertTrue(noHitText.contains("1 line(s) skipped"))
            assertEquals(1, noHit.content.size)
        } finally {
            dir.deleteRecursively()
        }
    }
}
