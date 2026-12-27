package io.github.sadami3066.sora.host.cli

import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.parse
import io.github.sadami3066.sora.host.core.SoraController
import io.github.sadami3066.sora.host.platform.LinuxHostPlatform
import io.github.sadami3066.sora.host.platform.PathLayout
import io.github.sadami3066.sora.host.server.DaemonApiClient
import io.github.sadami3066.sora.host.server.LocalControlServer
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.io.StringReader
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DaemonCliIntegrationTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun runCli(home: File, vararg args: String): Triple<Int, String, String> {
        val outBuf = ByteArrayOutputStream()
        val errBuf = ByteArrayOutputStream()
        val env = CliRuntimeEnv(
            homeOverride = home,
            out = PrintStream(outBuf, true, Charsets.UTF_8),
            err = PrintStream(errBuf, true, Charsets.UTF_8),
        )
        val cmd = SoraRootCommand(env)
        val code = try {
            cmd.parse(args.toList())
            0
        } catch (res: ProgramResult) {
            res.statusCode
        }
        return Triple(code, outBuf.toString(Charsets.UTF_8), errBuf.toString(Charsets.UTF_8))
    }

    @Test
    fun daemonAttachModeCoversFullCommandTreeWithCleanJson() = runBlocking {
        val tempDir = Files.createTempDirectory("sora-daemon-cli-test-").toFile()
        val homeDir = File(tempDir, ".sora")
        val platform = LinuxHostPlatform(PathLayout(homeDir))
        val controller = SoraController(platform)
        controller.bootstrap()
        val server = LocalControlServer(controller = controller, requestedPort = 0)
        try {
            server.start()
            assertTrue(platform.paths.serveLockFile.isFile)

            // Both root-level and subcommand-level --json placement.
            val (sCode, sOut, _) = runCli(homeDir, "--json", "status")
            assertEquals(0, sCode)
            val sJson = json.parseToJsonElement(sOut).jsonObject
            assertEquals(homeDir.absolutePath, sJson["homeDir"]?.jsonPrimitive?.content)

            val (rCode, rOut, _) = runCli(homeDir, "daemon", "reload", "--json")
            assertEquals(0, rCode)
            assertEquals("true", json.parseToJsonElement(rOut).jsonObject["ok"]?.jsonPrimitive?.content)

            // Bots CRUD + policy + instructions
            val (baCode, baOut, _) = runCli(homeDir, "bot", "add", "AgentCli", "--intro", "CLI bot", "--json")
            assertEquals(0, baCode)
            val botId = json.parseToJsonElement(baOut).jsonObject["id"]?.jsonPrimitive?.content
            assertNotNull(botId)

            val (blCode, blOut, _) = runCli(homeDir, "bot", "list", "--json")
            assertEquals(0, blCode)
            assertTrue(json.parseToJsonElement(blOut).jsonArray.any { it.jsonObject["id"]?.jsonPrimitive?.content == botId })

            val (bsCode, bsOut, _) = runCli(homeDir, "bot", "show", botId!!, "--json")
            assertEquals(0, bsCode)
            assertEquals("AgentCli", json.parseToJsonElement(bsOut).jsonObject["name"]?.jsonPrimitive?.content)

            val (bpCode, bpOut, _) = runCli(homeDir, "bot", "policy", "get", botId, "--json")
            assertEquals(0, bpCode)
            assertNotNull(json.parseToJsonElement(bpOut).jsonObject["memoryScope"])

            val (bisCode, bisOut, _) = runCli(homeDir, "bot", "instructions", "set", botId, "--text", "Be concise.", "--json")
            assertEquals(0, bisCode)
            assertEquals("true", json.parseToJsonElement(bisOut).jsonObject["exists"]?.jsonPrimitive?.content)

            val (bigCode, bigOut, _) = runCli(homeDir, "bot", "instructions", "get", botId, "--json")
            assertEquals(0, bigCode)
            assertEquals("Be concise.", json.parseToJsonElement(bigOut).jsonObject["content"]?.jsonPrimitive?.content?.trim())

            val (brmCode, _, _) = runCli(homeDir, "bot", "rm", botId, "--json")
            assertEquals(0, brmCode)

            // Groups CRUD
            val (gcCode, gcOut, _) = runCli(homeDir, "group", "create", "OpsGroup", "--brief", "Ops coordination", "--json")
            assertEquals(0, gcCode)
            val groupId = json.parseToJsonElement(gcOut).jsonObject["id"]?.jsonPrimitive?.content
            assertNotNull(groupId)

            val (glCode, glOut, _) = runCli(homeDir, "group", "list", "--json")
            assertEquals(0, glCode)
            assertTrue(json.parseToJsonElement(glOut).jsonArray.any { it.jsonObject["id"]?.jsonPrimitive?.content == groupId })

            val (gsCode, gsOut, _) = runCli(homeDir, "group", "show", groupId!!, "--json")
            assertEquals(0, gsCode)
            assertEquals("OpsGroup", json.parseToJsonElement(gsOut).jsonObject["name"]?.jsonPrimitive?.content)

            val (gdCode, _, _) = runCli(homeDir, "group", "delete", groupId, "--json")
            assertEquals(0, gdCode)

            // Super status & settings
            val (supCode, supOut, _) = runCli(homeDir, "super", "status", "--json")
            assertEquals(0, supCode)
            assertNotNull(json.parseToJsonElement(supOut).jsonObject["modelId"])

            val (ssetCode, ssetOut, _) = runCli(homeDir, "super", "settings", "set", "--receipt-max-chars", "2200", "--json")
            assertEquals(0, ssetCode)
            assertEquals("2200", json.parseToJsonElement(ssetOut).jsonObject["receiptMaxChars"]?.jsonPrimitive?.content)

            val (sgetCode, sgetOut, _) = runCli(homeDir, "super", "settings", "--json")
            assertEquals(0, sgetCode)
            assertEquals("2200", json.parseToJsonElement(sgetOut).jsonObject["receiptMaxChars"]?.jsonPrimitive?.content)

            // Workspace FS upload / ls / read / search / rm
            val uploadSrc = File(tempDir, "hello.txt").apply { writeText("hello from cli test\n", Charsets.UTF_8) }
            val (fuCode, _, _) = runCli(homeDir, "fs", "upload", uploadSrc.absolutePath, "hello.txt", "--bot", "home", "--json")
            assertEquals(0, fuCode)

            val (flsCode, flsOut, _) = runCli(homeDir, "fs", "ls", "--bot", "home", "--json")
            assertEquals(0, flsCode)
            assertTrue(json.parseToJsonElement(flsOut).jsonObject["entries"]?.jsonArray?.any { it.jsonObject["name"]?.jsonPrimitive?.content == "hello.txt" } == true)

            val (frdCode, frdOut, _) = runCli(homeDir, "fs", "read", "hello.txt", "--bot", "home", "--json")
            assertEquals(0, frdCode)
            assertTrue(json.parseToJsonElement(frdOut).jsonObject["content"]?.jsonPrimitive?.content?.contains("hello from cli test") == true)

            val (fshCode, fshOut, _) = runCli(homeDir, "fs", "search", "hello", "--bot", "home", "--json")
            assertEquals(0, fshCode)
            assertTrue(json.parseToJsonElement(fshOut).jsonObject["entries"]?.jsonArray?.isNotEmpty() == true)

            val (frmCode, _, _) = runCli(homeDir, "fs", "rm", "hello.txt", "--bot", "home", "--json")
            assertEquals(0, frmCode)

            // Terminals open / list / close + exec
            val (toCode, toOut, _) = runCli(homeDir, "term", "open", "--bot", "home", "--json")
            assertEquals(0, toCode)
            val termId = json.parseToJsonElement(toOut).jsonObject["id"]?.jsonPrimitive?.content
            assertNotNull(termId)

            val (tlCode, tlOut, _) = runCli(homeDir, "term", "list", "--bot", "home", "--json")
            assertEquals(0, tlCode)
            assertTrue(json.parseToJsonElement(tlOut).jsonArray.any { it.jsonObject["id"]?.jsonPrimitive?.content == termId })

            val (tcCode, _, _) = runCli(homeDir, "term", "close", termId!!, "--json")
            assertEquals(0, tcCode)

            val (exCode, exOut, exErr) = runCli(homeDir, "exec", "--bot", "home", "--timeout", "15", "--json", "echo sora-cli-ok")
            assertEquals("exec failed: err=$exErr out=$exOut", 0, exCode)
            val exJson = json.parseToJsonElement(exOut).jsonObject
            assertEquals("0", exJson["exitCode"]?.jsonPrimitive?.content)
            assertTrue(exJson["output"]?.jsonPrimitive?.content?.contains("sora-cli-ok") == true)

            // Custom provider CRUD
            val (paCode, paOut, _) = runCli(
                homeDir, "provider", "custom", "add",
                "--id", "cli-test-p",
                "--name", "CLI Test",
                "--protocol", "openai-completions",
                "--base-url", "https://example.invalid/v1",
                "--model", "test-model",
                "--json",
            )
            assertEquals(0, paCode)
            assertEquals("cli-test-p", json.parseToJsonElement(paOut).jsonObject["id"]?.jsonPrimitive?.content)

            val (plCode, plOut, _) = runCli(homeDir, "provider", "custom", "list", "--json")
            assertEquals(0, plCode)
            assertTrue(json.parseToJsonElement(plOut).jsonArray.any { it.jsonObject["id"]?.jsonPrimitive?.content == "cli-test-p" })

            val (prmCode, _, _) = runCli(homeDir, "provider", "custom", "rm", "cli-test-p", "--json")
            assertEquals(0, prmCode)

            // Timers CRUD
            val (taCode, taOut, _) = runCli(
                homeDir, "timer", "add", "MorningCheck",
                "--prompt", "check status",
                "--type", "daily",
                "--time", "09:00",
                "--target", "home",
                "--json",
            )
            assertEquals(0, taCode)
            val timerId = json.parseToJsonElement(taOut).jsonObject["id"]?.jsonPrimitive?.content
            assertNotNull(timerId)

            val (tmlCode, tmlOut, _) = runCli(homeDir, "timer", "list", "--json")
            assertEquals(0, tmlCode)
            assertTrue(json.parseToJsonElement(tmlOut).jsonArray.any { it.jsonObject["id"]?.jsonPrimitive?.content == timerId })

            val (tmtCode, tmtOut, _) = runCli(homeDir, "timer", "toggle", timerId!!, "false", "--json")
            assertEquals(0, tmtCode)
            assertEquals("false", json.parseToJsonElement(tmtOut).jsonObject["enabled"]?.jsonPrimitive?.content)

            val (tmrCode, _, _) = runCli(homeDir, "timer", "rm", timerId, "--json")
            assertEquals(0, tmrCode)

            // Memory status / event-add / events / export
            val (msCode, msOut, _) = runCli(homeDir, "memory", "status", "--json")
            assertEquals(0, msCode)
            assertNotNull(json.parseToJsonElement(msOut).jsonObject["activeEvents"])

            val (meaCode, meaOut, _) = runCli(homeDir, "memory", "event-add", "Prefers concise CLI output", "--kind", "PREFERENCE", "--json")
            assertEquals(0, meaCode)
            val evId = json.parseToJsonElement(meaOut).jsonObject["id"]?.jsonPrimitive?.content
            assertNotNull(evId)

            val (melCode, melOut, _) = runCli(homeDir, "memory", "events", "--query", "concise CLI", "--json")
            assertEquals(0, melCode)
            assertTrue(json.parseToJsonElement(melOut).jsonArray.any { it.jsonObject["id"]?.jsonPrimitive?.content == evId })

            val (mexCode, mexOut, _) = runCli(homeDir, "memory", "export", "--json")
            assertEquals(0, mexCode)
            assertTrue(json.parseToJsonElement(mexOut).jsonObject["markdown"]?.jsonPrimitive?.content?.isNotEmpty() == true)

            // Questions, skills, inbox
            val (qlCode, qlOut, _) = runCli(homeDir, "question", "list", "--json")
            assertEquals(0, qlCode)
            assertTrue(json.parseToJsonElement(qlOut).jsonArray.isEmpty())

            val (sklCode, sklOut, _) = runCli(homeDir, "skill", "list", "--json")
            assertEquals(0, sklCode)
            assertNotNull(json.parseToJsonElement(sklOut).jsonArray)

            val (inlCode, inlOut, _) = runCli(homeDir, "inbox", "list", "--json")
            assertEquals(0, inlCode)
            assertTrue(json.parseToJsonElement(inlOut).jsonArray.isEmpty())
        } finally {
            server.stop()
            controller.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun attachModeFailsWithExitCode3WhenNoDaemonRunning() {
        val tempDir = Files.createTempDirectory("sora-no-daemon-test-").toFile()
        try {
            val homeDir = File(tempDir, ".sora")
            val (code, out, err) = runCli(homeDir, "--daemon", "attach", "--json", "status")
            assertEquals(CliExitCodes.UNAVAILABLE_OR_CONFLICT, code)
            assertEquals("", out.trim())
            val errJson = json.parseToJsonElement(err.trim()).jsonObject
            assertEquals("daemon_not_running", errJson["code"]?.jsonPrimitive?.content)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun standaloneAutoFallbackDoesNotLeaveServeLock() {
        val tempDir = Files.createTempDirectory("sora-ephemeral-cli-test-").toFile()
        try {
            val homeDir = File(tempDir, ".sora")
            val lockFile = File(homeDir, "cache/serve.lock")

            val (c1, o1, _) = runCli(homeDir, "bot", "list", "--json")
            assertEquals(0, c1)
            assertTrue(json.parseToJsonElement(o1).jsonArray.isNotEmpty())
            assertFalse(lockFile.exists())

            val (c2, o2, _) = runCli(homeDir, "group", "list", "--json")
            assertEquals(0, c2)
            assertNotNull(json.parseToJsonElement(o2).jsonArray)
            assertFalse(lockFile.exists())

            val (c3, o3, _) = runCli(homeDir, "fs", "ls", "--bot", "home", "--json")
            assertEquals(0, c3)
            assertNotNull(json.parseToJsonElement(o3).jsonObject["entries"])
            assertFalse(lockFile.exists())

            val (c4, o4, _) = runCli(homeDir, "provider", "custom", "list", "--json")
            assertEquals(0, c4)
            assertNotNull(json.parseToJsonElement(o4).jsonArray)
            assertFalse(lockFile.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun outputGuardRoutesStraySystemOutToStderr() {
        val realOut = System.out
        val errBuf = ByteArrayOutputStream()
        val fakeErr = PrintStream(errBuf, true, Charsets.UTF_8)
        try {
            CliOutputGuard.withCleanStdout(enabled = true, out = realOut, err = fakeErr) {
                System.out.println("STRAY_LOG_LINE")
            }
            assertTrue(errBuf.toString(Charsets.UTF_8).contains("STRAY_LOG_LINE"))
        } finally {
            System.setOut(realOut)
        }
    }

    @Test
    fun continueLastReopensMostRecentAdhocSession() = runBlocking {
        val tempDir = Files.createTempDirectory("sora-continue-test-").toFile()
        val homeDir = File(tempDir, ".sora")
        val workDir = File(tempDir, "repo").apply { mkdirs() }
        val platform = LinuxHostPlatform(PathLayout(homeDir))
        val controller = SoraController(platform)
        controller.bootstrap()
        try {
            val first = HeadlessRunner.openTargetSession(
                controller,
                workDir,
                SessionLaunchOptions(cwd = workDir),
                botId = null,
            )
            val firstFile = first.filePath?.let(::File)
            assertNotNull(firstFile)
            // SDK SessionManager creates the JSONL file lazily on the first persisted message; seed the header
            // to simulate a previously active session on disk when no LLM turn is executed in unit tests.
            if (!firstFile!!.isFile) {
                firstFile.parentFile?.mkdirs()
                val escapedCwd = workDir.canonicalPath.replace("\\", "\\\\").replace("\"", "\\\"")
                firstFile.writeText(
                    """{"type":"session","version":3,"id":"${first.sessionId}","timestamp":"${java.time.Instant.now()}","cwd":"$escapedCwd"}""" + "\n",
                    Charsets.UTF_8,
                )
            }
            assertTrue(firstFile.isFile)
            controller.runtimeHost.closeSession(first.sessionId)

            val continued = HeadlessRunner.openTargetSession(
                controller,
                workDir,
                SessionLaunchOptions(cwd = workDir, continueLast = true),
                botId = null,
            )
            assertEquals(first.sessionId, continued.sessionId)
        } finally {
            controller.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun daemonRpcRunnerSupportsExpandedMethods() = runBlocking {
        val tempDir = Files.createTempDirectory("sora-daemon-rpc-test-").toFile()
        val homeDir = File(tempDir, ".sora")
        val platform = LinuxHostPlatform(PathLayout(homeDir))
        val controller = SoraController(platform)
        controller.bootstrap()
        val server = LocalControlServer(controller = controller, requestedPort = 0, lockFile = null)
        val port = server.start()
        val client = DaemonApiClient("http://127.0.0.1:$port", server.bearerToken)
        try {
            val ping = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":1,"method":"rpc.ping"}""")
            assertEquals("true", ping["result"]?.jsonObject?.get("pong")?.jsonPrimitive?.content)

            val caps = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":2,"method":"rpc.capabilities"}""")
            assertTrue(caps["result"]?.jsonObject?.get("methods")?.jsonArray?.size ?: 0 >= 40)

            val status = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":3,"method":"status.get"}""")
            assertEquals(homeDir.absolutePath, status["result"]?.jsonObject?.get("homeDir")?.jsonPrimitive?.content)

            val bots = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":4,"method":"bots.list"}""")
            assertTrue(bots["result"]?.jsonArray?.isNotEmpty() == true)

            val grpCreate = RpcRunner.handleDaemonLine(
                client, DaemonOrigin.EPHEMERAL,
                """{"jsonrpc":"2.0","id":5,"method":"groups.create","params":{"name":"RpcGroup"}}""",
            )
            val gid = grpCreate["result"]?.jsonObject?.get("id")?.jsonPrimitive?.content
            assertNotNull(gid)

            val grpList = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":6,"method":"groups.list"}""")
            assertTrue(grpList["result"]?.jsonArray?.any { it.jsonObject["id"]?.jsonPrimitive?.content == gid } == true)

            val superState = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":7,"method":"super.state"}""")
            assertNotNull(superState["result"]?.jsonObject?.get("modelId"))

            val qList = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":8,"method":"questions.list"}""")
            assertNotNull(qList["result"]?.jsonArray)

            val fsList = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":9,"method":"fs.list","params":{"botId":"home"}}""")
            assertNotNull(fsList["result"]?.jsonObject?.get("entries"))

            val tList = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":10,"method":"timers.list"}""")
            assertNotNull(tList["result"]?.jsonArray)

            val mSnap = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":11,"method":"memory.snapshot"}""")
            assertNotNull(mSnap["result"]?.jsonObject?.get("overview"))

            val unknown = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":12,"method":"does.not.exist"}""")
            assertEquals("-32601", unknown["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content)

            // Piped runWithDaemon smoke check
            val outBuf = ByteArrayOutputStream()
            val stdin = BufferedReader(StringReader("""{"jsonrpc":"2.0","id":99,"method":"rpc.ping"}""" + "\n"))
            val code = RpcRunner.runWithDaemon(client, DaemonOrigin.EPHEMERAL, stdin, PrintStream(outBuf, true, Charsets.UTF_8))
            assertEquals(0, code)
            assertTrue(outBuf.toString(Charsets.UTF_8).contains(""""pong":true"""))

            // session.list includes id/sessionId
            val sessList = RpcRunner.handleDaemonLine(client, DaemonOrigin.EPHEMERAL, """{"jsonrpc":"2.0","id":13,"method":"session.list"}""")
            val firstSess = sessList["result"]?.jsonArray?.firstOrNull()?.jsonObject
            assertNotNull(firstSess?.get("id")?.jsonPrimitive?.content)
            assertNotNull(firstSess?.get("sessionId")?.jsonPrimitive?.content)

            // bots.update applies defaultModel even without explicit updateDefaultModel
            val botAdded = RpcRunner.handleDaemonLine(
                client, DaemonOrigin.EPHEMERAL,
                """{"jsonrpc":"2.0","id":14,"method":"bots.add","params":{"name":"RpcModelBot"}}""",
            )
            val rpcBotId = botAdded["result"]?.jsonObject?.get("id")?.jsonPrimitive?.content
            assertNotNull(rpcBotId)
            val botUpdated = RpcRunner.handleDaemonLine(
                client, DaemonOrigin.EPHEMERAL,
                """{"jsonrpc":"2.0","id":15,"method":"bots.update","params":{"botId":"$rpcBotId","defaultModel":"openai/gpt-5","defaultThinkingLevel":"HIGH"}}""",
            )
            assertEquals("openai/gpt-5", botUpdated["result"]?.jsonObject?.get("defaultModel")?.jsonPrimitive?.content)
            assertEquals("HIGH", botUpdated["result"]?.jsonObject?.get("defaultThinkingLevel")?.jsonPrimitive?.content)

            // Concurrent piped RPC requests all complete before EOF exit
            val multiBuf = ByteArrayOutputStream()
            val multiIn = BufferedReader(
                StringReader(
                    listOf(
                        """{"jsonrpc":"2.0","id":101,"method":"rpc.ping"}""",
                        """{"jsonrpc":"2.0","id":102,"method":"status.get"}""",
                        """{"jsonrpc":"2.0","id":103,"method":"bots.list"}""",
                    ).joinToString("\n") + "\n",
                ),
            )
            val multiCode = RpcRunner.runWithDaemon(client, DaemonOrigin.EPHEMERAL, multiIn, PrintStream(multiBuf, true, Charsets.UTF_8))
            assertEquals(0, multiCode)
            val multiLines = multiBuf.toString(Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.toList()
            assertEquals(3, multiLines.size)
        } finally {
            client.close()
            server.stop()
            controller.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun cliRegressionFixesWorkEndToEnd() = runBlocking {
        val tempDir = Files.createTempDirectory("sora-cli-regressions-").toFile()
        val homeDir = File(tempDir, ".sora")
        val platform = LinuxHostPlatform(PathLayout(homeDir))
        val controller = SoraController(platform)
        controller.bootstrap()
        val server = LocalControlServer(controller = controller, requestedPort = 0)
        try {
            server.start()

            // 1. bot update --thinking preserves defaultModel; bot config --model preserves defaultThinkingLevel
            val (addCode, addOut, _) = runCli(homeDir, "bot", "add", "ModelKeepBot", "--model", "openai/gpt-4o", "--thinking", "medium", "--json")
            assertEquals(0, addCode)
            val botId = json.parseToJsonElement(addOut).jsonObject["id"]!!.jsonPrimitive.content

            val (updCode, updOut, _) = runCli(homeDir, "bot", "update", botId, "--thinking", "high", "--json")
            assertEquals(0, updCode)
            val updJson = json.parseToJsonElement(updOut).jsonObject
            assertEquals("openai/gpt-4o", updJson["defaultModel"]?.jsonPrimitive?.content)
            assertEquals("HIGH", updJson["defaultThinkingLevel"]?.jsonPrimitive?.content)

            val (cfgCode, _, _) = runCli(homeDir, "bot", "config", botId, "--model", "anthropic/claude-sonnet-4", "--json")
            assertEquals(0, cfgCode)
            val (_, showOut, _) = runCli(homeDir, "bot", "show", botId, "--json")
            val showJson = json.parseToJsonElement(showOut).jsonObject
            assertEquals("anthropic/claude-sonnet-4", showJson["defaultModel"]?.jsonPrimitive?.content)
            assertEquals("HIGH", showJson["defaultThinkingLevel"]?.jsonPrimitive?.content)

            // 2. config set servePort goes through HTTP API
            val (spCode, _, _) = runCli(homeDir, "config", "set", "servePort", "18765", "--json")
            assertEquals(0, spCode)
            val (gpCode, gpOut, _) = runCli(homeDir, "config", "get", "servePort", "--json")
            assertEquals(0, gpCode)
            assertEquals("18765", json.parseToJsonElement(gpOut).jsonObject["value"]?.jsonPrimitive?.content)

            // 3. provider custom update --clear-headers --clear-compat
            val (cpAddCode, _, _) = runCli(
                homeDir, "provider", "custom", "add",
                "--id", "clr-test",
                "--name", "Clear Test",
                "--base-url", "https://example.invalid/v1",
                "--header", "X-One:val",
                "--compat-json", """{"supportsDeveloperRole":false}""",
                "--model", "m1",
                "--json",
            )
            assertEquals(0, cpAddCode)
            val (cpUpdCode, cpUpdOut, _) = runCli(
                homeDir, "provider", "custom", "update", "clr-test",
                "--clear-headers", "--clear-compat", "--json",
            )
            assertEquals(0, cpUpdCode)
            val cpObj = json.parseToJsonElement(cpUpdOut).jsonObject
            val headersObj = cpObj["headers"]?.jsonObject
            assertTrue(headersObj == null || headersObj.isEmpty())
            assertTrue(cpObj["compat"] == null || cpObj["compat"] is kotlinx.serialization.json.JsonNull)

            // 4. exec preserves multi-digit exit code
            val (exCode, exOut, _) = runCli(homeDir, "exec", "--bot", "home", "--timeout", "15", "--json", "sh -c 'exit 42'")
            assertEquals(42, exCode)
            assertEquals("42", json.parseToJsonElement(exOut).jsonObject["exitCode"]?.jsonPrimitive?.content)

            // 5. question answer rejects empty answers
            val (qaCode, _, _) = runCli(homeDir, "question", "answer", "req-missing", "--json")
            assertEquals(CliExitCodes.USAGE_ERROR, qaCode)
        } finally {
            server.stop()
            controller.shutdown()
            tempDir.deleteRecursively()
        }
    }
}
