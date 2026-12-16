package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.coding.tools.FileMutationQueue
import io.github.sadami3066.sora.sdk.coding.tools.defaultCodingTools
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaseToolCatalogAndDecoratorTest {
    @Test
    fun coreLockedToolsCannotBeDisabledThroughSanitization() {
        val sanitized = BaseToolCatalog.sanitizeDisabled(
            setOf("read", "write", "edit", "ls", "grep", "find", "bash", "system_shell", "ask_user_question", "web_search", "job", "unknown_tool"),
        )
        assertEquals(setOf("web_search", "job"), sanitized)
        BaseToolCatalog.CORE_LOCKED_IDS.forEach { id ->
            assertTrue("$id must remain enabled", BaseToolCatalog.isEnabled(id, setOf(id)))
        }
        assertTrue(BaseToolCatalog.isEnabled("system_shell", setOf("system_shell")))
        assertFalse(BaseToolCatalog.isEnabled("web_search", sanitized))
        assertFalse(BaseToolCatalog.isEnabled("job", sanitized))
        assertTrue(BaseToolCatalog.isEnabled("goal", sanitized))
    }

    @Test
    fun availableBaseToolsExcludesCoreLockedSystemShell() {
        val desktop = BaseToolCatalog.availableFor(BaseToolPlatform.DESKTOP)
        assertFalse(desktop.any { it.id == "calendar" || it.id == "system_shell" })
        assertTrue(desktop.any { it.id == "web_search" && it.available })

        val android = BaseToolCatalog.availableFor(BaseToolPlatform.ANDROID)
        assertTrue(android.any { it.id == "calendar" && it.available })
        assertFalse(android.any { it.id == "system_shell" })
        assertTrue(BaseToolCatalog.isCoreLocked("system_shell"))
    }

    @Test
    fun readBeforeEditBlocksUnreadAndExternallyModifiedFilesButAllowsNewWrite() = runTest {
        val root = Files.createTempDirectory("sora-read-before-edit").toFile()
        try {
            val existing = File(root, "existing.txt").apply { writeText("alpha\nbeta\n") }
            val fresh = File(root, "fresh.txt")
            val tracker = SessionFileReadTracker()
            val tools = defaultCodingTools(root.absolutePath.toPath(), FileSystem.SYSTEM, FileMutationQueue(), null)
                .filter { it.name in setOf("read", "edit", "write") }
                .map { it.withAbsolutePaths(FileSystem.SYSTEM).withReadBeforeEditGuard(FileSystem.SYSTEM, tracker) }
                .associateBy { it.name }

            // Creating a brand-new file with write succeeds without prior read.
            val writeNew = tools.getValue("write").execute(
                "w1",
                buildJsonObject {
                    put("path", fresh.absolutePath)
                    put("content", "created\n")
                },
                null,
                null,
            )
            assertFalse(writeNew.isError == true)
            assertEquals("created\n", fresh.readText())

            // Editing an unread existing file fails cleanly.
            val unreadEdit = runCatching {
                tools.getValue("edit").execute(
                    "e1",
                    buildJsonObject {
                        put("path", existing.absolutePath)
                        put("edits", buildJsonArray {
                            add(buildJsonObject {
                                put("oldText", "alpha")
                                put("newText", "ALPHA")
                            })
                        })
                    },
                    null,
                    null,
                )
            }.exceptionOrNull()
            assertNotNull(unreadEdit)
            assertTrue(unreadEdit?.message.orEmpty().contains("read", ignoreCase = true))

            // Overwriting an unread existing file fails cleanly.
            val unreadWrite = runCatching {
                tools.getValue("write").execute(
                    "w2",
                    buildJsonObject {
                        put("path", existing.absolutePath)
                        put("content", "clobbered")
                    },
                    null,
                    null,
                )
            }.exceptionOrNull()
            assertNotNull(unreadWrite)

            // Reading the file unlocks edit.
            val readRes = tools.getValue("read").execute(
                "r1",
                buildJsonObject { put("path", existing.absolutePath) },
                null,
                null,
            )
            assertFalse(readRes.isError == true)

            val okEdit = tools.getValue("edit").execute(
                "e2",
                buildJsonObject {
                    put("path", existing.absolutePath)
                    put("edits", buildJsonArray {
                        add(buildJsonObject {
                            put("oldText", "alpha")
                            put("newText", "ALPHA")
                        })
                    })
                },
                null,
                null,
            )
            assertFalse(okEdit.isError == true)
            assertTrue(existing.readText().startsWith("ALPHA"))

            // External modification invalidates the stamp until re-read.
            existing.writeText("external-change-longer-payload\n")
            existing.setLastModified(System.currentTimeMillis() + 5_000L)
            val staleEdit = runCatching {
                tools.getValue("edit").execute(
                    "e3",
                    buildJsonObject {
                        put("path", existing.absolutePath)
                        put("edits", buildJsonArray {
                            add(buildJsonObject {
                                put("oldText", "external")
                                put("newText", "updated")
                            })
                        })
                    },
                    null,
                    null,
                )
            }.exceptionOrNull()
            assertNotNull(staleEdit)
            assertTrue(staleEdit?.message.orEmpty().contains("changed", ignoreCase = true))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun grepSpillsOversizedOutputToDiskAndReturnsFullPath() = runTest {
        val root = Files.createTempDirectory("sora-query-spill").toFile()
        val spillDir = File(root, "spill")
        try {
            val target = File(root, "big.txt")
            target.writeText((1..400).joinToString("\n") { idx -> "needle_line_${idx}_" + "x".repeat(220) })
            val grep = soraGrepTool(FileSystem.SYSTEM, spillDir = spillDir)
            val res = grep.execute(
                "g1",
                buildJsonObject {
                    put("pattern", "needle_line_")
                    put("path", target.absolutePath)
                    put("limit", JsonPrimitive(400))
                },
                null,
                null,
            )
            assertFalse(res.isError == true)
            val fullPath = (res.details as? kotlinx.serialization.json.JsonObject)
                ?.get("fullOutputPath")
                ?.let { (it as? JsonPrimitive)?.content }
            assertNotNull("Expected spill fullOutputPath on >50KB grep output", fullPath)
            assertTrue(File(fullPath!!).isFile)
            assertTrue(File(fullPath).readText().contains("needle_line_400_"))
        } finally {
            root.deleteRecursively()
        }
    }
}
