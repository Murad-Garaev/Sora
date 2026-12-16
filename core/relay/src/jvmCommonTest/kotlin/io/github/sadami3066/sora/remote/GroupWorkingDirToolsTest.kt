package io.github.sadami3066.sora.remote

import io.github.sadami3066.sora.runtime.GroupStore
import io.github.sadami3066.sora.runtime.GroupWorkingDir
import io.github.sadami3066.sora.runtime.QuestionCenter
import io.github.sadami3066.sora.sdk.ai.TextContent
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.ui.chat.testing.FakeAgentRuntime
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class GroupWorkingDirToolsTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun rejectsTraversalOutsideRemoteAndLocalSandboxes() {
        val localRoot = temp.newFolder("local_ws")
        val remoteRoot = "/srv/repo"

        assertEquals("/srv/repo", GroupWorkingDirTools.resolveRemotePath(remoteRoot, null))
        assertEquals("/srv/repo/src/Main.kt", GroupWorkingDirTools.resolveRemotePath(remoteRoot, "src/Main.kt"))

        for (bad in listOf("/etc/passwd", "../secret", "a/../../b", "\\win\\path", "a\u0000b", "C:drive")) {
            val remoteFailed = runCatching { GroupWorkingDirTools.resolveRemotePath(remoteRoot, bad) }.isFailure
            assertTrue("Expected remote rejection for: $bad", remoteFailed)

            val localFailed = runCatching { GroupWorkingDirTools.resolveLocalPath(localRoot.absolutePath, bad) }.isFailure
            assertTrue("Expected local rejection for: $bad", localFailed)
        }
    }

    @Test
    fun executesAllFiveToolsHandlesOptimisticLockConflictAndOfflineHost() = runTest {
        val localRoot = temp.newFolder("bot_ws")
        val remoteRoot = "/srv/repo"
        val transport = FakeRemoteTransport(online = true)
        val client = RemoteFileClient(
            transport = transport,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        val originalText = "fun version() = 1\n"
        val originalBytes = originalText.toByteArray()
        val originalSha = sha256Hex(originalBytes)

        var simulatedConflict = true

        transport.result = { call ->
            when (call.method) {
                "fs.list" -> {
                    val p = call.params.getValue("path").jsonPrimitive.content
                    if (p == remoteRoot) {
                        buildJsonObject {
                            put("path", remoteRoot)
                            put(
                                "entries",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("name", "src")
                                            put("path", "$remoteRoot/src")
                                            put("type", "directory")
                                            put("size", 0L)
                                            put("modifiedAt", 10L)
                                        },
                                    )
                                },
                            )
                        }
                    } else {
                        buildJsonObject {
                            put("path", p)
                            put(
                                "entries",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("name", "App.kt")
                                            put("path", "$remoteRoot/src/App.kt")
                                            put("type", "file")
                                            put("size", originalBytes.size.toLong())
                                            put("modifiedAt", 55L)
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
                "fs.stat" -> buildJsonObject {
                    put(
                        "entry",
                        buildJsonObject {
                            put("name", "App.kt")
                            put("path", "$remoteRoot/src/App.kt")
                            put("type", "file")
                            put("size", originalBytes.size.toLong())
                            put("modifiedAt", 55L)
                            put("sha256", originalSha)
                        },
                    )
                }
                "fs.read_chunk" -> buildJsonObject {
                    put("path", "$remoteRoot/src/App.kt")
                    put("offset", 0L)
                    put("data", Base64.getEncoder().encodeToString(originalBytes))
                    put("size", originalBytes.size.toLong())
                    put("eof", true)
                    put("binary", false)
                }
                "fs.write_chunk" -> {
                    if (simulatedConflict) {
                        transport.failNext = io.github.sadami3066.sora.data.relay.RemoteCallError(
                            "conflict",
                            "CONFLICT|sha_mismatch|$originalSha|55|Remote file changed concurrently",
                        )
                        null
                    } else {
                        buildJsonObject {
                            put("transferId", call.params.getValue("transferId").jsonPrimitive.content)
                            put("written", originalBytes.size.toLong())
                            put("eof", true)
                            put("sha256", call.params["expectedSha256"]?.jsonPrimitive?.content ?: originalSha)
                            put("modifiedAt", 99L)
                        }
                    }
                }
                else -> buildJsonObject {}
            }
        }

        val tools = GroupWorkingDirTools.build(
            remoteFileClient = client,
            targetDeviceId = FakeRemoteTransport.DEVICE_ID,
            targetDeviceName = "WorkPC",
            remoteRootPath = remoteRoot,
            localCwd = localRoot.absolutePath,
        ).associateBy { it.name }

        assertEquals(
            setOf("group_dir_list", "group_dir_search", "group_dir_read", "group_dir_pull", "group_dir_push"),
            tools.keys,
        )

        val listOut = tools.getValue("group_dir_list").exec(buildJsonObject {})
        assertTrue(listOut.contains("[dir]  src/"))

        val searchOut = tools.getValue("group_dir_search").exec(buildJsonObject { put("query", "App") })
        assertTrue(searchOut.contains("src/App.kt"))

        val readOut = tools.getValue("group_dir_read").exec(buildJsonObject { put("path", "src/App.kt") })
        assertTrue(readOut.contains("sha256: $originalSha"))
        assertTrue(readOut.contains("fun version() = 1"))

        val pullOut = tools.getValue("group_dir_pull").exec(
            buildJsonObject {
                put("remotePath", "src/App.kt")
                put("localPath", "copied/App.kt")
            },
        )
        assertTrue(pullOut.contains("Pulled src/App.kt -> copied/App.kt"))
        assertEquals(originalText, File(localRoot, "copied/App.kt").readText())

        // Simulated conflict on push (first test conflict path: inject failure via failNext on fs.write_chunk)
        transport.result = { call ->
            if (call.method == "fs.write_chunk") {
                transport.failNext = io.github.sadami3066.sora.data.relay.RemoteCallError(
                    "conflict",
                    "CONFLICT|sha_mismatch|$originalSha|55|Modified by peer",
                )
                // trigger second fail? Wait: failNext consumes BEFORE result() in FakeRemoteTransport,
                // so set simulatedConflict flag on first chunk by using server conflict error!
                null
            } else {
                buildJsonObject {}
            }
        }
        // Fail on fs.write_chunk via RemoteCallError directly
        transport.failNext = io.github.sadami3066.sora.data.relay.RemoteCallError(
            "conflict",
            "CONFLICT|sha_mismatch|$originalSha|55|Modified by peer",
        )
        val conflictResult = tools.getValue("group_dir_push").execute(
            "conflict-call",
            buildJsonObject {
                put("localPath", "copied/App.kt")
                put("remotePath", "src/App.kt")
                put("baseSha256", "deadbeef")
            },
            null,
            null,
        )
        assertEquals(true, conflictResult.isError)
        val conflictOut = (conflictResult.content.first() as TextContent).text
        assertTrue("Expected CONFLICT output, got: $conflictOut", conflictOut.startsWith("CONFLICT:"))
        assertTrue(conflictOut.contains("currentSha256=$originalSha"))

        assertEquals(
            io.github.sadami3066.sora.sdk.agent.ToolExecutionMode.Parallel,
            tools.getValue("group_dir_list").executionMode,
        )
        assertEquals(
            io.github.sadami3066.sora.sdk.agent.ToolExecutionMode.Parallel,
            tools.getValue("group_dir_search").executionMode,
        )
        assertEquals(
            io.github.sadami3066.sora.sdk.agent.ToolExecutionMode.Parallel,
            tools.getValue("group_dir_read").executionMode,
        )
        assertEquals(
            io.github.sadami3066.sora.sdk.agent.ToolExecutionMode.Sequential,
            tools.getValue("group_dir_push").executionMode,
        )
        val maxBytesProp = tools.getValue("group_dir_read").parameters["properties"]
            ?.let { it as kotlinx.serialization.json.JsonObject }
            ?.get("maxBytes")
            ?.let { it as kotlinx.serialization.json.JsonObject }
        val maxBytesDesc = (maxBytesProp?.get("description") as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        assertTrue("Expected default 51200 in description, got: $maxBytesDesc", maxBytesDesc.contains("51200"))

        // Successful push when remote accepts baseSha256
        simulatedConflict = false
        transport.result = { call ->
            when (call.method) {
                "fs.write_chunk" -> buildJsonObject {
                    put("transferId", call.params.getValue("transferId").jsonPrimitive.content)
                    put("written", originalBytes.size.toLong())
                    put("eof", true)
                    put("sha256", originalSha)
                    put("modifiedAt", 99L)
                }
                else -> buildJsonObject {}
            }
        }
        val pushOk = tools.getValue("group_dir_push").exec(
            buildJsonObject {
                put("localPath", "copied/App.kt")
                put("remotePath", "src/App.kt")
                put("baseSha256", originalSha)
            },
        )
        assertTrue(pushOk.contains("Pushed copied/App.kt -> src/App.kt"))

        // Offline host produces structured host_offline naming WorkPC (never raw deviceId)
        transport.setOnline(false)
        val offlineErr = runCatching {
            tools.getValue("group_dir_list").exec(buildJsonObject {})
        }.exceptionOrNull()
        assertTrue(offlineErr is IllegalStateException)
        val msg = offlineErr!!.message.orEmpty()
        assertTrue(msg.contains("host_offline"))
        assertTrue(msg.contains("WorkPC"))
        assertFalse(msg.contains(FakeRemoteTransport.DEVICE_ID))
    }

    @Test
    fun buildGroupToolsOnlyActiveWhenGroupWorkingDirIsRemote() = runTest {
        val rootDir = Files.createTempDirectory("grp-tools-coord").toFile()
        try {
            val store = GroupStore(rootDir)
            val runtime = FakeAgentRuntime(rootDir)
            val qc = QuestionCenter(persistScope = backgroundScope)
            val transport = FakeRemoteTransport(online = true)
            val fileClient = RemoteFileClient(transport, ioDispatcher = StandardTestDispatcher(testScheduler))
            val coord = GroupCoordinator(
                scope = backgroundScope,
                groupStore = store,
                runtimeHost = runtime,
                questionCenter = qc,
                botsProvider = {
                    listOf(
                        GroupBotTarget(
                            botRef = "bot:pc:api",
                            botId = "api",
                            botName = "API",
                            deviceId = "pc",
                            deviceName = "PC",
                            isLocal = true,
                        ),
                        GroupBotTarget(
                            botRef = "bot:dev_phone_xyz:qa",
                            botId = "qa",
                            botName = "QA",
                            deviceId = "dev_phone_xyz",
                            deviceName = "Pixel Phone",
                            isLocal = false,
                        ),
                    )
                },
                selfDeviceIdProvider = { "pc" },
                selfDeviceNameProvider = { "PC" },
                remoteTransport = transport,
                remoteFileClient = fileClient,
                deviceNameProvider = { if (it == "dev_phone_xyz") "Pixel Phone" else null },
            )

            // 1. No group yet -> empty tools
            assertTrue(coord.buildGroupToolsForLocalBot("api", "/tmp/ws").isEmpty())

            // 2. Group with local workingDir -> empty tools
            val gLocal = coord.createGroup(
                name = "LocalProj",
                workingDir = GroupWorkingDir("pc", "/tmp/local_proj"),
                memberBotRefs = listOf("bot:pc:api"),
            )
            assertTrue(coord.buildGroupToolsForLocalBot("api", "/tmp/ws").isEmpty())

            // 3. Switch workingDir to remote device -> 5 group_dir_* tools + prompt uses human name, no raw deviceId
            coord.updateGroup(gLocal.id, workingDir = GroupWorkingDir("dev_phone_xyz", "/sdcard/Work"))
            val activeTools = coord.buildGroupToolsForLocalBot("api", "/tmp/ws")
            assertEquals(5, activeTools.size)
            val sections = coord.buildGroupPromptSections("api", "/tmp/ws")
            val ctx = sections["group_context"].orEmpty()
            assertTrue(ctx.contains("Pixel Phone"))
            assertFalse(ctx.contains("dev_phone_xyz"))
            assertTrue(ctx.contains("group_dir_push"))
        } finally {
            rootDir.deleteRecursively()
        }
    }

    private suspend fun CodingTool.exec(args: JsonObject): String {
        val result = execute("call-1", args, null, null)
        return result.content.joinToString("\n") { (it as? TextContent)?.text.orEmpty() }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
