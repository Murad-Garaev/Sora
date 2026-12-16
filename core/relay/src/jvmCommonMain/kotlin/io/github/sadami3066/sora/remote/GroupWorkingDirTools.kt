package io.github.sadami3066.sora.remote

import io.github.sadami3066.sora.data.relay.RemoteCallCodes
import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.agent.ToolExecutionMode
import io.github.sadami3066.sora.sdk.ai.RunSignal
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.formatSize
import io.github.sadami3066.sora.sdk.coding.tools.textResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Provides 5 sandboxed remote file tools (`group_dir_*`) to a Group member bot whose
 * group shared working directory is hosted on a different device via Relay.
 */
object GroupWorkingDirTools {
    private const val DEFAULT_READ_BYTES = 50 * 1024L
    private const val MAX_READ_BYTES = 2L * 1024L * 1024L
    private const val DEFAULT_SEARCH_RESULTS = 50
    private const val MAX_SEARCH_RESULTS = 200
    private const val MAX_SEARCH_DIRS = 60

    fun build(
        remoteFileClient: RemoteFileClient,
        targetDeviceId: String,
        targetDeviceName: String,
        remoteRootPath: String,
        localCwd: String,
    ): List<CodingTool> {
        val cleanRoot = remoteRootPath.trim().trimEnd('/').ifEmpty { "/" }
        val hostLabel = targetDeviceName.trim().ifEmpty { "remote device" }
        return listOf(
            buildListTool(remoteFileClient, targetDeviceId, hostLabel, cleanRoot),
            buildSearchTool(remoteFileClient, targetDeviceId, hostLabel, cleanRoot),
            buildReadTool(remoteFileClient, targetDeviceId, hostLabel, cleanRoot),
            buildPullTool(remoteFileClient, targetDeviceId, hostLabel, cleanRoot, localCwd),
            buildPushTool(remoteFileClient, targetDeviceId, hostLabel, cleanRoot, localCwd),
        )
    }

    internal fun resolveRemotePath(remoteRootPath: String, relPath: String?): String {
        val cleanRoot = remoteRootPath.trim().trimEnd('/').ifEmpty { "/" }
        val raw = relPath?.trim().orEmpty()
        if (raw.isEmpty() || raw == ".") return cleanRoot
        require(!raw.contains('\u0000')) { "Invalid NUL byte in remote path" }
        require(!raw.startsWith('/') && !raw.startsWith('\\')) {
            "Path must be relative to the group working directory (leading slash not allowed): $raw"
        }
        require(!raw.contains('\\')) { "Backslashes are not allowed in relative path: $raw" }
        require(raw.length < 2 || !raw[0].isLetter() || raw[1] != ':') {
            "Drive-prefixed paths are not allowed: $raw"
        }
        val segments = raw.split('/').mapNotNull { seg ->
            when (seg) {
                "", "." -> null
                ".." -> throw IllegalArgumentException("Path traversal ('..') is not allowed: $raw")
                else -> seg
            }
        }
        if (segments.isEmpty()) return cleanRoot
        val joined = segments.joinToString("/")
        return if (cleanRoot == "/") "/$joined" else "$cleanRoot/$joined"
    }

    internal fun resolveLocalPath(localCwd: String, relPath: String, requireExists: Boolean = false): File {
        val raw = relPath.trim()
        require(raw.isNotEmpty()) { "localPath must not be empty" }
        require(!raw.contains('\u0000')) { "Invalid NUL byte in localPath" }
        require(!raw.startsWith('/') && !raw.startsWith('\\')) {
            "localPath must be relative to your workspace: $raw"
        }
        require(!raw.contains('\\')) { "Backslashes are not allowed in localPath: $raw" }
        require(raw.length < 2 || !raw[0].isLetter() || raw[1] != ':') {
            "Drive-prefixed paths are not allowed: $raw"
        }
        val segments = raw.split('/').mapNotNull { seg ->
            when (seg) {
                "", "." -> null
                ".." -> throw IllegalArgumentException("Path traversal ('..') is not allowed: $raw")
                else -> seg
            }
        }
        require(segments.isNotEmpty()) { "localPath must point to a file inside your workspace" }
        val rootCanon = File(localCwd).canonicalFile
        val rootPrefix = rootCanon.path.trimEnd(File.separatorChar) + File.separatorChar
        val targetCanon = File(rootCanon, segments.joinToString(File.separator)).canonicalFile
        require(targetCanon.path == rootCanon.path || targetCanon.path.startsWith(rootPrefix)) {
            "localPath escapes your workspace directory: $raw"
        }
        require(targetCanon.path != rootCanon.path) { "localPath must point to a file, not the workspace root" }
        if (requireExists) {
            require(targetCanon.isFile && targetCanon.canRead()) { "Local file not found or unreadable: $raw" }
        }
        return targetCanon
    }

    private fun buildListTool(
        client: RemoteFileClient,
        deviceId: String,
        hostLabel: String,
        remoteRoot: String,
    ): CodingTool = CodingTool(
        name = "group_dir_list",
        description = "List files and directories inside the remote group working directory on \"$hostLabel\" ($remoteRoot).",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "Optional relative subdirectory path inside the group working directory (empty or '.' for root).")
                }
            }
        },
        label = "group_dir_list",
        promptSnippet = "List remote group working directory",
        executionMode = ToolExecutionMode.Parallel,
        execute = { _, args, signal, _ ->
            signal?.throwIfAborted()
            val relPath = args.optString("path")
            val remotePath = resolveRemotePath(remoteRoot, relPath)
            val listing = when (val res = client.listDevice(deviceId, remotePath, limit = 500, scopeRoot = remoteRoot)) {
                is RemoteFileResult.Ok -> res.value
                is RemoteFileResult.Error -> failRemoteError(res, hostLabel, remotePath)
            }
            signal?.throwIfAborted()
            val text = buildString {
                appendLine("Group directory ($hostLabel): ${relPath?.ifBlank { "." } ?: "."} [${listing.path}]")
                if (listing.entries.isEmpty()) {
                    appendLine("(empty directory)")
                } else {
                    for (e in listing.entries) {
                        if (e.isDirectory) {
                            appendLine("[dir]  ${e.name}/")
                        } else {
                            appendLine("[file] ${e.name} (${formatSize(e.size)}, mtime=${e.modifiedAt})")
                        }
                    }
                }
            }
            textResult(text.trimEnd(), details = buildJsonObject { put("path", listing.path) })
        },
    )

    private fun buildSearchTool(
        client: RemoteFileClient,
        deviceId: String,
        hostLabel: String,
        remoteRoot: String,
    ): CodingTool = CodingTool(
        name = "group_dir_search",
        description = "Search file and directory names inside the remote group working directory on \"$hostLabel\" ($remoteRoot).",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("query") {
                    put("type", "string")
                    put("description", "Case-insensitive filename or relative path substring (e.g. 'UserService' or '.kt').")
                }
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "Optional relative subdirectory to start searching from (default '.').")
                }
                putJsonObject("maxResults") {
                    put("type", "integer")
                    put("description", "Maximum matching paths to return (default $DEFAULT_SEARCH_RESULTS, max $MAX_SEARCH_RESULTS).")
                }
            }
            put("required", buildJsonArray { add("query") })
        },
        label = "group_dir_search",
        promptSnippet = "Search files in remote group working directory",
        executionMode = ToolExecutionMode.Parallel,
        execute = { _, args, signal, _ ->
            signal?.throwIfAborted()
            val query = args.reqString("query")
            val relStart = args.optString("path")
            val startRemote = resolveRemotePath(remoteRoot, relStart)
            val maxResults = (args.optInt("maxResults") ?: DEFAULT_SEARCH_RESULTS).coerceIn(1, MAX_SEARCH_RESULTS)

            val queue = ArrayDeque<String>()
            queue.add(startRemote)
            val visited = HashSet<String>()
            val matches = mutableListOf<String>()
            var scannedDirs = 0

            while (queue.isNotEmpty() && scannedDirs < MAX_SEARCH_DIRS && matches.size < maxResults) {
                signal?.throwIfAborted()
                val dir = queue.removeFirst()
                if (!visited.add(dir)) continue
                scannedDirs += 1
                val listing = when (val res = client.listDevice(deviceId, dir, limit = 200, scopeRoot = remoteRoot)) {
                    is RemoteFileResult.Ok -> res.value
                    is RemoteFileResult.Error -> {
                        if (scannedDirs == 1) failRemoteError(res, hostLabel, dir)
                        continue
                    }
                }
                for (entry in listing.entries) {
                    val rel = entry.path.removePrefix(remoteRoot).trimStart('/')
                    if (entry.name.contains(query, ignoreCase = true) || rel.contains(query, ignoreCase = true)) {
                        matches += if (entry.isDirectory) "$rel/" else "$rel (${formatSize(entry.size)})"
                        if (matches.size >= maxResults) break
                    }
                    if (entry.isDirectory && visited.size + queue.size < MAX_SEARCH_DIRS && !entry.name.startsWith(".")) {
                        queue.addLast(entry.path)
                    }
                }
            }
            val text = if (matches.isEmpty()) {
                "No matches for \"$query\" under ${relStart?.ifBlank { "." } ?: "."} on \"$hostLabel\" (scanned $scannedDirs directories)."
            } else {
                buildString {
                    appendLine("Matches for \"$query\" on \"$hostLabel\" (${matches.size}):")
                    matches.forEach { appendLine("- $it") }
                    if (queue.isNotEmpty()) {
                        appendLine("(search capped at $scannedDirs directories / $maxResults results)")
                    }
                }.trimEnd()
            }
            textResult(text)
        },
    )

    private fun buildReadTool(
        client: RemoteFileClient,
        deviceId: String,
        hostLabel: String,
        remoteRoot: String,
    ): CodingTool = CodingTool(
        name = "group_dir_read",
        description = "Read a text file from the remote group working directory on \"$hostLabel\" along with its current sha256 and modifiedAt for safe concurrent edits.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "Relative file path inside the group working directory.")
                }
                putJsonObject("maxBytes") {
                    put("type", "integer")
                    put("description", "Optional byte limit to read (default 51200, max 2097152).")
                }
            }
            put("required", buildJsonArray { add("path") })
        },
        label = "group_dir_read",
        promptSnippet = "Read file and sha256 from remote group working directory",
        executionMode = ToolExecutionMode.Parallel,
        execute = { _, args, signal, _ ->
            signal?.throwIfAborted()
            val relPath = args.reqString("path")
            val remotePath = resolveRemotePath(remoteRoot, relPath)
            val maxBytes = (args.optLong("maxBytes") ?: DEFAULT_READ_BYTES).coerceIn(1024L, MAX_READ_BYTES)

            val stat = when (val st = client.statDevice(deviceId, remotePath, includeSha256 = true, scopeRoot = remoteRoot)) {
                is RemoteFileResult.Ok -> st.value
                is RemoteFileResult.Error -> failRemoteError(st, hostLabel, remotePath)
            }
            signal?.throwIfAborted()
            if (stat.isDirectory) {
                throw IllegalArgumentException("Path is a directory, use group_dir_list instead: $relPath")
            }
            val out = ByteArrayOutputStream()
            val verifyFull = stat.size <= maxBytes
            when (
                val dl = client.downloadDeviceToStream(
                    deviceId = deviceId,
                    remotePath = remotePath,
                    outputStream = out,
                    maxBytes = maxBytes,
                    verifySha256 = verifyFull,
                    scopeRoot = remoteRoot,
                )
            ) {
                is RemoteFileResult.Ok -> Unit
                is RemoteFileResult.Error -> failRemoteError(dl, hostLabel, remotePath)
            }
            signal?.throwIfAborted()
            val bytes = out.toByteArray()
            val sniffLimit = minOf(bytes.size, 4096)
            for (i in 0 until sniffLimit) {
                if (bytes[i].toInt() == 0) {
                    throw IllegalStateException("File appears to be binary ($relPath, ${stat.size} bytes). Use group_dir_pull to copy it into your local workspace instead.")
                }
            }
            val truncated = stat.size > bytes.size
            val content = decodeUtf8PrefixSafe(bytes)
            val header = buildString {
                appendLine("path: $relPath")
                appendLine("size: ${stat.size}")
                appendLine("modifiedAt: ${stat.modifiedAt}")
                appendLine("sha256: ${stat.sha256.orEmpty()}")
                if (truncated) {
                    appendLine("note: truncated to ${bytes.size} of ${stat.size} bytes")
                }
                appendLine("---")
                append(content)
            }
            textResult(
                header,
                details = buildJsonObject {
                    put("path", relPath)
                    put("size", stat.size)
                    put("modifiedAt", stat.modifiedAt)
                    stat.sha256?.let { put("sha256", it) }
                },
            )
        },
    )

    private fun buildPullTool(
        client: RemoteFileClient,
        deviceId: String,
        hostLabel: String,
        remoteRoot: String,
        localCwd: String,
    ): CodingTool = CodingTool(
        name = "group_dir_pull",
        description = "Download a file (up to 50 MB) from the remote group working directory on \"$hostLabel\" into your local workspace.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("remotePath") {
                    put("type", "string")
                    put("description", "Relative source path inside the remote group working directory.")
                }
                putJsonObject("localPath") {
                    put("type", "string")
                    put("description", "Relative destination path inside your local workspace.")
                }
            }
            put("required", buildJsonArray {
                add("remotePath")
                add("localPath")
            })
        },
        label = "group_dir_pull",
        promptSnippet = "Pull file from remote group working directory",
        execute = { _, args, signal, _ ->
            signal?.throwIfAborted()
            val relRemote = args.reqString("remotePath")
            val relLocal = args.reqString("localPath")
            val remotePath = resolveRemotePath(remoteRoot, relRemote)
            val localFile = resolveLocalPath(localCwd, relLocal, requireExists = false)

            val stat = when (val st = client.statDevice(deviceId, remotePath, includeSha256 = true, scopeRoot = remoteRoot)) {
                is RemoteFileResult.Ok -> st.value
                is RemoteFileResult.Error -> failRemoteError(st, hostLabel, remotePath)
            }
            signal?.throwIfAborted()
            if (stat.isDirectory) {
                throw IllegalArgumentException("Remote path is a directory: $relRemote")
            }
            if (stat.size > RemoteFileClient.MAX_TRANSFER_BYTES) {
                throw IllegalStateException("Remote file exceeds 50 MB transfer limit: $relRemote (${stat.size} bytes)")
            }

            val partFile = withContext(Dispatchers.IO) {
                localFile.parentFile?.mkdirs()
                File(localFile.parentFile, ".${localFile.name}.${System.nanoTime()}.part")
            }
            val downloadedBytes = try {
                val res = withContext(Dispatchers.IO) {
                    partFile.outputStream().buffered().use { out ->
                        client.downloadDeviceToStream(
                            deviceId = deviceId,
                            remotePath = remotePath,
                            outputStream = out,
                            maxBytes = RemoteFileClient.MAX_TRANSFER_BYTES,
                            verifySha256 = true,
                            scopeRoot = remoteRoot,
                        )
                    }
                }
                signal?.throwIfAborted()
                when (res) {
                    is RemoteFileResult.Ok -> {
                        withContext(Dispatchers.IO) {
                            try {
                                Files.move(
                                    partFile.toPath(),
                                    localFile.toPath(),
                                    StandardCopyOption.REPLACE_EXISTING,
                                    StandardCopyOption.ATOMIC_MOVE,
                                )
                            } catch (_: Exception) {
                                Files.move(
                                    partFile.toPath(),
                                    localFile.toPath(),
                                    StandardCopyOption.REPLACE_EXISTING,
                                )
                            }
                        }
                        res.value
                    }
                    is RemoteFileResult.Error -> {
                        withContext(Dispatchers.IO) { partFile.delete() }
                        failRemoteError(res, hostLabel, remotePath)
                    }
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.IO) { partFile.delete() }
                throw t
            }
            val localSha = stat.sha256 ?: withContext(Dispatchers.IO) { computeFileSha256Hex(localFile) }
            textResult(
                "Pulled $relRemote -> $relLocal ($downloadedBytes bytes, sha256=$localSha, modifiedAt=${stat.modifiedAt}).",
                details = buildJsonObject {
                    put("remotePath", relRemote)
                    put("localPath", relLocal)
                    put("bytes", downloadedBytes)
                    put("sha256", localSha)
                    put("modifiedAt", stat.modifiedAt)
                },
            )
        },
    )

    private fun buildPushTool(
        client: RemoteFileClient,
        deviceId: String,
        hostLabel: String,
        remoteRoot: String,
        localCwd: String,
    ): CodingTool = CodingTool(
        name = "group_dir_push",
        description = "Upload a file (up to 50 MB) from your local workspace to the remote group working directory on \"$hostLabel\" using SHA-256 optimistic locking.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("localPath") {
                    put("type", "string")
                    put("description", "Relative path to an existing file in your local workspace.")
                }
                putJsonObject("remotePath") {
                    put("type", "string")
                    put("description", "Relative destination path inside the remote group working directory.")
                }
                putJsonObject("baseSha256") {
                    put("type", "string")
                    put("description", "Expected SHA-256 hex digest obtained from group_dir_read or group_dir_pull when updating an existing file.")
                }
                putJsonObject("createOnly") {
                    put("type", "boolean")
                    put("description", "Set true when creating a brand new file so it fails if a file already exists at remotePath.")
                }
            }
            put("required", buildJsonArray {
                add("localPath")
                add("remotePath")
            })
        },
        label = "group_dir_push",
        promptSnippet = "Push local file to remote group working directory with optimistic lock",
        execute = { _, args, signal, _ ->
            signal?.throwIfAborted()
            val relLocal = args.reqString("localPath")
            val relRemote = args.reqString("remotePath")
            val baseSha256 = args.optString("baseSha256")
            val createOnly = args.optBoolean("createOnly") == true
            val localFile = resolveLocalPath(localCwd, relLocal, requireExists = true)
            val remotePath = resolveRemotePath(remoteRoot, relRemote)
            if (localFile.length() > RemoteFileClient.MAX_TRANSFER_BYTES) {
                throw IllegalStateException("Local file exceeds 50 MB transfer limit: $relLocal (${localFile.length()} bytes)")
            }

            val uploadRes = withContext(Dispatchers.IO) {
                localFile.inputStream().buffered().use { input ->
                    client.uploadDeviceWithLock(
                        deviceId = deviceId,
                        remotePath = remotePath,
                        inputStream = input,
                        totalBytes = localFile.length(),
                        overwrite = !createOnly,
                        expectedBaseSha256 = baseSha256,
                        createOnly = createOnly,
                        scopeRoot = remoteRoot,
                    )
                }
            }
            signal?.throwIfAborted()
            when (uploadRes) {
                is RemoteFileResult.Ok -> {
                    val info = uploadRes.value
                    textResult(
                        "Pushed $relLocal -> $relRemote (${info.written} bytes, sha256=${info.sha256.orEmpty()}, modifiedAt=${info.modifiedAt ?: 0L}).",
                        details = buildJsonObject {
                            put("localPath", relLocal)
                            put("remotePath", relRemote)
                            put("written", info.written)
                            info.sha256?.let { put("sha256", it) }
                            info.modifiedAt?.let { put("modifiedAt", it) }
                        },
                    )
                }
                is RemoteFileResult.Error -> {
                    val conflict = parseStructuredConflict(uploadRes.message)
                    if (conflict != null || uploadRes.code == "conflict" || uploadRes.code == "already_exists") {
                        val reason = conflict?.reason ?: uploadRes.code
                        val curSha = conflict?.sha256.orEmpty()
                        val curMtime = conflict?.modifiedAt
                        val detailMsg = conflict?.message ?: uploadRes.message
                        textResult(
                            buildString {
                                append("CONFLICT: Remote file \"$relRemote\" changed or already exists ($detailMsg). ")
                                append("reason=$reason")
                                if (curSha.isNotEmpty()) append(", currentSha256=$curSha")
                                if (curMtime != null) append(", currentModifiedAt=$curMtime")
                                append(". Inspect the remote file again using group_dir_read or group_dir_pull before re-applying your changes.")
                            },
                            details = buildJsonObject {
                                put("conflict", true)
                                put("reason", reason)
                                if (curSha.isNotEmpty()) put("currentSha256", curSha)
                                if (curMtime != null) put("currentModifiedAt", curMtime)
                            },
                            isError = true,
                        )
                    } else {
                        failRemoteError(uploadRes, hostLabel, remotePath)
                    }
                }
            }
        },
    )

    private data class ParsedConflict(
        val reason: String,
        val sha256: String?,
        val modifiedAt: Long?,
        val message: String,
    )

    private fun parseStructuredConflict(rawMessage: String): ParsedConflict? {
        if (!rawMessage.startsWith("CONFLICT|")) return null
        val parts = rawMessage.split('|', limit = 5)
        if (parts.size < 5) return null
        return ParsedConflict(
            reason = parts[1].trim(),
            sha256 = parts[2].trim().takeIf { it.isNotEmpty() },
            modifiedAt = parts[3].trim().toLongOrNull(),
            message = parts[4].trim(),
        )
    }

    private fun failRemoteError(
        err: RemoteFileResult.Error,
        hostLabel: String,
        targetPath: String,
    ): Nothing {
        if (err.code == RemoteCallCodes.NOT_CONNECTED ||
            err.code == "device_offline" ||
            err.code == "offline" ||
            err.code == "unreachable"
        ) {
            throw IllegalStateException(
                "host_offline: Group working directory host \"$hostLabel\" is currently offline and cannot be reached ($targetPath).",
            )
        }
        throw IllegalStateException("${err.code}: ${err.message}")
    }

    private fun computeFileSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun decodeUtf8PrefixSafe(bytes: ByteArray): String {
        var end = bytes.size
        if (end == 0) return ""
        var leadIndex = end - 1
        while (leadIndex >= 0 && (bytes[leadIndex].toInt() and 0xC0) == 0x80) {
            leadIndex--
        }
        if (leadIndex >= 0) {
            val leadByte = bytes[leadIndex].toInt() and 0xFF
            val expectedLen = when {
                (leadByte and 0x80) == 0 -> 1
                (leadByte and 0xE0) == 0xC0 -> 2
                (leadByte and 0xF0) == 0xE0 -> 3
                (leadByte and 0xF8) == 0xF0 -> 4
                else -> 1
            }
            if (leadIndex + expectedLen > end) end = leadIndex
        }
        return String(bytes, 0, end, Charsets.UTF_8)
    }

    private fun JsonObject.reqString(key: String): String =
        optString(key) ?: throw IllegalArgumentException("Missing required parameter '$key'")

    private fun JsonObject.optString(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.optInt(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.optLong(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.optBoolean(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}
