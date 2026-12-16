package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.RequestAbortedException
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.formatSize
import io.github.sadami3066.sora.sdk.coding.tools.textResult
import io.github.sadami3066.sora.sdk.coding.tools.truncateTail
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private val JOB_ACTION_VALUES = buildJsonArray {
    add(JsonPrimitive("output"))
    add(JsonPrimitive("list"))
    add(JsonPrimitive("kill"))
}

private val jobParameters: JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("action") {
            put("type", "string")
            put("enum", JOB_ACTION_VALUES)
            put("description", "output, list or kill (use bash with run_in_background=true to start new background commands)")
        }
        putJsonObject("jobId") {
            put("type", "string")
            put("description", "Background job id returned by bash(run_in_background=true) or job(action=list); required for output and kill")
        }
        putJsonObject("wait") {
            put("type", "boolean")
            put("description", "For output: wait for new output or completion instead of returning immediately")
        }
        putJsonObject("waitForExit") {
            put("type", "boolean")
            put("description", "For output with wait=true: block until the job exits (or timeoutMs expires) instead of returning on the first burst of output")
        }
        putJsonObject("timeoutMs") {
            put("type", "integer")
            put("description", "For output with wait=true: maximum wait in milliseconds (default 30000, clamped to 1..600000)")
        }
        putJsonObject("reason") {
            put("type", "string")
            put("description", "Optional reason recorded on the job for kill")
        }
    }
    put("required", buildJsonArray { add(JsonPrimitive("action")) })
}

private val JOB_TOOL_GUIDELINES = listOf(
    "Start long-running shell tasks with bash(run_in_background=true), then inspect or cancel them with job(action=output|list|kill).",
    "Prefer wait=true with waitForExit=true when waiting for a build/test job to finish instead of polling repeatedly.",
    "When a job exposes a logPath, you can inspect older output with read or grep.",
)

fun jobTools(binding: SessionBinding, registry: JobRegistry): List<CodingTool> =
    listOf(jobTool(binding, registry))

private fun jobTool(binding: SessionBinding, registry: JobRegistry): CodingTool = CodingTool(
    name = "job",
    description = "Inspect, list or cancel background shell jobs started via bash(run_in_background=true) in the current conversation. action=output returns incremental output plus status and log path; action=list lists this conversation's jobs; action=kill cancels a running job.",
    parameters = jobParameters,
    label = "job",
    promptSnippet = "Read, list, or stop background shell jobs",
    promptGuidelines = JOB_TOOL_GUIDELINES,
    execute = { _, args, signal, _ ->
        signal?.throwIfAborted()
        jobToolResult {
            when (val action = args.requiredJobString("action").lowercase()) {
                "start" -> textResult(
                    "job(action=start) has been merged into bash. Call bash with run_in_background=true (and optional label/workdir) to start a background shell job.",
                    isError = true,
                )
                "output" -> jobOutput(binding, registry, args, signal)
                "list" -> jobList(binding, registry, args)
                "kill" -> jobKill(binding, registry, args)
                else -> textResult("action must be output, list or kill.", isError = true)
            }
        }
    },
)

private suspend fun jobOutput(
    binding: SessionBinding,
    registry: JobRegistry,
    args: JsonObject,
    signal: io.github.sadami3066.sora.sdk.ai.RunSignal?,
): AgentToolResult {
    validateActionArgs(
        label = "job(action=output)",
        args = args,
        parameters = jobParameters,
        allowedFields = setOf("action", "jobId", "wait", "waitForExit", "timeoutMs"),
        requiredFields = setOf("jobId"),
    )
    val session = activeJobSession(binding)
    val jobId = args.requiredJobString("jobId")
    requireJobOwner(registry, session.sessionId, jobId)
    val wait = args.jobBoolOrNull("wait") ?: false
    val waitForExit = args.jobBoolOrNull("waitForExit") ?: false
    require(wait || (!args.hasNonNull("timeoutMs") && !waitForExit)) {
        "timeoutMs and waitForExit require wait=true"
    }
    val timeout = args.jobLongOrNull("timeoutMs")
    val read = when {
        !wait -> registry.readIncremental(jobId)
        timeout == null -> registry.awaitRead(jobId, wait = true, waitForExit = waitForExit, signal = signal)
        else -> registry.awaitRead(jobId, wait = true, timeoutMs = timeout, waitForExit = waitForExit, signal = signal)
    }
    val status = "[status: ${jobStatusText(read.status, read.exitCode)}]"
    val trimmed = read.output.trimEnd('\n')
    val tail = truncateTail(trimmed)
    val prefixes = buildList {
        if (read.dropped) add("[older output was dropped from the in-memory buffer]")
        if (tail.truncated) {
            val lines = if (tail.text.isEmpty()) 0 else tail.text.lineSequence().count()
            val bytes = tail.text.encodeToByteArray().size
            add("[output truncated to the last $lines lines (${formatSize(bytes)})]")
        }
        read.logPath?.let { add("[full log: $it]") }
    }
    val prefix = if (prefixes.isEmpty()) "" else prefixes.joinToString("\n") + "\n"
    val text = prefix + if (tail.text.isEmpty()) status else tail.text + "\n" + status
    return textResult(text, isError = read.status == JobStatus.FAILED)
}

private fun jobList(binding: SessionBinding, registry: JobRegistry, args: JsonObject): AgentToolResult {
    validateActionArgs("job(action=list)", args = args, parameters = jobParameters, allowedFields = setOf("action"))
    val session = activeJobSession(binding)
    val lines = registry.jobs.value
        .filter { it.sessionId == session.sessionId }
        .map { snap ->
            val logSuffix = snap.logPath?.let { " [log: $it]" }.orEmpty()
            "${snap.id} ${snap.status.name.lowercase()} — ${snap.label}$logSuffix"
        }
    return textResult(if (lines.isEmpty()) "no background jobs" else lines.joinToString("\n"))
}

private suspend fun jobKill(binding: SessionBinding, registry: JobRegistry, args: JsonObject): AgentToolResult {
    validateActionArgs(
        label = "job(action=kill)",
        args = args,
        parameters = jobParameters,
        allowedFields = setOf("action", "jobId", "reason"),
        requiredFields = setOf("jobId"),
    )
    val session = activeJobSession(binding)
    val jobId = args.requiredJobString("jobId")
    requireJobOwner(registry, session.sessionId, jobId)
    val reason = args.jobStringOrNull("reason")
    val requested = registry.kill(jobId, reason)
    return textResult(if (requested) "Cancellation requested." else "The job has already finished.")
}

private fun requireJobOwner(registry: JobRegistry, sessionId: String, jobId: String) {
    require(registry.jobs.value.any { it.id == jobId && it.sessionId == sessionId }) { "Job not found in this conversation: $jobId" }
}

private fun activeJobSession(binding: SessionBinding): BoundSession =
    binding.current() ?: throw IllegalStateException("No session is bound")

private suspend fun jobToolResult(block: suspend () -> AgentToolResult): AgentToolResult =
    try {
        block()
    } catch (error: RequestAbortedException) {
        throw error
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        textResult(error.message ?: "background job operation failed", isError = true)
    }

private fun JsonObject.hasNonNull(name: String): Boolean {
    val value = this[name] ?: return false
    return value !is kotlinx.serialization.json.JsonNull
}

private fun JsonObject.jobStringOrNull(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.requiredJobString(name: String): String =
    jobStringOrNull(name) ?: throw IllegalArgumentException("Missing required argument: $name")

private fun JsonObject.jobBoolOrNull(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

private fun JsonObject.jobLongOrNull(name: String): Long? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong()
