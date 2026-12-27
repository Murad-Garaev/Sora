package io.github.sadami3066.sora.host.cli

import io.github.sadami3066.sora.host.brand.AppBrand
import io.github.sadami3066.sora.host.config.ResolvedBotContext
import io.github.sadami3066.sora.host.core.SoraController
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.RunStatus
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.ThinkingLevel
import java.io.File
import java.io.PrintStream
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jline.reader.EndOfFileException
import org.jline.reader.LineReader
import org.jline.reader.LineReaderBuilder
import org.jline.reader.UserInterruptException
import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder

/**
 * Interactive JLine REPL (`sora`) supporting live streaming deltas, concise raw tool cards,
 * double Ctrl+C safety, Super mode switching, and Bot-aware slash commands.
 */
object ReplRunner {
    suspend fun run(
        controller: SoraController,
        options: SessionLaunchOptions,
        out: PrintStream = System.out,
        err: PrintStream = System.err,
    ): Int = coroutineScope {
        controller.bootstrap()

        var resolvedBot = if (!options.botSelector.isNullOrBlank()) {
            val found = controller.botRegistry.findBot(options.botSelector)
                ?: throw IllegalArgumentException("Bot not found: ${options.botSelector}")
            controller.botRegistry.resolveForCwd(File(found.cwd))
        } else {
            controller.botRegistry.resolveForCwd(options.cwd)
        }
        if (options.noSession && (options.continueLast || !options.resumeSessionId.isNullOrBlank())) {
            throw IllegalArgumentException("--no-session cannot be combined with --continue or --resume.")
        }
        var workDir = File(resolvedBot.effectiveCwd)
        var superMode = options.superMode
        var opened = if (!superMode) {
            HeadlessRunner.openTargetSession(
                controller,
                workDir,
                options,
                botId = resolvedBot.workspace?.id,
            ).also { session ->
                HeadlessRunner.applyModelOverride(
                    controller = controller,
                    sessionId = session.sessionId,
                    modelSpec = options.modelSpec,
                    thinkingOverride = options.thinking,
                    botDefault = resolvedBot.workspace?.defaultModel,
                )
            }
        } else {
            controller.superOrchestrator.ensureStarted()
            applySuperModelOptions(controller, options.modelSpec, options.thinking)
            null
        }
        val initialEphemeralPath = if (!superMode && options.noSession) opened?.filePath else null

        val terminal = buildTerminal()
        val reader = LineReaderBuilder.builder()
            .terminal(terminal)
            .variable(LineReader.HISTORY_FILE, controller.paths.replHistoryFile.toPath())
            .build()

        val activeTurnDone = AtomicReference<CompletableDeferred<Unit>?>(null)
        val turnRunning = AtomicBoolean(false)
        val inlineQuestionActive = AtomicBoolean(false)
        val deferredQuestions = ConcurrentLinkedQueue<PendingQuestion>()
        val activeSessionId = AtomicReference(opened?.sessionId)
        val isSuperActive = AtomicBoolean(superMode)

        terminal.handle(Terminal.Signal.INT) {
            if (inlineQuestionActive.get()) return@handle
            if (turnRunning.get()) {
                if (isSuperActive.get()) {
                    controller.superOrchestrator.abortSuper()
                } else {
                    activeSessionId.get()?.let { controller.runtimeHost.stop(it) }
                }
            }
        }

        val answerCardUnsub = controller.extensionRegistry.onAnswerCard { card ->
            val label = card.title?.takeIf { it.isNotBlank() } ?: card.type
            out.println("\n[card] $label")
            out.flush()
        }
        val handledQuestionIds = Collections.synchronizedSet(HashSet<String>())
        val questionWatcher: Job = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.questionCenter.pending.collect { list ->
                val targetSid = if (isSuperActive.get()) SuperRuntime.SUPER_THREAD_SESSION_ID else activeSessionId.get()
                val hit = targetSid?.let { sid -> list.firstOrNull { it.sessionId == sid } } ?: return@collect
                if (!handledQuestionIds.add(hit.requestId)) return@collect
                if (turnRunning.get()) {
                    inlineQuestionActive.set(true)
                    try {
                        promptQuestionInline(controller, reader, hit, out, err)
                    } finally {
                        inlineQuestionActive.set(false)
                    }
                } else {
                    deferredQuestions.offer(hit)
                }
            }
        }

        val eventPrinter = EventStreamPrinter(out, err)
        val botCollector: Job = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.runtimeHost.events
                .filter { wrapped -> !isSuperActive.get() && wrapped.sessionId == activeSessionId.get() }
                .collect { wrapped ->
                    if (eventPrinter.handle(wrapped.event)) {
                        turnRunning.set(false)
                        activeTurnDone.getAndSet(null)?.complete(Unit)
                    }
                }
        }
        var superCollector: Job? = null
        fun ensureSuperCollector() {
            if (superCollector?.isActive == true) return
            superCollector = launch(start = CoroutineStart.UNDISPATCHED) {
                controller.superOrchestrator.superThreadEvents
                    .filter { isSuperActive.get() }
                    .collect { event ->
                        if (eventPrinter.handle(event)) {
                            turnRunning.set(false)
                            activeTurnDone.getAndSet(null)?.complete(Unit)
                        }
                    }
            }
        }
        if (superMode) ensureSuperCollector()

        try {
            printBanner(controller, resolvedBot, opened?.sessionId, superMode, out)
            var lastIdleInterruptAt = 0L

            while (true) {
                while (true) {
                    val pendingQ = deferredQuestions.poll() ?: break
                    val stillPending = controller.questionCenter.pending.value.any { it.requestId == pendingQ.requestId }
                    if (stillPending) {
                        inlineQuestionActive.set(true)
                        try {
                            promptQuestionInline(controller, reader, pendingQ, out, err)
                        } finally {
                            inlineQuestionActive.set(false)
                        }
                    }
                }
                val promptLabel = buildPrompt(resolvedBot, superMode)
                val rawLine = try {
                    withContext(Dispatchers.IO) { reader.readLine(promptLabel) }
                } catch (_: UserInterruptException) {
                    if (turnRunning.get()) {
                        if (superMode) controller.superOrchestrator.abortSuper()
                        else opened?.sessionId?.let { controller.runtimeHost.stop(it) }
                        err.println("\n[aborted]")
                        continue
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastIdleInterruptAt <= 3_000L) {
                        out.println("\nBye.")
                        break
                    }
                    lastIdleInterruptAt = now
                    out.println("\nPress Ctrl+C again or type /exit to quit.")
                    continue
                } catch (_: EndOfFileException) {
                    out.println()
                    break
                }

                val line = rawLine.trim()
                if (line.isEmpty()) continue
                lastIdleInterruptAt = 0L

                if (line.startsWith("/")) {
                    val outcome = try {
                        handleSlashCommand(
                            line = line,
                            controller = controller,
                            workDir = workDir,
                            resolvedBot = resolvedBot,
                            sessionId = opened?.sessionId,
                            superMode = superMode,
                            out = out,
                            err = err,
                            onSwitchSession = { newOpened, newBot ->
                                resolvedBot = newBot
                                workDir = File(newBot.effectiveCwd)
                                opened = newOpened
                                activeSessionId.set(newOpened.sessionId)
                            },
                            onSwitchSuper = { nextSuper ->
                                if (nextSuper) ensureSuperCollector()
                                superMode = nextSuper
                                isSuperActive.set(nextSuper)
                            },
                        )
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        err.println("Command failed: ${e.message ?: e::class.simpleName}")
                        SlashResult.HANDLED
                    }
                    when (outcome) {
                        SlashResult.EXIT -> break
                        SlashResult.HANDLED -> continue
                        is SlashResult.SEND_EXPANDED -> {
                            runTurnSafely(
                                controller = controller,
                                superMode = superMode,
                                sessionId = opened?.sessionId,
                                prompt = outcome.prompt,
                                turnRunning = turnRunning,
                                activeTurnDone = activeTurnDone,
                                eventPrinter = eventPrinter,
                                err = err,
                            )
                        }
                    }
                    continue
                }

                runTurnSafely(
                    controller = controller,
                    superMode = superMode,
                    sessionId = opened?.sessionId,
                    prompt = line,
                    turnRunning = turnRunning,
                    activeTurnDone = activeTurnDone,
                    eventPrinter = eventPrinter,
                    err = err,
                )
            }
            0
        } finally {
            answerCardUnsub()
            questionWatcher.cancel()
            botCollector.cancel()
            superCollector?.cancel()
            if (initialEphemeralPath != null) {
                opened?.let { runCatching { controller.runtimeHost.closeSession(it.sessionId) } }
                runCatching { File(initialEphemeralPath).delete() }
            }
            runCatching { terminal.close() }
        }
    }

    private suspend fun runTurnSafely(
        controller: SoraController,
        superMode: Boolean,
        sessionId: String?,
        prompt: String,
        turnRunning: AtomicBoolean,
        activeTurnDone: AtomicReference<CompletableDeferred<Unit>?>,
        eventPrinter: EventStreamPrinter,
        err: PrintStream,
    ) {
        try {
            runTurn(controller, superMode, sessionId, prompt, turnRunning, activeTurnDone, eventPrinter)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            err.println("Error: ${error.message ?: error::class.java.simpleName}\n")
        }
    }

    private suspend fun runTurn(
        controller: SoraController,
        superMode: Boolean,
        sessionId: String?,
        prompt: String,
        turnRunning: AtomicBoolean,
        activeTurnDone: AtomicReference<CompletableDeferred<Unit>?>,
        eventPrinter: EventStreamPrinter,
    ) {
        if (!superMode && sessionId == null) {
            throw IllegalStateException("No active Bot session. Type /bot or /new first.")
        }
        val deferred = CompletableDeferred<Unit>()
        eventPrinter.resetTurn()
        turnRunning.set(true)
        activeTurnDone.set(deferred)
        try {
            if (superMode) {
                controller.superOrchestrator.send(prompt, emptyList())
            } else {
                controller.runtimeHost.send(sessionId!!, prompt)
            }
            deferred.await()
        } finally {
            turnRunning.set(false)
            activeTurnDone.set(null)
        }
    }

    private sealed interface SlashResult {
        data object HANDLED : SlashResult
        data object EXIT : SlashResult
        data class SEND_EXPANDED(val prompt: String) : SlashResult
    }

    private suspend fun handleSlashCommand(
        line: String,
        controller: SoraController,
        workDir: File,
        resolvedBot: ResolvedBotContext,
        sessionId: String?,
        superMode: Boolean,
        out: PrintStream,
        err: PrintStream,
        onSwitchSession: (io.github.sadami3066.sora.runtime.OpenedSession, ResolvedBotContext) -> Unit,
        onSwitchSuper: (Boolean) -> Unit,
    ): SlashResult {
        val body = line.removePrefix("/").trim()
        val space = body.indexOf(' ')
        val cmd = (if (space < 0) body else body.substring(0, space)).lowercase()
        val arg = if (space < 0) "" else body.substring(space + 1).trim()

        return when (cmd) {
            "exit", "quit", "q" -> SlashResult.EXIT
            "help", "?" -> {
                printHelp(out)
                SlashResult.HANDLED
            }

            "model" -> {
                if (arg.isBlank()) {
                    if (superMode) {
                        val t = controller.superOrchestrator.threadState.value
                        out.println("Super model: ${t.providerId}/${t.modelId} (thinking=${t.thinkingLevel.name.lowercase()})")
                    } else if (sessionId != null) {
                        val snap = controller.runtimeHost.sessionModel(sessionId)
                        if (snap != null) {
                            out.println("Session model: ${snap.providerId}/${snap.modelId} (thinking=${snap.thinkingLevel.name.lowercase()})")
                        }
                    }
                    val configured = controller.configuredProviderIds().sorted()
                    out.println("Configured providers: ${if (configured.isEmpty()) "none" else configured.joinToString(", ")}")
                } else {
                    val parsed = HeadlessRunner.parseModelSpec(arg)
                    if (parsed == null) {
                        err.println("Usage: /model <provider/model> (example: openai/gpt-5)")
                    } else if (superMode) {
                        val currentThinking = controller.superOrchestrator.threadState.value.thinkingLevel
                        controller.superOrchestrator.changeSuperModel(parsed.providerId, parsed.modelId, currentThinking)
                        out.println("Switched Super model to ${parsed.providerId}/${parsed.modelId}.")
                    } else if (sessionId != null) {
                        val currentThinking = controller.runtimeHost.sessionModel(sessionId)?.thinkingLevel ?: ThinkingLevel.OFF
                        controller.runtimeHost.setSessionModel(sessionId, parsed.providerId, parsed.modelId, currentThinking)
                        out.println("Switched session model to ${parsed.providerId}/${parsed.modelId}.")
                    }
                }
                SlashResult.HANDLED
            }

            "think" -> {
                if (arg.isBlank()) {
                    out.println("Usage: /think <off|low|medium|high|xhigh|max>")
                } else {
                    val level = ThinkingLevel.entries.firstOrNull { it.name.equals(arg, ignoreCase = true) }
                    if (level == null) {
                        err.println("Unknown thinking level '$arg'. Choose off, low, medium, high, xhigh, or max.")
                    } else if (superMode) {
                        controller.superOrchestrator.changeSuperThinking(level)
                        out.println("Super thinking level set to ${level.name.lowercase()}.")
                    } else if (sessionId != null) {
                        controller.runtimeHost.setSessionThinkingLevel(sessionId, level)
                        out.println("Thinking level set to ${level.name.lowercase()}.")
                    }
                }
                SlashResult.HANDLED
            }

            "super" -> {
                val target = when (arg.lowercase()) {
                    "on", "true", "1" -> true
                    "off", "false", "0" -> false
                    "" -> !superMode
                    else -> {
                        err.println("Usage: /super [on|off]")
                        return@handleSlashCommand SlashResult.HANDLED
                    }
                }
                if (target) {
                    controller.superOrchestrator.ensureStarted()
                } else if (sessionId == null) {
                    val fresh = resolvedBot.workspace?.id?.let { controller.runtimeHost.openBotSession(it) }
                        ?: controller.runtimeHost.openAdhocDirectorySession(workDir)
                    onSwitchSession(fresh, resolvedBot)
                }
                onSwitchSuper(target)
                out.println(if (target) "Switched to Super coordinator mode." else "Switched to Bot mode (${resolvedBot.workspace?.name ?: workDir.name}).")
                SlashResult.HANDLED
            }

            "bot" -> {
                if (arg.isBlank()) {
                    val bots = controller.botRegistry.listAllBots()
                    out.println("Current: ${resolvedBot.workspace?.let { "${it.name} (${it.id})" } ?: "ephemeral (${workDir.absolutePath})"}")
                    bots.forEach { ws ->
                        val marker = if (ws.id == resolvedBot.workspace?.id) "*" else " "
                        out.println("  $marker ${ws.id} · ${ws.name} -> ${ws.cwd}")
                    }
                } else {
                    val found = controller.botRegistry.findBot(arg)
                    if (found == null) {
                        err.println("Bot not found: $arg")
                    } else {
                        val nextResolved = controller.botRegistry.resolveForCwd(File(found.cwd))
                        val nextSession = controller.runtimeHost.openBotSession(found.id)
                        onSwitchSuper(false)
                        onSwitchSession(nextSession, nextResolved)
                        out.println("Switched to bot '${found.name}' (${found.cwd}), session ${nextSession.sessionId.take(8)}.")
                    }
                }
                SlashResult.HANDLED
            }

            "new", "reset" -> {
                if (superMode) {
                    controller.superOrchestrator.archiveAndResetSuper()
                    out.println("Archived and started a fresh Super thread.")
                } else {
                    val nextSession = resolvedBot.workspace?.id?.let {
                        controller.runtimeHost.archiveAndResetBot(it)
                    } ?: controller.runtimeHost.openAdhocDirectorySession(workDir)
                    resolvedBot.workspace?.defaultModel?.let { m ->
                        controller.runtimeHost.setSessionModel(nextSession.sessionId, m.providerId, m.modelId, m.thinkingLevel)
                    }
                    onSwitchSession(nextSession, resolvedBot)
                    out.println("Reset conversation: ${nextSession.sessionId.take(8)} (${nextSession.cwd})")
                }
                SlashResult.HANDLED
            }

            "archives", "sessions" -> {
                val bot = resolvedBot.workspace
                if (bot == null) {
                    out.println("No registered Bot selected.")
                } else {
                    val list = controller.runtimeHost.archivedBotSessions(bot.id).take(15)
                    if (list.isEmpty()) {
                        out.println("No archived sessions for bot '${bot.name}'.")
                    } else {
                        list.forEach { a ->
                            val preview = a.preview.take(60).ifBlank { "(empty)" }
                            out.println("  ${a.archiveId} · ${a.messageCount} msgs · $preview")
                        }
                    }
                }
                SlashResult.HANDLED
            }

            "steer" -> {
                if (arg.isBlank()) {
                    err.println("Usage: /steer <message>")
                } else if (superMode) {
                    if (controller.superOrchestrator.threadState.value.busy) {
                        controller.superOrchestrator.steer(arg, emptyList())
                        out.println("Steered active Super turn.")
                    } else {
                        err.println("No active Super turn in progress — send your message directly instead.")
                    }
                } else if (sessionId != null && sessionId in controller.runtimeHost.busySessionIds.value) {
                    controller.runtimeHost.steer(sessionId, arg, emptyList())
                    out.println("Steered active turn.")
                } else {
                    err.println("No active turn in progress — send your message directly instead.")
                }
                SlashResult.HANDLED
            }

            "followup" -> {
                if (arg.isBlank()) {
                    err.println("Usage: /followup <message>")
                } else if (superMode) {
                    err.println("/followup is not supported in Super mode — use /steer instead.")
                } else if (sessionId != null && sessionId in controller.runtimeHost.busySessionIds.value) {
                    controller.runtimeHost.followUp(sessionId, arg, emptyList())
                    out.println("Queued follow-up message.")
                } else {
                    err.println("No active turn in progress — send your message directly instead.")
                }
                SlashResult.HANDLED
            }

            "compact" -> {
                if (superMode) {
                    controller.superOrchestrator.compactSuper()
                    out.println("Compacted Super conversation.")
                } else if (sessionId != null) {
                    controller.runtimeHost.compact(sessionId)
                    out.println("Compacted current session.")
                }
                SlashResult.HANDLED
            }

            "mcp" -> {
                val snap = controller.mcpConfigStore.load()
                if (snap.entries.isEmpty()) {
                    out.println("No MCP servers configured. Add one with `${AppBrand.CLI_NAME} mcp add`.")
                } else {
                    val disabled = controller.settingsStore.current().disabledExtensions.toSet()
                    snap.entries.keys.sorted().forEach { name ->
                        val cfg = snap.servers[name]
                        val enabled = (cfg?.enabled != false) && ("mcp:$name" !in disabled)
                        out.println("  - $name [${if (enabled) "enabled" else "disabled"}]")
                    }
                }
                SlashResult.HANDLED
            }

            "memory" -> {
                val ov = controller.memoryStore.overview()
                val syncState = controller.relayMemorySync.state.value
                out.println("Memory v3: ${ov.entityCount} entities, ${ov.relationCount} relations, ${ov.activeEvents} events, ${ov.activeBlocks} blocks")
                out.println("Relay sync: ${syncState.status.name.lowercase()}")
                SlashResult.HANDLED
            }

            "reload" -> {
                controller.reloadAll()
                val snap = controller.extensionRegistry.snapshot(workDir.absolutePath)
                out.println("Reloaded: ${snap.skills.size} skill(s), ${snap.prompts.size} prompt(s), ${snap.mcp.entries.size} MCP server(s).")
                SlashResult.HANDLED
            }

            else -> {
                val expanded = controller.expandPromptCommand(workDir.absolutePath, line)
                if (expanded != line) {
                    SlashResult.SEND_EXPANDED(expanded)
                } else {
                    err.println("Unknown command '/$cmd'. Type /help for commands, or send text directly.")
                    SlashResult.HANDLED
                }
            }
        }
    }

    private suspend fun applySuperModelOptions(
        controller: SoraController,
        modelSpec: String?,
        thinking: ThinkingLevel?,
    ) {
        if (modelSpec != null) {
            val parsed = HeadlessRunner.parseModelSpec(modelSpec)
                ?: throw IllegalArgumentException("Invalid model format '$modelSpec'. Expected provider/model (e.g. openai/gpt-5).")
            val effectiveThinking = thinking ?: controller.settingsStore.read().thinkingLevel
            controller.superOrchestrator.changeSuperModel(parsed.providerId, parsed.modelId, effectiveThinking)
        } else if (thinking != null) {
            controller.superOrchestrator.changeSuperThinking(thinking)
        }
    }

    private suspend fun printBanner(
        controller: SoraController,
        resolved: ResolvedBotContext,
        sessionId: String?,
        superMode: Boolean,
        out: PrintStream,
    ) {
        val model = if (superMode) {
            val t = controller.superOrchestrator.threadState.value
            ModelConfig(t.providerId, t.modelId, t.thinkingLevel)
        } else if (sessionId != null) {
            val s = controller.runtimeHost.sessionModel(sessionId)
            if (s != null) ModelConfig(s.providerId, s.modelId, s.thinkingLevel) else controller.settingsStore.read()
        } else {
            controller.settingsStore.read()
        }
        val relay = controller.relayStore.read()
        val location = resolved.workspace?.let { "Bot: ${it.name} (${it.cwd})" }
            ?: "Directory: ${resolved.effectiveCwd} (ad-hoc)"
        out.println("${AppBrand.CLI_NAME} ${AppBrand.VERSION} · ${if (superMode) "Super" else "Bot"} mode")
        out.println("  $location")
        out.println("  Model: ${model.providerId}/${model.modelId} · Thinking: ${model.thinkingLevel.name.lowercase()}")
        out.println("  Relay: ${relay?.let { "${it.origin} (${it.deviceName})" } ?: "not paired"}")
        out.println("Type a message, or /help for commands. Ctrl+C aborts; /exit or Ctrl+D quits.\n")
    }

    private fun buildPrompt(resolved: ResolvedBotContext, superMode: Boolean): String =
        if (superMode) {
            "super> "
        } else {
            val label = resolved.workspace?.name ?: File(resolved.effectiveCwd).name.ifBlank { AppBrand.CLI_NAME }
            "$label> "
        }

    private fun printHelp(out: PrintStream) {
        out.println(
            """
            Commands:
              /help                  Show this command reference
              /model [provider/id]   Show or change current model
              /think <level>         Set thinking level (off|low|medium|high|xhigh|max)
              /super [on|off]        Toggle Super coordinator mode
              /bot [name|id]         Show or switch registered Bot
              /reset                 Archive current conversation and start fresh
              /archives              List read-only archived conversations for current Bot
              /steer <message>       Redirect an active turn
              /followup <message>    Queue a follow-up prompt after the active turn
              /compact               Compact current conversation context
              /mcp                   Show configured MCP servers
              /memory                Show Memory v3 summary
              /reload                Reload settings, skills, prompts, and MCP
              /skill:<name> [args]   Run an installed skill directly
              /exit                  Exit ${AppBrand.CLI_NAME}
            """.trimIndent(),
        )
    }

    private fun buildTerminal(): Terminal =
        runCatching { TerminalBuilder.builder().system(true).build() }
            .getOrElse { TerminalBuilder.builder().dumb(true).build() }

    private suspend fun promptQuestionInline(
        controller: SoraController,
        reader: LineReader,
        pending: PendingQuestion,
        out: PrintStream,
        err: PrintStream,
    ) {
        out.println("\n[question] Confirmation required (${pending.requestId.take(8)}):")
        val answers = ArrayList<QuestionAnswer>()
        try {
            for (q in pending.questions) {
                out.println("  ${q.question}")
                q.options.forEachIndexed { idx, opt ->
                    val desc = opt.description?.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                    out.println("    [${idx + 1}] ${opt.label}$desc")
                }
                val promptHint = if (q.multiSelect) {
                    "  answer (numbers comma-separated, text, or blank to skip)> "
                } else {
                    "  answer (number, text, or blank to skip)> "
                }
                val raw = withContext(Dispatchers.IO) {
                    reader.readLine(promptHint)
                }.trim()
                if (raw.isEmpty()) {
                    answers.add(QuestionAnswer(questionId = q.id, skipped = true))
                } else if (q.multiSelect) {
                    val tokens = raw.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
                    val picked = tokens.mapNotNull { tok ->
                        val num = tok.toIntOrNull()
                        if (num != null && num in 1..q.options.size) q.options[num - 1].label else null
                    }.distinct()
                    if (picked.isNotEmpty() && picked.size == tokens.size) {
                        answers.add(QuestionAnswer(questionId = q.id, selected = picked))
                    } else if (picked.isNotEmpty()) {
                        answers.add(QuestionAnswer(questionId = q.id, selected = picked, custom = raw))
                    } else {
                        answers.add(QuestionAnswer(questionId = q.id, custom = raw))
                    }
                } else {
                    val num = raw.toIntOrNull()
                    if (num != null && num in 1..q.options.size) {
                        answers.add(QuestionAnswer(questionId = q.id, selected = listOf(q.options[num - 1].label)))
                    } else {
                        answers.add(QuestionAnswer(questionId = q.id, custom = raw))
                    }
                }
            }
            controller.questionCenter.answer(pending.requestId, answers)
        } catch (_: Exception) {
            err.println("[question] cancelled")
            runCatching { controller.questionCenter.cancel(pending.requestId) }
        }
    }

    private class EventStreamPrinter(
        private val out: PrintStream,
        private val err: PrintStream,
    ) {
        @Volatile
        private var printedAnyText = false

        @Volatile
        private var atLineStart = true

        fun resetTurn() {
            printedAnyText = false
            atLineStart = true
        }

        fun handle(event: RuntimeEvent): Boolean {
            return when (event) {
                is RuntimeEvent.TextDelta -> {
                    printedAnyText = true
                    atLineStart = event.text.endsWith("\n")
                    out.print(event.text)
                    out.flush()
                    false
                }

                is RuntimeEvent.ToolStarted -> {
                    if (!atLineStart) {
                        out.println()
                        atLineStart = true
                    }
                    val desc = event.arguments["description"]?.takeIf { it.isNotBlank() }
                    val summary = desc ?: event.arguments.entries
                        .firstOrNull { it.key != "description" }
                        ?.let { "${it.key}=${it.value.take(60)}" }
                    err.println(if (summary != null) "[tool] ${event.name}: $summary" else "[tool] ${event.name}")
                    false
                }

                is RuntimeEvent.ToolFinished -> {
                    val status = if (event.isError) "err" else "done"
                    val duration = event.durationMs?.let { " (${it}ms)" }.orEmpty()
                    val preview = event.result.lineSequence().firstOrNull { it.isNotBlank() }?.take(120).orEmpty()
                    err.println(
                        if (event.isError && preview.isNotBlank()) {
                            "[$status] ${event.name}$duration: $preview"
                        } else {
                            "[$status] ${event.name}$duration"
                        },
                    )
                    false
                }

                is RuntimeEvent.RunFinished -> {
                    if (!printedAnyText && event.text.isNotBlank()) {
                        out.println(event.text)
                    } else if (!atLineStart) {
                        out.println()
                    }
                    if (event.status == RunStatus.STOPPED) {
                        err.println("[turn aborted]")
                    }
                    out.println()
                    out.flush()
                    atLineStart = true
                    true
                }

                is RuntimeEvent.RunFailed -> {
                    if (!atLineStart) out.println()
                    err.println("Error: ${event.message}\n")
                    atLineStart = true
                    true
                }

                else -> false
            }
        }
    }
}
