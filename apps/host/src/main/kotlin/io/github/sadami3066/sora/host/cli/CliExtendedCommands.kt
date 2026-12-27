package io.github.sadami3066.sora.host.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import io.github.sadami3066.sora.data.CustomProviderProtocol
import io.github.sadami3066.sora.host.server.CustomModelDto
import io.github.sadami3066.sora.host.server.CustomProviderDto
import io.github.sadami3066.sora.host.server.DiscoverModelsRequest
import io.github.sadami3066.sora.host.server.DiscoverModelsResponse
import io.github.sadami3066.sora.host.server.HealthResponse
import io.github.sadami3066.sora.host.server.PatchSettingsRequest
import io.github.sadami3066.sora.host.server.ProviderDto
import io.github.sadami3066.sora.host.server.RelayDeviceDto
import io.github.sadami3066.sora.host.server.SaveCustomProviderRequest
import io.github.sadami3066.sora.host.server.SettingsDto
import io.github.sadami3066.sora.host.server.WebSearchProviderDto
import io.github.sadami3066.sora.runtime.ThinkingLevel
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

internal class ProviderCommand : CliktCommand(name = "provider") {
    override fun help(context: Context): String = "Manage model providers, custom third-party providers, web search keys, and defaults."

    init {
        subcommands(
            ProviderListCommand(),
            ProviderSetKeyCommand(),
            ProviderRmKeyCommand(),
            ProviderDefaultCommand(),
            ProviderCustomCommand(),
            ProviderWebSearchCommand(),
        )
    }

    override fun run() = Unit
}

private class ProviderListCommand : SoraSubcommand("list") {
    override fun run() = runApi { client, _ ->
        val list = client.listProviders()
        if (isJson) {
            CliJson.print(out(), ListSerializer(ProviderDto.serializer()), list)
        } else {
            list.forEach { p ->
                val mask = p.keyHint ?: if (p.isCustom) "none" else "-"
                val status = if (p.configured) "configured" else "unconfigured"
                out().println("${p.id} (${p.name}) · $status · ${p.models.size} models · key=$mask")
            }
        }
        CliExitCodes.OK
    }
}

private class ProviderSetKeyCommand : SoraSubcommand("set-key") {
    private val providerId by argument("provider", help = "Provider ID (e.g. openai, anthropic, opencode-go)")
    private val keyOpt by option("--key", help = "API key (omit to read from stdin/console)")

    override fun run() = runApi { client, _ ->
        val cleanProvider = providerId.trim()
        val rawKey = keyOpt?.trim()?.takeIf { it.isNotEmpty() } ?: run {
            val console = System.console()
            if (console != null) {
                out().print("API key for $cleanProvider: ")
                out().flush()
                String(console.readPassword() ?: CharArray(0)).trim()
            } else {
                System.`in`.bufferedReader(Charsets.UTF_8).readLine()?.trim().orEmpty()
            }
        }
        if (cleanProvider.isEmpty() || rawKey.isEmpty()) {
            failUsage("Provider ID and API key are required.")
        }
        val res = client.saveProviderKey(cleanProvider, rawKey)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Saved API key for '$cleanProvider'.")
        CliExitCodes.OK
    }
}

private class ProviderRmKeyCommand : SoraSubcommand("rm-key") {
    private val providerId by argument("provider", help = "Provider ID")

    override fun run() = runApi { client, _ ->
        val cleanProvider = providerId.trim()
        if (cleanProvider.isEmpty()) failUsage("Provider ID is required.")
        val res = client.deleteProviderKey(cleanProvider)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Removed stored API key for '$cleanProvider'.")
        CliExitCodes.OK
    }
}

private class ProviderDefaultCommand : SoraSubcommand("default") {
    private val spec by argument("model", help = "Model spec as provider/model").optional()
    private val thinkingOpt by option("--thinking", help = "Thinking level: off, low, medium, high, xhigh, max")

    override fun run() = runApi { client, _ ->
        val raw = spec?.trim()?.takeIf { it.isNotEmpty() }
        if (raw == null) {
            val cur = client.getSettings()
            if (isJson) {
                CliJson.printElement(out(), buildJsonObject {
                    put("providerId", cur.defaultProvider)
                    put("modelId", cur.defaultModel)
                    put("thinkingLevel", cur.defaultThinkingLevel)
                })
            } else {
                out().println("${cur.defaultProvider}/${cur.defaultModel} (thinking=${cur.defaultThinkingLevel})")
            }
            return@runApi CliExitCodes.OK
        }
        val parsed = HeadlessRunner.parseModelSpec(raw)
            ?: failUsage("Invalid model '$raw'. Expected provider/model.")
        val thinking = thinkingOpt?.trim()?.takeIf { it.isNotEmpty() }?.let { tRaw ->
            ThinkingLevel.entries.firstOrNull { it.name.equals(tRaw, ignoreCase = true) }
                ?: failUsage("Invalid --thinking '$tRaw'. Expected off, low, medium, high, xhigh, or max.")
        }
        val updated = client.patchSettings(
            PatchSettingsRequest(
                defaultProvider = parsed.providerId,
                defaultModel = parsed.modelId,
                defaultThinkingLevel = thinking?.name,
            ),
        )
        if (isJson) {
            CliJson.printElement(out(), buildJsonObject {
                put("providerId", updated.defaultProvider)
                put("modelId", updated.defaultModel)
                put("thinkingLevel", updated.defaultThinkingLevel)
            })
        } else {
            out().println("Default model set to ${updated.defaultProvider}/${updated.defaultModel} (thinking=${updated.defaultThinkingLevel}).")
        }
        CliExitCodes.OK
    }
}

private class ProviderCustomCommand : CliktCommand(name = "custom") {
    override fun help(context: Context): String = "Manage custom third-party model providers."

    init {
        subcommands(
            ProviderCustomListCommand(),
            ProviderCustomAddCommand(),
            ProviderCustomUpdateCommand(),
            ProviderCustomRmCommand(),
            ProviderCustomDiscoverCommand(),
        )
    }

    override fun run() = Unit
}

private class ProviderCustomListCommand : SoraSubcommand("list") {
    override fun run() = runApi { client, _ ->
        val list = client.listCustomProviders()
        if (isJson) {
            CliJson.print(out(), ListSerializer(CustomProviderDto.serializer()), list)
        } else if (list.isEmpty()) {
            out().println("No custom providers configured.")
        } else {
            list.forEach { cp ->
                out().println("${cp.id} (${cp.name}) · ${cp.api} · ${cp.baseUrl} · ${cp.models.size} models · key=${cp.keyHint ?: "none"}")
            }
        }
        CliExitCodes.OK
    }
}

private class ProviderCustomAddCommand : SoraSubcommand("add") {
    private val idOpt by option("--id", help = "Optional provider slug ID")
    private val name by option("--name", help = "Display name")
    private val protocol by option("--protocol", help = "openai-completions|openai-responses|anthropic-messages|google-generative-ai|mistral-conversations")
        .default(CustomProviderProtocol.OpenAiCompletions.value)
    private val baseUrl by option("--base-url", help = "API base URL")
    private val apiKey by option("--api-key", help = "Optional API key")
    private val headersRaw by option("--header", help = "HTTP header Name:Value (repeatable)").multiple()
    private val authHeaderOpt by option("--auth-header", help = "Send Authorization header (true|false)")
    private val compatJson by option("--compat-json", help = "Raw JSON object for provider compat")
    private val modelsJson by option("--models-json", help = "Raw JSON array of CustomModelDto")
    private val modelIds by option("--model", help = "Quick model ID (repeatable)").multiple()

    override fun run() = runApi { client, _ ->
        val req = buildSaveCustomProviderRequest(
            id = idOpt,
            name = name ?: failUsage("--name is required."),
            api = protocol,
            baseUrl = baseUrl ?: failUsage("--base-url is required."),
            apiKey = apiKey.orEmpty(),
            clearApiKey = false,
            headersRaw = headersRaw,
            authHeader = authHeaderOpt?.let { parseBoolOrFail("--auth-header", it) } ?: false,
            compatJson = compatJson,
            modelsJson = modelsJson,
            modelIds = modelIds,
        )
        val created = client.createCustomProvider(req)
        if (isJson) CliJson.print(out(), CustomProviderDto.serializer(), created)
        else out().println("Added custom provider '${created.name}' (${created.id}).")
        CliExitCodes.OK
    }
}

private class ProviderCustomUpdateCommand : SoraSubcommand("update") {
    private val id by argument("id", help = "Custom provider ID")
    private val name by option("--name", help = "Display name")
    private val protocol by option("--protocol", help = "API protocol")
    private val baseUrl by option("--base-url", help = "API base URL")
    private val apiKey by option("--api-key", help = "New API key")
    private val clearApiKey by option("--clear-api-key", help = "Clear stored API key").flag(default = false)
    private val headersRaw by option("--header", help = "HTTP header Name:Value (replaces headers when specified)").multiple()
    private val clearHeaders by option("--clear-headers", help = "Clear all custom HTTP headers").flag(default = false)
    private val authHeaderOpt by option("--auth-header", help = "Send Authorization header (true|false)")
    private val compatJson by option("--compat-json", help = "Raw JSON object for provider compat")
    private val clearCompat by option("--clear-compat", help = "Clear provider compat overrides").flag(default = false)
    private val modelsJson by option("--models-json", help = "Raw JSON array of CustomModelDto")
    private val modelIds by option("--model", help = "Quick model ID (repeatable)").multiple()

    override fun run() = runApi { client, _ ->
        val existing = client.listCustomProviders().firstOrNull { it.id == id }
            ?: failRuntime("Custom provider not found: $id", code = "not_found")
        val mergedHeaders = when {
            clearHeaders -> emptyMap()
            headersRaw.isNotEmpty() -> parseColonHeaders(headersRaw)
            else -> existing.headers
        }
        val mergedCompat = when {
            clearCompat -> null
            compatJson != null -> parseJsonObjectOrFail("--compat-json", compatJson!!)
            else -> existing.compat
        }
        val mergedModels = when {
            modelsJson != null -> parseCustomModelsOrFail(modelsJson!!)
            modelIds.isNotEmpty() -> modelIds.map { CustomModelDto(id = it.trim(), name = it.trim()) }
            else -> existing.models
        }
        val updated = client.updateCustomProvider(
            id,
            SaveCustomProviderRequest(
                id = id,
                name = name ?: existing.name,
                api = protocol ?: existing.api,
                baseUrl = baseUrl ?: existing.baseUrl,
                apiKey = apiKey.orEmpty(),
                clearApiKey = clearApiKey,
                headers = mergedHeaders,
                authHeader = authHeaderOpt?.let { parseBoolOrFail("--auth-header", it) } ?: existing.authHeader,
                compat = mergedCompat,
                models = mergedModels,
            ),
        )
        if (isJson) CliJson.print(out(), CustomProviderDto.serializer(), updated)
        else out().println("Updated custom provider '${updated.name}' (${updated.id}).")
        CliExitCodes.OK
    }
}

private class ProviderCustomRmCommand : SoraSubcommand("rm") {
    private val id by argument("id", help = "Custom provider ID")

    override fun run() = runApi { client, _ ->
        val res = client.deleteCustomProvider(id)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Removed custom provider '$id'.")
        CliExitCodes.OK
    }
}

private class ProviderCustomDiscoverCommand : SoraSubcommand("discover") {
    private val providerId by option("--provider-id", help = "Optional existing custom provider ID to reuse stored key/headers")
    private val baseUrl by option("--base-url", help = "API base URL")
    private val apiKey by option("--api-key", help = "Optional API key")
    private val protocol by option("--protocol", help = "API protocol (defaults to existing provider protocol when --provider-id is set)")
    private val headersRaw by option("--header", help = "HTTP header Name:Value (repeatable)").multiple()
    private val authHeaderOpt by option("--auth-header", help = "Send Authorization header (true|false)")

    override fun run() = runApi { client, _ ->
        val url = baseUrl?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPid = providerId?.trim()?.takeIf { it.isNotEmpty() }
        if (url == null && cleanPid == null) failUsage("Specify --base-url or --provider-id.")
        val res = client.discoverCustomProviderModels(
            DiscoverModelsRequest(
                providerId = cleanPid,
                baseUrl = url.orEmpty(),
                apiKey = apiKey.orEmpty(),
                api = protocol?.trim()?.takeIf { it.isNotEmpty() },
                headers = if (headersRaw.isNotEmpty()) parseColonHeaders(headersRaw) else null,
                authHeader = authHeaderOpt?.let { parseBoolOrFail("--auth-header", it) },
            ),
        )
        if (isJson) {
            CliJson.print(out(), DiscoverModelsResponse.serializer(), res)
        } else if (res.models.isEmpty()) {
            out().println("No models discovered.")
        } else {
            res.models.forEach { out().println(it) }
        }
        CliExitCodes.OK
    }
}

private class ProviderWebSearchCommand : CliktCommand(name = "web-search") {
    override fun help(context: Context): String = "Manage web search provider API keys."

    init {
        subcommands(
            WebSearchListCommand(),
            WebSearchSetCommand(),
            WebSearchRmCommand(),
        )
    }

    override fun run() = Unit
}

private class WebSearchListCommand : SoraSubcommand("list") {
    override fun run() = runApi { client, _ ->
        val items = client.listWebSearch()
        if (isJson) CliJson.print(out(), ListSerializer(WebSearchProviderDto.serializer()), items)
        else items.forEach { w -> out().println("${w.id} (${w.name}) · configured=${w.configured} · key=${w.keyHint ?: "-"}") }
        CliExitCodes.OK
    }
}

private class WebSearchSetCommand : SoraSubcommand("set") {
    private val providerId by argument("providerId", help = "exa|tavily|brave|serper")
    private val keyOpt by option("--key", help = "API key")

    override fun run() = runApi { client, _ ->
        val key = keyOpt?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--key is required.")
        val res = client.saveWebSearchKey(providerId, key)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Saved web search key for '$providerId'.")
        CliExitCodes.OK
    }
}

private class WebSearchRmCommand : SoraSubcommand("rm") {
    private val providerId by argument("providerId", help = "exa|tavily|brave|serper")

    override fun run() = runApi { client, _ ->
        val res = client.deleteWebSearchKey(providerId)
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Removed web search key for '$providerId'.")
        CliExitCodes.OK
    }
}

internal class ConfigCommand : CliktCommand(name = "config") {
    override fun help(context: Context): String = "Read or update host settings in ~/.sora/settings.json."

    init {
        subcommands(ConfigListCommand(), ConfigGetCommand(), ConfigSetCommand())
    }

    override fun run() = Unit
}

private class ConfigListCommand : SoraSubcommand("list") {
    override fun run() = runApi { client, _ ->
        val s = client.getSettings()
        if (isJson) {
            CliJson.print(out(), SettingsDto.serializer(), s)
        } else {
            configEntries(s).forEach { (k, v) -> out().println("$k=$v") }
        }
        CliExitCodes.OK
    }
}

private class ConfigGetCommand : SoraSubcommand("get") {
    private val key by argument("key", help = "Setting key")

    override fun run() = runApi { client, _ ->
        val map = configEntries(client.getSettings()).toMap()
        val k = key.trim()
        val value = map[k] ?: failRuntime("Unknown config key: $key", code = "not_found")
        if (isJson) {
            CliJson.printElement(out(), buildJsonObject {
                put("key", k)
                put("value", value)
            })
        } else {
            out().println(value)
        }
        CliExitCodes.OK
    }
}

private class ConfigSetCommand : SoraSubcommand("set") {
    private val key by argument("key", help = "Setting key")
    private val value by argument("value", help = "New value")

    override fun run() = runApi { client, _ ->
        val k = key.trim()
        val v = value.trim()
        val patch = when (k) {
            "deviceName" -> if (v.isEmpty()) failUsage("deviceName must not be empty.") else PatchSettingsRequest(deviceName = v)
            "defaultProvider" -> if (v.isEmpty()) failUsage("defaultProvider must not be empty.") else PatchSettingsRequest(defaultProvider = v)
            "defaultModel" -> if (v.isEmpty()) failUsage("defaultModel must not be empty.") else PatchSettingsRequest(defaultModel = v)
            "defaultThinkingLevel" -> {
                val lvl = ThinkingLevel.entries.firstOrNull { it.name.equals(v, ignoreCase = true) }
                    ?: failUsage("Invalid thinking level '$v'. Expected off|low|medium|high|xhigh|max.")
                PatchSettingsRequest(defaultThinkingLevel = lvl.name)
            }
            "compactionTriggerPercent" -> {
                val n = v.toIntOrNull()?.takeIf { it in 50..95 }
                    ?: failUsage("compactionTriggerPercent must be an integer between 50 and 95.")
                PatchSettingsRequest(compactionTriggerPercent = n)
            }
            "language" -> {
                if (v !in setOf("system", "zh-CN", "en")) failUsage("language must be one of system, zh-CN, en.")
                PatchSettingsRequest(language = v)
            }
            "sendKey" -> {
                if (v !in setOf("enter", "mod_enter")) failUsage("sendKey must be enter or mod_enter.")
                PatchSettingsRequest(sendKey = v)
            }
            "sendWhileRunning" -> {
                if (v !in setOf("steer", "queue")) failUsage("sendWhileRunning must be steer or queue.")
                PatchSettingsRequest(sendWhileRunning = v)
            }
            "chatFontScale" -> {
                val n = v.toIntOrNull()?.takeIf { it in 85..140 }
                    ?: failUsage("chatFontScale must be between 85 and 140.")
                PatchSettingsRequest(chatFontScale = n)
            }
            "processDetail" -> {
                if (v !in setOf("detailed", "compact")) failUsage("processDetail must be detailed or compact.")
                PatchSettingsRequest(processDetail = v)
            }
            "autoRetry" -> {
                val b = v.lowercase().toBooleanStrictOrNull() ?: failUsage("autoRetry must be true or false.")
                PatchSettingsRequest(autoRetry = b)
            }
            "backgroundJobWake" -> {
                val b = v.lowercase().toBooleanStrictOrNull() ?: failUsage("backgroundJobWake must be true or false.")
                PatchSettingsRequest(backgroundJobWake = b)
            }
            "userNickname" -> PatchSettingsRequest(userNickname = v)
            "customSystemInstruction" -> PatchSettingsRequest(customSystemInstruction = v)
            "servePort" -> {
                val n = v.toIntOrNull()?.takeIf { it in 0..65535 }
                    ?: failUsage("servePort must be between 0 and 65535.")
                PatchSettingsRequest(servePort = n)
            }
            else -> failUsage("Unknown config key: $k")
        }
        val updated = client.patchSettings(patch)
        val persisted = configEntries(updated).firstOrNull { it.first == k }?.second ?: v
        if (isJson) {
            CliJson.printElement(out(), buildJsonObject {
                put("key", k)
                put("value", persisted)
            })
        } else {
            out().println("Updated $k=$persisted")
        }
        CliExitCodes.OK
    }
}

private fun configEntries(s: SettingsDto): List<Pair<String, String>> = listOf(
    "deviceName" to s.deviceName,
    "defaultProvider" to s.defaultProvider,
    "defaultModel" to s.defaultModel,
    "defaultThinkingLevel" to s.defaultThinkingLevel,
    "compactionTriggerPercent" to s.compactionTriggerPercent.toString(),
    "servePort" to s.servePort.toString(),
    "language" to s.language,
    "sendKey" to s.sendKey,
    "sendWhileRunning" to s.sendWhileRunning,
    "chatFontScale" to s.chatFontScale.toString(),
    "processDetail" to s.processDetail,
    "autoRetry" to s.autoRetry.toString(),
    "backgroundJobWake" to s.backgroundJobWake.toString(),
    "userNickname" to s.userNickname,
    "customSystemInstruction" to s.customSystemInstruction,
)

internal class RelayDevicesCommand : CliktCommand(name = "devices") {
    override fun help(context: Context): String = "List, rename, or revoke paired Relay devices."

    init {
        subcommands(
            RelayDevicesListCommand(),
            RelayDevicesRenameCommand(),
            RelayDevicesRevokeCommand(),
        )
    }

    override fun run() = Unit
}

private class RelayDevicesListCommand : SoraSubcommand("list") {
    override fun run() = runApi(needsRelay = true) { client, _ ->
        val devices = client.listRelayDevices()
        if (isJson) {
            CliJson.print(out(), ListSerializer(RelayDeviceDto.serializer()), devices)
        } else if (devices.isEmpty()) {
            out().println("No paired devices cached yet.")
        } else {
            devices.forEach { d ->
                val tag = if (d.isSelf) " [self]" else ""
                val hostTag = if (d.isSuperHost) " [super-host]" else ""
                val status = if (d.online) "online" else "offline"
                out().println("${d.deviceId}$tag$hostTag · ${d.name} (${d.platform}, $status, ${d.botCount} bots)")
            }
        }
        CliExitCodes.OK
    }
}

private class RelayDevicesRenameCommand : SoraSubcommand("rename") {
    private val deviceId by argument("deviceId", help = "Device ID")
    private val name by argument("name", help = "New display name")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.renameRelayDevice(deviceId.trim(), name.trim())
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Renamed device ${deviceId.trim()} -> '${name.trim()}'.")
        CliExitCodes.OK
    }
}

private class RelayDevicesRevokeCommand : SoraSubcommand("revoke") {
    private val deviceId by argument("deviceId", help = "Device ID to revoke")

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val res = client.revokeRelayDevice(deviceId.trim())
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res)
        else out().println("Revoked device ${deviceId.trim()}.")
        CliExitCodes.OK
    }
}

private fun SoraSubcommand.buildSaveCustomProviderRequest(
    id: String?,
    name: String,
    api: String,
    baseUrl: String,
    apiKey: String,
    clearApiKey: Boolean,
    headersRaw: List<String>,
    authHeader: Boolean,
    compatJson: String?,
    modelsJson: String?,
    modelIds: List<String>,
): SaveCustomProviderRequest {
    val models = when {
        modelsJson != null -> parseCustomModelsOrFail(modelsJson)
        modelIds.isNotEmpty() -> modelIds.map { CustomModelDto(id = it.trim(), name = it.trim()) }
        else -> emptyList()
    }
    return SaveCustomProviderRequest(
        id = id?.trim()?.takeIf { it.isNotEmpty() },
        name = name.trim(),
        api = api.trim(),
        baseUrl = baseUrl.trim(),
        apiKey = apiKey,
        clearApiKey = clearApiKey,
        headers = parseColonHeaders(headersRaw),
        authHeader = authHeader,
        compat = compatJson?.let { parseJsonObjectOrFail("--compat-json", it) },
        models = models,
    )
}

private fun SoraSubcommand.parseColonHeaders(items: List<String>): Map<String, String> = buildMap {
    items.forEach { raw ->
        val idx = raw.indexOf(':')
        if (idx <= 0) failUsage("Header must be formatted as Name:Value: '$raw'")
        put(raw.substring(0, idx).trim(), raw.substring(idx + 1).trim())
    }
}

private fun SoraSubcommand.parseJsonObjectOrFail(flag: String, raw: String): JsonObject =
    runCatching { CliJson.codec.parseToJsonElement(raw).jsonObject }
        .getOrElse { failUsage("Invalid $flag JSON object: ${it.message}") }

private fun SoraSubcommand.parseCustomModelsOrFail(raw: String): List<CustomModelDto> =
    runCatching { CliJson.codec.decodeFromString(ListSerializer(CustomModelDto.serializer()), raw) }
        .getOrElse { failUsage("Invalid --models-json array: ${it.message}") }
