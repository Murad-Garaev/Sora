package io.github.sadami3066.sora.data

import io.github.sadami3066.sora.data.relay.DEVICE_MAX_CONCURRENT_UPLOADS
import io.github.sadami3066.sora.data.relay.DEVICE_MAX_TOTAL_UPLOAD_BYTES
import io.github.sadami3066.sora.data.relay.DEVICE_UPLOAD_STALE_MS
import io.github.sadami3066.sora.data.relay.DEVICE_UPLOAD_TMP_PREFIX
import io.github.sadami3066.sora.data.relay.DEVICE_UPLOAD_TMP_SUFFIX
import io.github.sadami3066.sora.data.relay.DeviceFileSystemHandler
import io.github.sadami3066.sora.data.relay.DeviceFsRoot
import io.github.sadami3066.sora.data.relay.RelayFrames
import io.github.sadami3066.sora.data.relay.RemoteFileChunkReadResult
import io.github.sadami3066.sora.data.relay.RemoteFileEntryDto
import io.github.sadami3066.sora.data.relay.RemoteFileException
import io.github.sadami3066.sora.data.relay.RemoteFileWriteChunkInput
import io.github.sadami3066.sora.data.relay.RemoteFileWriteChunkResult
import io.github.sadami3066.sora.data.relay.decodeBase64FileChunk
import io.github.sadami3066.sora.data.relay.encodeConflictMessage
import io.github.sadami3066.sora.data.relay.guessFileMimeType
import io.github.sadami3066.sora.data.relay.isReservedFileTempName
import io.github.sadami3066.sora.data.relay.uploadTempToken
import io.github.sadami3066.sora.runtime.host.HostAccess
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import okio.Path.Companion.toPath

internal class AndroidDeviceFileSystemHandler(
    private val privateHomeDir: File,
    private val hostFiles: HostFiles,
    private val storageMounts: StorageMountStore,
    private val stagingDir: File = File(privateHomeDir, ".device-fs-staging"),
    private val clock: () -> Long = System::currentTimeMillis,
) : DeviceFileSystemHandler {
    private val uploads = LinkedHashMap<String, ActiveUpload>()

    private data class ActiveUpload(
        val id: String,
        val normalizedPath: String,
        val tmpFile: File,
        var written: Long,
        val overwrite: Boolean,
        val expectedBaseSha256: String?,
        val digest: MessageDigest,
        var updatedAt: Long,
    )

    override fun roots(): List<DeviceFsRoot> {
        val out = ArrayList<DeviceFsRoot>()
        val seen = HashSet<String>()
        fun add(id: String, label: String, path: String, kind: String) {
            val norm = runCatching { RelayFrames.validateAbsoluteDevicePath(path) }.getOrNull() ?: return
            if (seen.add(norm)) {
                out += DeviceFsRoot(id = id, label = label, path = norm, kind = kind)
            }
        }

        add("sora", "N&M", privateHomeDir.absolutePath, "sora")

        val env = hostFiles.environment()
        if (env?.sharedStorageEnabled == true) {
            val sharedDir = File("/storage/emulated/0")
            if (sharedDir.isDirectory) {
                add("shared", "Shared", sharedDir.absolutePath, "shared")
            }
            for (mount in storageMounts.cached()) {
                add("mount:${mount.id}", mount.name, mount.path, "mount")
            }
        }
        if (env?.access == HostAccess.ROOT && env.capabilities.rootLinuxReady) {
            add("root", "/", "/", "root")
        }
        return out
    }

    override fun list(
        path: String?,
        query: String?,
        limit: Int,
        scopeRoot: String?,
    ): Pair<String, List<RemoteFileEntryDto>> {
        val currentRoots = roots()
        val cleanScope = normalizeScopeRoot(scopeRoot)
        val resolvedTarget = if (path.isNullOrBlank()) {
            val defaultPath = cleanScope ?: currentRoots.firstOrNull()?.path ?: privateHomeDir.absolutePath
            requireAuthorizedPath(defaultPath, currentRoots, cleanScope)
        } else {
            requireAuthorizedPath(path, currentRoots, cleanScope)
        }
        val dirFile = File(resolvedTarget)
        val meta = hostFiles.metadata(dirFile)
            ?: throw RemoteFileException("not_found", "Directory not found: $resolvedTarget")
        if (!meta.isDirectory) {
            throw RemoteFileException("bad_request", "Not a directory: $resolvedTarget")
        }
        val cleanQuery = query?.trim()?.lowercase().orEmpty()
        val effectiveLimit = limit.coerceIn(1, DeviceFileSystemHandler.DEFAULT_LIMIT)
        if (cleanQuery.isNotEmpty()) {
            return resolvedTarget to searchEntries(dirFile, currentRoots, cleanScope, cleanQuery, effectiveLimit)
        }
        val children = hostFiles.list(dirFile)
            ?: throw RemoteFileException("permission_denied", "Cannot read directory")
        val canonScope = cleanScope?.let { resolveCanonicalWithAncestor(File(it)) }
        val entries = children.asSequence()
            .filter { file ->
                val name = file.name
                name != ".DS_Store" && !isReservedFileTempName(name)
            }
            .filter { file ->
                if (canonScope == null) {
                    true
                } else {
                    val childCanon = resolveCanonicalWithAncestor(file)
                    childCanon != null && isInsideOrEqual(canonScope, childCanon)
                }
            }
            .mapNotNull { file -> toEntry(file) }
            .sortedWith(compareBy<RemoteFileEntryDto> { if (it.type == "directory") 0 else 1 }.thenBy { it.name.lowercase() })
            .take(effectiveLimit)
            .toList()
        return resolvedTarget to entries
    }

    override fun stat(path: String): RemoteFileEntryDto = stat(path, includeSha256 = false, scopeRoot = null)

    override fun stat(path: String, includeSha256: Boolean, scopeRoot: String?): RemoteFileEntryDto {
        val safePath = requireAuthorizedPath(path, scopeRoot = scopeRoot)
        assertNotReservedTemp(safePath)
        val target = File(safePath)
        val entry = toEntry(target)
            ?: throw RemoteFileException("not_found", "Path not found: $safePath")
        if (!includeSha256 || entry.type != "file" || entry.size > RelayFrames.MAX_FILE_TRANSFER_BYTES) return entry
        return entry.copy(sha256 = hostFiles.sha256(target))
    }

    override fun readChunk(path: String, offset: Long, length: Int, scopeRoot: String?): RemoteFileChunkReadResult {
        val safePath = requireAuthorizedPath(path, scopeRoot = scopeRoot)
        assertNotReservedTemp(safePath)
        if (offset < 0L) {
            throw RemoteFileException("bad_request", "offset must be a non-negative integer")
        }
        if (length < 1 || length > RelayFrames.MAX_FILE_CHUNK_BYTES) {
            val code = if (length > RelayFrames.MAX_FILE_CHUNK_BYTES) "payload_too_large" else "bad_request"
            throw RemoteFileException(code, "length must be between 1 and ${RelayFrames.MAX_FILE_CHUNK_BYTES}")
        }
        val target = File(safePath)
        val meta = hostFiles.metadata(target)
            ?: throw RemoteFileException("not_found", "File not found: $safePath")
        if (!meta.isRegularFile) {
            throw RemoteFileException("bad_request", "Path is not a file: $safePath")
        }
        val size = meta.size ?: 0L
        if (size > RelayFrames.MAX_FILE_TRANSFER_BYTES) {
            throw RemoteFileException("payload_too_large", "File exceeds maximum transfer size")
        }
        if (offset > size) {
            throw RemoteFileException("bad_request", "offset exceeds file size")
        }
        val toRead = minOf(length.toLong(), maxOf(0L, size - offset)).toInt()
        val slice = if (toRead > 0) {
            hostFiles.readRange(target, offset, toRead)
                ?: throw RemoteFileException("permission_denied", "Cannot read file: $safePath")
        } else {
            ByteArray(0)
        }
        return RemoteFileChunkReadResult(
            path = safePath,
            offset = offset,
            data = Base64.getEncoder().encodeToString(slice),
            size = size,
            eof = offset + slice.size >= size,
            mimeType = guessFileMimeType(safePath),
            binary = slice.any { it == 0.toByte() },
        )
    }

    @Synchronized
    override fun writeChunk(input: RemoteFileWriteChunkInput): RemoteFileWriteChunkResult {
        pruneStaleUploadsLocked()
        val safePath = requireAuthorizedPath(input.path, scopeRoot = input.scopeRoot)
        assertNotReservedTemp(safePath)
        if (input.offset < 0L) {
            throw RemoteFileException("bad_request", "offset must be a non-negative integer")
        }
        val chunk = decodeBase64FileChunk(input.data, input.eof)
        if (chunk.size > RelayFrames.MAX_FILE_CHUNK_BYTES) {
            throw RemoteFileException("payload_too_large", "chunk exceeds maximum byte size")
        }

        val targetFile = File(safePath)
        val upload = if (input.offset == 0L) {
            if (hostFiles.isDirectory(targetFile)) {
                throw RemoteFileException("bad_request", "Target path is a directory")
            }
            val existingMeta = hostFiles.metadata(targetFile)
            val effectiveOverwrite = if (input.createOnly == true) false else (input.overwrite != false)
            val normalizedBaseSha = input.expectedBaseSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            if (!effectiveOverwrite && existingMeta != null) {
                val actualSha = hostFiles.sha256(targetFile)
                val actualMtime = existingMeta.lastModifiedAtMillis ?: targetFile.lastModified()
                throw RemoteFileException(
                    "already_exists",
                    encodeConflictMessage("exists", actualSha, actualMtime, "File already exists: $safePath"),
                )
            }
            if (normalizedBaseSha != null) {
                if (existingMeta == null || !existingMeta.isRegularFile) {
                    throw RemoteFileException(
                        "conflict",
                        encodeConflictMessage("missing", null, 0L, "Target file no longer exists: $safePath"),
                    )
                }
                if ((existingMeta.size ?: 0L) > RelayFrames.MAX_FILE_TRANSFER_BYTES) {
                    throw RemoteFileException("payload_too_large", "Target file exceeds maximum transfer size")
                }
                val actualSha = hostFiles.sha256(targetFile)
                val actualMtime = existingMeta.lastModifiedAtMillis ?: targetFile.lastModified()
                if (actualSha != normalizedBaseSha) {
                    throw RemoteFileException(
                        "conflict",
                        encodeConflictMessage(
                            "mismatch",
                            actualSha,
                            actualMtime,
                            "Remote file was modified (sha256=$actualSha, modifiedAt=$actualMtime)",
                        ),
                    )
                }
            }
            val transferId = input.transferId?.trim()?.takeIf { it.isNotEmpty() } ?: UUID.randomUUID().toString()
            val existing = uploads[transferId]
            val existingBytes = if (existing != null) {
                if (existing.normalizedPath != safePath) {
                    throw RemoteFileException("conflict", "transferId is already in use for another file")
                }
                existing.written
            } else {
                0L
            }
            if (existing == null && uploads.size >= DEVICE_MAX_CONCURRENT_UPLOADS) {
                throw RemoteFileException("payload_too_large", "Too many concurrent uploads in progress")
            }
            val totalBuffered = uploads.values.sumOf { it.written } - existingBytes
            if (totalBuffered + chunk.size > DEVICE_MAX_TOTAL_UPLOAD_BYTES) {
                throw RemoteFileException("payload_too_large", "Active upload buffer limit exceeded")
            }
            if (existing != null) {
                cleanupUpload(existing)
                uploads.remove(transferId)
            }
            stagingDir.mkdirs()
            val safeToken = uploadTempToken(transferId)
            val tmpFile = File(stagingDir, "$DEVICE_UPLOAD_TMP_PREFIX$safeToken$DEVICE_UPLOAD_TMP_SUFFIX")
            FileOutputStream(tmpFile, false).close()
            ActiveUpload(
                id = transferId,
                normalizedPath = safePath,
                tmpFile = tmpFile,
                written = 0L,
                overwrite = effectiveOverwrite,
                expectedBaseSha256 = normalizedBaseSha,
                digest = MessageDigest.getInstance("SHA-256"),
                updatedAt = clock(),
            ).also { uploads[transferId] = it }
        } else {
            val transferId = input.transferId?.trim().orEmpty()
            if (transferId.isEmpty()) {
                throw RemoteFileException("bad_request", "transferId is required for non-zero offset")
            }
            val existing = uploads[transferId]
            if (existing == null || existing.normalizedPath != safePath) {
                throw RemoteFileException("not_found", "Upload session not found: $transferId")
            }
            if (input.offset != existing.written) {
                throw RemoteFileException("conflict", "Unexpected chunk offset ${input.offset}; expected ${existing.written}")
            }
            existing
        }

        if (upload.written + chunk.size > RelayFrames.MAX_FILE_TRANSFER_BYTES ||
            uploads.values.sumOf { it.written } + chunk.size > DEVICE_MAX_TOTAL_UPLOAD_BYTES
        ) {
            uploads.remove(upload.id)
            cleanupUpload(upload)
            throw RemoteFileException("payload_too_large", "file exceeds maximum transfer size")
        }

        try {
            if (chunk.isNotEmpty()) {
                FileOutputStream(upload.tmpFile, true).use { output -> output.write(chunk) }
                upload.digest.update(chunk)
                upload.written += chunk.size
            }
            upload.updatedAt = clock()
        } catch (failure: Exception) {
            uploads.remove(upload.id)
            cleanupUpload(upload)
            throw failure
        }

        if (!input.eof) {
            return RemoteFileWriteChunkResult(upload.id, upload.written, false)
        }

        uploads.remove(upload.id)
        val sha256 = upload.digest.digest().joinToString("") { "%02x".format(it) }
        val expected = input.expectedSha256?.trim()?.lowercase()
        if (!expected.isNullOrEmpty() && sha256 != expected) {
            cleanupUpload(upload)
            throw RemoteFileException("bad_request", "Uploaded file SHA-256 verification failed")
        }
        val existingFinal = hostFiles.metadata(targetFile)
        if (!upload.overwrite && existingFinal != null) {
            val actualSha = hostFiles.sha256(targetFile)
            val actualMtime = existingFinal.lastModifiedAtMillis ?: targetFile.lastModified()
            cleanupUpload(upload)
            throw RemoteFileException(
                "already_exists",
                encodeConflictMessage("exists", actualSha, actualMtime, "File already exists: $safePath"),
            )
        }
        val expectedBase = upload.expectedBaseSha256
        if (expectedBase != null) {
            if (existingFinal == null || !existingFinal.isRegularFile) {
                cleanupUpload(upload)
                throw RemoteFileException(
                    "conflict",
                    encodeConflictMessage("missing", null, 0L, "Target file no longer exists: $safePath"),
                )
            }
            if ((existingFinal.size ?: 0L) > RelayFrames.MAX_FILE_TRANSFER_BYTES) {
                cleanupUpload(upload)
                throw RemoteFileException("payload_too_large", "Target file exceeds maximum transfer size")
            }
            val actualSha = hostFiles.sha256(targetFile)
            val actualMtime = existingFinal.lastModifiedAtMillis ?: targetFile.lastModified()
            if (actualSha != expectedBase) {
                cleanupUpload(upload)
                throw RemoteFileException(
                    "conflict",
                    encodeConflictMessage(
                        "mismatch",
                        actualSha,
                        actualMtime,
                        "Remote file was modified during upload (sha256=$actualSha, modifiedAt=$actualMtime)",
                    ),
                )
            }
        }
        val writtenOk = try {
            upload.tmpFile.inputStream().use { inputStream ->
                hostFiles.write(targetFile, inputStream, RelayFrames.MAX_FILE_TRANSFER_BYTES)
            }
        } finally {
            cleanupUpload(upload)
        }
        if (!writtenOk) {
            throw RemoteFileException("permission_denied", "Cannot write file: $safePath")
        }
        val finalMtime = hostFiles.metadata(targetFile)?.lastModifiedAtMillis ?: targetFile.lastModified()
        return RemoteFileWriteChunkResult(upload.id, upload.written, true, upload.written, sha256, finalMtime)
    }

    @Synchronized
    override fun cancelWrite(transferId: String): Boolean {
        val cleanId = transferId.trim()
        if (cleanId.isEmpty()) return false
        val removed = uploads.remove(cleanId) ?: return false
        cleanupUpload(removed)
        return true
    }

    override fun mkdir(path: String, scopeRoot: String?): Pair<String, Boolean> {
        val safePath = requireAuthorizedPath(path, scopeRoot = scopeRoot)
        assertNotReservedTemp(safePath)
        val target = File(safePath)
        val existing = hostFiles.metadata(target)
        if (existing != null) {
            if (existing.isDirectory) return safePath to false
            throw RemoteFileException("already_exists", "A file already exists at $safePath")
        }
        if (!hostFiles.mkdir(target)) {
            throw RemoteFileException("permission_denied", "Cannot create directory: $safePath")
        }
        return safePath to true
    }

    override fun rename(from: String, to: String, scopeRoot: String?): Pair<String, String> {
        val currentRoots = roots()
        val cleanScope = normalizeScopeRoot(scopeRoot)
        val safeFrom = requireAuthorizedPath(from, currentRoots, cleanScope)
        val safeTo = requireAuthorizedPath(to, currentRoots, cleanScope)
        assertNotReservedTemp(safeFrom)
        assertNotReservedTemp(safeTo)
        if (safeFrom == "/" || currentRoots.any { it.path == safeFrom }) {
            throw RemoteFileException("permission_denied", "Cannot rename filesystem root")
        }
        val src = File(safeFrom)
        if (hostFiles.metadata(src) == null) {
            throw RemoteFileException("not_found", "Source not found: $safeFrom")
        }
        val dst = File(safeTo)
        if (hostFiles.metadata(dst) != null) {
            throw RemoteFileException("already_exists", "Destination already exists: $safeTo")
        }
        if (!hostFiles.rename(src, dst)) {
            throw RemoteFileException("permission_denied", "Cannot rename $safeFrom to $safeTo")
        }
        return safeFrom to safeTo
    }

    override fun delete(path: String, recursive: Boolean, scopeRoot: String?): Pair<Boolean, String> {
        val currentRoots = roots()
        val safePath = requireAuthorizedPath(path, currentRoots, scopeRoot)
        assertNotReservedTemp(safePath)
        if (safePath == "/" || currentRoots.any { it.path == safePath }) {
            throw RemoteFileException("permission_denied", "Cannot delete filesystem root")
        }
        val target = File(safePath)
        val meta = hostFiles.metadata(target)
            ?: throw RemoteFileException("not_found", "Path not found: $safePath")
        if (meta.symlinkTarget != null) {
            if (!hostFiles.delete(target)) {
                throw RemoteFileException("permission_denied", "Cannot delete $safePath")
            }
        } else if (meta.isDirectory) {
            val children = hostFiles.list(target).orEmpty()
            if (!recursive && children.isNotEmpty()) {
                throw RemoteFileException("conflict", "Directory is not empty: $safePath")
            }
            if (!deleteRecursivelyViaHostFiles(target)) {
                throw RemoteFileException("permission_denied", "Cannot delete $safePath")
            }
        } else if (!hostFiles.delete(target)) {
            throw RemoteFileException("permission_denied", "Cannot delete $safePath")
        }
        return true to safePath
    }

    @Synchronized
    override fun dispose() {
        val active = uploads.values.toList()
        uploads.clear()
        active.forEach(::cleanupUpload)
    }

    private fun deleteRecursivelyViaHostFiles(dir: File): Boolean {
        val dirMeta = hostFiles.metadata(dir) ?: return false
        if (dirMeta.symlinkTarget != null) {
            return hostFiles.delete(dir)
        }
        val children = hostFiles.list(dir).orEmpty()
        for (child in children) {
            val childMeta = hostFiles.metadata(child)
            if (childMeta?.symlinkTarget != null) {
                if (!hostFiles.delete(child)) return false
            } else if (childMeta?.isDirectory == true) {
                if (!deleteRecursivelyViaHostFiles(child)) return false
            } else if (!hostFiles.delete(child)) {
                return false
            }
        }
        return hostFiles.delete(dir)
    }

    private fun normalizeScopeRoot(scopeRoot: String?): String? {
        val raw = scopeRoot?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            RelayFrames.validateAbsoluteDevicePath(raw)
        } catch (err: IllegalArgumentException) {
            throw RemoteFileException("bad_request", err.message ?: "Invalid scopeRoot")
        }
    }

    private fun resolveCanonicalWithAncestor(target: File): String? {
        var probe: File? = target
        val trailing = ArrayList<String>()
        while (probe != null && hostFiles.metadata(probe) == null) {
            val name = probe.name
            if (name == "..") return null
            if (name.isNotEmpty() && name != ".") {
                trailing.add(name)
            }
            probe = probe.parentFile
        }
        if (probe == null) return null
        val canonBase = runCatching { hostFiles.canonical(probe)?.absolutePath }.getOrNull()
            ?.let { runCatching { RelayFrames.validateAbsoluteDevicePath(it) }.getOrNull() }
            ?: return null
        var acc = canonBase
        for (i in trailing.indices.reversed()) {
            val seg = trailing[i]
            acc = if (acc == "/") "/$seg" else "$acc/$seg"
        }
        return acc
    }

    private fun requireAuthorizedPath(
        rawPath: String,
        currentRoots: List<DeviceFsRoot> = roots(),
        scopeRoot: String? = null,
    ): String {
        val safePath = RelayFrames.validateAbsoluteDevicePath(rawPath)
        val cleanScope = normalizeScopeRoot(scopeRoot)
        if (cleanScope != null) {
            if (!isInsideOrEqual(cleanScope, safePath)) {
                throw RemoteFileException("permission_denied", "Path escapes permitted directory scope: $safePath")
            }
            val canonScope = resolveCanonicalWithAncestor(File(cleanScope))
                ?: throw RemoteFileException("permission_denied", "Cannot resolve permitted directory scope")
            val canonTarget = resolveCanonicalWithAncestor(File(safePath))
                ?: throw RemoteFileException("permission_denied", "Cannot resolve path within permitted scope")
            if (!isInsideOrEqual(canonScope, canonTarget)) {
                throw RemoteFileException("permission_denied", "Symlink target escapes permitted directory scope")
            }
        }

        val hasFullRoot = currentRoots.any { it.path == "/" }
        if (hasFullRoot) return safePath

        val isUnderRoot = currentRoots.any { root ->
            isInsideOrEqual(root.path, safePath)
        }
        if (!isUnderRoot) {
            throw RemoteFileException("permission_denied", "Path is outside authorized directories: $safePath")
        }
        // Fail-closed canonical check walking up to nearest existing ancestor when non-root
        val canonicalSafe = resolveCanonicalWithAncestor(File(safePath))
            ?: throw RemoteFileException("permission_denied", "Cannot resolve canonical path under authorized directories")
        val canonicalAllowed = currentRoots.any { root ->
            val canonRoot = resolveCanonicalWithAncestor(File(root.path)) ?: return@any false
            isInsideOrEqual(canonRoot, canonicalSafe)
        }
        if (!canonicalAllowed) {
            throw RemoteFileException("permission_denied", "Symlink target escapes authorized directory")
        }
        return safePath
    }

    private fun isInsideOrEqual(rootPath: String, targetPath: String): Boolean {
        val normRoot = rootPath.trimEnd('/').ifEmpty { "/" }
        if (normRoot == "/") return true
        return targetPath == normRoot || targetPath.startsWith("$normRoot/")
    }

    private fun toEntry(file: File): RemoteFileEntryDto? {
        val meta = hostFiles.metadata(file) ?: return null
        if (!meta.isDirectory && !meta.isRegularFile) return null
        val norm = runCatching { RelayFrames.validateAbsoluteDevicePath(file.absolutePath) }.getOrNull() ?: return null
        val name = file.name.ifBlank { norm }
        return RemoteFileEntryDto(
            name = name,
            path = norm,
            type = if (meta.isDirectory) "directory" else "file",
            size = if (meta.isDirectory) 0L else (meta.size ?: 0L),
            modifiedAt = meta.lastModifiedAtMillis ?: file.lastModified(),
            mimeType = if (meta.isDirectory) null else guessFileMimeType(name),
        )
    }

    private fun searchEntries(
        startDir: File,
        currentRoots: List<DeviceFsRoot>,
        scopeRoot: String?,
        needle: String,
        limit: Int,
    ): List<RemoteFileEntryDto> {
        val results = ArrayList<RemoteFileEntryDto>()
        val queue = ArrayDeque<File>()
        val visitedDirs = HashSet<String>()
        val canonScope = scopeRoot?.let { resolveCanonicalWithAncestor(File(it)) }
        resolveCanonicalWithAncestor(startDir)?.let { visitedDirs.add(it) }
        queue.addLast(startDir)
        var scannedDirs = 0
        while (queue.isNotEmpty() && results.size < limit && scannedDirs < 350) {
            val current = queue.removeFirst()
            scannedDirs += 1
            val children = hostFiles.list(current) ?: continue
            for (child in children) {
                val name = child.name
                if (name in SKIP_SEARCH_DIRS || name == ".DS_Store" || isReservedFileTempName(name)) continue
                val norm = runCatching { RelayFrames.validateAbsoluteDevicePath(child.absolutePath) }.getOrNull() ?: continue
                if (norm in SKIP_SEARCH_ABS_PATHS) continue
                if (!currentRoots.any { isInsideOrEqual(it.path, norm) }) continue
                if (canonScope != null) {
                    val canonChild = resolveCanonicalWithAncestor(child) ?: continue
                    if (!isInsideOrEqual(canonScope, canonChild)) continue
                }
                val meta = hostFiles.metadata(child) ?: continue
                if (meta.isDirectory && meta.symlinkTarget == null) {
                    val canonDir = resolveCanonicalWithAncestor(child) ?: norm
                    if (visitedDirs.add(canonDir)) {
                        queue.addLast(child)
                    }
                } else if (meta.isRegularFile && name.lowercase().contains(needle)) {
                    results += RemoteFileEntryDto(
                        name = name,
                        path = norm,
                        type = "file",
                        size = meta.size ?: 0L,
                        modifiedAt = meta.lastModifiedAtMillis ?: child.lastModified(),
                        mimeType = guessFileMimeType(name),
                    )
                    if (results.size >= limit) break
                }
            }
        }
        return results
    }

    private fun assertNotReservedTemp(normalizedPath: String) {
        if (normalizedPath.split('/').any(::isReservedFileTempName)) {
            throw RemoteFileException("permission_denied", "Reserved temporary upload name is not accessible")
        }
    }

    private fun pruneStaleUploadsLocked() {
        val cutoff = clock() - DEVICE_UPLOAD_STALE_MS
        val stale = uploads.entries.filter { it.value.updatedAt < cutoff }.toList()
        for ((key, entry) in stale) {
            uploads.remove(key)
            cleanupUpload(entry)
        }
    }

    private fun cleanupUpload(upload: ActiveUpload) {
        runCatching { upload.tmpFile.delete() }
    }

    private companion object {
        val SKIP_SEARCH_DIRS = setOf(".git", "node_modules", ".gradle", ".kotlin", "build", "dist", ".next", "target", "__pycache__")
        val SKIP_SEARCH_ABS_PATHS = setOf("/proc", "/sys", "/dev")
    }
}
