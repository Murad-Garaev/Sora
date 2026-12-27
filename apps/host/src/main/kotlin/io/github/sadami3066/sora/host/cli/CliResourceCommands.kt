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
import io.github.sadami3066.sora.host.core.InboxItem
import io.github.sadami3066.sora.host.market.MarketCatalogResponse
import io.github.sadami3066.sora.host.market.MarketInstallResponse
import io.github.sadami3066.sora.host.server.HealthResponse
import io.github.sadami3066.sora.host.server.InstalledSkillDto
import io.github.sadami3066.sora.host.server.SaveTimerRequest
import io.github.sadami3066.sora.host.server.SkillContentResponse
import io.github.sadami3066.sora.host.server.TimerDto
import java.util.Base64
import kotlinx.serialization.builtins.ListSerializer

internal class SkillCommand : CliktCommand(name = "skill") {
    override fun help(context: Context): String = "List, inspect, install, toggle, or remove skills."

    init {
        subcommands(
            SkillListCommand(),
            SkillShowCommand(),
            SkillInstallCommand(),
            SkillToggleCommand(),
            SkillRmCommand(),
        )
    }

    override fun run() = Unit
}

private class SkillListCommand : SoraSubcommand("list") {
    override fun run() = runApi { client, _ ->
        val items = client.listSkills()
        if (isJson) CliJson.print(out(), ListSerializer(InstalledSkillDto.serializer()), items)
        else if (items.isEmpty()) out().println("No skills installed.")
        else items.forEach { s -> out().println("${s.id} · ${s.name} [enabled=${s.enabled}, source=${s.source}]") }
        CliExitCodes.OK
    }
}

private class SkillShowCommand : SoraSubcommand("show") {
    private val id by argument("id", help = "Skill ID")

    override fun run() = runApi { client, _ ->
        val res = client.getSkillContent(id)
        if (isJson) CliJson.print(out(), SkillContentResponse.serializer(), res)
        else {
            out().print(res.content)
            if (res.content.isNotEmpty() && !res.content.endsWith("\n")) out().println()
        }
        CliExitCodes.OK
    }
}

private class SkillInstallCommand : SoraSubcommand("install") {
    private val zipFile by argument("zip", help = "Path to skill .zip archive").file(mustExist = true, canBeDir = false)

    override fun run() = runApi { client, _ ->
        val b64 = Base64.getEncoder().encodeToString(zipFile.readBytes())
        val installed = client.installSkillZip(zipFile.name, b64)
        if (isJson) CliJson.print(out(), InstalledSkillDto.serializer(), installed)
        else out().println("Installed skill '${installed.name}' (${installed.id}).")
        CliExitCodes.OK
    }
}

private class SkillToggleCommand : SoraSubcommand("toggle") {
    private val name by argument("name", help = "Skill name")
    private val enabledRaw by argument("enabled", help = "true or false")

    override fun run() = runApi { client, _ ->
        val enabled = parseBoolOrFail("enabled", enabledRaw)
        val res = client.toggleSkill(name, enabled)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Skill '$name' enabled=$enabled.")
        CliExitCodes.OK
    }
}

private class SkillRmCommand : SoraSubcommand("rm") {
    private val id by argument("id", help = "Skill ID")

    override fun run() = runApi { client, _ ->
        val res = client.deleteSkill(id)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Removed skill '$id'.")
        CliExitCodes.OK
    }
}

internal class TimerCommand : CliktCommand(name = "timer") {
    override fun help(context: Context): String = "Manage federated scheduled timers across devices."

    init {
        subcommands(
            TimerListCommand(),
            TimerAddCommand(),
            TimerToggleCommand(),
            TimerRunNowCommand(),
            TimerRmCommand(),
        )
    }

    override fun run() = Unit
}

private class TimerListCommand : SoraSubcommand("list") {
    private val scope by option("--scope", help = "Optional scope: super or pi")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val list = client.listTimers(scope)
        if (isJson) CliJson.print(out(), ListSerializer(TimerDto.serializer()), list)
        else if (list.isEmpty()) out().println("No timers configured.")
        else list.forEach { t ->
            out().println("${t.id} · ${t.name} [${t.triggerType}, enabled=${t.enabled}, target=${t.targetBotRef ?: t.targetBotId}]")
        }
        CliExitCodes.OK
    }
}

private class TimerAddCommand : SoraSubcommand("add") {
    private val name by argument("name", help = "Timer name")
    private val prompt by option("--prompt", help = "Prompt to execute")
    private val triggerType by option("--type", help = "once|daily|weekly|cron").default("daily")
    private val date by option("--date", help = "YYYY-MM-DD (for once)")
    private val time by option("--time", help = "HH:mm (for once/daily/weekly)")
    private val days by option("--day", help = "ISO day number 1-7 (repeatable, for weekly)").multiple()
    private val cron by option("--cron", help = "Cron expression (for cron)")
    private val target by option("--target", help = "Target bot ID, group:<id>, or super:router")
    private val deviceId by option("--device", help = "Target device ID")
    private val disabled by option("--disabled", help = "Create disabled").flag(default = false)

    override fun run() = runApi(
        needsRelay = !deviceId.isNullOrBlank() ||
            target?.startsWith("group:") == true ||
            target?.startsWith("super:") == true ||
            holder.selectorNeedsRelay(target),
    ) { client, _ ->
        val promptText = prompt?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--prompt is required.")
        val dayNums = days.map { it.toIntOrNull() ?: failUsage("Invalid --day '$it'. Expected 1-7.") }
        val created = client.createTimer(
            SaveTimerRequest(
                name = name,
                prompt = promptText,
                triggerType = triggerType,
                date = date,
                time = time,
                days = dayNums,
                cronExpression = cron,
                enabled = !disabled,
                targetBotId = target,
                deviceId = deviceId,
            ),
        )
        if (isJson) CliJson.print(out(), TimerDto.serializer(), created)
        else out().println("Created timer '${created.name}' (${created.id}).")
        CliExitCodes.OK
    }
}

private class TimerToggleCommand : SoraSubcommand("toggle") {
    private val id by argument("id", help = "Timer ID")
    private val enabledRaw by argument("enabled", help = "true or false")
    private val deviceId by option("--device", help = "Optional remote device ID")

    override fun run() = runApi(needsRelay = !deviceId.isNullOrBlank()) { client, _ ->
        val enabled = parseBoolOrFail("enabled", enabledRaw)
        val updated = client.toggleTimer(id, enabled, deviceId)
        if (isJson) CliJson.print(out(), TimerDto.serializer(), updated)
        else out().println("Timer '${updated.name}' enabled=${updated.enabled}.")
        CliExitCodes.OK
    }
}

private class TimerRunNowCommand : SoraSubcommand("run-now") {
    private val id by argument("id", help = "Timer ID")
    private val deviceId by option("--device", help = "Optional remote device ID")

    override fun run() = runApi(needsRelay = !deviceId.isNullOrBlank()) { client, _ ->
        val res = client.runTimerNow(id, deviceId)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Triggered timer $id.")
        CliExitCodes.OK
    }
}

private class TimerRmCommand : SoraSubcommand("rm") {
    private val id by argument("id", help = "Timer ID")
    private val deviceId by option("--device", help = "Optional remote device ID")

    override fun run() = runApi(needsRelay = !deviceId.isNullOrBlank()) { client, _ ->
        val res = client.deleteTimer(id, deviceId)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Deleted timer $id.")
        CliExitCodes.OK
    }
}

internal class MarketCommand : CliktCommand(name = "market") {
    override fun help(context: Context): String = "Browse and install skills or MCP connectors from the market catalog."

    init {
        subcommands(MarketListCommand(), MarketInstallCommand())
    }

    override fun run() = Unit
}

private class MarketListCommand : SoraSubcommand("list") {
    private val type by option("--type", help = "Optional filter: skill or mcp")
    private val refresh by option("--refresh", help = "Force refresh catalog").flag(default = false)

    override fun run() = runApi { client, _ ->
        val catalog = client.listMarketEntries(type, refresh)
        if (isJson) CliJson.print(out(), MarketCatalogResponse.serializer(), catalog)
        else catalog.entries.forEach { e ->
            val label = e.name["en"] ?: e.name.values.firstOrNull() ?: e.id
            out().println("${e.id} (${e.type}) · $label [${e.installState}]")
        }
        CliExitCodes.OK
    }
}

private class MarketInstallCommand : SoraSubcommand("install") {
    private val entryId by argument("entryId", help = "Market entry ID")
    private val apiKey by option("--api-key", help = "Optional API key for MCP connectors requiring auth")

    override fun run() = runApi { client, _ ->
        val res = client.installMarketEntry(entryId, apiKey)
        if (isJson) CliJson.print(out(), MarketInstallResponse.serializer(), res)
        else out().println("Installed ${res.installedName} (${res.type}).")
        CliExitCodes.OK
    }
}

internal class InboxCommand : CliktCommand(name = "inbox") {
    override fun help(context: Context): String = "Review and manage unattended task notifications in the inbox."

    init {
        subcommands(
            InboxListCommand(),
            InboxMarkCommand(),
            InboxClearCommand(),
            InboxRmCommand(),
        )
    }

    override fun run() = Unit
}

private class InboxListCommand : SoraSubcommand("list") {
    override fun run() = runApi { client, _ ->
        val items = client.listInbox()
        if (isJson) CliJson.print(out(), ListSerializer(InboxItem.serializer()), items)
        else if (items.isEmpty()) out().println("Inbox is empty.")
        else items.forEach { i -> out().println("${i.id} [${i.status} · ${i.source}] ${i.title}: ${i.summary}") }
        CliExitCodes.OK
    }
}

private class InboxMarkCommand : SoraSubcommand("mark") {
    private val id by argument("id", help = "Inbox item ID")
    private val status by argument("status", help = "unread|approved|dismissed")

    override fun run() = runApi { client, _ ->
        val updated = client.updateInboxStatus(id, status)
        if (isJson) CliJson.print(out(), InboxItem.serializer(), updated)
        else out().println("Marked ${updated.id} as ${updated.status}.")
        CliExitCodes.OK
    }
}

private class InboxClearCommand : SoraSubcommand("clear") {
    override fun run() = runApi { client, _ ->
        val remaining = client.clearSettledInbox()
        if (isJson) CliJson.print(out(), ListSerializer(InboxItem.serializer()), remaining)
        else out().println("Cleared settled inbox items (${remaining.size} remaining).")
        CliExitCodes.OK
    }
}

private class InboxRmCommand : SoraSubcommand("rm") {
    private val id by argument("id", help = "Inbox item ID")

    override fun run() = runApi { client, _ ->
        val res = client.deleteInboxItem(id)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Removed inbox item $id.")
        CliExitCodes.OK
    }
}
