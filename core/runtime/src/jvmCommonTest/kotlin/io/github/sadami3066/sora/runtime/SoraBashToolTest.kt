package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.RequestAbortedException
import io.github.sadami3066.sora.sdk.ai.RunSignal
import io.github.sadami3066.sora.sdk.ai.TextContent
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.ShellExecutionException
import io.github.sadami3066.sora.sdk.coding.tools.ShellExecutor
import io.github.sadami3066.sora.sdk.coding.tools.ShellResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SoraBashToolTest {
    private fun tool(executor: ShellExecutor): CodingTool = soraBashTool(executor)

    private fun executor(
        handler: suspend (command: String, timeoutSeconds: Long?, signal: RunSignal?) -> ShellResult,
    ): ShellExecutor = object : ShellExecutor {
        override suspend fun run(command: String, timeoutSeconds: Long?, signal: RunSignal?): ShellResult =
            handler(command, timeoutSeconds, signal)
    }

    private fun args(
        command: String = "true",
        description: String = "Run command",
        timeout: Double? = null,
    ): JsonObject = buildJsonObject {
        put("command", command)
        put("description", description)
        if (timeout != null) put("timeout", timeout)
    }

    private fun resultText(result: AgentToolResult): String =
        result.content.filterIsInstance<TextContent>().joinToString("") { it.text }

    @Test
    fun exposesBashSchema() {
        val schema = tool(executor { _, _, _ -> ShellResult("", 0) })

        assertEquals("bash", schema.name)
        assertEquals(
            listOf("description", "command"),
            schema.parameters.getValue("required").jsonArray.map { it.jsonPrimitive.content },
        )
        assertTrue(schema.parameters.getValue("properties").jsonObject.containsKey("timeout"))
        val timeout = schema.parameters.getValue("properties").jsonObject.getValue("timeout").jsonObject
        assertEquals(1, timeout.getValue("minimum").jsonPrimitive.int)
        assertEquals(600, timeout.getValue("maximum").jsonPrimitive.int)
        assertTrue(timeout.getValue("description").jsonPrimitive.content.contains("1-600"))
        assertTrue(schema.description.contains("[exit: N]"))
    }

    @Test
    fun reportsZeroExitCodeWithOutput() = runBlocking {
        val result = tool(executor { _, _, _ -> ShellResult("hello\n", 0) }).execute("call", args(), null, null)

        assertTrue(resultText(result).startsWith("hello"))
        assertTrue(resultText(result).contains("[exit: 0]"))
        assertNull(result.isError)
    }

    @Test
    fun reportsNonZeroExitCodeAsError() = runBlocking {
        val result = tool(executor { _, _, _ -> ShellResult("boom\n", 3) }).execute("call", args("false"), null, null)

        assertTrue(resultText(result).contains("boom"))
        assertTrue(resultText(result).contains("[exit: 3]"))
        assertEquals(true, result.isError)
    }

    @Test
    fun reportsMissingExitCodeAsError() = runBlocking {
        val result = tool(executor { _, _, _ -> ShellResult("killed", null) }).execute("call", args(), null, null)

        assertTrue(resultText(result).contains("Command terminated without an exit code"))
        assertEquals(true, result.isError)
    }

    @Test
    fun reportsEmptyOutput() = runBlocking {
        val result = tool(executor { _, _, _ -> ShellResult("", 0) }).execute("call", args(), null, null)

        assertTrue(resultText(result).contains("(no output)"))
        assertTrue(resultText(result).contains("[exit: 0]"))
    }

    @Test
    fun truncatesLongOutputTail() = runBlocking {
        val output = (1..3000).joinToString("\n") { "line $it" }
        val result = tool(executor { _, _, _ -> ShellResult(output, 0) }).execute("call", args(), null, null)
        val text = resultText(result)

        assertTrue(text.contains("Showing lines 1001-3000 of 3000"))
        assertTrue(text.contains("line 3000"))
        assertTrue(!text.contains("line 1\n"))
        assertTrue(text.contains("[exit: 0]"))
    }

    @Test
    fun reportsExecutorTruncation() = runBlocking {
        val result = tool(executor { _, _, _ -> ShellResult("tail", 0, truncated = true) })
            .execute("call", args(), null, null)

        assertTrue(resultText(result).contains("Output incomplete: upstream truncated"))
    }

    @Test
    fun reportsTimeoutAsError() = runBlocking {
        val result = tool(executor { _, _, _ -> throw ShellExecutionException("command timed out after 60s") })
            .execute("call", args(), null, null)

        assertEquals("command timed out after 60s", resultText(result))
        assertEquals(true, result.isError)
    }

    @Test
    fun passesTimeoutToExecutor() = runBlocking {
        var seenTimeout: Long? = null
        val result = tool(executor { _, timeout, _ ->
            seenTimeout = timeout
            ShellResult("ok", 0)
        }).execute("call", args(timeout = 5.0), null, null)

        assertEquals(5L, seenTimeout)
        assertTrue(resultText(result).contains("[exit: 0]"))
    }

    @Test
    fun rejectsNonPositiveTimeout() {
        listOf(0.0, -3.0).forEach { timeout ->
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    tool(executor { _, _, _ -> ShellResult("", 0) }).execute("call", args(timeout = timeout), null, null)
                }
            }
        }
    }

    @Test
    fun rejectsTimeoutAboveMaximum() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                tool(executor { _, _, _ -> ShellResult("", 0) }).execute("call", args(timeout = 600.5), null, null)
            }
        }
        assertEquals("Invalid timeout: maximum is 600 seconds", error.message)
    }

    @Test
    fun acceptsMaximumTimeout() = runBlocking {
        var seenTimeout: Long? = null
        val result = tool(executor { _, timeout, _ ->
            seenTimeout = timeout
            ShellResult("ok", 0)
        }).execute("call", args(timeout = 600.0), null, null)

        assertEquals(600L, seenTimeout)
        assertTrue(resultText(result).contains("[exit: 0]"))
    }

    @Test
    fun requiresCommand() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                tool(executor { _, _, _ -> ShellResult("", 0) })
                    .execute("call", buildJsonObject { }, null, null)
            }
        }
    }

    @Test
    fun abortedSignalSkipsExecution() {
        var called = false
        val bashTool = tool(executor { _, _, _ ->
            called = true
            ShellResult("", 0)
        })
        val signal = RunSignal().apply { abort("stop") }

        assertThrows(RequestAbortedException::class.java) {
            runBlocking { bashTool.execute("call", args(), signal, null) }
        }
        assertTrue(!called)
    }

    @Test
    fun detailedTimeoutKeepsOutputAndFullLogPath() = runBlocking {
        val executor = object : DetailedShellExecutor {
            override suspend fun runDetailed(command: String, timeoutSeconds: Long?, signal: RunSignal?) =
                CommandResult("last error", null, timedOut = true, truncated = true, fullOutputPath = "/tmp/full.log")
        }
        val result = tool(executor).execute("timeout", args(), null, null)
        assertEquals(true, result.isError)
        assertTrue(resultText(result).contains("last error"))
        assertTrue(resultText(result).contains("Command timed out"))
        assertTrue(resultText(result).contains("Full output: /tmp/full.log"))
        assertEquals("/tmp/full.log", result.details!!.jsonObject.getValue("fullOutputPath").jsonPrimitive.content)
    }

    @Test
    fun executorAbortPropagates() {
        assertThrows(RequestAbortedException::class.java) {
            runBlocking {
                tool(executor { _, _, _ -> throw RequestAbortedException("stop") })
                    .execute("call", args(), null, null)
            }
        }
    }

    @Test
    fun requiresDescriptionInSchemaAndExecution() = runBlocking {
        val bashTool = tool(executor { _, _, _ -> ShellResult("done\n", 0) })
        val properties = bashTool.parameters.getValue("properties").jsonObject
        val required = bashTool.parameters.getValue("required").jsonArray.map { it.jsonPrimitive.content }
        assertTrue(properties.containsKey("description"))
        assertTrue(required.contains("description"))

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                bashTool.execute("missing-desc", buildJsonObject { put("command", "echo hi") }, null, null)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                bashTool.execute(
                    "blank-desc",
                    buildJsonObject {
                        put("command", "echo hi")
                        put("description", "   ")
                    },
                    null,
                    null,
                )
            }
        }

        val result = bashTool.execute(
            "desc-call",
            buildJsonObject {
                put("command", "echo hi")
                put("description", "Print greeting")
            },
            null,
            null,
        )
        assertNull(result.isError)
        assertTrue(resultText(result).contains("[exit: 0]"))
    }

    @Test
    fun supportsWorkdirAndBackgroundModeAndJsonNulls() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("bash-workdir-test").toFile()
        val sub = dir.resolve("nested").apply { mkdirs() }
        try {
            var seenCwd: String? = null
            var bgCommand: String? = null
            var bgLabel: String? = null
            var bgCwd: String? = null
            var bgEnabled = true
            val bashTool = soraBashTool(
                shellExecutor = executor { _, _, _ -> ShellResult("default\n", 0) },
                defaultCwd = dir.absolutePath,
                shellExecutorForCwd = { cwd ->
                    seenCwd = cwd
                    executor { _, _, _ -> ShellResult("nested-ok\n", 0) }
                },
                backgroundStarter = { cmd, label, cwd ->
                    bgCommand = cmd
                    bgLabel = label
                    bgCwd = cwd
                    JobStart(id = "job-1234", logPath = "/tmp/job-1234.log")
                },
                isBackgroundEnabled = { bgEnabled },
            )

            val fg = bashTool.execute(
                "workdir-call",
                buildJsonObject {
                    put("command", "pwd")
                    put("description", "Check nested dir")
                    put("workdir", "nested")
                    put("timeout", kotlinx.serialization.json.JsonNull)
                    put("run_in_background", kotlinx.serialization.json.JsonNull)
                },
                null,
                null,
            )
            assertNull(fg.isError)
            assertEquals(sub.canonicalPath, java.io.File(seenCwd!!).canonicalPath)
            assertTrue(resultText(fg).contains("nested-ok"))

            val bg = bashTool.execute(
                "bg-call",
                buildJsonObject {
                    put("command", "./gradlew test")
                    put("description", "Run gradle tests")
                    put("workdir", "nested")
                    put("run_in_background", true)
                    put("label", "gradle-test")
                },
                null,
                null,
            )
            assertNull(bg.isError)
            assertEquals("./gradlew test", bgCommand)
            assertEquals("gradle-test", bgLabel)
            assertEquals(sub.canonicalPath, java.io.File(bgCwd!!).canonicalPath)
            assertTrue(resultText(bg).contains("job-1234"))
            assertTrue(resultText(bg).contains("/tmp/job-1234.log"))

            bgEnabled = false
            val bgDisabled = bashTool.execute(
                "bg-disabled",
                buildJsonObject {
                    put("command", "sleep 10")
                    put("description", "Background disabled")
                    put("run_in_background", true)
                },
                null,
                null,
            )
            assertEquals(true, bgDisabled.isError)
            assertTrue(resultText(bgDisabled).contains("disabled"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun promotesForegroundCommandOnTimeoutAndReturnsFastCompletionNormally() = runBlocking {
        var promoteCalled = false
        var directFallbackCalled = false
        var nextPromoted = true
        val bashTool = soraBashTool(
            shellExecutor = executor { _, _, _ ->
                directFallbackCalled = true
                ShellResult("direct\n", 0)
            },
            backgroundStarter = { _, _, _ -> JobStart(id = "bg-unused", logPath = "/tmp/unused.log") },
            foregroundOrPromote = { _, _, _, timeoutMs, _ ->
                promoteCalled = true
                assertEquals(5_000L, timeoutMs)
                if (nextPromoted) {
                    ForegroundOrPromotedResult(
                        promoted = true,
                        jobId = "job-42",
                        output = "building...",
                        timedOut = true,
                        logPath = "/tmp/job-42.log",
                    )
                } else {
                    ForegroundOrPromotedResult(
                        promoted = false,
                        output = "fast-ok\n",
                        exitCode = 0,
                        timedOut = false,
                        logPath = "/tmp/fast.log",
                    )
                }
            },
        )

        val promotedResult = bashTool.execute(
            "promote-1",
            buildJsonObject {
                put("description", "Long build")
                put("command", "gradle build")
                put("timeout", 5)
            },
            null,
            null,
        )
        assertTrue(promoteCalled)
        assertEquals(false, directFallbackCalled)
        assertNull(promotedResult.isError)
        val promotedText = resultText(promotedResult)
        assertTrue(promotedText.contains("building..."))
        assertTrue(promotedText.contains("promoted to background job job-42"))
        assertTrue(promotedText.contains("job(action=output, jobId=\"job-42\""))
        assertEquals(true, (promotedResult.details as JsonObject)["promoted"]?.jsonPrimitive?.content?.toBooleanStrict())

        nextPromoted = false
        val fastResult = bashTool.execute(
            "fast-1",
            buildJsonObject {
                put("description", "Quick build")
                put("command", "echo fast")
                put("timeout", 5)
            },
            null,
            null,
        )
        assertEquals(false, directFallbackCalled)
        assertNull(fastResult.isError)
        assertTrue(resultText(fastResult).contains("fast-ok"))
        assertTrue(resultText(fastResult).contains("[exit: 0]"))

        val optOutResult = bashTool.execute(
            "opt-out-1",
            buildJsonObject {
                put("description", "Foreground only")
                put("command", "echo direct")
                put("promoteOnTimeout", false)
            },
            null,
            null,
        )
        assertTrue(directFallbackCalled)
        assertTrue(resultText(optOutResult).contains("direct"))
    }

    @Test
    fun validatesWorkdirViaInjectedFileSystem() = runBlocking {
        val virtualFs = object : okio.ForwardingFileSystem(okio.FileSystem.SYSTEM) {
            override fun metadataOrNull(path: okio.Path): okio.FileMetadata? = when (path.toString()) {
                "/virtual/project", "/virtual/project/sub" -> okio.FileMetadata(isDirectory = true)
                "/virtual/file.txt" -> okio.FileMetadata(isRegularFile = true)
                else -> null
            }
        }
        var capturedCwd: String? = null
        val bashTool = soraBashTool(
            shellExecutor = executor { _, _, _ -> ShellResult("ok\n", 0) },
            defaultCwd = "/virtual/project",
            shellExecutorForCwd = { cwd ->
                capturedCwd = cwd
                executor { _, _, _ -> ShellResult("ok\n", 0) }
            },
            fs = virtualFs,
        )

        val ok = bashTool.execute(
            "fs-ok",
            buildJsonObject {
                put("description", "Check virtual subdir")
                put("command", "pwd")
                put("workdir", "sub")
            },
            null,
            null,
        )
        assertNull(ok.isError)
        assertEquals("/virtual/project/sub", capturedCwd)

        val notDir = assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                bashTool.execute(
                    "fs-file",
                    buildJsonObject {
                        put("description", "Invalid workdir file")
                        put("command", "pwd")
                        put("workdir", "/virtual/file.txt")
                    },
                    null,
                    null,
                )
            }
        }
        assertTrue(notDir.message!!.contains("not a directory"))
    }
}
