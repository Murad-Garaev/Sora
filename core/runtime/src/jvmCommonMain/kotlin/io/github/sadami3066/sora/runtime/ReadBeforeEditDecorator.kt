package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import java.util.Collections
import kotlinx.serialization.json.JsonPrimitive
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

internal data class FileReadStamp(
    val lastModifiedAtMillis: Long?,
    val sizeBytes: Long?,
)

/**
 * Per-session tracker of files read via the `read` tool so `edit` and overwriting `write`
 * cannot blindly clobber unread or externally modified files.
 */
internal class SessionFileReadTracker(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val entries: MutableMap<String, FileReadStamp> = Collections.synchronizedMap(
        object : LinkedHashMap<String, FileReadStamp>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FileReadStamp>?): Boolean =
                size > maxEntries
        },
    )

    fun record(canonicalKey: String, stamp: FileReadStamp) {
        entries[canonicalKey] = stamp
    }

    fun get(canonicalKey: String): FileReadStamp? = entries[canonicalKey]

    fun clear() {
        entries.clear()
    }

    companion object {
        private const val DEFAULT_MAX_ENTRIES = 512
    }
}

internal fun CodingTool.withReadBeforeEditGuard(
    fs: FileSystem,
    tracker: SessionFileReadTracker,
    enabled: Boolean = true,
): CodingTool {
    if (!enabled || (name != "read" && name != "edit" && name != "write")) return this
    val original = this
    val extraGuidelines = when (name) {
        "edit" -> listOf(
            "Always read a file with the read tool in the current session before calling edit; re-read if the file changed on disk.",
        )
        "write" -> listOf(
            "Read existing files before overwriting them with write; creating new files does not require a prior read.",
        )
        else -> emptyList()
    }
    return CodingTool(
        name = original.name,
        description = original.description,
        parameters = original.parameters,
        label = original.label,
        promptSnippet = original.promptSnippet,
        promptGuidelines = original.promptGuidelines.orEmpty() + extraGuidelines,
        prepareArguments = original.prepareArguments,
        executionMode = original.executionMode,
        execute = { id, args, signal, update ->
            val rawPath = (args["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            val resolved = rawPath?.takeIf { it.isNotEmpty() }?.let { resolveRegularFileTarget(fs, it) }

            if (name == "edit" && rawPath != null && resolved != null && resolved.existsRegularFile) {
                val previous = tracker.get(resolved.key)
                    ?: throw IllegalArgumentException(
                        "File has not been read in this session. Call read on $rawPath before editing.",
                    )
                if (resolved.stamp != null && previous != resolved.stamp) {
                    throw IllegalArgumentException(
                        "File changed on disk since it was last read. Call read on $rawPath again before editing.",
                    )
                }
            } else if (name == "write" && rawPath != null && resolved != null && resolved.existsRegularFile) {
                val previous = tracker.get(resolved.key)
                    ?: throw IllegalArgumentException(
                        "Existing file has not been read in this session. Call read on $rawPath before overwriting, or write to a new path.",
                    )
                if (resolved.stamp != null && previous != resolved.stamp) {
                    throw IllegalArgumentException(
                        "Existing file changed on disk since it was last read. Call read on $rawPath again before overwriting.",
                    )
                }
            }

            val result = original.execute(id, args, signal, update)
            if (result.isError != true && rawPath != null) {
                val after = resolveRegularFileTarget(fs, rawPath)
                if (after != null && after.existsRegularFile && after.stamp != null) {
                    tracker.record(after.key, after.stamp)
                }
            }
            result
        },
    )
}

private data class ResolvedFileState(
    val key: String,
    val existsRegularFile: Boolean,
    val stamp: FileReadStamp?,
)

private fun resolveRegularFileTarget(fs: FileSystem, rawPath: String): ResolvedFileState? {
    val path: Path = runCatching { rawPath.toPath(normalize = true) }.getOrNull() ?: return null
    val direct = runCatching { fs.metadataOrNull(path) }.getOrNull()
    if (direct == null) {
        return ResolvedFileState(
            key = path.toString(),
            existsRegularFile = false,
            stamp = null,
        )
    }
    val canonical = if (direct.symlinkTarget != null) {
        runCatching { fs.canonicalize(path) }.getOrDefault(path)
    } else {
        path
    }
    val meta = if (canonical == path) {
        direct
    } else {
        runCatching { fs.metadataOrNull(canonical) }.getOrDefault(direct)
    }
    val isRegular = meta?.isRegularFile == true
    return ResolvedFileState(
        key = canonical.toString(),
        existsRegularFile = isRegular,
        stamp = if (isRegular && meta != null) {
            FileReadStamp(
                lastModifiedAtMillis = meta.lastModifiedAtMillis,
                sizeBytes = meta.size,
            )
        } else {
            null
        },
    )
}
