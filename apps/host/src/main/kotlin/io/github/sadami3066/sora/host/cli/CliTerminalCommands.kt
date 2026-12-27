package io.github.sadami3066.sora.host.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.multiple
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.int
import io.github.sadami3066.sora.host.server.CreateTerminalRequest
import io.github.sadami3066.sora.host.server.HealthResponse
import io.github.sadami3066.sora.host.server.TerminalInfoDto
import java.util.UUID
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class TermCommand : CliktCommand(name = "term") {
    override fun help(context: Context): String = "Manage local and remote PTY terminal sessions."

    init {
        subcommands(
            TermListCommand(),
            TermOpenCommand(),
            TermSendCommand(),
            TermReadCommand(),
            TermCloseCommand(),
        )
    }

    override fun run() = Unit
}

private class TermListCommand : SoraSubcommand("list") {
    private val botSelector by option("--bot", help = "Filter by Bot ID or name (supports remote bots)")
    private val cwd by option("--cwd", help = "Filter by working directory")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(botSelector)) { client, _ ->
        val resolvedBotId = botSelector?.let { resolveBotSelector(client, it).id }
        val list = client.listTerminals(botId = resolvedBotId, cwd = cwd)
        if (isJson) {
            CliJson.print(out(), ListSerializer(TerminalInfoDto.serializer()), list)
        } else if (list.isEmpty()) {
            out().println("No terminals found.")
        } else {
            list.forEach { t ->
                out().println("${t.id} · alive=${t.alive} · remote=${t.isRemote} · cwd=${t.cwd} · shell=${t.shell}")
            }
        }
        CliExitCodes.OK
    }
}

private class TermOpenCommand : SoraSubcommand("open") {
    private val botSelector by option("--bot", help = "Bot ID or name")
    private val cwd by option("--cwd", help = "Working directory")
    private val fresh by option("--fresh", help = "Always spawn a new PTY").flag(default = false)
    private val cols by option("--cols", help = "Terminal columns").int()
    private val rows by option("--rows", help = "Terminal rows").int()

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(botSelector)) { client, _ ->
        val resolvedBotId = botSelector?.let { resolveBotSelector(client, it).id }
        val opened = client.openTerminal(
            CreateTerminalRequest(botId = resolvedBotId, cwd = cwd, fresh = fresh, cols = cols, rows = rows),
        )
        if (isJson) {
            CliJson.print(out(), TerminalInfoDto.serializer(), opened)
        } else {
            out().println("${opened.id} · cwd=${opened.cwd} · shell=${opened.shell} · remote=${opened.isRemote}")
        }
        CliExitCodes.OK
    }
}

private class TermSendCommand : SoraSubcommand("send") {
    private val termId by argument("termId", help = "Terminal ID (local or rt:<deviceId>:<id>)")
    private val noNewline by option("--no-newline", help = "Do not append newline").flag(default = false)
    private val parts by argument("input", help = "Input text").multiple(required = true)

    override fun run() = runApi(needsRelay = termId.startsWith("rt:")) { client, _ ->
        val raw = parts.joinToString(" ")
        val data = if (noNewline) raw else "$raw\n"
        val res = client.sendTerminalInput(termId, data)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Sent input to $termId.")
        CliExitCodes.OK
    }
}

private class TermReadCommand : SoraSubcommand("read") {
    private val termId by argument("termId", help = "Terminal ID")
    private val follow by option("--follow", "-f", help = "Keep streaming until exit or timeout").flag(default = false)
    private val timeoutSec by option("--timeout", help = "Seconds to read (default 2s if not following, 0=unlimited)").int()

    override fun run() = runApi(needsRelay = termId.startsWith("rt:")) { client, _ ->
        val effectiveTimeout = timeoutSec ?: if (follow) 0 else 2
        val buf = StringBuilder()
        client.openTerminalStream(termId).use { stream ->
            val reader: suspend () -> Unit = {
                for (frame in stream.frames) {
                    if (frame.type == "exit") break
                    if (frame.data.isNotEmpty()) {
                        buf.append(frame.data)
                        if (!isJson && follow) {
                            out().print(frame.data)
                            out().flush()
                        }
                    }
                }
            }
            if (effectiveTimeout > 0) {
                withTimeoutOrNull(effectiveTimeout.toLong() * 1_000L) { reader() }
            } else {
                reader()
            }
        }
        if (isJson) {
            CliJson.printElement(out(), buildJsonObject {
                put("termId", termId)
                put("output", buf.toString())
            })
        } else if (!follow) {
            out().print(buf.toString())
            out().flush()
        }
        CliExitCodes.OK
    }
}

private class TermCloseCommand : SoraSubcommand("close") {
    private val termId by argument("termId", help = "Terminal ID")

    override fun run() = runApi(needsRelay = termId.startsWith("rt:")) { client, _ ->
        val res = client.closeTerminal(termId)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Closed terminal $termId.")
        CliExitCodes.OK
    }
}

internal class ExecCommand : SoraSubcommand("exec") {
    override fun help(context: Context): String = "Execute a shell command non-interactively in a local or remote Bot PTY."

    private val botSelector by option("--bot", help = "Target Bot ID or name (local or remote)")
    private val cwd by option("--cwd", help = "Optional working directory override")
    private val timeoutSec by option("--timeout", help = "Timeout in seconds").int().default(60)
    private val cmdParts by argument("command", help = "Command to execute").multiple(required = true)

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(botSelector)) { client, _ ->
        val command = cmdParts.joinToString(" ").trim()
        if (command.isEmpty()) failUsage("Command must not be empty.")
        val resolvedBotId = botSelector?.let { resolveBotSelector(client, it).id }
        val term = client.openTerminal(
            CreateTerminalRequest(botId = resolvedBotId, cwd = cwd, fresh = true, cols = 200, rows = 40),
        )
        val nonce = UUID.randomUUID().toString().replace("-", "").take(12)
        val startMarker = "__SORA_EXEC_START_${nonce}__"
        val startRegex = Regex("""(?m)^${Regex.escape(startMarker)}\r?\n""")
        val markerPrefix = "__SORA_EXEC_EXIT_${nonce}__:"
        val markerRegex = Regex("""__SORA_EXEC_EXIT_${nonce}__:(-?\d+)__""")
        val captured = StringBuilder()
        var exitCode: Int? = null
        try {
            client.openTerminalStream(term.id).use { stream ->
                val wrapped = wrapExecCommand(term.shell, command, startMarker, markerPrefix)
                client.sendTerminalInput(term.id, wrapped)
                val finished = withTimeoutOrNull(timeoutSec.toLong().coerceAtLeast(1L) * 1_000L) {
                    for (frame in stream.frames) {
                        if ((frame.type == "chunk" || frame.type == "data") && frame.data.isNotEmpty()) {
                            captured.append(frame.data)
                            val hit = markerRegex.find(captured)
                            if (hit != null) {
                                exitCode = hit.groupValues[1].toIntOrNull() ?: 1
                                break
                            }
                        } else if (frame.type == "exit") {
                            exitCode = frame.exitCode ?: 1
                            break
                        }
                    }
                    true
                }
                if (finished == null) {
                    CliJson.emitError(
                        err(),
                        isJson,
                        "Command timed out after ${timeoutSec}s",
                        code = "timeout",
                        exitCode = CliExitCodes.TIMEOUT,
                    )
                    return@runApi CliExitCodes.TIMEOUT
                }
            }
        } finally {
            runCatching { client.closeTerminal(term.id) }
        }

        val cleaned = cleanExecOutput(captured.toString(), startRegex, markerRegex, markerPrefix)
        val code = exitCode ?: CliExitCodes.RUNTIME_ERROR
        if (isJson) {
            CliJson.printElement(
                out(),
                buildJsonObject {
                    put("exitCode", code)
                    put("output", cleaned)
                    put("termId", term.id)
                    put("isRemote", term.isRemote)
                    term.deviceId?.let { put("deviceId", it) }
                },
            )
        } else if (cleaned.isNotEmpty()) {
            out().print(cleaned)
            if (!cleaned.endsWith("\n")) out().println()
            out().flush()
        }
        code
    }

    private fun cleanExecOutput(
        raw: String,
        startRegex: Regex,
        markerRegex: Regex,
        markerPrefix: String,
    ): String {
        val noAnsi = raw
            .replace("\r\n", "\n")
            .replace("\r", "")
            .replace(Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]"""), "")
            .replace(Regex("""\u001B\][^\u0007\u001B]*(\u0007|\u001B\\)"""), "")
        val endMatch = markerRegex.find(noAnsi)
        val beforeMarker = if (endMatch != null) noAnsi.substring(0, endMatch.range.first) else noAnsi
        val startMatch = startRegex.find(beforeMarker)
        if (startMatch != null) {
            return beforeMarker.substring(startMatch.range.last + 1).trimEnd('\n')
        }
        val lines = beforeMarker.lines().toMutableList()
        if (lines.isNotEmpty() && lines.first().contains(markerPrefix)) {
            lines.removeAt(0)
        }
        return lines.joinToString("\n").trimEnd('\n')
    }

    private fun wrapExecCommand(
        shell: String,
        command: String,
        startMarker: String,
        markerPrefix: String,
    ): String {
        val sh = shell.lowercase()
        return when {
            "powershell" in sh || sh.endsWith("pwsh") || sh.endsWith("pwsh.exe") ->
                "Write-Output '$startMarker'; & { $command }; \$__ec = if (\$null -ne \$LASTEXITCODE) { \$LASTEXITCODE } elseif (\$?) { 0 } else { 1 }; Write-Output ('${markerPrefix}' + \$__ec + '__')\n"
            sh.endsWith("cmd") || sh.endsWith("cmd.exe") ->
                "@echo off & echo $startMarker & ($command) & echo ${markerPrefix}%ERRORLEVEL%__\n"
            sh.endsWith("fish") || "/fish" in sh ->
                "stty -echo 2>/dev/null; or true; printf '\\n${startMarker}\\n'; begin; $command; end; printf '\\n${markerPrefix}%d__\\n' \$status\n"
            else ->
                "stty -echo 2>/dev/null || true; printf '\\n${startMarker}\\n'; ( $command ); printf '\\n${markerPrefix}%d__\\n' \$?\n"
        }
    }
}
