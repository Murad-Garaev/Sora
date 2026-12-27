package io.github.sadami3066.sora.host.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.file
import io.github.sadami3066.sora.host.server.DeviceFsRootsResponse
import io.github.sadami3066.sora.host.server.FsMkdirRequest
import io.github.sadami3066.sora.host.server.FsReadResponse
import io.github.sadami3066.sora.host.server.FsRenameRequest
import io.github.sadami3066.sora.host.server.FsSearchResponse
import io.github.sadami3066.sora.host.server.FsUploadRequest
import io.github.sadami3066.sora.host.server.GitDiffResponse
import io.github.sadami3066.sora.host.server.GitStatusResponse
import io.github.sadami3066.sora.host.server.HealthResponse
import io.github.sadami3066.sora.host.server.UploadWorkspaceFileRequest
import io.github.sadami3066.sora.host.server.UploadWorkspaceFileResponse
import io.github.sadami3066.sora.host.server.WorkspaceFileListResponse
import io.github.sadami3066.sora.host.server.WorkspaceFileReadResponse
import io.github.sadami3066.sora.host.server.WorkspaceSearchResponse
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class FsCommand : CliktCommand(name = "fs") {
    override fun help(context: Context): String = "Browse, read, upload, download, search, and diff files across local & remote workspaces or device roots."

    init {
        subcommands(
            FsRootsCommand(),
            FsLsCommand(),
            FsReadCommand(),
            FsDownloadCommand(),
            FsUploadCommand(),
            FsMkdirCommand(),
            FsMvCommand(),
            FsRmCommand(),
            FsSearchCommand(),
            FsGitStatusCommand(),
            FsGitDiffCommand(),
        )
    }

    override fun run() = Unit
}

private class FsRootsCommand : SoraSubcommand("roots") {
    private val deviceId by option("--device", help = "Optional remote device ID")

    override fun run() = runApi(needsRelay = !deviceId.isNullOrBlank()) { client, _ ->
        val res = client.listFsRoots(deviceId)
        if (isJson) {
            CliJson.print(out(), DeviceFsRootsResponse.serializer(), res)
        } else {
            res.roots.forEach { r -> out().println("${r.id} (${r.kind}) · ${r.label} -> ${r.path}") }
        }
        CliExitCodes.OK
    }
}

private class FsLsCommand : SoraSubcommand("ls") {
    private val botSelector by option("--bot", help = "Bot workspace ID or name")
    private val deviceId by option("--device", help = "Optional remote device ID")
    private val root by option("--root", help = "Device filesystem root")
    private val path by argument("path", help = "Relative path").optional()

    override fun run() = runApi(needsRelay = needsRelayForFs(holder, botSelector, deviceId)) { client, _ ->
        if (!botSelector.isNullOrBlank()) {
            val bot = resolveBotSelector(client, botSelector!!)
            val res = client.listBotFiles(bot.id, path)
            if (isJson) {
                CliJson.print(out(), WorkspaceFileListResponse.serializer(), res)
            } else {
                res.entries.forEach { e ->
                    val kind = if (e.isDirectory) "dir " else "file"
                    out().println("$kind ${e.path} (${e.sizeBytes}B)")
                }
            }
        } else {
            val r = root?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("Specify --bot <target> or --root <path>.")
            val res = client.listFs(deviceId, r, path)
            if (isJson) {
                CliJson.print(out(), io.github.sadami3066.sora.host.server.FsListResponse.serializer(), res)
            } else {
                res.entries.forEach { e ->
                    val kind = if (e.isDirectory) "dir " else "file"
                    out().println("$kind ${e.path} (${e.sizeBytes}B)")
                }
            }
        }
        CliExitCodes.OK
    }
}

private class FsReadCommand : SoraSubcommand("read") {
    private val botSelector by option("--bot", help = "Bot workspace ID or name")
    private val deviceId by option("--device", help = "Optional remote device ID")
    private val root by option("--root", help = "Device filesystem root")
    private val path by argument("path", help = "Relative path")

    override fun run() = runApi(needsRelay = needsRelayForFs(holder, botSelector, deviceId)) { client, _ ->
        if (!botSelector.isNullOrBlank()) {
            val bot = resolveBotSelector(client, botSelector!!)
            val res = client.readBotFile(bot.id, path)
            if (isJson) CliJson.print(out(), WorkspaceFileReadResponse.serializer(), res)
            else {
                if (res.isBinary) failRuntime("Binary file (${res.sizeBytes} bytes); use `fs download` instead.", code = "binary_file")
                out().print(res.content)
                if (res.content.isNotEmpty() && !res.content.endsWith("\n")) out().println()
            }
        } else {
            val r = root?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("Specify --bot <target> or --root <path>.")
            val res = client.readFs(deviceId, r, path)
            if (isJson) CliJson.print(out(), FsReadResponse.serializer(), res)
            else {
                if (res.isBinary) failRuntime("Binary file (${res.sizeBytes} bytes); use `fs download` instead.", code = "binary_file")
                out().print(res.content)
                if (res.content.isNotEmpty() && !res.content.endsWith("\n")) out().println()
            }
        }
        CliExitCodes.OK
    }
}

private class FsDownloadCommand : SoraSubcommand("download") {
    private val botSelector by option("--bot", help = "Bot workspace ID or name")
    private val deviceId by option("--device", help = "Optional remote device ID")
    private val root by option("--root", help = "Device filesystem root")
    private val remotePath by argument("remotePath", help = "Remote file path")
    private val outFile by option("--out", help = "Destination local file").file(canBeDir = false)

    override fun run() = runApi(needsRelay = needsRelayForFs(holder, botSelector, deviceId)) { client, _ ->
        val dest = outFile ?: failUsage("--out <file> is required.")
        val bytes = if (!botSelector.isNullOrBlank()) {
            val bot = resolveBotSelector(client, botSelector!!)
            client.downloadBotFileRaw(bot.id, remotePath, dest)
        } else {
            val r = root?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("Specify --bot <target> or --root <path>.")
            client.downloadFsRaw(deviceId, r, remotePath, dest)
        }
        if (isJson) {
            CliJson.printElement(out(), buildJsonObject {
                put("ok", true)
                put("path", dest.absolutePath)
                put("bytes", bytes)
            })
        } else {
            out().println("Downloaded $bytes bytes -> ${dest.absolutePath}")
        }
        CliExitCodes.OK
    }
}

private class FsUploadCommand : SoraSubcommand("upload") {
    private val botSelector by option("--bot", help = "Bot workspace ID or name")
    private val deviceId by option("--device", help = "Optional remote device ID")
    private val root by option("--root", help = "Device filesystem root")
    private val localFile by argument("localPath", help = "Local file to upload").file(mustExist = true, canBeDir = false)
    private val remotePath by argument("remotePath", help = "Destination relative path")
    private val overwrite by option("--overwrite", help = "Overwrite existing file").flag("--no-overwrite", default = true)

    override fun run() = runApi(needsRelay = needsRelayForFs(holder, botSelector, deviceId)) { client, _ ->
        val b64 = Base64.getEncoder().encodeToString(localFile.readBytes())
        val res = if (!botSelector.isNullOrBlank()) {
            val bot = resolveBotSelector(client, botSelector!!)
            client.uploadBotFile(
                bot.id,
                UploadWorkspaceFileRequest(path = remotePath, dataBase64 = b64, overwrite = overwrite),
            )
        } else {
            val r = root?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("Specify --bot <target> or --root <path>.")
            client.uploadFs(
                FsUploadRequest(root = r, path = remotePath, dataBase64 = b64, overwrite = overwrite, deviceId = deviceId),
            )
        }
        if (isJson) CliJson.print(out(), UploadWorkspaceFileResponse.serializer(), res)
        else out().println("Uploaded ${localFile.name} -> $remotePath")
        CliExitCodes.OK
    }
}

private class FsMkdirCommand : SoraSubcommand("mkdir") {
    private val botSelector by option("--bot", help = "Bot workspace ID or name")
    private val deviceId by option("--device", help = "Optional remote device ID")
    private val root by option("--root", help = "Device filesystem root")
    private val path by argument("path", help = "Directory path")

    override fun run() = runApi(needsRelay = needsRelayForFs(holder, botSelector, deviceId)) { client, _ ->
        val res = if (!botSelector.isNullOrBlank()) {
            val bot = resolveBotSelector(client, botSelector!!)
            client.mkdirBotFile(bot.id, path)
        } else {
            val r = root?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("Specify --bot <target> or --root <path>.")
            client.mkdirFs(FsMkdirRequest(root = r, path = path, deviceId = deviceId))
        }
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Created directory $path")
        CliExitCodes.OK
    }
}

private class FsMvCommand : SoraSubcommand("mv") {
    private val botSelector by option("--bot", help = "Bot workspace ID or name")
    private val deviceId by option("--device", help = "Optional remote device ID")
    private val root by option("--root", help = "Device filesystem root")
    private val from by argument("from", help = "Source path")
    private val to by argument("to", help = "Destination path")

    override fun run() = runApi(needsRelay = needsRelayForFs(holder, botSelector, deviceId)) { client, _ ->
        val res = if (!botSelector.isNullOrBlank()) {
            val bot = resolveBotSelector(client, botSelector!!)
            client.renameBotFile(bot.id, from, to)
        } else {
            val r = root?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("Specify --bot <target> or --root <path>.")
            client.renameFs(FsRenameRequest(root = r, from = from, to = to, deviceId = deviceId))
        }
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Moved $from -> $to")
        CliExitCodes.OK
    }
}

private class FsRmCommand : SoraSubcommand("rm") {
    private val botSelector by option("--bot", help = "Bot workspace ID or name")
    private val deviceId by option("--device", help = "Optional remote device ID")
    private val root by option("--root", help = "Device filesystem root")
    private val path by argument("path", help = "Path to delete")
    private val recursive by option("--recursive", "-r", help = "Delete directory recursively").flag(default = false)

    override fun run() = runApi(needsRelay = needsRelayForFs(holder, botSelector, deviceId)) { client, _ ->
        val res = if (!botSelector.isNullOrBlank()) {
            val bot = resolveBotSelector(client, botSelector!!)
            client.deleteBotFile(bot.id, path, recursive)
        } else {
            val r = root?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("Specify --bot <target> or --root <path>.")
            client.deleteFs(deviceId, r, path, recursive)
        }
        if (isJson) CliJson.print(out(), HealthResponse.serializer(), res) else out().println("Removed $path")
        CliExitCodes.OK
    }
}

private class FsSearchCommand : SoraSubcommand("search") {
    private val botSelector by option("--bot", help = "Bot workspace ID or name")
    private val deviceId by option("--device", help = "Optional remote device ID")
    private val root by option("--root", help = "Device filesystem root")
    private val basePath by option("--path", help = "Subdirectory to search in")
    private val query by argument("query", help = "Filename search query")

    override fun run() = runApi(needsRelay = needsRelayForFs(holder, botSelector, deviceId)) { client, _ ->
        if (!botSelector.isNullOrBlank()) {
            val bot = resolveBotSelector(client, botSelector!!)
            val res = client.searchBotFiles(bot.id, query, basePath)
            if (isJson) CliJson.print(out(), WorkspaceSearchResponse.serializer(), res)
            else res.entries.forEach { out().println(it.path) }
        } else {
            val r = root?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("Specify --bot <target> or --root <path>.")
            val res = client.searchFs(deviceId, r, query, basePath)
            if (isJson) CliJson.print(out(), FsSearchResponse.serializer(), res)
            else res.entries.forEach { out().println(it.path) }
        }
        CliExitCodes.OK
    }
}

private class FsGitStatusCommand : SoraSubcommand("git-status") {
    private val botSelector by option("--bot", help = "Bot workspace ID or name")
    private val root by option("--root", help = "Local filesystem root")

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(botSelector)) { client, _ ->
        val res = if (!botSelector.isNullOrBlank()) {
            val bot = resolveBotSelector(client, botSelector!!)
            client.getBotGitStatus(bot.id)
        } else {
            val r = root?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("Specify --bot <target> or --root <path>.")
            client.getFsGitStatus(r)
        }
        if (isJson) {
            CliJson.print(out(), GitStatusResponse.serializer(), res)
        } else if (!res.isGitRepo) {
            out().println("Not a git repository.")
        } else {
            out().println("branch: ${res.branch ?: "(detached)"}")
            res.files.forEach { f -> out().println("${f.indexStatus}${f.workTreeStatus} ${f.path}") }
        }
        CliExitCodes.OK
    }
}

private class FsGitDiffCommand : SoraSubcommand("git-diff") {
    private val botSelector by option("--bot", help = "Bot workspace ID or name")
    private val root by option("--root", help = "Local filesystem root")
    private val path by option("--path", help = "Optional file path")
    private val staged by option("--staged", help = "Show staged diff").flag(default = false)

    override fun run() = runApi(needsRelay = holder.selectorNeedsRelay(botSelector)) { client, _ ->
        val res = if (!botSelector.isNullOrBlank()) {
            val bot = resolveBotSelector(client, botSelector!!)
            client.getBotGitDiff(bot.id, path, staged)
        } else {
            val r = root?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("Specify --bot <target> or --root <path>.")
            client.getFsGitDiff(r, path, staged)
        }
        if (isJson) {
            CliJson.print(out(), GitDiffResponse.serializer(), res)
        } else {
            out().print(res.diff)
            if (res.diff.isNotEmpty() && !res.diff.endsWith("\n")) out().println()
        }
        CliExitCodes.OK
    }
}

internal class ArtifactCommand : CliktCommand(name = "artifact") {
    override fun help(context: Context): String = "Download presented artifacts from Bot sessions or Groups."

    init {
        subcommands(ArtifactFetchCommand())
    }

    override fun run() = Unit
}

private class ArtifactFetchCommand : SoraSubcommand("fetch") {
    private val sessionId by option("--session", help = "Bot session ID (or archive session key)")
    private val groupId by option("--group", help = "Group ID")
    private val botRef by option("--bot", help = "Bot ref (required with --group)")
    private val artifactId by option("--artifact-id", help = "Artifact ID")
    private val path by option("--path", help = "Artifact file path")
    private val name by option("--name", help = "Optional display filename")
    private val outFile by option("--out", help = "Local output path").file(canBeDir = false)

    override fun run() = runApi(needsRelay = true) { client, _ ->
        val dest = outFile ?: failUsage("--out <file> is required.")
        val bytes = when {
            !groupId.isNullOrBlank() -> {
                val g = resolveGroupSelector(client, groupId!!)
                val ref = botRef?.trim()?.takeIf { it.isNotEmpty() } ?: failUsage("--bot <botRef> is required with --group.")
                val aid = artifactId?.trim()?.takeIf { it.isNotEmpty() } ?: "_path"
                client.downloadGroupArtifact(g.id, ref, aid, path = path, name = name, destFile = dest)
            }
            !sessionId.isNullOrBlank() -> {
                if (path.isNullOrBlank() && artifactId.isNullOrBlank()) {
                    failUsage("Provide --path or --artifact-id with --session.")
                }
                client.downloadSessionArtifact(sessionId!!, path = path, artifactId = artifactId, destFile = dest)
            }
            else -> failUsage("Specify either --session <sid> or --group <gid> --bot <botRef>.")
        }
        if (isJson) {
            CliJson.printElement(out(), buildJsonObject {
                put("ok", true)
                put("path", dest.absolutePath)
                put("bytes", bytes)
            })
        } else {
            out().println("Saved artifact ($bytes bytes) -> ${dest.absolutePath}")
        }
        CliExitCodes.OK
    }
}

private fun needsRelayForFs(holder: ControllerHolder, botSelector: String?, deviceId: String?): Boolean =
    holder.selectorNeedsRelay(botSelector) || !deviceId.isNullOrBlank()
