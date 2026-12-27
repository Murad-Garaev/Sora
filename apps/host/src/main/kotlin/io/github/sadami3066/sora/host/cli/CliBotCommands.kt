package io.github.sadami3066.sora.host.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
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
import io.github.sadami3066.sora.host.server.AddBotRequest
import io.github.sadami3066.sora.host.server.AgentDocDto
import io.github.sadami3066.sora.host.server.ArchivedSessionDetailDto
import io.github.sadami3066.sora.host.server.ArchivedSessionSummaryDto
import io.github.sadami3066.sora.host.server.BotDto
import io.github.sadami3066.sora.host.server.BotPolicyDto
import io.github.sadami3066.sora.host.server.CompactResponse
import io.github.sadami3066.sora.host.server.CreateGoalRequest
import io.github.sadami3066.sora.host.server.GoalResponse
import io.github.sadami3066.sora.host.server.HealthResponse
import io.github.sadami3066.sora.host.server.JobOutputDto
import io.github.sadami3066.sora.host.server.JobSnapshotDto
import io.github.sadami3066.sora.host.server.PromptRequest
import io.github.sadami3066.sora.host.server.RemoteBotModelsResponse
import io.github.sadami3066.sora.host.server.ResetBotSessionResponse
import io.github.sadami3066.sora.host.server.SessionDetailDto
import io.github.sadami3066.sora.host.server.SetModelRequest
import io.github.sadami3066.sora.host.server.UpdateBotPolicyRequest
import io.github.sadami3066.sora.host.server.UpdateBotRequest
import io.github.sadami3066.sora.runtime.MemoryAccessScope
import io.github.sadami3066.sora.runtime.ThinkingLevel
import java.io.File
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class BotCommand : CliktCommand(name = "bot") {
    override fun help(context: Context): String = "Manage local & remote Bots, sessions, policies, goals, and jobs."

    init {
        subcommands(
            BotListCommand(),
            BotShowCommand(),
            BotAddCommand(),
            BotUpdateCommand(),
            BotRmCommand(),
            BotConfigCommand(),
            BotPolicyCommand(),
            BotInstructionsCommand(),
            BotModelsCommand(),
            BotSetModelCommand(),
            BotHistoryCommand(),
            BotSendCommand(),
            BotSteerCommand(),
            BotFollowupCommand(),
            BotAbortCommand(),
            BotRetryCommand(),
            BotCompactCommand(),
            BotResetCommand(),
            BotRewindCommand(),
            BotArchivesCommand(),
            BotArchiveReadCommand(),
            BotExportCommand(),
            BotGoalCommand(),
            BotJobsCommand(),
        )
    }

    override fun run() = Unit
}

private class BotListCommand : SoraSubcommand("list") {
    private val localOnly by option("--local", help = "List local bots only").flag(default = false)
    private val remoteOnly by option("--remote", help = "List remote paired-device bots only").flag(default = false)

    override fun run() = runApi(needsRelay = !localOnly) { client, _ ->
        val bots = client.listBots().filter { bot ->
            when {
                localOnly && !remoteOnly -> !bot.isRemote
                remoteOnly && !localOnly -> bot.isRemote
                else -> true
            }
        }
        if (isJson) {
            CliJson.print(out(), ListSerializer(BotDto.serializer()), bots)
        } else {
            if (bots.isEmpty()) {
                out().println("No bots found.")
            } else {
                bots.forEach { b ->
                    val tags = buildList {
                        if (b.isHome) add("home")
                        if (b.isRemote) add("remote:${b.deviceName ?: b.deviceId.orEmpty()}")
                        if (!b.online) add("offline")
                        if (b.busy) add("busy")
                    }.joinToString(", ")
                    val tagStr = if (tags.isNotEmpty()) " [$tags]" else ""
                    val model = b.defaultModel ?: "global default"
                    out().println("${b.id}$tagStr · ${b.name}")
                    out().println("  cwd: ${b.cwd} | model: $model | super: ${b.enabledInSuper} | memory: ${b.memoryScope} | AGENTS.md: ${if (b.hasAgentsDoc) "yes" else "no"}")
                }
            }
        }
        CliExitCodes.OK
    }
}

private class BotShowCommand : SoraSubcommand("show") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        if (isJson) {
            CliJson.print(out(), BotDto.serializer(), bot)
        } else {
            out().println("${bot.id} · ${bot.name} (remote=${bot.isRemote}, online=${bot.online}, busy=${bot.busy})")
            out().println("  cwd: ${bot.cwd}")
            bot.customCwd?.let { out().println("  customCwd: $it") }
            out().println("  model: ${bot.defaultModel ?: "global default"} (thinking=${bot.defaultThinkingLevel ?: "default"})")
            out().println("  super: ${bot.enabledInSuper} | memory: ${bot.memoryScope} | dispatch: ${bot.memoryDispatch}")
            bot.intro?.takeIf { it.isNotBlank() }?.let { out().println("  intro: $it") }
            if (bot.capabilities.isNotEmpty()) out().println("  capabilities: ${bot.capabilities.joinToString(", ")}")
        }
        CliExitCodes.OK
    }
}

private class BotAddCommand : SoraSubcommand("add") {
    private val name by argument("name", help = "Display name for the Bot")
    private val deviceId by option("--device", help = "Create bot on a paired remote device ID")
    private val modelSpec by option("--model", help = "Default model (provider/model)")
    private val thinkingRaw by option("--thinking", help = "Default thinking level (off|low|medium|high|xhigh|max)")
    private val intro by option("--intro", help = "Short description of this Bot's role")
    private val customCwd by option("--cwd", help = "Custom working directory")
    private val superEnabledOpt by option("--super-enabled", help = "Allow Super coordinator to dispatch to this Bot (true|false)")

    override fun run() = runApi(needsRelay = !deviceId.isNullOrBlank()) { client, _ ->
        val model = modelSpec?.let { raw ->
            HeadlessRunner.parseModelSpec(raw) ?: failUsage("Invalid --model '$raw'. Expected provider/model.")
        }
        val thinking = thinkingRaw?.let { parseThinkingOrFail(it) }
        val superEnabled = superEnabledOpt?.let { parseBoolOrFail("--super-enabled", it) } ?: true
        val created = client.addBot(
            AddBotRequest(
                name = name,
                model = model?.let { "${it.providerId}/${it.modelId}" },
                thinkingLevel = thinking?.name,
                intro = intro,
                targetDeviceId = deviceId?.trim()?.takeIf { it.isNotEmpty() },
                enabledInSuper = superEnabled,
                customCwd = customCwd?.trim()?.takeIf { it.isNotEmpty() },
            ),
        )
        if (isJson) {
            CliJson.print(out(), BotDto.serializer(), created)
        } else {
            out().println("Added bot '${created.name}' (${created.id}) -> ${created.cwd}")
        }
        CliExitCodes.OK
    }
}

private class BotUpdateCommand : SoraSubcommand("update") {
    private val target by argument("target", help = "Bot ID or name")
    private val name by option("--name", help = "New display name")
    private val intro by option("--intro", help = "New intro description")
    private val clearIntro by option("--clear-intro", help = "Clear intro description").flag(default = false)
    private val modelOpt by option("--model", help = "Default model provider/model or 'default' to clear")
    private val thinkingRaw by option("--thinking", help = "Default thinking level")
    private val customCwd by option("--cwd", help = "Custom working directory")
    private val clearCwd by option("--clear-cwd", help = "Clear custom working directory").flag(default = false)
    private val superEnabledOpt by option("--super-enabled", help = "Enable in Super team (true|false)")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val clearModel = modelOpt?.let { it.equals("default", ignoreCase = true) || it.equals("clear", ignoreCase = true) } == true
        val parsedModel = if (modelOpt != null && !clearModel) {
            HeadlessRunner.parseModelSpec(modelOpt!!) ?: failUsage("Invalid --model '$modelOpt'. Expected provider/model or 'default'.")
        } else {
            null
        }
        val thinking = thinkingRaw?.let { parseThinkingOrFail(it) }
        if (thinking != null && modelOpt == null && bot.defaultModel.isNullOrBlank()) {
            failUsage("Bot '${bot.name}' has no default model override yet. Pass --model provider/model along with --thinking, or use `bot set-model`.")
        }
        val effectiveModel = when {
            clearModel -> null
            parsedModel != null -> "${parsedModel.providerId}/${parsedModel.modelId}"
            thinking != null -> bot.defaultModel
            else -> null
        }
        val effectiveThinking = when {
            clearModel -> null
            thinking != null -> thinking.name
            parsedModel != null -> bot.defaultThinkingLevel
            else -> null
        }
        val updated = client.updateBot(
            bot.id,
            UpdateBotRequest(
                name = name,
                intro = intro,
                clearIntro = clearIntro,
                defaultModel = effectiveModel,
                defaultThinkingLevel = effectiveThinking,
                updateDefaultModel = modelOpt != null || thinking != null,
                enabledInSuper = superEnabledOpt?.let { parseBoolOrFail("--super-enabled", it) },
                customCwd = customCwd,
                clearCustomCwd = clearCwd,
            ),
        )
        if (isJson) {
            CliJson.print(out(), BotDto.serializer(), updated)
        } else {
            out().println("Updated bot '${updated.name}' (${updated.id}).")
        }
        CliExitCodes.OK
    }
}

private class BotRmCommand : SoraSubcommand("rm") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val res = client.deleteBot(bot.id)
        if (isJson) {
            CliJson.print(out(), HealthResponse.serializer(), res)
        } else {
            out().println("Removed bot '${bot.name}' (${bot.id}).")
        }
        CliExitCodes.OK
    }
}

private class BotConfigCommand : SoraSubcommand("config") {
    private val target by argument("target", help = "Bot ID or name")
    private val modelOpt by option("--model", help = "Set provider/model, or 'default' to clear override")
    private val memoryScopeOpt by option("--memory-scope", help = "personal, work_only, or off")
    private val memoryDispatchOpt by option("--memory-dispatch", help = "true or false")
    private val mcpDeltas by option("--mcp", help = "Toggle MCP access (+server or -server)").multiple()
    private val skillDeltas by option("--skill", help = "Toggle Skill access (+skill or -skill)").multiple()
    private val superEnabledOpt by option("--super-enabled", help = "Allow Super coordinator to delegate to this bot (true or false)")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        if (modelOpt != null) {
            val clearModel = modelOpt.equals("default", ignoreCase = true) || modelOpt.equals("clear", ignoreCase = true)
            val parsed = if (clearModel) {
                null
            } else {
                HeadlessRunner.parseModelSpec(modelOpt!!)
                    ?: failUsage("Invalid --model '$modelOpt'. Expected provider/model or 'default'.")
            }
            client.updateBot(
                bot.id,
                UpdateBotRequest(
                    defaultModel = parsed?.let { "${it.providerId}/${it.modelId}" },
                    defaultThinkingLevel = if (clearModel) null else bot.defaultThinkingLevel,
                    updateDefaultModel = true,
                ),
            )
        }
        val curPolicy = client.getBotPolicy(bot.id)
        val nextScope = memoryScopeOpt?.let { raw ->
            MemoryAccessScope.entries.firstOrNull {
                it.wire.equals(raw.trim(), ignoreCase = true) || it.name.equals(raw.trim(), ignoreCase = true)
            }?.wire ?: failUsage("Invalid --memory-scope '$raw'. Use personal, work_only, or off.")
        }
        val nextDispatch = memoryDispatchOpt?.let { parseBoolOrFail("--memory-dispatch", it) }
        val nextSuper = superEnabledOpt?.let { parseBoolOrFail("--super-enabled", it) }
        val nextMcp = if (mcpDeltas.isNotEmpty()) {
            applyPolicyToggleSet(curPolicy.allCapabilities, curPolicy.mcpServers.toSet(), mcpDeltas).sorted()
        } else {
            null
        }
        val nextSkills = if (skillDeltas.isNotEmpty()) {
            applyPolicyToggleSet(curPolicy.allCapabilities, curPolicy.skills.toSet(), skillDeltas).sorted()
        } else {
            null
        }
        val updated = client.updateBotPolicy(
            bot.id,
            UpdateBotPolicyRequest(
                skills = nextSkills,
                mcpServers = nextMcp,
                memoryScope = nextScope,
                memoryDispatch = nextDispatch,
                superEnabled = nextSuper,
            ),
        )
        if (isJson) {
            CliJson.print(out(), BotPolicyDto.serializer(), updated)
        } else {
            out().println("Updated bot '${bot.name}' (${bot.id}).")
        }
        CliExitCodes.OK
    }
}

private class BotPolicyCommand : CliktCommand(name = "policy") {
    override fun help(context: Context): String = "Inspect or update a Bot's capability policy."

    init {
        subcommands(BotPolicyGetCommand(), BotPolicySetCommand())
    }

    override fun run() = Unit
}

private class BotPolicyGetCommand : SoraSubcommand("get") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val policy = client.getBotPolicy(bot.id)
        if (isJson) {
            CliJson.print(out(), BotPolicyDto.serializer(), policy)
        } else {
            out().println("Policy for '${bot.name}' (${bot.id}):")
            out().println("  allCapabilities: ${policy.allCapabilities}")
            out().println("  memoryScope: ${policy.memoryScope} | memoryDispatch: ${policy.memoryDispatch} | superEnabled: ${policy.superEnabled}")
            out().println("  screenTools: ${policy.screenTools} | miniappTools: ${policy.miniappTools} | browserTools: ${policy.browserTools}")
            out().println("  skills: ${policy.skills.joinToString(", ").ifEmpty { "(none)" }}")
            out().println("  mcpServers: ${policy.mcpServers.joinToString(", ").ifEmpty { "(none)" }}")
            out().println("  disabledBaseTools: ${policy.disabledBaseTools.joinToString(", ").ifEmpty { "(none)" }}")
        }
        CliExitCodes.OK
    }
}

private class BotPolicySetCommand : SoraSubcommand("set") {
    private val target by argument("target", help = "Bot ID or name")
    private val allCapsOpt by option("--all-capabilities", help = "true or false")
    private val screenToolsOpt by option("--screen-tools", help = "true or false")
    private val miniappToolsOpt by option("--miniapp-tools", help = "true or false")
    private val browserToolsOpt by option("--browser-tools", help = "true or false")
    private val memoryScopeOpt by option("--memory-scope", help = "personal, work_only, or off")
    private val memoryDispatchOpt by option("--memory-dispatch", help = "true or false")
    private val superEnabledOpt by option("--super-enabled", help = "true or false")
    private val mcpDeltas by option("--mcp", help = "Toggle MCP access (+server or -server)").multiple()
    private val skillDeltas by option("--skill", help = "Toggle Skill access (+skill or -skill)").multiple()
    private val disableTools by option("--disable-tool", help = "Disable base tool (repeatable)").multiple()
    private val enableTools by option("--enable-tool", help = "Re-enable base tool (repeatable)").multiple()

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val cur = client.getBotPolicy(bot.id)
        val allCaps = allCapsOpt?.let { parseBoolOrFail("--all-capabilities", it) }
        val effectiveAllCaps = allCaps ?: cur.allCapabilities
        val nextScope = memoryScopeOpt?.let { raw ->
            MemoryAccessScope.entries.firstOrNull {
                it.wire.equals(raw.trim(), ignoreCase = true) || it.name.equals(raw.trim(), ignoreCase = true)
            }?.wire ?: failUsage("Invalid --memory-scope '$raw'.")
        }
        val nextDisabledBase = if (disableTools.isNotEmpty() || enableTools.isNotEmpty()) {
            val s = cur.disabledBaseTools.toMutableSet()
            disableTools.forEach { s.add(it.trim()) }
            enableTools.forEach { s.remove(it.trim()) }
            s.filter { it.isNotEmpty() }.sorted()
        } else {
            null
        }
        val updated = client.updateBotPolicy(
            bot.id,
            UpdateBotPolicyRequest(
                allCapabilities = allCaps,
                skills = if (skillDeltas.isNotEmpty()) applyPolicyToggleSet(effectiveAllCaps, cur.skills.toSet(), skillDeltas).sorted() else null,
                mcpServers = if (mcpDeltas.isNotEmpty()) applyPolicyToggleSet(effectiveAllCaps, cur.mcpServers.toSet(), mcpDeltas).sorted() else null,
                screenTools = screenToolsOpt?.let { parseBoolOrFail("--screen-tools", it) },
                miniappTools = miniappToolsOpt?.let { parseBoolOrFail("--miniapp-tools", it) },
                browserTools = browserToolsOpt?.let { parseBoolOrFail("--browser-tools", it) },
                memoryScope = nextScope,
                memoryDispatch = memoryDispatchOpt?.let { parseBoolOrFail("--memory-dispatch", it) },
                superEnabled = superEnabledOpt?.let { parseBoolOrFail("--super-enabled", it) },
                disabledBaseTools = nextDisabledBase,
            ),
        )
        if (isJson) {
            CliJson.print(out(), BotPolicyDto.serializer(), updated)
        } else {
            out().println("Updated policy for '${bot.name}' (${bot.id}).")
        }
        CliExitCodes.OK
    }
}

private class BotInstructionsCommand : CliktCommand(name = "instructions") {
    override fun help(context: Context): String = "Read, update, or remove a Bot's AGENTS.md instructions."

    init {
        subcommands(
            BotInstructionsGetCommand(),
            BotInstructionsSetCommand(),
            BotInstructionsRmCommand(),
        )
    }

    override fun run() = Unit
}

private class BotInstructionsGetCommand : SoraSubcommand("get") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val doc = client.getBotAgentsDoc(bot.id)
        if (isJson) {
            CliJson.print(out(), AgentDocDto.serializer(), doc)
        } else if (!doc.exists) {
            out().println("(no AGENTS.md configured)")
        } else {
            out().print(doc.content)
            if (!doc.content.endsWith("\n")) out().println()
        }
        CliExitCodes.OK
    }
}

private class BotInstructionsSetCommand : SoraSubcommand("set") {
    private val target by argument("target", help = "Bot ID or name")
    private val fileOpt by option("--file", help = "Read instructions from file").file(mustExist = true, canBeDir = false)
    private val textOpt by option("--text", help = "Instructions text")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val content = when {
            fileOpt != null -> fileOpt!!.readText(Charsets.UTF_8)
            textOpt != null -> textOpt!!
            CliStdin.hasPipedInput(hasArgs = false) -> System.`in`.bufferedReader(Charsets.UTF_8).readText()
            else -> failUsage("Provide --file, --text, or pipe instructions via stdin.")
        }
        val saved = client.saveBotAgentsDoc(bot.id, content)
        if (isJson) {
            CliJson.print(out(), AgentDocDto.serializer(), saved)
        } else {
            out().println("Saved ${saved.fileName} for '${bot.name}' (${saved.content.length} chars).")
        }
        CliExitCodes.OK
    }
}

private class BotInstructionsRmCommand : SoraSubcommand("rm") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val res = client.deleteBotAgentsDoc(bot.id)
        if (isJson) {
            CliJson.print(out(), HealthResponse.serializer(), res)
        } else {
            out().println("Removed AGENTS.md for '${bot.name}'.")
        }
        CliExitCodes.OK
    }
}

private class BotModelsCommand : SoraSubcommand("models") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val res = client.getBotModels(bot.id)
        if (isJson) {
            CliJson.print(out(), RemoteBotModelsResponse.serializer(), res)
        } else {
            if (res.currentProviderId != null && res.currentModelId != null) {
                out().println("Current: ${res.currentProviderId}/${res.currentModelId} (thinking=${res.currentThinkingLevel ?: "OFF"})")
            }
            res.providers.forEach { p ->
                out().println("${p.id} (${p.name}) · configured=${p.configured} · ${p.models.size} models")
                p.models.forEach { m -> out().println("  - ${p.id}/${m.id} (${m.thinkingLevels.joinToString(",")})") }
            }
        }
        CliExitCodes.OK
    }
}

private class BotSetModelCommand : SoraSubcommand("set-model") {
    private val target by argument("target", help = "Bot ID or name")
    private val modelSpec by argument("model", help = "Model spec as provider/model")
    private val thinkingRaw by option("--thinking", help = "Thinking level (off|low|medium|high|xhigh|max)")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val parsed = HeadlessRunner.parseModelSpec(modelSpec)
            ?: failUsage("Invalid model '$modelSpec'. Expected provider/model.")
        val bot = resolveBotSelector(client, target)
        val detail = client.getBotSession(bot.id, limit = 1)
        val thinking = thinkingRaw?.let { parseThinkingOrFail(it).name } ?: detail.model?.thinkingLevel ?: ThinkingLevel.OFF.name
        val res = client.setSessionModel(detail.sessionId, SetModelRequest(parsed.providerId, parsed.modelId, thinking))
        if (isJson) {
            CliJson.print(out(), HealthResponse.serializer(), res)
        } else {
            out().println("Set model for '${bot.name}' to ${parsed.providerId}/${parsed.modelId} (thinking=$thinking).")
        }
        CliExitCodes.OK
    }
}

private class BotHistoryCommand : SoraSubcommand("history") {
    private val target by argument("target", help = "Bot ID or name")
    private val limit by option("--limit", help = "Max messages to return").int().default(40)
    private val before by option("--before", help = "Pagination offset").int()

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val detail = client.getBotSession(bot.id, limit = limit, before = before)
        if (isJson) {
            CliJson.print(out(), SessionDetailDto.serializer(), detail)
        } else {
            out().println("Session ${detail.sessionId} (${detail.messages.size}/${detail.totalMessages} msgs, busy=${detail.busy})")
            detail.messages.forEach { m ->
                val preview = m.text.replace('\n', ' ').take(160)
                out().println("[${m.role} · ${m.status}] $preview")
            }
        }
        CliExitCodes.OK
    }
}

private class BotSendCommand : SoraSubcommand("send") {
    private val target by argument("target", help = "Bot ID or name")
    private val modelSpec by option("--model", help = "Override model provider/model")
    private val thinkingRaw by option("--thinking", help = "Thinking level")
    private val attachments by option("--attach", help = "Attach local file (repeatable)").file(mustExist = true, canBeDir = false).multiple()
    private val images by option("--image", help = "Attach local image (repeatable)").file(mustExist = true, canBeDir = false).multiple()
    private val steer by option("--steer", help = "Steer active turn").flag(default = false)
    private val followup by option("--followup", help = "Queue follow-up prompt").flag(default = false)
    private val async by option("--async", help = "Return immediately after accepting prompt").flag(default = false)
    private val timeoutSec by option("--timeout", help = "Timeout in seconds (0 = wait)").int().default(0)
    private val onQuestionRaw by option("--on-question", help = "fail|dismiss|wait").default("fail")
    private val showThinking by option("--show-thinking", help = "Print reasoning tokens to stderr in text mode").flag(default = false)
    private val promptParts by argument("prompt", help = "Prompt text").multiple()

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val onQuestion = QuestionPolicy.parse(onQuestionRaw)
            ?: failUsage("Invalid --on-question '$onQuestionRaw'. Expected fail, dismiss, or wait.")
        val thinking = thinkingRaw?.let { parseThinkingOrFail(it) }
        val expanded = CliAttachments.expandPromptTokens(promptParts, File(".").absoluteFile, images, attachments)
        val stdinText = CliStdin.readPipedText(hasArgs = expanded.text.isNotEmpty())
        val prompt = listOf(expanded.text, stdinText).filter { it.isNotEmpty() }.joinToString("\n\n")
        val mode = if (isJson) CliOutputMode.JSON else CliOutputMode.TEXT
        DaemonTurnRunner.runBotTurn(
            client = client,
            botSelector = target,
            prompt = prompt,
            options = TurnRunOptions(
                outputMode = mode,
                modelSpec = modelSpec,
                thinking = thinking,
                attachments = expanded.attachments,
                images = expanded.images,
                steer = steer,
                followup = followup,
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

private class BotSteerCommand : SoraSubcommand("steer") {
    private val target by argument("target", help = "Bot ID or name")
    private val parts by argument("text", help = "Steer text").multiple(required = true)

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.steerSession(sid, PromptRequest(text = parts.joinToString(" "), steer = true))
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Steered '${bot.name}'.")
        CliExitCodes.OK
    }
}

private class BotFollowupCommand : SoraSubcommand("followup") {
    private val target by argument("target", help = "Bot ID or name")
    private val parts by argument("text", help = "Follow-up text").multiple(required = true)

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.followupSession(sid, PromptRequest(text = parts.joinToString(" ")))
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Queued follow-up for '${bot.name}'.")
        CliExitCodes.OK
    }
}

private class BotAbortCommand : SoraSubcommand("abort") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.abortSession(sid)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Aborted '${bot.name}'.")
        CliExitCodes.OK
    }
}

private class BotRetryCommand : SoraSubcommand("retry") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.retrySession(sid)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Retrying last turn for '${bot.name}'.")
        CliExitCodes.OK
    }
}

private class BotCompactCommand : SoraSubcommand("compact") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.compactSession(sid)
        if (isJson) {
            CliJson.print(out(), CompactResponse.serializer(), res)
        } else {
            out().println("Compact '${bot.name}': ${res.status}${res.message?.let { " ($it)" }.orEmpty()}")
        }
        if (res.ok || res.status == "empty") CliExitCodes.OK else CliExitCodes.RUNTIME_ERROR
    }
}

private class BotResetCommand : SoraSubcommand("reset") {
    override fun help(context: Context): String = "Archive a Bot's current conversation and start fresh."
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val res = client.resetBot(bot.id)
        if (isJson) {
            CliJson.print(out(), ResetBotSessionResponse.serializer(), res)
        } else {
            out().println("Reset bot '${bot.name}' (${bot.id}) -> session ${res.newSessionId}.")
        }
        CliExitCodes.OK
    }
}

private class BotRewindCommand : SoraSubcommand("rewind") {
    private val target by argument("target", help = "Bot ID or name")
    private val beforeTurn by option("--before-turn", help = "Zero-based user turn index").int()

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val idx = beforeTurn ?: failUsage("--before-turn is required.")
        if (idx < 0) failUsage("--before-turn must be non-negative.")
        val bot = resolveBotSelector(client, target)
        val res = client.rewindBot(bot.id, idx)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Rewound '${bot.name}' before turn $idx.")
        CliExitCodes.OK
    }
}

private class BotArchivesCommand : SoraSubcommand("archives") {
    override fun help(context: Context): String = "List read-only archived conversations for a Bot."
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val archives = client.listBotArchives(bot.id)
        if (isJson) {
            CliJson.print(out(), ListSerializer(ArchivedSessionSummaryDto.serializer()), archives)
        } else if (archives.isEmpty()) {
            out().println("No archives for bot '${bot.name}' (${bot.id}).")
        } else {
            archives.forEach { a ->
                val preview = a.preview.take(80).ifBlank { "(no preview)" }
                out().println("${a.archiveId} · ${a.messageCount} msgs · $preview")
            }
        }
        CliExitCodes.OK
    }
}

private class BotArchiveReadCommand : SoraSubcommand("archive-read") {
    private val target by argument("target", help = "Bot ID or name")
    private val archiveId by argument("archiveId", help = "Archive ID")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val detail = client.readBotArchive(bot.id, archiveId)
        if (isJson) {
            CliJson.print(out(), ArchivedSessionDetailDto.serializer(), detail)
        } else {
            out().println("Archive ${detail.archiveId} (${detail.messages.size} msgs)")
            detail.messages.forEach { m -> out().println("[${m.role}] ${m.text.replace('\n', ' ').take(160)}") }
        }
        CliExitCodes.OK
    }
}

private class BotExportCommand : SoraSubcommand("export") {
    private val target by argument("target", help = "Bot ID or name")
    private val outFile by option("--out", help = "Write JSONL export to file").file(canBeDir = false)

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val jsonl = client.exportSessionJsonl(sid)
        if (outFile != null) {
            outFile!!.parentFile?.mkdirs()
            outFile!!.writeText(jsonl, Charsets.UTF_8)
            if (isJson) {
                CliJson.printElement(out(), buildJsonObject {
                    put("ok", true)
                    put("sessionId", sid)
                    put("path", outFile!!.absolutePath)
                    put("bytes", outFile!!.length())
                })
            } else {
                out().println("Exported session $sid to ${outFile!!.absolutePath}")
            }
        } else {
            out().print(jsonl)
            if (!jsonl.endsWith("\n")) out().println()
        }
        CliExitCodes.OK
    }
}

private class BotGoalCommand : CliktCommand(name = "goal") {
    override fun help(context: Context): String = "Manage long-running goals for a Bot session."

    init {
        subcommands(
            BotGoalShowCommand(),
            BotGoalStartCommand(),
            BotGoalPauseCommand(),
            BotGoalResumeCommand(),
            BotGoalClearCommand(),
        )
    }

    override fun run() = Unit
}

private class BotGoalShowCommand : SoraSubcommand("show") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.getGoal(sid)
        if (isJson) {
            CliJson.print(out(), GoalResponse.serializer(), res)
        } else if (res.goal == null) {
            out().println("No active goal for '${bot.name}'.")
        } else {
            val g = res.goal
            out().println("${g.id} · ${g.phase} (${g.roundsStarted}/${g.maxRounds}): ${g.objective}")
        }
        CliExitCodes.OK
    }
}

private class BotGoalStartCommand : SoraSubcommand("start") {
    private val target by argument("target", help = "Bot ID or name")
    private val objectiveParts by argument("objective", help = "Goal objective").multiple(required = true)
    private val maxRounds by option("--max-rounds", help = "Optional max rounds").int()

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.createGoal(sid, CreateGoalRequest(objectiveParts.joinToString(" "), maxRounds))
        if (isJson) CliJson.print(out(), GoalResponse.serializer(), res) else out().println("Started goal for '${bot.name}'.")
        CliExitCodes.OK
    }
}

private class BotGoalPauseCommand : SoraSubcommand("pause") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.pauseGoal(sid)
        if (isJson) CliJson.print(out(), GoalResponse.serializer(), res) else out().println("Paused goal for '${bot.name}'.")
        CliExitCodes.OK
    }
}

private class BotGoalResumeCommand : SoraSubcommand("resume") {
    private val target by argument("target", help = "Bot ID or name")
    private val extraRounds by option("--extra-rounds", help = "Extend round budget").int()

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.resumeGoal(sid, extraRounds)
        if (isJson) CliJson.print(out(), GoalResponse.serializer(), res) else out().println("Resumed goal for '${bot.name}'.")
        CliExitCodes.OK
    }
}

private class BotGoalClearCommand : SoraSubcommand("clear") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.clearGoal(sid)
        if (isJson) CliJson.print(out(), GoalResponse.serializer(), res) else out().println("Cleared goal for '${bot.name}'.")
        CliExitCodes.OK
    }
}

private class BotJobsCommand : CliktCommand(name = "jobs") {
    override fun help(context: Context): String = "Inspect or kill background shell jobs for a Bot session."

    init {
        subcommands(
            BotJobsListCommand(),
            BotJobsOutputCommand(),
            BotJobsKillCommand(),
            BotJobsClearCommand(),
        )
    }

    override fun run() = Unit
}

private class BotJobsListCommand : SoraSubcommand("list") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val jobs = client.listJobs(sid)
        if (isJson) {
            CliJson.print(out(), ListSerializer(JobSnapshotDto.serializer()), jobs)
        } else if (jobs.isEmpty()) {
            out().println("No background jobs for '${bot.name}'.")
        } else {
            jobs.forEach { j -> out().println("${j.id} · ${j.status} · ${j.label} (${j.command})") }
        }
        CliExitCodes.OK
    }
}

private class BotJobsOutputCommand : SoraSubcommand("output") {
    private val target by argument("target", help = "Bot ID or name")
    private val jobId by argument("jobId", help = "Job ID")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.getJobOutput(sid, jobId)
        if (isJson) {
            CliJson.print(out(), JobOutputDto.serializer(), res)
        } else {
            out().print(res.output)
            if (res.output.isNotEmpty() && !res.output.endsWith("\n")) out().println()
        }
        CliExitCodes.OK
    }
}

private class BotJobsKillCommand : SoraSubcommand("kill") {
    private val target by argument("target", help = "Bot ID or name")
    private val jobId by argument("jobId", help = "Job ID")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.killJob(sid, jobId)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Killed job $jobId.")
        CliExitCodes.OK
    }
}

private class BotJobsClearCommand : SoraSubcommand("clear") {
    private val target by argument("target", help = "Bot ID or name")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(target)) { client, _ ->
        val bot = resolveBotSelector(client, target)
        val sid = client.getBotSession(bot.id, limit = 1).sessionId
        val res = client.clearSettledJobs(sid)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Cleared settled jobs for '${bot.name}'.")
        CliExitCodes.OK
    }
}

internal fun applyPolicyToggleSet(allCapabilities: Boolean, currentSet: Set<String>, tokens: List<String>): Set<String> {
    val next = currentSet.toMutableSet()
    tokens.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }.forEach { token ->
        val enable = !token.startsWith("-")
        val name = token.removePrefix("+").removePrefix("-").trim()
        if (name.isEmpty()) return@forEach
        if (allCapabilities) {
            if (enable) next.remove(name) else next.add(name)
        } else {
            if (enable) next.add(name) else next.remove(name)
        }
    }
    return next
}

internal fun SoraSubcommand.parseBoolOrFail(flag: String, raw: String): Boolean =
    raw.trim().lowercase().toBooleanStrictOrNull()
        ?: failUsage("Invalid $flag '$raw'. Expected true or false.")

internal fun SoraSubcommand.parseThinkingOrFail(raw: String): ThinkingLevel =
    ThinkingLevel.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
        ?: failUsage("Invalid --thinking '$raw'. Expected off, low, medium, high, xhigh, or max.")
