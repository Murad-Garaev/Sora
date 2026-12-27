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
import io.github.sadami3066.sora.host.server.CreateGroupRequest
import io.github.sadami3066.sora.host.server.GroupFeedPageDto
import io.github.sadami3066.sora.host.server.GroupReplyDto
import io.github.sadami3066.sora.host.server.GroupWorkingDirDto
import io.github.sadami3066.sora.host.server.HealthResponse
import io.github.sadami3066.sora.host.server.ProjectGroupDto
import io.github.sadami3066.sora.host.server.StopGroupRequest
import io.github.sadami3066.sora.host.server.UpdateGroupRequest
import java.io.File
import kotlinx.serialization.builtins.ListSerializer

internal class GroupCommand : CliktCommand(name = "group") {
    override fun help(context: Context): String = "Manage cross-device Groups, members, messages, and dispatch."

    init {
        subcommands(
            GroupListCommand(),
            GroupShowCommand(),
            GroupCreateCommand(),
            GroupUpdateCommand(),
            GroupDeleteCommand(),
            GroupInviteCommand(),
            GroupKickCommand(),
            GroupMessagesCommand(),
            GroupSendCommand(),
            GroupStopCommand(),
            GroupRetryCommand(),
        )
    }

    override fun run() = Unit
}

private class GroupListCommand : SoraSubcommand("list") {
    private val refresh by option("--refresh", help = "Refresh groups from Relay before listing").flag(default = false)

    override fun run() = runApi(needsRelay = refresh) { client, _ ->
        val groups = client.listGroups(refresh = refresh)
        if (isJson) {
            CliJson.print(out(), ListSerializer(ProjectGroupDto.serializer()), groups)
        } else if (groups.isEmpty()) {
            out().println("No groups found.")
        } else {
            groups.forEach { g ->
                out().println("${g.id} · ${g.name} (${g.memberBotRefs.size} members, super=${g.enabledInSuper})")
                g.workingDir?.let { out().println("  cwd: ${it.deviceId}:${it.path}") }
            }
        }
        CliExitCodes.OK
    }
}

private class GroupShowCommand : SoraSubcommand("show") {
    private val selector by argument("group", help = "Group ID or name")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val group = resolveGroupSelector(client, selector, refresh = false)
        if (isJson) {
            CliJson.print(out(), ProjectGroupDto.serializer(), group)
        } else {
            out().println("${group.id} · ${group.name} (super=${group.enabledInSuper})")
            if (group.projectBrief.isNotBlank()) out().println("  brief: ${group.projectBrief}")
            group.workingDir?.let { out().println("  cwd: ${it.deviceId}:${it.path}") }
            out().println("  members: ${group.memberBotRefs.joinToString(", ").ifEmpty { "(none)" }}")
        }
        CliExitCodes.OK
    }
}

private class GroupCreateCommand : SoraSubcommand("create") {
    private val name by argument("name", help = "Group display name")
    private val brief by option("--brief", help = "Project brief").default("")
    private val members by option("--member", help = "Member bot ref or ID (repeatable)").multiple()
    private val cwdDevice by option("--cwd-device", help = "Working directory device ID")
    private val cwdPath by option("--cwd", help = "Working directory path")
    private val superEnabledOpt by option("--super-enabled", help = "Enable in Super team (true|false)")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val wd = if (!cwdPath.isNullOrBlank()) {
            val dev = cwdDevice?.trim()?.takeIf { it.isNotEmpty() }
                ?: client.getRelayStatus().deviceId
                ?: "local"
            GroupWorkingDirDto(deviceId = dev, path = cwdPath!!.trim())
        } else {
            null
        }
        val created = client.createGroup(
            CreateGroupRequest(
                name = name,
                projectBrief = brief,
                workingDir = wd,
                memberBotRefs = members,
                enabledInSuper = superEnabledOpt?.let { parseBoolOrFail("--super-enabled", it) } ?: true,
            ),
        )
        if (isJson) CliJson.print(out(), ProjectGroupDto.serializer(), created)
        else out().println("Created group '${created.name}' (${created.id}).")
        CliExitCodes.OK
    }
}

private class GroupUpdateCommand : SoraSubcommand("update") {
    private val selector by argument("group", help = "Group ID or name")
    private val name by option("--name", help = "New group name")
    private val brief by option("--brief", help = "New project brief")
    private val cwdDevice by option("--cwd-device", help = "Working directory device ID")
    private val cwdPath by option("--cwd", help = "Working directory path")
    private val clearCwd by option("--clear-cwd", help = "Clear working directory").flag(default = false)
    private val superEnabledOpt by option("--super-enabled", help = "Enable in Super team (true|false)")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val group = resolveGroupSelector(client, selector)
        val wd = if (!cwdPath.isNullOrBlank()) {
            val dev = cwdDevice?.trim()?.takeIf { it.isNotEmpty() }
                ?: group.workingDir?.deviceId
                ?: client.getRelayStatus().deviceId
                ?: "local"
            GroupWorkingDirDto(deviceId = dev, path = cwdPath!!.trim())
        } else {
            null
        }
        val updated = client.updateGroup(
            group.id,
            UpdateGroupRequest(
                name = name,
                projectBrief = brief,
                workingDir = wd,
                clearWorkingDir = clearCwd,
                enabledInSuper = superEnabledOpt?.let { parseBoolOrFail("--super-enabled", it) },
            ),
        )
        if (isJson) CliJson.print(out(), ProjectGroupDto.serializer(), updated)
        else out().println("Updated group '${updated.name}' (${updated.id}).")
        CliExitCodes.OK
    }
}

private class GroupDeleteCommand : SoraSubcommand("delete") {
    private val selector by argument("group", help = "Group ID or name")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val group = resolveGroupSelector(client, selector)
        val res = client.deleteGroup(group.id)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Deleted group '${group.name}' (${group.id}).")
        CliExitCodes.OK
    }
}

private class GroupInviteCommand : SoraSubcommand("invite") {
    private val selector by argument("group", help = "Group ID or name")
    private val botRefs by argument("botRefs", help = "Bot refs or IDs to invite").multiple(required = true)

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val group = resolveGroupSelector(client, selector)
        val updated = client.inviteGroupMembers(group.id, botRefs)
        if (isJson) CliJson.print(out(), ProjectGroupDto.serializer(), updated)
        else out().println("Updated '${updated.name}' members (${updated.memberBotRefs.size}).")
        CliExitCodes.OK
    }
}

private class GroupKickCommand : SoraSubcommand("kick") {
    private val selector by argument("group", help = "Group ID or name")
    private val botRef by argument("botRef", help = "Bot ref to remove")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val group = resolveGroupSelector(client, selector)
        val updated = client.kickGroupMember(group.id, botRef)
        if (isJson) CliJson.print(out(), ProjectGroupDto.serializer(), updated)
        else out().println("Removed '$botRef' from '${updated.name}'.")
        CliExitCodes.OK
    }
}

private class GroupMessagesCommand : SoraSubcommand("messages") {
    private val selector by argument("group", help = "Group ID or name")
    private val limit by option("--limit", help = "Max messages").int().default(40)
    private val before by option("--before", help = "Pagination seq cursor").long()

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val group = resolveGroupSelector(client, selector)
        val page = client.listGroupMessages(group.id, limit = limit, before = before)
        if (isJson) {
            CliJson.print(out(), GroupFeedPageDto.serializer(), page)
        } else {
            page.messages.forEach { m ->
                out().println("[${m.id}] ${m.text.replace('\n', ' ').take(160)}")
                m.replies.forEach { r ->
                    out().println("  -> ${r.botName} (${r.status}): ${r.text.replace('\n', ' ').take(120)}")
                }
            }
        }
        CliExitCodes.OK
    }
}

private class GroupSendCommand : SoraSubcommand("send") {
    private val selector by argument("group", help = "Group ID or name")
    private val mentions by option("--mention", help = "Target bot ref/name (repeatable)").multiple()
    private val dispatchMode by option("--dispatch-mode", help = "broadcast or mention")
    private val attachments by option("--attach", help = "Attach local file (repeatable)").file(mustExist = true, canBeDir = false).multiple()
    private val images by option("--image", help = "Attach local image (repeatable)").file(mustExist = true, canBeDir = false).multiple()
    private val async by option("--async", help = "Return immediately after sending").flag(default = false)
    private val timeoutSec by option("--timeout", help = "Timeout in seconds (0 = wait)").int().default(0)
    private val onQuestionRaw by option("--on-question", help = "fail|dismiss|wait").default("fail")
    private val promptParts by argument("text", help = "Message text").multiple()

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val onQuestion = QuestionPolicy.parse(onQuestionRaw)
            ?: failUsage("Invalid --on-question '$onQuestionRaw'. Expected fail, dismiss, or wait.")
        val expanded = CliAttachments.expandPromptTokens(promptParts, File(".").absoluteFile, images, attachments)
        val stdinText = CliStdin.readPipedText(hasArgs = expanded.text.isNotEmpty())
        val prompt = listOf(expanded.text, stdinText).filter { it.isNotEmpty() }.joinToString("\n\n")
        val mode = if (isJson) CliOutputMode.JSON else CliOutputMode.TEXT
        DaemonTurnRunner.runGroupTurn(
            client = client,
            groupSelector = selector,
            prompt = prompt,
            mentions = mentions,
            dispatchMode = dispatchMode,
            options = TurnRunOptions(
                outputMode = mode,
                attachments = expanded.attachments,
                images = expanded.images,
                async = async,
                timeoutSeconds = timeoutSec,
                onQuestion = onQuestion,
            ),
            out = out(),
            err = err(),
        )
    }
}

private class GroupStopCommand : SoraSubcommand("stop") {
    private val selector by argument("group", help = "Group ID or name")
    private val botRef by option("--bot", help = "Optional specific bot ref")
    private val messageId by option("--message", help = "Optional specific message ID")
    private val cancelQueued by option("--cancel-queued", help = "Also cancel queued replies").flag(default = false)

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val group = resolveGroupSelector(client, selector)
        val res = client.stopGroup(
            group.id,
            StopGroupRequest(botRef = botRef, messageId = messageId, cancelQueued = cancelQueued),
        )
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Stopped group '${group.name}'.")
        CliExitCodes.OK
    }
}

private class GroupRetryCommand : SoraSubcommand("retry") {
    private val selector by argument("group", help = "Group ID or name")
    private val messageId by argument("messageId", help = "Group message ID")
    private val botRef by option("--bot", help = "Bot ref to retry")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val ref = botRef?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--bot <botRef> is required.")
        val group = resolveGroupSelector(client, selector)
        val res = client.retryGroupReply(group.id, messageId, ref)
        if (isJson) CliJson.print(out(), GroupReplyDto.serializer(), res)
        else out().println("Retried reply for $ref on message $messageId (status=${res.status}).")
        CliExitCodes.OK
    }
}
