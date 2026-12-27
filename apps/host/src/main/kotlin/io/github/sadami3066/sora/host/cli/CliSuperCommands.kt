package io.github.sadami3066.sora.host.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.multiple
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.file
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.long
import io.github.sadami3066.sora.host.server.AgentDocDto
import io.github.sadami3066.sora.host.server.BotInspectDto
import io.github.sadami3066.sora.host.server.CompactResponse
import io.github.sadami3066.sora.host.server.DispatchedCardDto
import io.github.sadami3066.sora.host.server.HealthResponse
import io.github.sadami3066.sora.host.server.ProviderDto
import io.github.sadami3066.sora.host.server.SetModelRequest
import io.github.sadami3066.sora.host.server.SuperHostResponseDto
import io.github.sadami3066.sora.host.server.SuperSettingsDto
import io.github.sadami3066.sora.host.server.SuperStateResponse
import io.github.sadami3066.sora.host.server.SuperTeamBotDto
import io.github.sadami3066.sora.host.server.SwitchSuperHostRequest
import io.github.sadami3066.sora.host.server.SwitchSuperHostResponse
import io.github.sadami3066.sora.host.server.UpdateSuperSettingsRequest
import java.io.File
import kotlinx.serialization.builtins.ListSerializer

internal class SuperCommand : CliktCommand(name = "super") {
    override fun help(context: Context): String = "Control Sora Super coordinator, host failover, team, and dispatched bots."

    init {
        subcommands(
            SuperStatusCommand(),
            SuperHostCommand(),
            SuperModelsCommand(),
            SuperSetModelCommand(),
            SuperTeamCommand(),
            SuperSendCommand(),
            SuperAbortCommand(),
            SuperCompactCommand(),
            SuperResetCommand(),
            SuperInspectCommand(),
            SuperStopBotCommand(),
            SuperSettingsCommand(),
            SuperInstructionsCommand(),
            SuperCardCommand(),
        )
    }

    override fun run() = Unit
}

private class SuperStatusCommand : SoraSubcommand("status") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val st = client.getSuperState()
        if (isJson) {
            CliJson.print(out(), SuperStateResponse.serializer(), st)
        } else {
            out().println("Super · mode=${st.hostStatus?.mode ?: "local"} · busy=${st.busy} · ready=${st.ready}")
            out().println("  model: ${st.providerId}/${st.modelId} (thinking=${st.thinkingLevel})")
            out().println("  activeDispatches: ${st.activeDispatches.size} · pendingBotQuestions: ${st.pendingBotQuestions.size}")
            st.pendingQuestion?.let { out().println("  pendingSuperQuestion: ${it.requestId}") }
            st.error?.let { out().println("  error: $it") }
        }
        CliExitCodes.OK
    }
}

private class SuperHostCommand : SoraSubcommand("host") {
    override val invokeWithoutSubcommand: Boolean = true
    override fun help(context: Context): String = "Inspect or switch the active Super host device."

    init {
        subcommands(
            SuperHostStatusCommand(),
            SuperHostSwitchCommand(),
            SuperHostRetryCommand(),
            SuperHostForceTakeoverCommand(),
        )
    }

    override fun run() {
        if (currentContext.invokedSubcommand != null) return
        runApi(needsRelay = true) { client, _ -> printSuperHost(client, isJson, out()) }
    }
}

private class SuperHostStatusCommand : SoraSubcommand("status") {
    override fun run() = runApi(needsRelay = true) { client, _ -> printSuperHost(client, isJson, out()) }
}

private fun printSuperHost(client: io.github.sadami3066.sora.host.server.DaemonApiClient, isJson: Boolean, out: java.io.PrintStream): Int {
    val res = client.getSuperHost()
    if (isJson) {
        CliJson.print(out, SuperHostResponseDto.serializer(), res)
    } else {
        out.println("mode=${res.status.mode} · host=${res.status.hostDeviceId ?: "self"} (${res.status.hostDeviceName}) · online=${res.status.hostOnline}")
        res.candidates.forEach { c ->
            val mark = if (c.isCurrentHost) "*" else " "
            out.println("  $mark ${c.deviceId} · ${c.name} (${c.platform}, online=${c.online}, self=${c.isSelf})")
        }
    }
    return CliExitCodes.OK
}

private class SuperHostSwitchCommand : SoraSubcommand("switch") {
    private val targetDeviceId by argument("deviceId", help = "Target host device ID")
    private val abortIfBusy by option("--abort-if-busy", help = "Abort active run if busy").flag(default = false)

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.switchSuperHost(SwitchSuperHostRequest(targetDeviceId, abortIfBusy))
        if (isJson) {
            CliJson.print(out(), SwitchSuperHostResponse.serializer(), res)
        } else if (res.ok) {
            out().println("Switched Super host to ${res.hostDeviceId ?: targetDeviceId}.")
        } else {
            err().println("Switch failed: ${res.error ?: res.code ?: "busy"}")
        }
        if (res.ok) CliExitCodes.OK else CliExitCodes.UNAVAILABLE_OR_CONFLICT
    }
}

private class SuperHostRetryCommand : SoraSubcommand("retry") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.retrySuperHost()
        if (isJson) CliJson.print(out(), SuperHostResponseDto.serializer(), res)
        else out().println("Retried Super host connection (mode=${res.status.mode}).")
        CliExitCodes.OK
    }
}

private class SuperHostForceTakeoverCommand : SoraSubcommand("force-takeover") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.forceTakeoverSuperHost()
        if (isJson) CliJson.print(out(), SuperHostResponseDto.serializer(), res)
        else out().println("Forced Super host takeover (mode=${res.status.mode}).")
        CliExitCodes.OK
    }
}

private class SuperModelsCommand : SoraSubcommand("models") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val list = client.listSuperModels()
        if (isJson) {
            CliJson.print(out(), ListSerializer(ProviderDto.serializer()), list)
        } else {
            list.forEach { p ->
                out().println("${p.id} (${p.name}) · ${p.models.size} models")
                p.models.forEach { m -> out().println("  - ${p.id}/${m.id}") }
            }
        }
        CliExitCodes.OK
    }
}

private class SuperSetModelCommand : SoraSubcommand("set-model") {
    private val modelSpec by argument("model", help = "provider/model")
    private val thinkingRaw by option("--thinking", help = "Thinking level")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val parsed = HeadlessRunner.parseModelSpec(modelSpec)
            ?: failUsage("Invalid model '$modelSpec'. Expected provider/model.")
        val current = client.getSuperState()
        val thinking = thinkingRaw?.let { parseThinkingOrFail(it).name } ?: current.thinkingLevel
        val res = client.setSuperModel(SetModelRequest(parsed.providerId, parsed.modelId, thinking))
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Set Super model to ${parsed.providerId}/${parsed.modelId} (thinking=$thinking).")
        CliExitCodes.OK
    }
}

private class SuperTeamCommand : SoraSubcommand("team") {
    override val invokeWithoutSubcommand: Boolean = true
    override fun help(context: Context): String = "List or toggle Bots participating in Sora's team."

    init {
        subcommands(SuperTeamListCommand(), SuperTeamEnableCommand(), SuperTeamDisableCommand())
    }

    override fun run() {
        if (currentContext.invokedSubcommand != null) return
        runApi(needsRelay = true) { client, _ -> printSuperTeam(client, isJson, out()) }
    }
}

private class SuperTeamListCommand : SoraSubcommand("list") {
    override fun run() = runApi(needsRelay = true) { client, _ -> printSuperTeam(client, isJson, out()) }
}

private fun printSuperTeam(client: io.github.sadami3066.sora.host.server.DaemonApiClient, isJson: Boolean, out: java.io.PrintStream): Int {
    val team = client.getSuperTeam()
    if (isJson) {
        CliJson.print(out, ListSerializer(SuperTeamBotDto.serializer()), team)
    } else {
        team.forEach { b ->
            out.println("${b.ref} · ${b.name} (${b.deviceName.ifBlank { "local" }}, enabled=${b.enabledInSuper}, online=${b.online}, busy=${b.busy})")
        }
    }
    return CliExitCodes.OK
}

private class SuperTeamEnableCommand : SoraSubcommand("enable") {
    private val botRef by argument("botRef", help = "Bot ref")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val team = client.setSuperTeam(botRef, true)
        if (isJson) CliJson.print(out(), ListSerializer(SuperTeamBotDto.serializer()), team)
        else out().println("Enabled $botRef in Super team.")
        CliExitCodes.OK
    }
}

private class SuperTeamDisableCommand : SoraSubcommand("disable") {
    private val botRef by argument("botRef", help = "Bot ref")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val team = client.setSuperTeam(botRef, false)
        if (isJson) CliJson.print(out(), ListSerializer(SuperTeamBotDto.serializer()), team)
        else out().println("Disabled $botRef in Super team.")
        CliExitCodes.OK
    }
}

private class SuperSendCommand : SoraSubcommand("send") {
    private val modelSpec by option("--model", help = "Override Super model provider/model")
    private val thinkingRaw by option("--thinking", help = "Thinking level")
    private val attachments by option("--attach", help = "Attach local file (repeatable)").file(mustExist = true, canBeDir = false).multiple()
    private val images by option("--image", help = "Attach local image (repeatable)").file(mustExist = true, canBeDir = false).multiple()
    private val steer by option("--steer", help = "Steer active Super turn").flag(default = false)
    private val async by option("--async", help = "Return immediately").flag(default = false)
    private val timeoutSec by option("--timeout", help = "Timeout in seconds").int().default(0)
    private val onQuestionRaw by option("--on-question", help = "fail|dismiss|wait").default("fail")
    private val showThinking by option("--show-thinking", help = "Print reasoning tokens to stderr in text mode").flag(default = false)
    private val promptParts by argument("prompt", help = "Prompt text").multiple()

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val onQuestion = QuestionPolicy.parse(onQuestionRaw)
            ?: failUsage("Invalid --on-question '$onQuestionRaw'. Expected fail, dismiss, or wait.")
        val thinking = thinkingRaw?.let { parseThinkingOrFail(it) }
        val expanded = CliAttachments.expandPromptTokens(promptParts, File(".").absoluteFile, images, attachments)
        val stdinText = CliStdin.readPipedText(hasArgs = expanded.text.isNotEmpty())
        val prompt = listOf(expanded.text, stdinText).filter { it.isNotEmpty() }.joinToString("\n\n")
        DaemonTurnRunner.runSuperTurn(
            client = client,
            prompt = prompt,
            options = TurnRunOptions(
                outputMode = if (isJson) CliOutputMode.JSON else CliOutputMode.TEXT,
                modelSpec = modelSpec,
                thinking = thinking,
                attachments = expanded.attachments,
                images = expanded.images,
                steer = steer,
                async = async,
                timeoutSeconds = timeoutSec,
                onQuestion = onQuestion,
                showThinking = showThinking,
            ),
            out = out(),
            err = err(),
        )
    }
}

private class SuperAbortCommand : SoraSubcommand("abort") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.abortSuper()
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Aborted Super turn.")
        CliExitCodes.OK
    }
}

private class SuperCompactCommand : SoraSubcommand("compact") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.compactSuper()
        if (isJson) CliJson.print(out(), CompactResponse.serializer(), res) else out().println("Compacted Super thread: ${res.status}")
        if (res.ok) CliExitCodes.OK else CliExitCodes.RUNTIME_ERROR
    }
}

private class SuperResetCommand : SoraSubcommand("reset") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.resetSuper()
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Reset Super thread.")
        CliExitCodes.OK
    }
}

private class SuperInspectCommand : SoraSubcommand("inspect") {
    private val botRef by argument("botRef", help = "Dispatched bot ref")
    private val tail by option("--tail", help = "Recent message count").int().default(20)

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.inspectSuperBot(botRef, tail)
        if (isJson) {
            CliJson.print(out(), BotInspectDto.serializer(), res)
        } else {
            out().println("${res.botRef} · ${res.botName} (busy=${res.busy})")
            res.messages.forEach { m -> out().println("[${m.role}] ${m.text.replace('\n', ' ').take(160)}") }
        }
        CliExitCodes.OK
    }
}

private class SuperStopBotCommand : SoraSubcommand("stop-bot") {
    private val botRef by argument("botRef", help = "Dispatched bot ref")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.stopSuperBot(botRef)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Stopped dispatched bot $botRef.")
        CliExitCodes.OK
    }
}

private class SuperSettingsCommand : SoraSubcommand("settings") {
    override val invokeWithoutSubcommand: Boolean = true
    override fun help(context: Context): String = "Get or update Super orchestration settings."

    init {
        subcommands(SuperSettingsGetCommand(), SuperSettingsSetCommand())
    }

    override fun run() {
        if (currentContext.invokedSubcommand != null) return
        runApi(needsRelay = true) { client, _ -> printSuperSettings(client, isJson, out()) }
    }
}

private class SuperSettingsGetCommand : SoraSubcommand("get") {
    override fun run() = runApi(needsRelay = true) { client, _ -> printSuperSettings(client, isJson, out()) }
}

private fun printSuperSettings(client: io.github.sadami3066.sora.host.server.DaemonApiClient, isJson: Boolean, out: java.io.PrintStream): Int {
    val s = client.getSuperSettings()
    if (isJson) {
        CliJson.print(out, SuperSettingsDto.serializer(), s)
    } else {
        out.println("stallTimeoutMinutes=${s.stallTimeoutMinutes}")
        out.println("questionTimeoutMinutes=${s.questionTimeoutMinutes}")
        out.println("coalesceWindowMs=${s.coalesceWindowMs}")
        out.println("receiptMaxChars=${s.receiptMaxChars}")
    }
    return CliExitCodes.OK
}

private class SuperSettingsSetCommand : SoraSubcommand("set") {
    private val stallTimeoutMinutes by option("--stall-timeout-minutes", help = "0-60").int()
    private val questionTimeoutMinutes by option("--question-timeout-minutes", help = "0-180").int()
    private val coalesceWindowMs by option("--coalesce-window-ms", help = "0-10000").long()
    private val receiptMaxChars by option("--receipt-max-chars", help = "500-10000").int()

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val updated = client.updateSuperSettings(
            UpdateSuperSettingsRequest(
                stallTimeoutMinutes = stallTimeoutMinutes,
                questionTimeoutMinutes = questionTimeoutMinutes,
                coalesceWindowMs = coalesceWindowMs,
                receiptMaxChars = receiptMaxChars,
            ),
        )
        if (isJson) CliJson.print(out(), SuperSettingsDto.serializer(), updated)
        else out().println("Updated Super settings.")
        CliExitCodes.OK
    }
}

private class SuperInstructionsCommand : CliktCommand(name = "instructions") {
    override fun help(context: Context): String = "Read, update, or remove Super's AGENTS.md."

    init {
        subcommands(SuperInstructionsGetCommand(), SuperInstructionsSetCommand(), SuperInstructionsRmCommand())
    }

    override fun run() = Unit
}

private class SuperInstructionsGetCommand : SoraSubcommand("get") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val doc = client.getSuperAgentsDoc()
        if (isJson) CliJson.print(out(), AgentDocDto.serializer(), doc)
        else if (!doc.exists) out().println("(no Super AGENTS.md configured)")
        else {
            out().print(doc.content)
            if (!doc.content.endsWith("\n")) out().println()
        }
        CliExitCodes.OK
    }
}

private class SuperInstructionsSetCommand : SoraSubcommand("set") {
    private val fileOpt by option("--file", help = "Read instructions from file").file(mustExist = true, canBeDir = false)
    private val textOpt by option("--text", help = "Instructions text")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val content = when {
            fileOpt != null -> fileOpt!!.readText(Charsets.UTF_8)
            textOpt != null -> textOpt!!
            CliStdin.hasPipedInput(hasArgs = false) -> System.`in`.bufferedReader(Charsets.UTF_8).readText()
            else -> failUsage("Provide --file, --text, or pipe instructions via stdin.")
        }
        val saved = client.saveSuperAgentsDoc(content)
        if (isJson) CliJson.print(out(), AgentDocDto.serializer(), saved)
        else out().println("Saved Super ${saved.fileName} (${saved.content.length} chars).")
        CliExitCodes.OK
    }
}

private class SuperInstructionsRmCommand : SoraSubcommand("rm") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.deleteSuperAgentsDoc()
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Removed Super AGENTS.md.")
        CliExitCodes.OK
    }
}

private class SuperCardCommand : SoraSubcommand("card") {
    private val cardId by argument("cardId", help = "Dispatched card ID")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val card = client.getSuperCard(cardId)
        if (isJson) {
            CliJson.print(out(), DispatchedCardDto.serializer(), card)
        } else {
            out().println("${card.cardId} · ${card.toolName} (${card.botRef})")
            card.title?.let { out().println("  title: $it") }
            if (card.outputText.isNotBlank()) out().println(card.outputText)
        }
        CliExitCodes.OK
    }
}
