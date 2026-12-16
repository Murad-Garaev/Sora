package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.runtime.host.ShellToolProfile
import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.JsonValue
import io.github.sadami3066.sora.sdk.ai.RequestAbortedException
import io.github.sadami3066.sora.sdk.ai.RunSignal
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.ShellExecutor
import io.github.sadami3066.sora.sdk.coding.tools.Truncated
import io.github.sadami3066.sora.sdk.coding.tools.formatSize
import io.github.sadami3066.sora.sdk.coding.tools.textResult
import io.github.sadami3066.sora.sdk.coding.tools.truncateTail
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okio.FileSystem
import okio.Path.Companion.toPath

private const val BASH_MAX_LINES = 2000
private const val BASH_MAX_BYTES = 51200
private const val BASH_DEFAULT_TIMEOUT_SECONDS = 60L
private const val BASH_MAX_TIMEOUT_SECONDS = 600

private fun bashParameters(includeBackground: Boolean): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("description") {
            put("type", "string")
            put("description", "Short plain-language description of what this command does for UI display (e.g. 'Run unit tests', 'List disk usage')")
        }
        putJsonObject("command") {
            put("type", "string")
            put("description", "Shell command to execute (e.g. 'git status --short')")
        }
        putJsonObject("workdir") {
            put("type", "string")
            put("description", "Optional working directory (absolute path or relative to the session working directory)")
        }
        putJsonObject("timeout") {
            put("type", "number")
            put("minimum", 1)
            put("maximum", BASH_MAX_TIMEOUT_SECONDS)
            put("description", "Foreground timeout in seconds (1-$BASH_MAX_TIMEOUT_SECONDS, optional, default 60)")
        }
        if (includeBackground) {
            putJsonObject("run_in_background") {
                put("type", "boolean")
                put("description", "When true, start the command asynchronously as a background job and return its jobId immediately; inspect or stop it with the job tool")
            }
            putJsonObject("promoteOnTimeout") {
                put("type", "boolean")
                put("description", "When true (default), promote a foreground command that exceeds timeout into a background job instead of killing it")
            }
            putJsonObject("label") {
                put("type", "string")
                put("description", "Optional short label shown in the background jobs list (defaults to description)")
            }
        }
    }
    put("required", buildJsonArray {
        add(JsonPrimitive("description"))
        add(JsonPrimitive("command"))
    })
}

private const val DEFAULT_BASH_DESCRIPTION =
    "Execute a command in the Linux shell for the current working directory (or an explicit workdir). Returns merged stdout and stderr, ending with the exit code as [exit: N]. The active shell mode, user, and path layout are described in the system prompt environment section. Output is truncated to the last $BASH_MAX_LINES lines or ${BASH_MAX_BYTES / 1024}KB (whichever is hit first). Oversized output is saved to a complete log when available. Cancellation stops execution and is not retried. Optionally provide a timeout in seconds."

private const val BACKGROUND_BASH_DESCRIPTION_SUFFIX =
    " Pass run_in_background=true for long-running builds, servers, or downloads; it returns a jobId and logPath you can monitor or cancel via the job tool."

private val DEFAULT_BASH_GUIDELINES = listOf(
    "Check the [exit: N] marker on every bash result; investigate failures before moving on.",
    "Always provide a short plain-language description argument when running bash so the user sees what is happening.",
)

internal fun soraBashTool(
    shellExecutor: ShellExecutor,
    profile: ShellToolProfile? = null,
    defaultCwd: String? = null,
    shellExecutorForCwd: ((String) -> ShellExecutor)? = null,
    backgroundStarter: ((command: String, label: String, workdir: String?) -> JobStart)? = null,
    isBackgroundEnabled: () -> Boolean = { backgroundStarter != null },
    fs: FileSystem = FileSystem.SYSTEM,
    foregroundOrPromote: (suspend (command: String, label: String, workdir: String?, timeoutMs: Long, signal: RunSignal?) -> ForegroundOrPromotedResult)? = null,
): CodingTool {
    val exposeBackground = backgroundStarter != null && isBackgroundEnabled()
    val baseDescription = profile?.toolDescription ?: DEFAULT_BASH_DESCRIPTION
    val fullDescription = if (exposeBackground && !baseDescription.contains("run_in_background")) {
        baseDescription + BACKGROUND_BASH_DESCRIPTION_SUFFIX
    } else {
        baseDescription
    }
    val baseGuidelines = profile?.guidelines ?: DEFAULT_BASH_GUIDELINES
    val fullGuidelines = baseGuidelines

    return CodingTool(
        name = "bash",
        description = fullDescription,
        parameters = bashParameters(includeBackground = exposeBackground),
        label = "bash",
        promptSnippet = "Run shell commands",
        promptGuidelines = fullGuidelines,
        execute = { _toolCallId, args, signal, _onUpdate ->
            val command = args.requiredString("command")
            val description = args.requiredNonBlankString("description")
            val rawWorkdir = args.optionalString("workdir")
            val resolvedWorkdir = resolveWorkdir(rawWorkdir, defaultCwd, fs)
            val runInBackground = args.optionalBoolean("run_in_background") == true
            val label = args.optionalString("label") ?: description
            signal?.throwIfAborted()

            if (runInBackground) {
                val starter = backgroundStarter
                if (starter == null || !isBackgroundEnabled()) {
                    return@CodingTool textResult(
                        "Background jobs are disabled for this assistant. Run the command in the foreground instead.",
                        isError = true,
                    )
                }
                val start = starter(command, label, resolvedWorkdir ?: defaultCwd)
                val jobId = start.id
                return@CodingTool if (jobId == null) {
                    textResult(start.error ?: "Failed to start background job", isError = true)
                } else {
                    val logInfo = start.logPath?.let { "\nLog file: $it" }.orEmpty()
                    textResult(
                        "Started background job $jobId ($label).$logInfo\n\n" +
                            "Use job(action=output, jobId=\"$jobId\", wait=true, waitForExit=true) to wait for completion, or job(action=kill, jobId=\"$jobId\") to stop it.",
                        buildJsonObject {
                            put("jobId", jobId)
                            put("background", true)
                            start.logPath?.let { put("logPath", it) }
                        },
                    )
                }
            }

            val timeoutSeconds = args.timeoutSeconds()
            val promoteOnTimeout = args.optionalBoolean("promoteOnTimeout") != false
            if (exposeBackground && promoteOnTimeout && foregroundOrPromote != null) {
                val effectiveTimeoutSec = timeoutSeconds ?: BASH_DEFAULT_TIMEOUT_SECONDS
                val promoted = foregroundOrPromote(
                    command,
                    label,
                    resolvedWorkdir ?: defaultCwd,
                    effectiveTimeoutSec * 1000L,
                    signal,
                )
                if (promoted.startError == null) {
                    return@CodingTool if (promoted.promoted && promoted.jobId != null) {
                        formatPromotedBashResult(promoted, effectiveTimeoutSec)
                    } else {
                        formatBashResult(
                            CommandResult(
                                output = promoted.output,
                                exitCode = promoted.exitCode,
                                timedOut = promoted.timedOut,
                                truncated = promoted.truncated,
                                fullOutputPath = promoted.logPath,
                            ),
                            canBackground = true,
                        )
                    }
                }
            }

            val effectiveExecutor = when {
                resolvedWorkdir == null -> shellExecutor
                shellExecutorForCwd != null -> shellExecutorForCwd(resolvedWorkdir)
                else -> shellExecutor
            }
            val effectiveCommand = if (resolvedWorkdir != null && shellExecutorForCwd == null) {
                if (isWindowsOs()) {
                    "cd /d ${shellQuoteWindowsCmd(resolvedWorkdir)} && $command"
                } else {
                    "cd ${shellQuotePosix(resolvedWorkdir)} && $command"
                }
            } else {
                command
            }
            var failure: String? = null
            val result = try {
                if (effectiveExecutor is DetailedShellExecutor) {
                    effectiveExecutor.runDetailed(effectiveCommand, timeoutSeconds, signal)
                } else {
                    effectiveExecutor.run(effectiveCommand, timeoutSeconds, signal)
                        .let { CommandResult(it.output, it.exitCode, truncated = it.truncated) }
                }
            } catch (aborted: RequestAbortedException) {
                throw aborted
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                failure = error.message ?: error.toString()
                null
            }
            if (result == null) {
                textResult(failure ?: "Command failed", null, true)
            } else {
                formatBashResult(result, canBackground = backgroundStarter != null && isBackgroundEnabled())
            }
        },
    )
}

private fun resolveWorkdir(raw: String?, defaultCwd: String?, fs: FileSystem): String? {
    val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val rawPath = clean.toPath(normalize = true)
    val isExplicitAbsolute = rawPath.isAbsolute || clean.startsWith("/") || clean.startsWith("\\") ||
        (clean.length >= 2 && clean[0].isLetter() && clean[1] == ':')
    val resolved = when {
        isExplicitAbsolute -> rawPath
        !defaultCwd.isNullOrBlank() -> defaultCwd.toPath(normalize = true).resolve(rawPath, normalize = true)
        else -> rawPath
    }
    val meta = runCatching { fs.metadataOrNull(resolved) }.getOrNull()
        ?: throw IllegalArgumentException("workdir does not exist: $resolved")
    val effectiveMeta = if (meta.symlinkTarget != null) {
        val canonical = runCatching { fs.canonicalize(resolved) }.getOrNull()
        if (canonical != null) runCatching { fs.metadataOrNull(canonical) }.getOrNull() ?: meta else meta
    } else {
        meta
    }
    if (!effectiveMeta.isDirectory) {
        throw IllegalArgumentException("workdir is not a directory: $resolved")
    }
    if (fs === FileSystem.SYSTEM) {
        val canonical = runCatching { File(resolved.toString()).canonicalFile.path }.getOrNull()
        if (canonical != null) return canonical
    }
    return resolved.toString()
}

private fun isWindowsOs(): Boolean =
    System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("win")

private fun shellQuoteWindowsCmd(value: String): String =
    "\"" + value.replace("\"", "\\\"") + "\""

private fun shellQuotePosix(value: String): String =
    "'" + value.replace("'", "'\"'\"'") + "'"

private fun formatPromotedBashResult(result: ForegroundOrPromotedResult, timeoutSeconds: Long): AgentToolResult {
    val truncation = truncateTail(result.output, maxLines = BASH_MAX_LINES, maxBytes = BASH_MAX_BYTES)
    val body = truncation.text.ifEmpty { "(no output yet)" }
    val notices = mutableListOf(
        "Command still running after ${timeoutSeconds}s timeout; promoted to background job ${result.jobId}. " +
            "Use job(action=output, jobId=\"${result.jobId}\", wait=true, waitForExit=true) to wait for completion, or job(action=kill, jobId=\"${result.jobId}\") to stop it.",
    )
    if (result.logPath != null) notices += "Full log: ${result.logPath}"
    val text = body + "\n\n[" + notices.joinToString(". ") + "]"
    val details = buildJsonObject {
        result.jobId?.let { put("jobId", it) }
        put("promoted", true)
        put("background", true)
        result.logPath?.let { put("logPath", it) }
    }
    return textResult(text, details, isError = false)
}

private fun formatBashResult(result: CommandResult, canBackground: Boolean): AgentToolResult {
    val truncation = truncateTail(result.output, maxLines = BASH_MAX_LINES, maxBytes = BASH_MAX_BYTES)
    var text = truncation.text.ifEmpty { "(no output)" }
    val notices = mutableListOf<String>()
    if (truncation.truncated) {
        val totalLines = countOutputLines(result.output)
        val shownLines = countOutputLines(truncation.text)
        val startLine = (totalLines - shownLines + 1).coerceAtLeast(1)
        notices += if (truncation.truncatedBy == "bytes") {
            "Showing lines $startLine-$totalLines of $totalLines (${formatSize(BASH_MAX_BYTES)} limit)"
        } else {
            "Showing lines $startLine-$totalLines of $totalLines"
        }
    }
    if (result.fullOutputPath != null) notices += "Full output: ${result.fullOutputPath}"
    else if (result.truncated) notices += "Output incomplete: upstream truncated it; no complete log is available"
    if (result.timedOut) {
        notices += if (canBackground) {
            "Command timed out and was terminated; re-run with run_in_background=true if it needs longer execution"
        } else {
            "Command timed out; it was terminated and was not retried"
        }
    }
    if (notices.isNotEmpty()) {
        text += "\n\n[" + notices.joinToString(". ") + "]"
    }
    val exitCode = result.exitCode
    if (exitCode == null) {
        text += "\n\nCommand terminated without an exit code"
    } else {
        text += "\n\n[exit: $exitCode]"
    }
    val isError = result.timedOut || exitCode == null || exitCode != 0
    return textResult(text, bashDetails(truncation, result), isError)
}

private fun bashDetails(truncation: Truncated, result: CommandResult): JsonValue? {
    if (!truncation.truncated && !result.truncated && !result.timedOut && result.fullOutputPath == null) return null
    return buildJsonObject {
        put("timedOut", result.timedOut)
        result.fullOutputPath?.let { put("fullOutputPath", it) }
        if (truncation.truncated) {
            putJsonObject("truncation") {
                put("truncated", true)
                truncation.truncatedBy?.let { put("truncatedBy", it) }
            }
        }
        if (result.truncated) {
            put("executorTruncated", true)
        }
    }
}

private fun JsonObject.requiredString(name: String): String {
    val value = (this[name] as? JsonPrimitive)?.contentOrNull
    require(!value.isNullOrEmpty()) { "Missing required argument: $name" }
    return value
}

private fun JsonObject.requiredNonBlankString(name: String): String {
    val value = (this[name] as? JsonPrimitive)?.contentOrNull?.trim()
    require(!value.isNullOrEmpty()) { "Missing required argument: $name" }
    return value
}

private fun JsonObject.optionalString(name: String): String? {
    val element = this[name] ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}

private fun JsonObject.optionalBoolean(name: String): Boolean? {
    val element = this[name] ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.booleanOrNull
}

private fun JsonObject.timeoutSeconds(): Long? {
    val element = this["timeout"] ?: return null
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    val seconds = primitive.doubleOrNull ?: return null
    if (seconds.isNaN() || seconds.isInfinite() || seconds <= 0.0) {
        throw IllegalArgumentException("Invalid timeout: must be a finite number of seconds")
    }
    if (seconds > BASH_MAX_TIMEOUT_SECONDS) {
        throw IllegalArgumentException("Invalid timeout: maximum is $BASH_MAX_TIMEOUT_SECONDS seconds")
    }
    return kotlin.math.ceil(seconds).toLong()
}

private fun countOutputLines(text: String): Int {
    if (text.isEmpty()) {
        return 0
    }
    val lines = text.split("\n")
    return if (text.endsWith("\n")) lines.size - 1 else lines.size
}
