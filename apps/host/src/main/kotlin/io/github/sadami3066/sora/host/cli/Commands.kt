package io.github.sadami3066.sora.host.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.requireObject
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.multiple
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.file
import com.github.ajalt.clikt.parameters.types.int
import io.github.sadami3066.sora.data.relay.RelayError
import io.github.sadami3066.sora.data.relay.RelayLiveState
import io.github.sadami3066.sora.host.brand.AppBrand
import io.github.sadami3066.sora.host.core.CheckSeverity
import io.github.sadami3066.sora.host.core.DoctorReport
import io.github.sadami3066.sora.host.core.SoraController
import io.github.sadami3066.sora.host.platform.HostPlatform
import io.github.sadami3066.sora.host.platform.HostPlatforms
import io.github.sadami3066.sora.host.platform.HostServiceManagers
import io.github.sadami3066.sora.host.platform.OsKind
import io.github.sadami3066.sora.host.server.CreateMemoryEventRequest
import io.github.sadami3066.sora.host.server.DaemonApiClient
import io.github.sadami3066.sora.host.server.DaemonApiException
import io.github.sadami3066.sora.host.server.HealthResponse
import io.github.sadami3066.sora.host.server.ImportMcpRawRequest
import io.github.sadami3066.sora.host.server.LocalControlClient
import io.github.sadami3066.sora.host.server.LocalControlServer
import io.github.sadami3066.sora.host.server.McpServerDto
import io.github.sadami3066.sora.host.server.MemoryBlockDto
import io.github.sadami3066.sora.host.server.MemoryEntityDto
import io.github.sadami3066.sora.host.server.MemoryEventDto
import io.github.sadami3066.sora.host.server.MemoryFullSnapshotResponse
import io.github.sadami3066.sora.host.server.PairCodeResponse
import io.github.sadami3066.sora.host.server.RelayPairRequest
import io.github.sadami3066.sora.host.server.RelayStatusDto
import io.github.sadami3066.sora.host.server.StatusResponse
import io.github.sadami3066.sora.host.server.UpsertMcpServerRequest
import io.github.sadami3066.sora.runtime.ProviderCatalog
import io.github.sadami3066.sora.runtime.ThinkingLevel
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.PrintStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class CliRuntimeEnv(
    val homeOverride: File? = null,
    val out: PrintStream = System.out,
    val err: PrintStream = System.err,
    val platformFactory: (File?) -> HostPlatform = { HostPlatforms.detect(it) },
)

internal class ControllerHolder(
    val env: CliRuntimeEnv,
    val cliHomeDir: File? = null,
    val jsonFlag: Boolean = false,
    val daemonMode: CliDaemonMode = CliDaemonMode.AUTO,
    val relayWaitSeconds: Int = 5,
) {
    fun withController(homeArg: File? = null, block: suspend (SoraController) -> Int): Int {
        val platform = env.platformFactory(homeArg ?: cliHomeDir ?: env.homeOverride)
        val controller = SoraController(platform)
        return runBlocking {
            try {
                block(controller)
            } finally {
                runCatching { controller.shutdown() }
            }
        }
    }

    internal fun selectorNeedsRelay(selector: String?): Boolean {
        val clean = selector?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (clean.equals("home", ignoreCase = true)) return false
        if (clean.startsWith("remote:")) return true
        val platform = env.platformFactory(cliHomeDir ?: env.homeOverride)
        val registry = io.github.sadami3066.sora.host.config.BotRegistry(
            paths = platform.paths,
            settingsStore = io.github.sadami3066.sora.host.config.HostSettingsStore(platform.paths.settingsFile),
        )
        return runBlocking { registry.findBot(clean) == null }
    }

    suspend fun <T> withApiClient(
        needsRelay: Boolean = false,
        block: suspend (DaemonApiClient, DaemonOrigin) -> T,
    ): T {
        val platform = env.platformFactory(cliHomeDir ?: env.homeOverride)
        if (daemonMode != CliDaemonMode.STANDALONE) {
            val attachedLock = LocalControlClient(platform.paths.serveLockFile).use { probe ->
                val lock = probe.activeLock()
                if (lock != null && probe.fetchStatus() != null) lock else null
            }
            if (attachedLock != null) {
                val client = DaemonApiClient("http://127.0.0.1:${attachedLock.port}", attachedLock.token)
                return try {
                    block(client, DaemonOrigin.ATTACHED)
                } finally {
                    client.close()
                }
            }
        }

        if (daemonMode == CliDaemonMode.ATTACH) {
            throw DaemonApiException(
                httpStatus = 503,
                code = "daemon_not_running",
                message = "No running ${AppBrand.CLI_NAME} daemon found for ${platform.paths.homeDir.absolutePath}. Start it with `${AppBrand.CLI_NAME} serve` or omit `--daemon attach`.",
            )
        }

        val controller = SoraController(platform)
        controller.bootstrap()
        var server: LocalControlServer? = null
        var client: DaemonApiClient? = null
        return try {
            if (needsRelay && controller.relayStore.read() != null) {
                val timeoutMs = relayWaitSeconds.coerceIn(1, 60).toLong() * 1_000L
                val deadlineMs = System.currentTimeMillis() + timeoutMs
                coroutineScope {
                    val devicesRefreshed = CompletableDeferred<Unit>()
                    val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) {
                        controller.relayLive.devices.drop(1).first()
                        devicesRefreshed.complete(Unit)
                    }
                    try {
                        controller.startDaemonServices()
                        val connected = withTimeoutOrNull(timeoutMs) {
                            controller.relayLive.state.first { it == RelayLiveState.Online }
                        }
                        if (connected != null) {
                            val remainingMs = (deadlineMs - System.currentTimeMillis()).coerceAtLeast(150L)
                            withTimeoutOrNull(minOf(remainingMs, 1_500L)) {
                                devicesRefreshed.await()
                            }
                        }
                    } finally {
                        refreshJob.cancel()
                    }
                }
            }
            val ephemeral = LocalControlServer(
                controller = controller,
                requestedPort = 0,
                lockFile = null,
            )
            server = ephemeral
            val port = ephemeral.start()
            val api = DaemonApiClient("http://127.0.0.1:$port", ephemeral.bearerToken)
            client = api
            block(api, DaemonOrigin.EPHEMERAL)
        } finally {
            runCatching { client?.close() }
            runCatching { server?.stop() }
            runCatching { controller.shutdown() }
        }
    }
}

class SoraRootCommand internal constructor(
    private val env: CliRuntimeEnv = CliRuntimeEnv(),
) : CliktCommand(name = AppBrand.CLI_NAME) {
    override val invokeWithoutSubcommand: Boolean = true

    private val homeDir by option("--home", help = "Override data directory (default: ~/.sora or \$${AppBrand.ENV_HOME})")
        .file(canBeFile = false, mustExist = false)
    private val cwdOption by option("--cwd", help = "Working directory for session/bot resolution")
        .file(canBeFile = false, mustExist = false)
    private val printFlag by option("-p", "--print", help = "Run a single non-interactive turn and exit")
        .flag(default = false)
    private val jsonFlag by option("--json", help = "Emit machine-readable JSON/JSONL output")
        .flag(default = false)
    private val modeOption by option("--mode", help = "Output mode: interactive, text, json, or rpc")
    private val daemonModeRaw by option("--daemon", help = "Daemon mode: auto, attach, or standalone")
    private val relayWaitSec by option("--relay-wait", help = "Seconds to wait for Relay when starting ephemeral host")
        .int()
        .default(5)
    private val continueFlag by option("-c", "--continue", help = "Continue the most recent session in cwd")
        .flag(default = false)
    private val resumeId by option("-r", "--resume", help = "Resume a specific session by ID prefix")
    private val modelSpec by option("--model", help = "Override model as provider/model")
    private val thinkingRaw by option("--thinking", help = "Thinking level: off, low, medium, high, xhigh, max")
    private val superFlag by option("--super", help = "Use the Super coordinator thread instead of a Bot session")
        .flag(default = false)
    private val botSelector by option("--bot", help = "Target a registered Bot by id or name (local or remote)")
    private val groupSelector by option("--group", help = "Target a Group by id or name")
    private val mentions by option("--mention", help = "Group mention target (repeatable)").multiple()
    private val attachments by option("--attach", help = "Attach local file (repeatable)").file(mustExist = true, canBeDir = false).multiple()
    private val images by option("--image", help = "Attach local image (repeatable)").file(mustExist = true, canBeDir = false).multiple()
    private val steerFlag by option("--steer", help = "Steer active turn").flag(default = false)
    private val followupFlag by option("--followup", help = "Queue follow-up prompt").flag(default = false)
    private val asyncFlag by option("--async", help = "Return immediately after accepting turn").flag(default = false)
    private val timeoutSec by option("--timeout", help = "Timeout in seconds (0 = wait)").int().default(0)
    private val onQuestionRaw by option("--on-question", help = "Question handling: fail, dismiss, or wait").default("fail")
    private val showThinking by option("--show-thinking", help = "Print reasoning tokens to stderr in text mode").flag(default = false)
    private val noSession by option("--no-session", help = "Delete the one-shot session file after completion")
        .flag(default = false)
    private val versionFlag by option("--version", "-V", help = "Print version and exit")
        .flag(default = false)
    private val promptParts by argument("prompt", help = "Optional prompt text for one-shot -p mode").multiple()

    init {
        subcommands(
            ServeCommand(),
            WebCommand(),
            DaemonCommand(),
            StatusCommand(),
            InitCommand(),
            DoctorCommand(),
            BotCommand(),
            GroupCommand(),
            SuperCommand(),
            TermCommand(),
            ExecCommand(),
            FsCommand(),
            ArtifactCommand(),
            QuestionCommand(),
            ProviderCommand(),
            ConfigCommand(),
            RelayCommand(),
            McpCommand(),
            SkillCommand(),
            TimerCommand(),
            MemoryCommand(),
            MarketCommand(),
            InboxCommand(),
            ServiceCommand(),
        )
    }

    override fun help(context: Context): String =
        "${AppBrand.DISPLAY_NAME} Host CLI — agent-first local & cross-device control CLI for Bots, Groups, Super, Memory, and Relay."

    override fun run() {
        val parsedDaemonMode = CliDaemonMode.parse(daemonModeRaw) ?: run {
            CliJson.emitError(
                env.err,
                jsonFlag,
                "Invalid --daemon '$daemonModeRaw'. Expected auto, attach, or standalone.",
                code = "usage_error",
                exitCode = CliExitCodes.USAGE_ERROR,
            )
            throw ProgramResult(CliExitCodes.USAGE_ERROR)
        }
        val holder = ControllerHolder(
            env = env,
            cliHomeDir = homeDir,
            jsonFlag = jsonFlag,
            daemonMode = parsedDaemonMode,
            relayWaitSeconds = relayWaitSec,
        )
        currentContext.findOrSetObject { holder }

        if (versionFlag) {
            if (jsonFlag) {
                CliJson.printElement(env.out, buildJsonObject {
                    put("name", AppBrand.CLI_NAME)
                    put("version", AppBrand.VERSION)
                })
            } else {
                env.out.println("${AppBrand.CLI_NAME} ${AppBrand.VERSION}")
            }
            throw ProgramResult(CliExitCodes.OK)
        }
        if (currentContext.invokedSubcommand != null) return

        val mode = parseOutputMode(modeOption, printFlag, jsonFlag, env.err)
        val thinking = parseThinking(thinkingRaw, env.err)
        val onQuestion = QuestionPolicy.parse(onQuestionRaw) ?: run {
            CliJson.emitError(
                env.err,
                jsonFlag || mode == CliOutputMode.JSON,
                "Invalid --on-question '$onQuestionRaw'. Expected fail, dismiss, or wait.",
                code = "usage_error",
                exitCode = CliExitCodes.USAGE_ERROR,
            )
            throw ProgramResult(CliExitCodes.USAGE_ERROR)
        }
        if (noSession && (continueFlag || !resumeId.isNullOrBlank())) {
            CliJson.emitError(
                env.err,
                jsonFlag || mode == CliOutputMode.JSON,
                "--no-session cannot be combined with --continue or --resume.",
                code = "usage_error",
                exitCode = CliExitCodes.USAGE_ERROR,
            )
            throw ProgramResult(CliExitCodes.USAGE_ERROR)
        }
        if (mode == CliOutputMode.INTERACTIVE && promptParts.isNotEmpty()) {
            env.err.println(
                "Unknown command or unexpected arguments: ${promptParts.joinToString(" ")}. " +
                    "Use -p \"<prompt>\" for one-shot headless prompts or --help for commands.",
            )
            throw ProgramResult(CliExitCodes.USAGE_ERROR)
        }

        val workDir = (cwdOption ?: File(System.getProperty("user.dir").orEmpty().ifBlank { "." })).absoluteFile

        val exitCode = when {
            mode == CliOutputMode.RPC -> CliOutputGuard.withCleanStdout(true, env.out, env.err) {
                runBlocking {
                    try {
                        holder.withApiClient(needsRelay = true) { client, origin ->
                            RpcRunner.runWithDaemon(client, origin, out = env.out)
                        }
                    } catch (err: DaemonApiException) {
                        val exit = err.toCliExitCode()
                        CliJson.emitError(env.err, true, err.message, code = err.code, exitCode = exit)
                        exit
                    }
                }
            }

            mode == CliOutputMode.TEXT || mode == CliOutputMode.JSON -> {
                val cleanJson = mode == CliOutputMode.JSON || jsonFlag
                val expandedArgs = CliAttachments.expandPromptTokens(promptParts, workDir, images, attachments)
                val stdinText = CliStdin.readPipedText(hasArgs = expandedArgs.text.isNotEmpty())
                val prompt = listOf(expandedArgs.text, stdinText).filter { it.isNotEmpty() }.joinToString("\n\n")
                if (prompt.isBlank() && expandedArgs.images.isEmpty() && expandedArgs.attachments.isEmpty()) {
                    CliJson.emitError(
                        env.err,
                        cleanJson,
                        "No prompt provided for headless mode. Pass a prompt or pipe stdin.",
                        code = "usage_error",
                        exitCode = CliExitCodes.USAGE_ERROR,
                    )
                    throw ProgramResult(CliExitCodes.USAGE_ERROR)
                }
                val turnOptions = TurnRunOptions(
                    outputMode = if (cleanJson) CliOutputMode.JSON else CliOutputMode.TEXT,
                    modelSpec = modelSpec,
                    thinking = thinking,
                    attachments = expandedArgs.attachments,
                    images = expandedArgs.images,
                    steer = steerFlag,
                    followup = followupFlag,
                    async = asyncFlag,
                    timeoutSeconds = timeoutSec,
                    onQuestion = onQuestion,
                    showThinking = showThinking,
                )
                val useDaemonPath = !groupSelector.isNullOrBlank() || superFlag || (!botSelector.isNullOrBlank() && !noSession)
                if (useDaemonPath) {
                    val needsRelay = !groupSelector.isNullOrBlank() || superFlag || holder.selectorNeedsRelay(botSelector)
                    CliOutputGuard.withCleanStdout(cleanJson, env.out, env.err) {
                        runBlocking {
                            try {
                                holder.withApiClient(needsRelay = needsRelay) { client, _ ->
                                    when {
                                        !groupSelector.isNullOrBlank() -> DaemonTurnRunner.runGroupTurn(
                                            client = client,
                                            groupSelector = groupSelector!!,
                                            prompt = prompt,
                                            mentions = mentions,
                                            dispatchMode = null,
                                            options = turnOptions,
                                            out = env.out,
                                            err = env.err,
                                        )
                                        superFlag -> DaemonTurnRunner.runSuperTurn(
                                            client = client,
                                            prompt = prompt,
                                            options = turnOptions,
                                            out = env.out,
                                            err = env.err,
                                        )
                                        else -> DaemonTurnRunner.runBotTurn(
                                            client = client,
                                            botSelector = botSelector!!,
                                            prompt = prompt,
                                            options = turnOptions,
                                            out = env.out,
                                            err = env.err,
                                        )
                                    }
                                }
                            } catch (err: DaemonApiException) {
                                val exit = err.toCliExitCode()
                                CliJson.emitError(env.err, cleanJson, err.message, code = err.code, exitCode = exit)
                                exit
                            } catch (err: IllegalArgumentException) {
                                CliJson.emitError(env.err, cleanJson, err.message ?: "Invalid argument", code = "usage_error", exitCode = CliExitCodes.USAGE_ERROR)
                                CliExitCodes.USAGE_ERROR
                            }
                        }
                    }
                } else {
                    val launchOptions = SessionLaunchOptions(
                        cwd = workDir,
                        botSelector = botSelector,
                        continueLast = continueFlag,
                        resumeSessionId = resumeId,
                        modelSpec = modelSpec,
                        thinking = thinking,
                        superMode = false,
                        noSession = noSession,
                        images = expandedArgs.images,
                        attachments = expandedArgs.attachments,
                        timeoutSeconds = timeoutSec,
                        onQuestion = onQuestion,
                        showThinking = showThinking,
                    )
                    CliOutputGuard.withCleanStdout(cleanJson, env.out, env.err) {
                        holder.withController(homeDir) { controller ->
                            try {
                                HeadlessRunner.runSingleTurn(
                                    controller,
                                    launchOptions,
                                    prompt,
                                    if (cleanJson) CliOutputMode.JSON else CliOutputMode.TEXT,
                                    out = env.out,
                                    err = env.err,
                                )
                            } catch (err: IllegalArgumentException) {
                                CliJson.emitError(env.err, cleanJson, err.message ?: "Invalid argument", code = "usage_error", exitCode = CliExitCodes.USAGE_ERROR)
                                CliExitCodes.USAGE_ERROR
                            }
                        }
                    }
                }
            }

            else -> {
                val launchOptions = SessionLaunchOptions(
                    cwd = workDir,
                    botSelector = botSelector,
                    continueLast = continueFlag,
                    resumeSessionId = resumeId,
                    modelSpec = modelSpec,
                    thinking = thinking,
                    superMode = superFlag,
                    noSession = noSession,
                )
                holder.withController(homeDir) { controller ->
                    try {
                        ReplRunner.run(controller, launchOptions, out = env.out, err = env.err)
                    } catch (err: IllegalArgumentException) {
                        env.err.println("Error: ${err.message}")
                        CliExitCodes.USAGE_ERROR
                    }
                }
            }
        }
        if (exitCode != 0) throw ProgramResult(exitCode)
    }

    private fun parseOutputMode(raw: String?, isPrint: Boolean, isJson: Boolean, err: PrintStream): CliOutputMode {
        val normalized = raw?.trim()?.lowercase()
        if (normalized == null) {
            return when {
                isPrint && isJson -> CliOutputMode.JSON
                isPrint -> CliOutputMode.TEXT
                else -> CliOutputMode.INTERACTIVE
            }
        }
        return when (normalized) {
            "interactive" -> if (isPrint) (if (isJson) CliOutputMode.JSON else CliOutputMode.TEXT) else CliOutputMode.INTERACTIVE
            "text" -> if (isJson) CliOutputMode.JSON else CliOutputMode.TEXT
            "json" -> CliOutputMode.JSON
            "rpc" -> CliOutputMode.RPC
            else -> {
                err.println("Invalid --mode '$raw'. Expected interactive, text, json, or rpc.")
                throw ProgramResult(CliExitCodes.USAGE_ERROR)
            }
        }
    }

    private fun parseThinking(raw: String?, err: PrintStream): ThinkingLevel? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return ThinkingLevel.entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) } ?: run {
            err.println("Invalid --thinking '$raw'. Expected off, low, medium, high, xhigh, or max.")
            throw ProgramResult(CliExitCodes.USAGE_ERROR)
        }
    }
}

private class DaemonCommand : CliktCommand(name = "daemon") {
    override fun help(context: Context): String = "Inspect, reload, or stop the running host daemon."

    init {
        subcommands(DaemonStatusCommand(), DaemonReloadCommand(), DaemonStopCommand())
    }

    override fun run() = Unit
}

private class DaemonStatusCommand : SoraSubcommand("status") {
    override fun run() = runApi { client, origin ->
        val status = client.getStatus()
        if (isJson) {
            CliJson.printElement(out(), buildJsonObject {
                put("running", origin == DaemonOrigin.ATTACHED)
                put("status", CliJson.codec.encodeToJsonElement(StatusResponse.serializer(), status))
            })
        } else {
            val state = if (origin == DaemonOrigin.ATTACHED) "RUNNING" else "STOPPED (ephemeral)"
            out().println("${AppBrand.CLI_NAME} ${status.version} · daemon $state (PID ${status.pid}, http://127.0.0.1:${status.port})")
        }
        CliExitCodes.OK
    }
}

private class DaemonReloadCommand : SoraSubcommand("reload") {
    override fun run() = runApi { client, origin ->
        if (origin != DaemonOrigin.ATTACHED) {
            failRuntime("No running daemon found to reload.", code = "daemon_not_running", exitCode = CliExitCodes.UNAVAILABLE_OR_CONFLICT)
        }
        val res = client.reload()
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Reloaded daemon.")
        CliExitCodes.OK
    }
}

private class DaemonStopCommand : SoraSubcommand("stop") {
    override fun run() = runApi { client, origin ->
        if (origin != DaemonOrigin.ATTACHED) {
            failRuntime("No running daemon found to stop.", code = "daemon_not_running", exitCode = CliExitCodes.UNAVAILABLE_OR_CONFLICT)
        }
        val res = client.shutdown()
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Requested daemon shutdown.")
        CliExitCodes.OK
    }
}

private class ServeCommand : CliktCommand(name = "serve") {
    private val holder by requireObject<ControllerHolder>()
    private val portOption by option("--port", help = "Localhost control port (0 picks an available port)")
        .int()
    private val attachOrServe by option(
        "--attach-or-serve",
        help = "Exit cleanly if another healthy host daemon is already running for this home directory",
    ).flag(default = false)
    private val rotateToken by option(
        "--rotate-token",
        help = "Generate a fresh local API bearer token instead of reusing the persisted token",
    ).flag(default = false)

    override fun help(context: Context): String = "Run the background host daemon (Relay, timers, Memory sync, localhost control API)."

    override fun run() {
        val shutdownDone = CountDownLatch(1)
        val code = try {
            holder.withController { controller ->
                if (attachOrServe) {
                    val existing = LocalControlClient(controller.paths.serveLockFile).use { it.fetchStatus() }
                    if (existing != null) {
                        holder.env.out.println(
                            "${AppBrand.CLI_NAME} serve is already running (PID ${existing.pid}, http://127.0.0.1:${existing.port}); exiting cleanly.",
                        )
                        return@withController 0
                    }
                }
                controller.startDaemonServices()
                val requestedPort = portOption ?: controller.settingsStore.current().servePort
                val stopSignal = CompletableDeferred<Unit>()
                val server = LocalControlServer(
                    controller = controller,
                    requestedPort = requestedPort,
                    onShutdownRequested = { stopSignal.complete(Unit) },
                    rotateToken = rotateToken,
                )
                val boundPort = try {
                    server.start()
                } catch (err: IllegalStateException) {
                    if (attachOrServe) {
                        val existing = LocalControlClient(controller.paths.serveLockFile).use { it.fetchStatus() }
                        if (existing != null) {
                            holder.env.out.println(
                                "${AppBrand.CLI_NAME} serve is already running (PID ${existing.pid}, http://127.0.0.1:${existing.port}); exiting cleanly.",
                            )
                            return@withController 0
                        }
                    }
                    throw err
                }
                val hook = Thread {
                    stopSignal.complete(Unit)
                    runCatching { shutdownDone.await(10, TimeUnit.SECONDS) }
                }
                Runtime.getRuntime().addShutdownHook(hook)
                holder.env.out.println("${AppBrand.CLI_NAME} serve listening on http://127.0.0.1:$boundPort (PID ${ProcessHandle.current().pid()})")
                holder.env.out.println("Press Ctrl+C to stop.")
                try {
                    stopSignal.await()
                } finally {
                    runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
                    server.stop()
                }
                0
            }
        } finally {
            shutdownDone.countDown()
        }
        if (code != 0) throw ProgramResult(code)
    }
}

private class WebCommand : CliktCommand(name = "web") {
    private val holder by requireObject<ControllerHolder>()
    private val portOption by option("--port", help = "Localhost port (0 picks an available port)")
        .int()
    private val noOpen by option("--no-open", help = "Do not automatically open the system browser")
        .flag(default = false)

    override fun help(context: Context): String = "Open the Sora Web UI backed by the local control server."

    override fun run() {
        val shutdownDone = CountDownLatch(1)
        val code = try {
            holder.withController { controller ->
                val controlClient = LocalControlClient(controller.paths.serveLockFile)
                val (existingLock, liveStatus) = try {
                    val lock = controlClient.activeLock()
                    val status = if (lock != null) controlClient.fetchStatus() else null
                    lock to status
                } finally {
                    controlClient.close()
                }
                if (existingLock != null && liveStatus != null) {
                    val url = "http://127.0.0.1:${existingLock.port}/#token=${existingLock.token}"
                    holder.env.out.println("${AppBrand.DISPLAY_NAME} Web UI (attached to PID ${liveStatus.pid}): $url")
                    if (!noOpen) openSystemBrowser(url, controller.platform.profile.os, controller.paths.homeDir)
                    return@withController 0
                }

                controller.startDaemonServices()
                val requestedPort = portOption ?: controller.settingsStore.current().servePort
                val stopSignal = CompletableDeferred<Unit>()
                val server = LocalControlServer(
                    controller = controller,
                    requestedPort = requestedPort,
                    onShutdownRequested = { stopSignal.complete(Unit) },
                )
                val boundPort = server.start()
                val url = "http://127.0.0.1:$boundPort/#token=${server.bearerToken}"
                val hook = Thread {
                    stopSignal.complete(Unit)
                    runCatching { shutdownDone.await(10, TimeUnit.SECONDS) }
                }
                Runtime.getRuntime().addShutdownHook(hook)
                holder.env.out.println("${AppBrand.DISPLAY_NAME} Web UI listening on $url (PID ${ProcessHandle.current().pid()})")
                holder.env.out.println("Press Ctrl+C to stop.")
                val launchFile = if (!noOpen) openSystemBrowser(url, controller.platform.profile.os, controller.paths.homeDir) else null
                try {
                    stopSignal.await()
                } finally {
                    runCatching { launchFile?.delete() }
                    runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
                    server.stop()
                }
                0
            }
        } finally {
            shutdownDone.countDown()
        }
        if (code != 0) throw ProgramResult(code)
    }

    private fun openSystemBrowser(url: String, os: OsKind, homeDir: File): File? {
        val redirectFile = runCatching {
            homeDir.mkdirs()
            val file = File(homeDir, ".web-launch-${ProcessHandle.current().pid()}.html")
            val safeUrl = url.replace("\\", "\\\\").replace("\"", "\\\"")
            val html = """<!doctype html><meta charset="utf-8"><script>window.location.replace("$safeUrl");</script>"""
            file.writeText(html, Charsets.UTF_8)
            runCatching {
                Files.setPosixFilePermissions(
                    file.toPath(),
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"),
                )
            }
            file.deleteOnExit()
            file
        }.getOrNull()
        val target = redirectFile?.toURI()?.toString() ?: url
        val cmd = when (os) {
            OsKind.MACOS -> listOf("open", target)
            OsKind.WINDOWS -> listOf("rundll32", "url.dll,FileProtocolHandler", target)
            OsKind.LINUX -> listOf("xdg-open", target)
        }
        runCatching {
            ProcessBuilder(cmd)
                .redirectInput(ProcessBuilder.Redirect.DISCARD)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        }
        return redirectFile
    }
}

private class StatusCommand : SoraSubcommand("status") {
    override fun help(context: Context): String = "Show running daemon status or local configuration summary."

    override fun run() = runApi { client, origin ->
        val status = client.getStatus()
        if (isJson) {
            CliJson.print(out(), StatusResponse.serializer(), status)
        } else if (origin == DaemonOrigin.ATTACHED) {
            out().println("${AppBrand.CLI_NAME} ${status.version} · daemon RUNNING (PID ${status.pid}, http://127.0.0.1:${status.port})")
            out().println("  Home:   ${status.homeDir}")
            out().println("  Relay:  ${status.relayState} (${status.relayOrigin ?: "not paired"})")
            out().println("  Bots:   ${status.botsCount} · Active sessions: ${status.busySessionsCount} · Timers: ${status.activeTimersCount}")
            out().println("  MCP:    ${status.mcpServersCount} server(s) · Memory: ${status.memoryEntities} entities, ${status.memoryEvents} events")
        } else {
            out().println("${AppBrand.CLI_NAME} ${status.version} · daemon STOPPED")
            out().println("  Home:   ${status.homeDir}")
            out().println("  Relay:  ${status.relayOrigin ?: "not paired"}")
            out().println("  Bots:   ${status.botsCount} · MCP: ${status.mcpServersCount} server(s)")
            out().println("  Memory: ${status.memoryEntities} entities, ${status.memoryEvents} events")
        }
        CliExitCodes.OK
    }
}

private class InitCommand : CliktCommand(name = "init") {
    private val holder by requireObject<ControllerHolder>()
    private val providerOption by option("--provider", help = "Default provider ID (e.g. openai, anthropic, deepseek)")
    private val apiKeyOption by option("--api-key", help = "API key to store encrypted in secrets.enc")
    private val modelOption by option("--model", help = "Default model ID for the chosen provider")
    private val deviceNameOption by option("--device-name", help = "Device display name")
    private val relayLinkOption by option("--relay-link", help = "Optional Relay pairing URL to enroll immediately")

    override fun help(context: Context): String = "Initialize ~/.sora, configure a model provider API key, and optionally pair Relay."

    override fun run() {
        val code = holder.withController { controller ->
            controller.bootstrap()
            val console = System.console()
            val stdinReader = if (console == null) BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8)) else null
            val currentSettings = controller.settingsStore.current()
            val interactiveConsole = if (providerOption == null) console else null

            val deviceName = deviceNameOption?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (interactiveConsole == null) currentSettings.deviceName else promptConsoleLine(interactiveConsole, "Device name", currentSettings.deviceName)

            val summaries = controller.providerCatalog.summaries
            val providers = summaries.map { it.id }
            val defaultProvider = providerOption?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (interactiveConsole == null) {
                    currentSettings.defaultProvider
                } else {
                    promptConsoleLine(
                        interactiveConsole,
                        "Default provider (${providers.take(5).joinToString("/")})",
                        currentSettings.defaultProvider,
                    )
                }

            val suggestedModel = if (defaultProvider != currentSettings.defaultProvider) {
                controller.providerCatalog.models(defaultProvider).firstOrNull()?.id
                    ?: currentSettings.defaultModel.ifBlank { ProviderCatalog.DEFAULT_MODEL_ID }
            } else {
                currentSettings.defaultModel.ifBlank { ProviderCatalog.DEFAULT_MODEL_ID }
            }
            val defaultModelId = modelOption?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (interactiveConsole == null) suggestedModel else promptConsoleLine(interactiveConsole, "Default model ID", suggestedModel)

            val existingKey = controller.credentials.readApiKey(defaultProvider)
            val apiKey = apiKeyOption?.trim()?.takeIf { it.isNotEmpty() } ?: when {
                console != null -> {
                    val hint = if (!existingKey.isNullOrBlank()) "keep existing" else "optional, press Enter to skip"
                    holder.env.out.print("API key for $defaultProvider [$hint]: ")
                    holder.env.out.flush()
                    String(console.readPassword() ?: CharArray(0)).trim().takeIf { it.isNotEmpty() }
                }
                stdinReader != null && runCatching { System.`in`.available() > 0 }.getOrDefault(false) -> {
                    runCatching { stdinReader.readLine() }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                }
                else -> null
            }
            if (!apiKey.isNullOrBlank()) {
                controller.apiKeyStore.save(defaultProvider, apiKey)
            }

            controller.settingsStore.update {
                it.copy(
                    deviceName = deviceName,
                    defaultProvider = defaultProvider,
                    defaultModel = defaultModelId,
                )
            }
            LocalControlClient(controller.paths.serveLockFile).use { it.reloadDaemon() }
            holder.env.out.println("Saved settings to ${controller.paths.settingsFile.absolutePath}")

            val link = relayLinkOption?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (interactiveConsole != null) {
                    promptConsoleLine(interactiveConsole, "Relay pairing link (optional, Enter to skip)", "")
                } else {
                    ""
                }

            if (link.isNotBlank()) {
                val ok = enrollRelay(controller, link, null, deviceName, holder.env.out, holder.env.err)
                if (!ok) return@withController 1
                LocalControlClient(controller.paths.serveLockFile).use { it.reloadDaemon() }
            }
            0
        }
        if (code != 0) throw ProgramResult(code)
    }

    private fun promptConsoleLine(console: java.io.Console, label: String, default: String): String {
        val suffix = if (default.isNotBlank()) " [$default]" else ""
        holder.env.out.print("$label$suffix: ")
        holder.env.out.flush()
        val line = runCatching { console.readLine() }.getOrNull()?.trim().orEmpty()
        return line.ifEmpty { default }
    }
}

private class DoctorCommand : SoraSubcommand("doctor") {
    private val noMcpProbe by option("--no-mcp-probe", help = "Skip live MCP server handshakes").flag(default = false)
    private val exportMd by option("--export", help = "Export redacted Markdown diagnostics report").flag(default = false)

    override fun help(context: Context): String = "Run environment, credentials, Memory, Bot, Relay, and MCP diagnostics."

    override fun run() = runApi { client, _ ->
        if (exportMd) {
            val md = client.exportDoctorMarkdown(probeMcp = !noMcpProbe)
            if (isJson) {
                CliJson.printElement(out(), buildJsonObject { put("markdown", md) })
            } else {
                out().print(md)
                if (!md.endsWith("\n")) out().println()
            }
            return@runApi CliExitCodes.OK
        }
        val report = client.getDoctor(probeMcp = !noMcpProbe)
        if (isJson) {
            CliJson.print(out(), DoctorReport.serializer(), report)
        } else {
            out().println("${AppBrand.CLI_NAME} doctor · ${report.version} · ${report.os}")
            out().println("Home: ${report.homeDir}\n")
            report.checks.forEach { item ->
                val badge = when (item.status) {
                    CheckSeverity.PASS -> "[OK]  "
                    CheckSeverity.WARN -> "[WARN]"
                    CheckSeverity.FAIL -> "[FAIL]"
                }
                out().println("$badge ${item.name}: ${item.summary}")
                item.fixHint?.let { out().println("       -> $it") }
            }
        }
        if (report.hasFailures) CliExitCodes.RUNTIME_ERROR else CliExitCodes.OK
    }
}

private class RelayCommand : CliktCommand(name = "relay") {
    override fun help(context: Context): String = "Manage Relay pairing and cross-device connection."

    init {
        subcommands(
            RelayPairCommand(),
            RelayLoginCommand(),
            RelayStatusCommand(),
            RelayDevicesCommand(),
            RelayAllowRemoteCommand(),
            RelayLogoutCommand(),
        )
    }

    override fun run() = Unit
}

private class RelayPairCommand : SoraSubcommand("pair") {
    private val link by argument("link", help = "Pairing URL from another device; omit to generate a QR code")
        .optional()
    private val deviceName by option("--name", help = "Device display name on Relay")

    override fun run() = runApi { client, _ ->
        val rawLink = link?.trim()?.takeIf { it.isNotEmpty() }
        if (rawLink != null) {
            val res = client.pairRelay(RelayPairRequest(link = rawLink, deviceName = deviceName))
            if (isJson) CliJson.print(out(), RelayStatusDto.serializer(), res)
            else out().println("Paired with Relay ${res.origin} as '${res.deviceName}' (${res.deviceId}).")
            CliExitCodes.OK
        } else {
            val resp = client.requestPairCode()
            if (isJson) {
                CliJson.print(out(), PairCodeResponse.serializer(), resp)
            } else {
                out().println("Scan with Sora Android or paste this link:\n${resp.link}\n")
                out().println(TerminalQr.render(resp.link))
            }
            CliExitCodes.OK
        }
    }
}

private class RelayLoginCommand : SoraSubcommand("login") {
    private val url by option("--url", help = "Relay server origin URL (e.g. https://relay.example.com)")
    private val secret by option("--secret", help = "Relay login secret")
    private val fingerprint by option("--fingerprint", help = "Optional SHA-256 TLS CA fingerprint")
    private val deviceName by option("--name", help = "Device display name on Relay")

    override fun run() = runApi { client, _ ->
        val origin = url?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--url is required.")
        val loginSecret = secret?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--secret is required.")
        val fullLink = if (!fingerprint.isNullOrBlank()) {
            val fp = fingerprint!!.trim()
            when {
                '#' in origin -> "$origin&fp=$fp"
                "/pair" in origin -> "${origin.trimEnd('/')}#fp=$fp"
                else -> "${origin.trimEnd('/')}/pair#fp=$fp"
            }
        } else {
            origin
        }
        val res = client.pairRelay(RelayPairRequest(link = fullLink, loginSecret = loginSecret, deviceName = deviceName))
        if (isJson) CliJson.print(out(), RelayStatusDto.serializer(), res)
        else out().println("Paired with Relay ${res.origin} as '${res.deviceName}' (${res.deviceId}).")
        CliExitCodes.OK
    }
}

private class RelayStatusCommand : SoraSubcommand("status") {
    override fun run() = runApi { client, origin ->
        val st = client.getRelayStatus()
        if (isJson) {
            CliJson.print(out(), RelayStatusDto.serializer(), st)
        } else if (!st.enrolled) {
            out().println("Relay: not paired")
        } else {
            out().println("Relay origin: ${st.origin}")
            out().println("Device:       ${st.deviceName} (${st.deviceId})")
            out().println("Allow remote: ${st.allowRemote}")
            out().println("Live state:   ${if (origin == DaemonOrigin.ATTACHED) st.state else "daemon stopped (run `${AppBrand.CLI_NAME} serve` to go online)"}")
        }
        CliExitCodes.OK
    }
}

private class RelayAllowRemoteCommand : SoraSubcommand("allow-remote") {
    private val enabledRaw by argument("enabled", help = "true or false")

    override fun run() = runApi { client, _ ->
        val enabled = parseBoolOrFail("enabled", enabledRaw)
        val st = client.setAllowRemote(enabled)
        if (isJson) CliJson.print(out(), RelayStatusDto.serializer(), st)
        else out().println("allowRemote=${st.allowRemote}")
        CliExitCodes.OK
    }
}

private class RelayLogoutCommand : SoraSubcommand("logout") {
    override fun run() = runApi { client, _ ->
        val res = client.logoutRelay()
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Signed out of Relay.")
        CliExitCodes.OK
    }
}

private class McpCommand : CliktCommand(name = "mcp") {
    override fun help(context: Context): String = "Manage stdio and HTTP MCP servers in ~/.sora/mcp.json."

    init {
        subcommands(
            McpListCommand(),
            McpAddCommand(),
            McpToggleCommand(),
            McpImportCommand(),
            McpRmCommand(),
            McpTestCommand(),
        )
    }

    override fun run() = Unit
}

private class McpListCommand : SoraSubcommand("list") {
    override fun run() = runApi { client, _ ->
        val list = client.listMcp()
        if (isJson) {
            CliJson.print(out(), ListSerializer(McpServerDto.serializer()), list)
        } else if (list.isEmpty()) {
            out().println("No MCP servers configured.")
        } else {
            list.forEach { m ->
                out().println("${m.name} -> ${m.transport}: ${m.target} (enabled=${m.enabled})")
            }
        }
        CliExitCodes.OK
    }
}

private class McpAddCommand : SoraSubcommand("add") {
    private val name by argument("name", help = "MCP server name")
    private val url by option("--url", help = "HTTP MCP endpoint URL")
    private val stdio by option("--stdio", help = "Executable command for stdio MCP server")
    private val args by option("--arg", help = "Command argument (repeatable)").multiple()
    private val envPairs by option("--env", help = "Environment variable KEY=VALUE (repeatable)").multiple()
    private val headerPairs by option("--header", help = "HTTP header Name:Value (repeatable)").multiple()
    private val cwd by option("--cwd", help = "Working directory for stdio MCP process")
    private val disabled by option("--disabled", help = "Create disabled").flag(default = false)

    override fun run() = runApi { client, _ ->
        if ((url == null) == (stdio == null)) {
            failUsage("Specify exactly one of --url or --stdio.")
        }
        val req = if (url != null) {
            UpsertMcpServerRequest(
                transport = "http",
                url = url!!.trim(),
                headers = parseKeyValues(headerPairs, ':', "Header"),
                enabled = !disabled,
            )
        } else {
            UpsertMcpServerRequest(
                transport = "stdio",
                command = stdio!!.trim(),
                args = args,
                env = parseKeyValues(envPairs, '=', "Env pair"),
                cwd = cwd?.trim()?.takeIf { it.isNotEmpty() },
                enabled = !disabled,
            )
        }
        val res = client.upsertMcp(name.trim(), req)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Saved MCP server '$name'.")
        CliExitCodes.OK
    }

    private fun parseKeyValues(items: List<String>, delimiter: Char, label: String): Map<String, String> =
        buildMap {
            items.forEach { item ->
                val idx = item.indexOf(delimiter)
                if (idx <= 0) failUsage("$label must be formatted as Key${delimiter}Value: '$item'")
                put(item.substring(0, idx).trim(), item.substring(idx + 1).trim())
            }
        }
}

private class McpToggleCommand : SoraSubcommand("toggle") {
    private val name by argument("name", help = "MCP server name")
    private val enabledRaw by argument("enabled", help = "true or false")

    override fun run() = runApi { client, _ ->
        val enabled = parseBoolOrFail("enabled", enabledRaw)
        val res = client.toggleMcp(name.trim(), enabled)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("MCP server '$name' enabled=$enabled.")
        CliExitCodes.OK
    }
}

private class McpImportCommand : SoraSubcommand("import") {
    private val source by argument("source", help = "JSON file path or '-' for stdin")
    private val originalName by option("--original-name", help = "Optional existing server name when updating single entry")

    override fun run() = runApi { client, _ ->
        val raw = if (source == "-") {
            System.`in`.bufferedReader(Charsets.UTF_8).readText()
        } else {
            val f = File(source)
            if (!f.isFile || !f.canRead()) failUsage("File not found: $source")
            f.readText(Charsets.UTF_8)
        }
        val res = client.importMcpRaw(ImportMcpRawRequest(json = raw, originalName = originalName))
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Imported MCP configuration.")
        CliExitCodes.OK
    }
}

private class McpRmCommand : SoraSubcommand("rm") {
    private val name by argument("name", help = "MCP server name")

    override fun run() = runApi { client, _ ->
        val key = name.trim()
        val res = client.deleteMcp(key)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Removed MCP server '$key'.")
        CliExitCodes.OK
    }
}

private class McpTestCommand : SoraSubcommand("test") {
    private val name by argument("name", help = "Optional MCP server name to test").optional()

    override fun run() = runApi { client, _ ->
        val targetName = name?.trim()?.takeIf { it.isNotEmpty() }
        val results = if (targetName != null) listOf(client.probeMcp(targetName)) else client.probeMcpAll()
        if (isJson) {
            CliJson.print(out(), ListSerializer(McpServerDto.serializer()), results)
        } else if (results.isEmpty()) {
            out().println("No MCP servers configured.")
        } else {
            results.forEach { r ->
                when (r.probeState) {
                    "OK" -> out().println("[OK]   ${r.name} (${r.toolCount ?: 0} tools)")
                    "SKIPPED" -> out().println("[SKIP] ${r.name} (disabled)")
                    "AUTH_REQUIRED" -> out().println("[AUTH] ${r.name} requires OAuth authorization")
                    else -> out().println("[FAIL] ${r.name}: ${r.error ?: "connection failed"}")
                }
            }
        }
        val anyFailed = results.any { it.probeState == "FAILED" || it.probeState == "UNSUPPORTED" }
        if (anyFailed) CliExitCodes.RUNTIME_ERROR else CliExitCodes.OK
    }
}

private class MemoryCommand : CliktCommand(name = "memory") {
    override fun help(context: Context): String = "Inspect, edit, consolidate, export, or sync Memory."

    init {
        subcommands(
            MemoryStatusCommand(),
            MemorySnapshotCommand(),
            MemoryBlocksCommand(),
            MemoryEntitiesCommand(),
            MemoryEventsCommand(),
            MemoryEventAddCommand(),
            MemoryEventRmCommand(),
            MemoryConsolidateCommand(),
            MemorySyncCommand(),
            MemoryExportCommand(),
        )
    }

    override fun run() = Unit
}

private class MemoryStatusCommand : SoraSubcommand("status") {
    override fun run() = runApi { client, _ ->
        val snap = client.getMemorySnapshot()
        val ov = snap.overview
        if (isJson) {
            CliJson.print(out(), io.github.sadami3066.sora.host.server.MemoryOverviewDto.serializer(), ov)
        } else {
            out().println("Memory · ${snap.syncStatus.status}")
            out().println("  Blocks:    ${ov.activeBlocks} active, ${ov.archivedBlocks} archived")
            out().println("  Events:    ${ov.activeEvents} active")
            out().println("  Graph:     ${ov.entityCount} entities, ${ov.relationCount} relations")
            out().println("  Pending:   ${ov.pendingProposals} proposals, ${ov.pendingDispatchJobs} dispatch jobs")
            out().println("  Consolidation: ${ov.lastConsolidationAt ?: "never"}")
        }
        CliExitCodes.OK
    }
}

private class MemorySnapshotCommand : SoraSubcommand("snapshot") {
    private val includeArchived by option("--include-archived", help = "Include archived blocks").flag(default = false)

    override fun run() = runApi { client, _ ->
        val snap = client.getMemorySnapshot(includeArchived)
        if (isJson) {
            CliJson.print(out(), MemoryFullSnapshotResponse.serializer(), snap)
        } else {
            out().println("Blocks=${snap.blocks.size} Entities=${snap.entities.size} Relations=${snap.relations.size} Events=${snap.events.size}")
        }
        CliExitCodes.OK
    }
}

private class MemoryBlocksCommand : SoraSubcommand("blocks") {
    override fun run() = runApi { client, _ ->
        val blocks = client.getMemorySnapshot().blocks
        if (isJson) CliJson.print(out(), ListSerializer(MemoryBlockDto.serializer()), blocks)
        else blocks.forEach { b -> out().println("${b.id} [${b.domain}] ${b.title} (${b.slug})") }
        CliExitCodes.OK
    }
}

private class MemoryEntitiesCommand : SoraSubcommand("entities") {
    override fun run() = runApi { client, _ ->
        val entities = client.getMemorySnapshot().entities
        if (isJson) CliJson.print(out(), ListSerializer(MemoryEntityDto.serializer()), entities)
        else entities.forEach { e -> out().println("${e.id} [${e.entityType}] ${e.canonicalName}") }
        CliExitCodes.OK
    }
}

private class MemoryEventsCommand : SoraSubcommand("events") {
    private val query by option("--query", "-q", help = "Search filter")
    private val limit by option("--limit", help = "Max events (10-400)").int().default(100)
    private val includeHistory by option("--include-history", help = "Include inactive/historical events").flag(default = false)

    override fun run() = runApi { client, _ ->
        val events = client.listMemoryEvents(query = query, limit = limit, includeHistory = includeHistory)
        if (isJson) CliJson.print(out(), ListSerializer(MemoryEventDto.serializer()), events)
        else events.forEach { e -> out().println("${e.id} [${e.eventKind} · ${e.domain}] ${e.summary ?: e.content.take(120)}") }
        CliExitCodes.OK
    }
}

private class MemoryEventAddCommand : SoraSubcommand("event-add") {
    private val contentParts by argument("content", help = "Event content").multiple(required = true)
    private val kind by option("--kind", help = "Event kind (FACT, PREFERENCE, GOAL, etc.)").default("FACT")
    private val domain by option("--domain", help = "Domain (PERSONAL, WORK, etc.)").default("PERSONAL")
    private val tags by option("--tag", help = "Tag (repeatable)").multiple()
    private val importance by option("--importance", help = "1-5").int().default(3)
    private val pinned by option("--pinned", help = "Pin event").flag(default = false)

    override fun run() = runApi { client, _ ->
        val created = client.createMemoryEvent(
            CreateMemoryEventRequest(
                eventKind = kind,
                content = contentParts.joinToString(" "),
                tags = tags,
                domain = domain,
                importance = importance,
                pinned = pinned,
            ),
        )
        if (isJson) CliJson.print(out(), MemoryEventDto.serializer(), created)
        else out().println("Created memory event ${created.id}.")
        CliExitCodes.OK
    }
}

private class MemoryEventRmCommand : SoraSubcommand("event-rm") {
    private val id by argument("id", help = "Event ID")

    override fun run() = runApi { client, _ ->
        val res = client.deleteMemoryEvent(id)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Deleted memory event $id.")
        CliExitCodes.OK
    }
}

private class MemoryConsolidateCommand : SoraSubcommand("consolidate") {
    override fun run() = runApi { client, _ ->
        val res = client.consolidateMemory()
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Triggered memory consolidation.")
        CliExitCodes.OK
    }
}

private class MemorySyncCommand : SoraSubcommand("sync") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.syncMemory()
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Memory synced successfully.")
        CliExitCodes.OK
    }
}

private class MemoryExportCommand : SoraSubcommand("export") {
    private val outFile by option("--out", help = "Output markdown file").file(canBeDir = false)

    override fun run() = runApi { client, _ ->
        val md = client.exportMemoryMarkdown()
        if (outFile != null) {
            outFile!!.parentFile?.mkdirs()
            outFile!!.writeText(md, Charsets.UTF_8)
            if (isJson) {
                CliJson.printElement(out(), buildJsonObject {
                    put("ok", true)
                    put("path", outFile!!.absolutePath)
                    put("bytes", outFile!!.length())
                })
            } else {
                out().println("Exported memory -> ${outFile!!.absolutePath}")
            }
        } else if (isJson) {
            CliJson.printElement(out(), buildJsonObject { put("markdown", md) })
        } else {
            out().print(md)
            if (!md.endsWith("\n")) out().println()
        }
        CliExitCodes.OK
    }
}

private class ServiceCommand : CliktCommand(name = "service") {
    override fun help(context: Context): String =
        "Manage the OS background service (systemd / LaunchAgent / Task Scheduler) for `${AppBrand.CLI_NAME} serve`."

    init {
        subcommands(
            ServiceInstallCommand(),
            ServiceUninstallCommand(),
            ServiceStartCommand(),
            ServiceStopCommand(),
            ServiceStatusCommand(),
            ServiceLogsCommand(),
        )
    }

    override fun run() = Unit
}

private class ServiceInstallCommand : CliktCommand(name = "install") {
    private val holder by requireObject<ControllerHolder>()
    private val port by option("--port", help = "Fixed localhost control port (default: auto)")
        .int()
        .default(0)

    override fun run() {
        val code = holder.withController { controller ->
            val mgr = HostServiceManagers.forPlatform(controller.platform)
            val res = mgr.install(controller.paths, port)
            res.fold(
                onSuccess = { file ->
                    holder.env.out.println("Installed and enabled ${mgr.label}: ${file.absolutePath}")
                    holder.env.out.println("Start it with: ${AppBrand.CLI_NAME} service start")
                    if (controller.platform.profile.os == OsKind.LINUX &&
                        io.github.sadami3066.sora.host.platform.LinuxServiceManager.isLingerEnabled() == false
                    ) {
                        val user = System.getProperty("user.name").orEmpty().ifBlank { "\$USER" }
                        holder.env.out.println(
                            "Note: systemd user lingering is not enabled. On headless servers, run:\n" +
                                "  sudo loginctl enable-linger $user\n" +
                                "so the service starts at boot and keeps running after you log out.",
                        )
                    }
                    0
                },
                onFailure = { err ->
                    holder.env.err.println("Failed to install service: ${err.message}")
                    1
                },
            )
        }
        if (code != 0) throw ProgramResult(code)
    }
}

private class ServiceUninstallCommand : CliktCommand(name = "uninstall") {
    private val holder by requireObject<ControllerHolder>()

    override fun run() {
        val code = holder.withController { controller ->
            val mgr = HostServiceManagers.forPlatform(controller.platform)
            mgr.uninstall(controller.paths).fold(
                onSuccess = {
                    holder.env.out.println("Removed ${mgr.label}.")
                    0
                },
                onFailure = { err ->
                    holder.env.err.println("Failed to uninstall service: ${err.message}")
                    1
                },
            )
        }
        if (code != 0) throw ProgramResult(code)
    }
}

private class ServiceStartCommand : CliktCommand(name = "start") {
    private val holder by requireObject<ControllerHolder>()

    override fun run() {
        val code = holder.withController { controller ->
            val mgr = HostServiceManagers.forPlatform(controller.platform)
            val res = mgr.start(controller.paths)
            if (res.output.isNotBlank()) holder.env.out.println(res.output)
            res.exitCode
        }
        if (code != 0) throw ProgramResult(code)
    }
}

private class ServiceStopCommand : CliktCommand(name = "stop") {
    private val holder by requireObject<ControllerHolder>()

    override fun run() {
        val code = holder.withController { controller ->
            val mgr = HostServiceManagers.forPlatform(controller.platform)
            val res = mgr.stop(controller.paths)
            if (res.output.isNotBlank()) holder.env.out.println(res.output)
            res.exitCode
        }
        if (code != 0) throw ProgramResult(code)
    }
}

private class ServiceStatusCommand : CliktCommand(name = "status") {
    private val holder by requireObject<ControllerHolder>()

    override fun run() {
        val code = holder.withController { controller ->
            val mgr = HostServiceManagers.forPlatform(controller.platform)
            val res = mgr.status(controller.paths)
            if (res.output.isNotBlank()) holder.env.out.println(res.output)
            res.exitCode
        }
        if (code != 0) throw ProgramResult(code)
    }
}

private class ServiceLogsCommand : CliktCommand(name = "logs") {
    private val holder by requireObject<ControllerHolder>()
    private val follow by option("-f", "--follow", help = "Stream live service logs").flag(default = false)

    override fun run() {
        val code = holder.withController { controller ->
            val mgr = HostServiceManagers.forPlatform(controller.platform)
            mgr.logs(controller.paths, follow = follow)
        }
        if (code != 0) throw ProgramResult(code)
    }
}

private suspend fun enrollRelay(
    controller: SoraController,
    link: String,
    loginSecret: String?,
    deviceName: String,
    out: PrintStream,
    err: PrintStream,
): Boolean {
    withTimeoutOrNull(1_000L) { controller.relayController.state.first { !it.signingIn } }
    controller.relayController.signIn(link, loginSecret, deviceName)
    val started = withTimeoutOrNull(2_000L) {
        controller.relayController.state.first { it.signingIn || it.error != null }
    }
    if (started != null && !started.signingIn && started.error != null) {
        err.println("Relay pairing failed: ${started.error!!.name}")
        return false
    }
    val settled = withTimeoutOrNull(20_000L) {
        controller.relayController.state.first { !it.signingIn && (it.error != null || it.account != null) }
    }
    val account = settled?.account
    return if (settled != null && settled.error == null && account != null) {
        out.println("Paired with Relay ${account.origin} as '${account.deviceName}' (${account.deviceId}).")
        true
    } else {
        err.println("Relay pairing failed: ${settled?.error?.name ?: "Timed out"}")
        false
    }
}
