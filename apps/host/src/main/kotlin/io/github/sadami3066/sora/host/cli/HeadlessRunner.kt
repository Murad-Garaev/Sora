package io.github.sadami3066.sora.host.cli

import io.github.sadami3066.sora.host.core.SoraController
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.RunStatus
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.ThinkingLevel
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.io.PrintStream
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

enum class CliOutputMode {
    INTERACTIVE,
    TEXT,
    JSON,
    RPC,
}

data class SessionLaunchOptions(
    val cwd: File,
    val botSelector: String? = null,
    val continueLast: Boolean = false,
    val resumeSessionId: String? = null,
    val modelSpec: String? = null,
    val thinking: ThinkingLevel? = null,
    val superMode: Boolean = false,
    val noSession: Boolean = false,
    val images: List<File> = emptyList(),
    val attachments: List<File> = emptyList(),
    val timeoutSeconds: Int = 0,
    val onQuestion: QuestionPolicy = QuestionPolicy.FAIL,
    val showThinking: Boolean = false,
)

/**
 * Runs one-shot `-p` prompts in local standalone/ad-hoc mode (clean text or JSONL output).
 */
object HeadlessRunner {
    private val headerJson = Json { ignoreUnknownKeys = true }

    suspend fun runSingleTurn(
        controller: SoraController,
        options: SessionLaunchOptions,
        prompt: String,
        outputMode: CliOutputMode,
        out: PrintStream = System.out,
        err: PrintStream = System.err,
    ): Int = coroutineScope {
        controller.bootstrap()
        val resolvedBot = if (!options.botSelector.isNullOrBlank()) {
            val found = controller.botRegistry.findBot(options.botSelector)
                ?: throw IllegalArgumentException("Bot not found: ${options.botSelector}")
            controller.botRegistry.resolveForCwd(File(found.cwd))
        } else {
            controller.botRegistry.resolveForCwd(options.cwd)
        }
        val workDir = File(resolvedBot.effectiveCwd)
        val attachmentNotes = options.attachments.map { file ->
            if (!file.isFile || !file.canRead()) {
                throw IllegalArgumentException("Attachment file not found or unreadable: ${file.path}")
            }
            "[Attached file: ${file.name} (${file.canonicalPath})]"
        }
        val imageParts = CliAttachments.encodeImages(options.images).map {
            ImagePart(data = it.data, mimeType = it.mimeType, path = it.name)
        }
        val combinedPrompt = buildString {
            if (attachmentNotes.isNotEmpty()) {
                append(attachmentNotes.joinToString("\n"))
                if (prompt.isNotBlank()) append("\n\n")
            }
            append(prompt)
        }.trim()
        val expandedPrompt = if (combinedPrompt.isNotBlank()) {
            controller.expandPromptCommand(workDir.absolutePath, combinedPrompt)
        } else {
            ""
        }

        if (options.noSession && (options.continueLast || !options.resumeSessionId.isNullOrBlank())) {
            throw IllegalArgumentException("--no-session cannot be combined with --continue or --resume.")
        }

        if (options.superMode) {
            return@coroutineScope runSuperSingleTurn(
                controller = controller,
                workDir = workDir,
                options = options,
                expandedPrompt = expandedPrompt,
                images = imageParts,
                outputMode = outputMode,
                out = out,
                err = err,
            )
        }

        val opened = openTargetSession(controller, workDir, options, botId = resolvedBot.workspace?.id)
        val sessionId = opened.sessionId

        return@coroutineScope try {
            applyModelOverride(controller, sessionId, options.modelSpec, options.thinking, resolvedBot.workspace?.defaultModel)

            if (outputMode == CliOutputMode.JSON) {
                emitJson(
                    out,
                    buildJsonObject {
                        put("type", "session_started")
                        put("sessionId", sessionId)
                        put("mode", "bot")
                        put("cwd", opened.cwd)
                        resolvedBot.workspace?.let { put("botId", it.id); put("botName", it.name) }
                    },
                )
            }

            val outcome = collectTurnEvents(
                controller = controller,
                targetSessionId = sessionId,
                events = controller.runtimeHost.events
                    .filter { it.sessionId == sessionId }
                    .map { it.event },
                outputMode = outputMode,
                options = options,
                out = out,
                err = err,
            ) {
                controller.runtimeHost.send(sessionId, expandedPrompt, imageParts)
            }

            val usage = controller.runtimeHost.usage(sessionId)
            if (outputMode == CliOutputMode.JSON && usage != null) {
                emitJson(
                    out,
                    buildJsonObject {
                        put("type", "usage")
                        put("sessionId", sessionId)
                        put("inputTokens", usage.inputTokens)
                        put("outputTokens", usage.outputTokens)
                        put("contextTokens", usage.contextTokens)
                    },
                )
            }
            outcome.exitCode
        } finally {
            if (options.noSession) {
                runCatching { controller.runtimeHost.closeSession(sessionId) }
                opened.filePath?.let { path -> runCatching { File(path).delete() } }
            }
        }
    }

    private suspend fun runSuperSingleTurn(
        controller: SoraController,
        workDir: File,
        options: SessionLaunchOptions,
        expandedPrompt: String,
        images: List<ImagePart>,
        outputMode: CliOutputMode,
        out: PrintStream,
        err: PrintStream,
    ): Int {
        controller.superOrchestrator.ensureStarted()
        val rawModel = options.modelSpec
        if (rawModel != null) {
            val parsed = parseModelSpec(rawModel)
                ?: throw IllegalArgumentException("Invalid model format '$rawModel'. Expected provider/model (e.g. openai/gpt-5).")
            val thinking = options.thinking ?: controller.settingsStore.read().thinkingLevel
            controller.superOrchestrator.changeSuperModel(parsed.providerId, parsed.modelId, thinking)
        } else if (options.thinking != null) {
            controller.superOrchestrator.changeSuperThinking(options.thinking)
        }

        if (outputMode == CliOutputMode.JSON) {
            emitJson(
                out,
                buildJsonObject {
                    put("type", "session_started")
                    put("sessionId", SuperRuntime.SUPER_THREAD_SESSION_ID)
                    put("mode", "super")
                    put("cwd", workDir.absolutePath)
                },
            )
        }

        val outcome = collectTurnEvents(
            controller = controller,
            targetSessionId = SuperRuntime.SUPER_THREAD_SESSION_ID,
            events = controller.superOrchestrator.superThreadEvents,
            outputMode = outputMode,
            options = options,
            out = out,
            err = err,
        ) {
            controller.superOrchestrator.send(expandedPrompt, images)
        }
        return outcome.exitCode
    }

    private suspend fun collectTurnEvents(
        controller: SoraController,
        targetSessionId: String,
        events: Flow<RuntimeEvent>,
        outputMode: CliOutputMode,
        options: SessionLaunchOptions,
        out: PrintStream,
        err: PrintStream,
        sendAction: suspend () -> Unit,
    ): RunOutcome = coroutineScope {
        val done = CompletableDeferred<RunOutcome>()
        val handledQuestions = HashSet<String>()
        val questionJob = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.questionCenter.pending.collect { pendingList ->
                val hit = pendingList.firstOrNull { it.sessionId == targetSessionId } ?: return@collect
                if (!handledQuestions.add(hit.requestId)) return@collect
                emitLocalQuestion(out, err, outputMode == CliOutputMode.JSON, hit)
                when (options.onQuestion) {
                    QuestionPolicy.FAIL -> done.complete(RunOutcome(exitCode = CliExitCodes.QUESTION_REQUIRED, error = "question_required"))
                    QuestionPolicy.DISMISS -> runCatching { controller.questionCenter.cancel(hit.requestId) }
                    QuestionPolicy.WAIT -> Unit
                }
            }
        }
        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            var printedAnyText = false
            events.collect { event ->
                when (event) {
                    is RuntimeEvent.ReasoningDelta -> {
                        if (outputMode == CliOutputMode.JSON) {
                            emitJson(
                                out,
                                buildJsonObject {
                                    put("type", "thinking_delta")
                                    put("runId", event.runId)
                                    put("text", event.text)
                                },
                            )
                        } else if (options.showThinking) {
                            err.print(event.text)
                            err.flush()
                        }
                    }

                    is RuntimeEvent.TextDelta -> {
                        printedAnyText = true
                        if (outputMode == CliOutputMode.JSON) {
                            emitJson(
                                out,
                                buildJsonObject {
                                    put("type", "assistant_delta")
                                    put("runId", event.runId)
                                    put("text", event.text)
                                },
                            )
                        } else {
                            out.print(event.text)
                            out.flush()
                        }
                    }

                    is RuntimeEvent.ToolStarted -> {
                        if (outputMode == CliOutputMode.JSON) {
                            emitJson(
                                out,
                                buildJsonObject {
                                    put("type", "tool_start")
                                    put("runId", event.runId)
                                    put("callId", event.callId)
                                    put("name", event.name)
                                    event.rawArguments?.let { put("arguments", it) }
                                },
                            )
                        } else {
                            val desc = event.arguments["description"]?.takeIf { it.isNotBlank() }
                            err.println(if (desc != null) "[tool] ${event.name}: $desc" else "[tool] ${event.name}")
                        }
                    }

                    is RuntimeEvent.ToolFinished -> {
                        if (outputMode == CliOutputMode.JSON) {
                            emitJson(
                                out,
                                buildJsonObject {
                                    put("type", "tool_end")
                                    put("runId", event.runId)
                                    put("callId", event.callId)
                                    put("name", event.name)
                                    put("isError", event.isError)
                                    event.durationMs?.let { put("durationMs", it) }
                                    put("output", event.result)
                                },
                            )
                        } else if (event.isError) {
                            err.println("[tool error] ${event.name}: ${event.result.lineSequence().firstOrNull().orEmpty()}")
                        }
                    }

                    is RuntimeEvent.RunFinished -> {
                        if (outputMode == CliOutputMode.TEXT) {
                            if (!printedAnyText && event.text.isNotBlank()) {
                                out.println(event.text)
                            } else if (printedAnyText) {
                                out.println()
                            }
                        } else {
                            emitJson(
                                out,
                                buildJsonObject {
                                    put("type", "turn_done")
                                    put("runId", event.runId)
                                    put("status", event.status.name)
                                    put("text", event.text)
                                },
                            )
                        }
                        done.complete(
                            RunOutcome(
                                exitCode = if (event.status == RunStatus.DONE) CliExitCodes.OK else CliExitCodes.RUNTIME_ERROR,
                                error = null,
                            ),
                        )
                    }

                    is RuntimeEvent.RunFailed -> {
                        if (outputMode == CliOutputMode.JSON) {
                            emitJson(
                                out,
                                buildJsonObject {
                                    put("type", "error")
                                    put("runId", event.runId)
                                    put("message", event.message)
                                },
                            )
                        } else {
                            err.println("Error: ${event.message}")
                        }
                        done.complete(RunOutcome(exitCode = CliExitCodes.RUNTIME_ERROR, error = event.message))
                    }

                    else -> Unit
                }
            }
        }
        try {
            sendAction()
            val waited = if (options.timeoutSeconds > 0) {
                withTimeoutOrNull(options.timeoutSeconds.toLong() * 1_000L) { done.await() }
            } else {
                done.await()
            }
            waited ?: run {
                CliJson.emitError(
                    err,
                    outputMode == CliOutputMode.JSON,
                    "Timed out after ${options.timeoutSeconds}s",
                    code = "timeout",
                    exitCode = CliExitCodes.TIMEOUT,
                )
                RunOutcome(exitCode = CliExitCodes.TIMEOUT, error = "timeout")
            }
        } finally {
            questionJob.cancel()
            collectorJob.cancel()
        }
    }

    internal suspend fun openTargetSession(
        controller: SoraController,
        workDir: File,
        options: SessionLaunchOptions,
        botId: String? = null,
    ) = when {
        options.noSession -> controller.runtimeHost.openAdhocDirectorySession(workDir)
        !options.resumeSessionId.isNullOrBlank() -> {
            val prefix = options.resumeSessionId.trim()
            val targetBot = controller.botRegistry.findBot(prefix)
                ?: controller.botRegistry.listAllBots().firstOrNull {
                    controller.runtimeHost.botSessionId(it.id)?.startsWith(prefix) == true
                }
            if (targetBot != null) {
                controller.runtimeHost.openBotSession(targetBot.id)
            } else {
                val adhocFile = findAdhocSessionByIdPrefix(controller.paths.sessionsDir, prefix)
                    ?: throw IllegalArgumentException("Session or bot not found: $prefix")
                controller.runtimeHost.openAdhocDirectorySession(workDir, sessionFile = adhocFile)
            }
        }
        options.continueLast && botId == null -> {
            val latest = findMostRecentAdhocSession(controller.paths.sessionsDir, workDir)
            controller.runtimeHost.openAdhocDirectorySession(workDir, sessionFile = latest)
        }
        botId != null -> controller.runtimeHost.openBotSession(botId)
        else -> controller.runtimeHost.openAdhocDirectorySession(workDir)
    }

    internal fun findMostRecentAdhocSession(sessionsDir: File, workDir: File): File? {
        if (!sessionsDir.isDirectory) return null
        val targetCanonical = runCatching { workDir.canonicalPath }.getOrDefault(workDir.absolutePath)
        return scanSessionHeaders(sessionsDir)
            .filter { entry ->
                val cwd = entry.cwd?.let { runCatching { File(it).canonicalPath }.getOrDefault(it) }
                cwd == targetCanonical
            }
            .maxByOrNull { it.sortKey }
            ?.file
    }

    internal fun findAdhocSessionByIdPrefix(sessionsDir: File, prefix: String): File? {
        if (!sessionsDir.isDirectory || prefix.isBlank()) return null
        return scanSessionHeaders(sessionsDir)
            .firstOrNull { it.id.startsWith(prefix, ignoreCase = true) }
            ?.file
    }

    private data class SessionHeaderEntry(
        val id: String,
        val cwd: String?,
        val sortKey: Long,
        val file: File,
    )

    private fun scanSessionHeaders(sessionsDir: File): List<SessionHeaderEntry> {
        val results = ArrayList<SessionHeaderEntry>()
        sessionsDir.walkTopDown()
            .maxDepth(4)
            .filter { it.isFile && it.extension.equals("jsonl", ignoreCase = true) }
            .forEach { file ->
                val firstLine = runCatching {
                    BufferedReader(FileReader(file, Charsets.UTF_8)).use { it.readLine() }
                }.getOrNull() ?: return@forEach
                val obj = runCatching { headerJson.parseToJsonElement(firstLine).jsonObject }.getOrNull()
                    ?: return@forEach
                val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
                if (type != "session") return@forEach
                val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@forEach
                val cwd = (obj["cwd"] as? JsonPrimitive)?.contentOrNull
                val tsRaw = (obj["timestamp"] as? JsonPrimitive)?.contentOrNull
                val ts = tsRaw?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                    ?: file.lastModified()
                results.add(SessionHeaderEntry(id = id, cwd = cwd, sortKey = maxOf(ts, file.lastModified()), file = file))
            }
        return results
    }

    internal suspend fun applyModelOverride(
        controller: SoraController,
        sessionId: String,
        modelSpec: String?,
        thinkingOverride: ThinkingLevel?,
        botDefault: ModelConfig?,
    ) {
        val base = botDefault ?: controller.settingsStore.read()
        val parsed = if (modelSpec != null) {
            parseModelSpec(modelSpec)
                ?: throw IllegalArgumentException("Invalid model format '$modelSpec'. Expected provider/model (e.g. openai/gpt-5).")
        } else {
            null
        }
        val targetProvider = parsed?.providerId ?: base.providerId
        val targetModel = parsed?.modelId ?: base.modelId
        val targetThinking = thinkingOverride ?: base.thinkingLevel
        if (modelSpec != null || thinkingOverride != null || botDefault != null) {
            controller.runtimeHost.setSessionModel(sessionId, targetProvider, targetModel, targetThinking)
        }
    }

    internal fun parseModelSpec(raw: String): ModelConfig? {
        val trimmed = raw.trim()
        val slash = trimmed.indexOf('/')
        if (slash <= 0 || slash >= trimmed.lastIndex) return null
        return ModelConfig(
            providerId = trimmed.substring(0, slash).trim(),
            modelId = trimmed.substring(slash + 1).trim(),
            thinkingLevel = ThinkingLevel.OFF,
        )
    }

    private fun emitLocalQuestion(out: PrintStream, err: PrintStream, isJson: Boolean, q: PendingQuestion) {
        if (isJson) {
            emitJson(
                out,
                buildJsonObject {
                    put("type", "question_requested")
                    put("scope", "bot")
                    put("requestId", q.requestId)
                    put("sessionId", q.sessionId)
                    put("questions", buildJsonArray {
                        q.questions.forEach { item ->
                            add(
                                buildJsonObject {
                                    put("id", item.id)
                                    item.header?.let { put("header", it) }
                                    put("question", item.question)
                                    put("multiSelect", item.multiSelect)
                                    put("options", buildJsonArray {
                                        item.options.forEach { opt ->
                                            add(buildJsonObject {
                                                put("label", opt.label)
                                                opt.description?.let { put("description", it) }
                                            })
                                        }
                                    })
                                },
                            )
                        }
                    })
                },
            )
        } else {
            err.println("[question] Pending confirmation: requestId=${q.requestId}")
            q.questions.forEach { err.println("  - ${it.id}: ${it.question}") }
        }
    }

    private fun emitJson(out: PrintStream, obj: JsonObject) {
        synchronized(out) {
            out.println(obj.toString())
            out.flush()
        }
    }

    private data class RunOutcome(val exitCode: Int, val error: String?)
}
