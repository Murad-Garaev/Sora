package io.github.sadami3066.sora.runtime

import com.google.re2j.Pattern as Re2Pattern
import com.google.re2j.PatternSyntaxException as Re2PatternSyntaxException
import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.agent.ToolExecutionMode
import io.github.sadami3066.sora.sdk.ai.RequestAbortedException
import io.github.sadami3066.sora.sdk.ai.RunSignal
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.DEFAULT_MAX_BYTES
import io.github.sadami3066.sora.sdk.coding.tools.formatSize
import io.github.sadami3066.sora.sdk.coding.tools.textResult
import io.github.sadami3066.sora.sdk.coding.tools.truncateHead
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okio.BufferedSource
import okio.FileMetadata
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer

private const val LS_DEFAULT_LIMIT = 200
private const val LS_MAX_LIMIT = 500
private const val GREP_DEFAULT_LIMIT = 100
private const val GREP_MAX_LIMIT = 500
private const val FIND_DEFAULT_LIMIT = 200
private const val FIND_MAX_LIMIT = 1000
private const val MAX_SCAN_FILE_BYTES = 16L * 1024 * 1024
private const val MAX_GREP_SINGLE_LINE_BYTES = 64 * 1024
private const val MAX_GREP_LINE_CHARS = 500
private const val MAX_GREP_CONTEXT_LINES = 20
private const val MAX_WALK_FILES = 5000
private const val MAX_FIND_VISITED = 10000
private const val LINE_SIGNAL_CHECK_INTERVAL = 512
private const val BINARY_SNIFF_BYTES = 8192
private const val GREP_NEWLINE_BYTE = '\n'.code.toByte()
private const val GREP_TIMEOUT_MS = 15_000L
private val VIRTUAL_ROOT_DIRS = setOf("/proc", "/sys", "/dev", "/acct")
private val IGNORE_FILENAMES = listOf(".gitignore", ".ignore", ".fdignore")
private const val LS_TOOL_GUIDELINE = "Use ls to inspect a single directory; use find to locate files recursively by name."
private const val GREP_TOOL_GUIDELINE = "Use grep to search file contents instead of shell grep/rg; inspect truncated matches with read."
private const val FIND_TOOL_GUIDELINE = "Use find to locate files by path or filename glob pattern instead of shell find."

private val lsParameters: JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("path") {
            put("type", "string")
            put("description", "Explicit absolute directory path to list.")
        }
        putJsonObject("limit") {
            put("type", "integer")
            put("minimum", 1)
            put("maximum", LS_MAX_LIMIT)
            put("description", "Maximum number of entries to return (default: $LS_DEFAULT_LIMIT, max: $LS_MAX_LIMIT).")
        }
    }
    put("required", buildJsonArray { add("path") })
}

private val grepParameters: JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("pattern") {
            put("type", "string")
            put("description", "Search pattern (regex or literal string).")
        }
        putJsonObject("path") {
            put("type", "string")
            put("description", "Explicit absolute file or directory path to search.")
        }
        putJsonObject("glob") {
            put("type", "string")
            put("description", "Optional glob filter on file path/name, e.g. '*.kt' or '**/*.json'.")
        }
        putJsonObject("ignoreCase") {
            put("type", "boolean")
            put("description", "Case-insensitive search (default: false).")
        }
        putJsonObject("literal") {
            put("type", "boolean")
            put("description", "Treat pattern as literal string instead of regex (default: false).")
        }
        putJsonObject("context") {
            put("type", "integer")
            put("minimum", 0)
            put("maximum", MAX_GREP_CONTEXT_LINES)
            put("description", "Number of context lines before and after each match (default: 0).")
        }
        putJsonObject("limit") {
            put("type", "integer")
            put("minimum", 1)
            put("maximum", GREP_MAX_LIMIT)
            put("description", "Maximum number of matches to return (default: $GREP_DEFAULT_LIMIT, max: $GREP_MAX_LIMIT).")
        }
    }
    put("required", buildJsonArray {
        add("pattern")
        add("path")
    })
}

private val findParameters: JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("pattern") {
            put("type", "string")
            put("description", "Glob pattern to match file paths or names, e.g. '*.pdf', '**/*.kt', or '*backup*'.")
        }
        putJsonObject("path") {
            put("type", "string")
            put("description", "Explicit absolute directory path to search.")
        }
        putJsonObject("limit") {
            put("type", "integer")
            put("minimum", 1)
            put("maximum", FIND_MAX_LIMIT)
            put("description", "Maximum number of matching paths to return (default: $FIND_DEFAULT_LIMIT, max: $FIND_MAX_LIMIT).")
        }
    }
    put("required", buildJsonArray {
        add("pattern")
        add("path")
    })
}

internal fun soraLsTool(
    fs: FileSystem,
    supportsRootAccess: Boolean = false,
    spillDir: File? = null,
): CodingTool = CodingTool(
    name = "ls",
    description = if (supportsRootAccess) {
        "List entries in an explicit absolute directory path (supports Root access when enabled). Returns sorted absolute paths with '/' suffix for directories."
    } else {
        "List entries in an explicit absolute directory path. Returns sorted absolute paths with '/' suffix for directories."
    },
    parameters = lsParameters,
    label = "ls",
    promptSnippet = "List directory contents",
    promptGuidelines = listOf(ABSOLUTE_PATH_GUIDELINE, LS_TOOL_GUIDELINE),
    prepareArguments = { args -> prepareAbsolutePathArg(args) },
    executionMode = ToolExecutionMode.Parallel,
    execute = { _, args, signal, _ ->
        signal?.throwIfAborted()
        runQueryTool {
            val pathStr = requireAbsolutePath(args.queryRequiredString("path"))
            val limit = (args.queryIntOrNull("limit") ?: LS_DEFAULT_LIMIT).coerceIn(1, LS_MAX_LIMIT)
            val inputPath = pathStr.toPath(normalize = true)
            val resolved = resolveTargetPath(fs, inputPath)
                ?: throw IllegalArgumentException("Path not found: $pathStr")
            if (!resolved.metadata.isDirectory) {
                throw IllegalArgumentException("Not a directory: $pathStr")
            }
            val entries = try {
                fs.list(resolved.path)
            } catch (error: Throwable) {
                throw IllegalArgumentException("Cannot read directory: ${error.message ?: pathStr}")
            }
            val sorted = entries.sortedWith(compareBy { it.name.lowercase() })
            val prefix = pathStr.trimEnd('/')
            val results = mutableListOf<String>()
            var limitReached = false
            for (entry in sorted) {
                signal?.throwIfAborted()
                if (results.size >= limit) {
                    limitReached = true
                    break
                }
                val meta = runCatching { fs.metadataOrNull(entry) }.getOrNull()
                val suffix = if (meta?.isDirectory == true) "/" else ""
                results += "$prefix/${entry.name}$suffix"
            }
            if (results.isEmpty()) {
                textResult("(empty directory)")
            } else {
                val fullText = results.joinToString("\n")
                val truncation = truncateHead(fullText, maxLines = Int.MAX_VALUE, maxBytes = DEFAULT_MAX_BYTES)
                val spillPath = if (truncation.truncated) spillQueryOutput(spillDir, "ls", fullText) else null
                val notices = mutableListOf<String>()
                if (limitReached) notices += "$limit entries limit reached. Use limit=${(limit * 2).coerceAtMost(LS_MAX_LIMIT)} for more"
                if (truncation.truncated) notices += "${formatSize(DEFAULT_MAX_BYTES)} limit reached"
                if (spillPath != null) notices += "Full output: $spillPath"
                val output = if (notices.isEmpty()) truncation.text else truncation.text + "\n\n[" + notices.joinToString(". ") + "]"
                val details = buildJsonObject {
                    if (limitReached) put("entryLimitReached", limit)
                    spillPath?.let { put("fullOutputPath", it) }
                    if (truncation.truncated) {
                        putJsonObject("truncation") {
                            put("truncated", true)
                            truncation.truncatedBy?.let { put("truncatedBy", it) }
                        }
                    }
                }
                textResult(output, details.takeIf { it.isNotEmpty() })
            }
        }
    },
)

fun soraGrepTool(
    fs: FileSystem,
    maxScanFileBytes: Long = MAX_SCAN_FILE_BYTES,
    supportsRootAccess: Boolean = false,
    spillDir: File? = null,
    timeoutMs: Long = GREP_TIMEOUT_MS,
    clock: () -> Long = System::currentTimeMillis,
): CodingTool = CodingTool(
    name = "grep",
    description = if (supportsRootAccess) {
        "Search file contents in an explicit absolute path (supports Root access when enabled). Returns <absolute_path>:<line>: <text>. Respects .gitignore and skips binaries and kernel virtual filesystems."
    } else {
        "Search file contents in an explicit absolute path. Returns <absolute_path>:<line>: <text>. Respects .gitignore and skips binaries and kernel virtual filesystems."
    },
    parameters = grepParameters,
    label = "grep",
    promptSnippet = "Search file contents",
    promptGuidelines = listOf(ABSOLUTE_PATH_GUIDELINE, GREP_TOOL_GUIDELINE),
    prepareArguments = { args -> prepareAbsolutePathArg(args) },
    executionMode = ToolExecutionMode.Parallel,
    execute = { _, args, signal, _ ->
        signal?.throwIfAborted()
        runQueryTool {
            val pattern = args.queryRequiredString("pattern")
            val pathStr = requireAbsolutePath(args.queryRequiredString("path"))
            val globPattern = args.queryStringOrNull("glob")?.takeIf { it.isNotEmpty() }
            val ignoreCase = args.queryBooleanOrNull("ignoreCase") ?: false
            val literal = args.queryBooleanOrNull("literal") ?: false
            val contextLines = (args.queryIntOrNull("context") ?: 0).coerceIn(0, MAX_GREP_CONTEXT_LINES)
            val limit = (args.queryIntOrNull("limit") ?: GREP_DEFAULT_LIMIT).coerceIn(1, GREP_MAX_LIMIT)
            val resolved = resolveTargetPath(fs, pathStr.toPath(normalize = true))
                ?: throw IllegalArgumentException("Path not found: $pathStr")
            val matcher = buildPatternMatcher(pattern, ignoreCase, literal)
            val fileFilter = globPattern?.let { buildPathGlobMatcher(it) }
            val prefix = pathStr.trimEnd('/')
            val outputLines = mutableListOf<String>()
            val deadlineMs = clock() + timeoutMs.coerceAtLeast(1L)
            val stats = GrepScanStats()
            var matchCount = 0
            var linesTruncated = false
            var walkedLimitReached = false

            if (resolved.metadata.isDirectory) {
                walkedLimitReached = walkFilesBounded(
                    fs = fs,
                    root = resolved.path,
                    displayRoot = prefix,
                    maxFiles = MAX_WALK_FILES,
                    signal = signal,
                ) { file, displayPath, meta ->
                    if (clock() >= deadlineMs) {
                        stats.timedOut = true
                        return@walkFilesBounded false
                    }
                    val relative = displayPath.removePrefix("$prefix/").removePrefix("/")
                    if (fileFilter != null && !fileFilter(relative) && !fileFilter(displayPath)) {
                        return@walkFilesBounded true
                    }
                    val size = meta.size
                    if (size != null && size > maxScanFileBytes) {
                        stats.skippedOversizedFiles++
                        return@walkFilesBounded true
                    }
                    val scan = scanFileLines(
                        fs = fs,
                        file = file,
                        displayPath = displayPath,
                        matches = matcher,
                        contextLines = contextLines,
                        remaining = limit - matchCount,
                        deadlineMs = deadlineMs,
                        clock = clock,
                        signal = signal,
                        outputLines = outputLines,
                        stats = stats,
                    )
                    matchCount += scan.matchesAdded
                    if (scan.linesTruncated) linesTruncated = true
                    !stats.timedOut && matchCount < limit
                }
            } else {
                val size = resolved.metadata.size
                if (size != null && size > maxScanFileBytes) {
                    stats.skippedOversizedFiles++
                } else {
                    val scan = scanFileLines(
                        fs = fs,
                        file = resolved.path,
                        displayPath = pathStr,
                        matches = matcher,
                        contextLines = contextLines,
                        remaining = limit,
                        deadlineMs = deadlineMs,
                        clock = clock,
                        signal = signal,
                        outputLines = outputLines,
                        stats = stats,
                    )
                    matchCount += scan.matchesAdded
                    if (scan.linesTruncated) linesTruncated = true
                }
            }

            val diagNotes = stats.diagnosticNotes(maxScanFileBytes)
            if (matchCount == 0) {
                val extra = buildList {
                    addAll(diagNotes)
                    if (walkedLimitReached) add("stopped after $MAX_WALK_FILES files; narrow the search path")
                }
                val text = if (extra.isEmpty()) "No matches found" else "No matches found (${extra.joinToString("; ")})"
                textResult(text)
            } else {
                val matchLimitReached = matchCount >= limit
                val fullText = outputLines.joinToString("\n")
                val truncation = truncateHead(fullText, maxLines = Int.MAX_VALUE, maxBytes = DEFAULT_MAX_BYTES)
                val spillPath = if (truncation.truncated) spillQueryOutput(spillDir, "grep", fullText) else null
                val notices = mutableListOf<String>()
                if (matchLimitReached) notices += "$limit matches limit reached. Use limit=${(limit * 2).coerceAtMost(GREP_MAX_LIMIT)} for more, or refine pattern"
                if (walkedLimitReached) notices += "Scanned max $MAX_WALK_FILES files; narrow path to search deeper"
                notices.addAll(diagNotes)
                if (truncation.truncated) notices += "${formatSize(DEFAULT_MAX_BYTES)} limit reached"
                if (spillPath != null) notices += "Full output: $spillPath"
                if (linesTruncated) notices += "Some lines truncated to $MAX_GREP_LINE_CHARS chars. Use read to inspect full lines"
                val output = if (notices.isEmpty()) truncation.text else truncation.text + "\n\n[" + notices.joinToString(". ") + "]"
                val details = buildJsonObject {
                    if (matchLimitReached) put("matchLimitReached", limit)
                    if (linesTruncated) put("linesTruncated", true)
                    if (stats.skippedLongLines > 0) put("skippedLongLines", stats.skippedLongLines)
                    if (stats.skippedBinaryFiles > 0) put("skippedBinaryFiles", stats.skippedBinaryFiles)
                    if (stats.unreadableFiles > 0) put("unreadableFiles", stats.unreadableFiles)
                    if (stats.timedOut) put("timedOut", true)
                    spillPath?.let { put("fullOutputPath", it) }
                    if (truncation.truncated) {
                        putJsonObject("truncation") {
                            put("truncated", true)
                            truncation.truncatedBy?.let { put("truncatedBy", it) }
                        }
                    }
                }
                textResult(output, details.takeIf { it.isNotEmpty() })
            }
        }
    },
)

internal fun soraFindTool(
    fs: FileSystem,
    supportsRootAccess: Boolean = false,
    spillDir: File? = null,
): CodingTool = CodingTool(
    name = "find",
    description = if (supportsRootAccess) {
        "Find files by glob pattern under an explicit absolute directory path (supports Root access when enabled). Respects .gitignore and skips kernel virtual filesystems."
    } else {
        "Find files by glob pattern under an explicit absolute directory path. Respects .gitignore and skips kernel virtual filesystems."
    },
    parameters = findParameters,
    label = "find",
    promptSnippet = "Find files by pattern",
    promptGuidelines = listOf(ABSOLUTE_PATH_GUIDELINE, FIND_TOOL_GUIDELINE),
    prepareArguments = { args -> prepareAbsolutePathArg(args) },
    executionMode = ToolExecutionMode.Parallel,
    execute = { _, args, signal, _ ->
        signal?.throwIfAborted()
        runQueryTool {
            val pattern = args.queryRequiredString("pattern")
            val pathStr = requireAbsolutePath(args.queryRequiredString("path"))
            val limit = (args.queryIntOrNull("limit") ?: FIND_DEFAULT_LIMIT).coerceIn(1, FIND_MAX_LIMIT)
            val resolved = resolveTargetPath(fs, pathStr.toPath(normalize = true))
                ?: throw IllegalArgumentException("Path not found: $pathStr")
            val matcher = buildPathGlobMatcher(pattern)
            val prefix = pathStr.trimEnd('/')
            val results = mutableListOf<String>()
            var walkedLimitReached = false
            if (resolved.metadata.isDirectory) {
                walkedLimitReached = walkFilesBounded(
                    fs = fs,
                    root = resolved.path,
                    displayRoot = prefix,
                    maxFiles = MAX_FIND_VISITED,
                    signal = signal,
                ) { _, displayPath, _ ->
                    val relative = displayPath.removePrefix("$prefix/").removePrefix("/")
                    if (matcher(relative) || matcher(displayPath)) {
                        results += displayPath
                        results.size < limit
                    } else {
                        true
                    }
                }
            } else if (matcher(resolved.path.name) || matcher(pathStr)) {
                results += pathStr
            }

            if (results.isEmpty()) {
                val text = if (walkedLimitReached) {
                    "No files found matching pattern (stopped after $MAX_FIND_VISITED entries; narrow the path)"
                } else {
                    "No files found matching pattern"
                }
                textResult(text)
            } else {
                val limitReached = results.size >= limit
                val fullText = results.joinToString("\n")
                val truncation = truncateHead(fullText, maxLines = Int.MAX_VALUE, maxBytes = DEFAULT_MAX_BYTES)
                val spillPath = if (truncation.truncated) spillQueryOutput(spillDir, "find", fullText) else null
                val notices = mutableListOf<String>()
                if (limitReached) notices += "$limit results limit reached. Use limit=${(limit * 2).coerceAtMost(FIND_MAX_LIMIT)} for more, or refine pattern"
                if (walkedLimitReached) notices += "Scanned max $MAX_FIND_VISITED entries; narrow path to search deeper"
                if (truncation.truncated) notices += "${formatSize(DEFAULT_MAX_BYTES)} limit reached"
                if (spillPath != null) notices += "Full output: $spillPath"
                val output = if (notices.isEmpty()) truncation.text else truncation.text + "\n\n[" + notices.joinToString(". ") + "]"
                val details = buildJsonObject {
                    if (limitReached) put("resultLimitReached", limit)
                    spillPath?.let { put("fullOutputPath", it) }
                    if (truncation.truncated) {
                        putJsonObject("truncation") {
                            put("truncated", true)
                            truncation.truncatedBy?.let { put("truncatedBy", it) }
                        }
                    }
                }
                textResult(output, details.takeIf { it.isNotEmpty() })
            }
        }
    },
)

private suspend fun runQueryTool(block: suspend () -> AgentToolResult): AgentToolResult = try {
    block()
} catch (error: RequestAbortedException) {
    throw error
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    textResult(error.message ?: "Query failed", isError = true)
}

private data class ResolvedPathTarget(val path: Path, val metadata: FileMetadata)

private fun resolveTargetPath(fs: FileSystem, rawPath: Path): ResolvedPathTarget? {
    val direct = runCatching { fs.metadataOrNull(rawPath) }.getOrNull() ?: return null
    if (direct.symlinkTarget == null) return ResolvedPathTarget(rawPath, direct)
    val canonical = runCatching { fs.canonicalize(rawPath) }.getOrNull() ?: return ResolvedPathTarget(rawPath, direct)
    val targetMeta = runCatching { fs.metadataOrNull(canonical) }.getOrNull() ?: return ResolvedPathTarget(rawPath, direct)
    return ResolvedPathTarget(canonical, targetMeta)
}

private fun prepareAbsolutePathArg(args: JsonObject): JsonObject {
    val raw = args.queryStringOrNull("path")
        ?: throw IllegalArgumentException("path is required and must be an explicit absolute path")
    return JsonObject(args + ("path" to JsonPrimitive(requireAbsolutePath(raw))))
}

private suspend fun walkFilesBounded(
    fs: FileSystem,
    root: Path,
    displayRoot: String,
    maxFiles: Int,
    signal: RunSignal?,
    onFile: suspend (Path, String, FileMetadata) -> Boolean,
): Boolean {
    val canonicalRoot = runCatching { fs.canonicalize(root).toString() }.getOrNull() ?: root.toString()
    val allowVirtual = VIRTUAL_ROOT_DIRS.any { v ->
        canonicalRoot == v || canonicalRoot.startsWith("$v/")
    }
    var visitedCount = 0
    var stoppedByBudget = false

    suspend fun recurse(
        dir: Path,
        canonicalDir: String,
        displayDir: String,
        inheritedRules: List<IgnoreRule>,
        relBase: String,
    ): Boolean {
        signal?.throwIfAborted()
        val rawChildren = runCatching { fs.list(dir) }.getOrNull()?.sortedWith(compareBy { it.name.lowercase() })
            ?: return true
        val localRules = readIgnoreRulesFromChildren(fs, rawChildren, relBase)
        val effectiveRules = if (localRules.isEmpty()) inheritedRules else inheritedRules + localRules
        val dirs = mutableListOf<Triple<Path, String, String>>()
        val dirDisplays = mutableListOf<String>()
        for (child in rawChildren) {
            visitedCount++
            if (visitedCount % 64 == 0) signal?.throwIfAborted()
            if (visitedCount > maxFiles) {
                stoppedByBudget = true
                return false
            }
            val name = child.name
            if (name == ".git") continue
            val displayChild = if (displayDir.isEmpty()) "/$name" else "$displayDir/$name"
            val canonicalChild = if (canonicalDir == "/") "/$name" else "$canonicalDir/$name"
            if (!allowVirtual && (displayChild in VIRTUAL_ROOT_DIRS || canonicalChild in VIRTUAL_ROOT_DIRS)) continue
            val meta = runCatching { fs.metadataOrNull(child) }.getOrNull() ?: continue
            val relPath = if (relBase.isEmpty()) name else "$relBase/$name"
            if (isPathIgnored(effectiveRules, relPath, meta.isDirectory)) continue
            if (meta.isDirectory) {
                dirs += Triple(child, canonicalChild, relPath)
                dirDisplays += displayChild
            } else if (meta.isRegularFile) {
                if (!onFile(child, displayChild, meta)) return false
            }
        }
        for (i in dirs.indices) {
            val (subDir, subCanonical, subRel) = dirs[i]
            if (!recurse(subDir, subCanonical, dirDisplays[i], effectiveRules, subRel)) return false
        }
        return true
    }

    recurse(root, canonicalRoot.trimEnd('/').ifEmpty { "/" }, displayRoot, emptyList(), "")
    return stoppedByBudget
}

private data class IgnoreRule(
    val basePath: String,
    val regex: Regex,
    val negated: Boolean,
    val directoryOnly: Boolean,
    val basenameOnly: Boolean,
)

private fun readIgnoreRulesFromChildren(fs: FileSystem, children: List<Path>, basePath: String): List<IgnoreRule> {
    val byName = children.associateBy { it.name }
    val rules = mutableListOf<IgnoreRule>()
    for (ignoreName in IGNORE_FILENAMES) {
        val file = byName[ignoreName] ?: continue
        val text = runCatching { fs.read(file) { readUtf8() } }.getOrNull() ?: continue
        rules += parseIgnoreRules(text, basePath)
    }
    return rules
}

private fun parseIgnoreRules(text: String, basePath: String): List<IgnoreRule> {
    val rules = mutableListOf<IgnoreRule>()
    for (rawLine in text.split("\n")) {
        var line = rawLine.removeSuffix("\r").trimEnd(' ', '\t')
        if (line.isEmpty() || line.startsWith("#")) continue
        if (line.startsWith("\\#")) line = line.substring(1)
        var negated = false
        if (line.startsWith("!")) {
            negated = true
            line = line.substring(1)
        } else if (line.startsWith("\\!")) {
            line = line.substring(1)
        }
        if (line.isEmpty()) continue
        var directoryOnly = false
        if (line.endsWith("/")) {
            directoryOnly = true
            line = line.dropLast(1)
        }
        if (line.isEmpty()) continue
        val anchored = line.startsWith("/")
        val body = if (anchored) line.substring(1) else line
        if (body.isEmpty()) continue
        val basenameOnly = !anchored && !body.contains('/')
        rules += IgnoreRule(
            basePath = basePath,
            regex = Regex("^" + simpleGlobToRegex(body) + "$"),
            negated = negated,
            directoryOnly = directoryOnly,
            basenameOnly = basenameOnly,
        )
    }
    return rules
}

private fun isPathIgnored(rules: List<IgnoreRule>, relativePath: String, isDirectory: Boolean): Boolean {
    for (index in rules.indices.reversed()) {
        val rule = rules[index]
        if (rule.directoryOnly && !isDirectory) continue
        val target = if (rule.basenameOnly) {
            relativePath.substringAfterLast('/')
        } else {
            if (rule.basePath.isNotEmpty() && !relativePath.startsWith(rule.basePath + "/")) continue
            if (rule.basePath.isEmpty()) relativePath else relativePath.substring(rule.basePath.length + 1)
        }
        if (rule.regex.matches(target)) return !rule.negated
    }
    return false
}

private class GrepScanStats(
    var scannedFiles: Int = 0,
    var skippedBinaryFiles: Int = 0,
    var skippedOversizedFiles: Int = 0,
    var skippedLongLines: Int = 0,
    var unreadableFiles: Int = 0,
    var timedOut: Boolean = false,
) {
    fun diagnosticNotes(maxScanFileBytes: Long): List<String> = buildList {
        if (timedOut) {
            add("search timed out after ${GREP_TIMEOUT_MS / 1000}s across $scannedFiles file(s); narrow the path or glob")
        }
        if (skippedOversizedFiles > 0) {
            val maxBytes = maxScanFileBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            add("$skippedOversizedFiles file(s) skipped: larger than ${formatSize(maxBytes)}")
        }
        if (skippedLongLines > 0) {
            add("$skippedLongLines line(s) skipped: longer than ${formatSize(MAX_GREP_SINGLE_LINE_BYTES)}")
        }
        if (skippedBinaryFiles > 0) {
            add("$skippedBinaryFiles binary file(s) skipped")
        }
        if (unreadableFiles > 0) {
            add("$unreadableFiles unreadable file(s) skipped")
        }
    }
}

private class ScanOutcome(val matchesAdded: Int, val linesTruncated: Boolean)

private sealed interface BoundedLine {
    class Text(val value: String) : BoundedLine
    data object TooLong : BoundedLine
    data object Binary : BoundedLine
}

// Cap single-line buffering at 64KB before regex matching; Android ICU JNI crashes when handed huge lines via CharSequence.
private fun readBoundedLine(source: BufferedSource): BoundedLine? {
    if (source.exhausted()) return null
    val window = MAX_GREP_SINGLE_LINE_BYTES.toLong()
    val newlineIndex = source.indexOf(GREP_NEWLINE_BYTE, 0L, window + 1L)
    if (newlineIndex in 0L..window) {
        val bytes = source.readByteArray(newlineIndex)
        source.skip(1L)
        if (bytes.any { it == 0.toByte() }) return BoundedLine.Binary
        return BoundedLine.Text(bytes.decodeToString().removeSuffix("\r"))
    }
    if (source.buffer.size <= window) {
        val bytes = source.readByteArray(source.buffer.size)
        if (bytes.any { it == 0.toByte() }) return BoundedLine.Binary
        return BoundedLine.Text(bytes.decodeToString().removeSuffix("\r"))
    }
    val head = source.readByteArray(window)
    if (head.any { it == 0.toByte() }) return BoundedLine.Binary
    while (!source.exhausted()) {
        val nl = source.indexOf(GREP_NEWLINE_BYTE, 0L, window)
        if (nl >= 0L) {
            source.skip(nl + 1L)
            break
        }
        val chunk = minOf(source.buffer.size, window)
        if (chunk <= 0L) break
        source.skip(chunk)
    }
    return BoundedLine.TooLong
}

private suspend fun scanFileLines(
    fs: FileSystem,
    file: Path,
    displayPath: String,
    matches: (String) -> Boolean,
    contextLines: Int,
    remaining: Int,
    deadlineMs: Long,
    clock: () -> Long,
    signal: RunSignal?,
    outputLines: MutableList<String>,
    stats: GrepScanStats,
): ScanOutcome {
    if (remaining <= 0) return ScanOutcome(0, false)
    val source = try {
        fs.source(file).buffer()
    } catch (aborted: RequestAbortedException) {
        throw aborted
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        stats.unreadableFiles++
        return ScanOutcome(0, false)
    }
    val startOutputSize = outputLines.size
    val ring = ArrayDeque<Pair<Int, String>>()
    var afterRemaining = 0
    var lastEmitted = 0
    var added = 0
    var linesTruncated = false
    var binary = false
    var fileSkippedLongLines = 0
    try {
        val peek = source.peek()
        peek.request(BINARY_SNIFF_BYTES.toLong())
        val sniffBuffer = peek.buffer
        val sniffLimit = minOf(sniffBuffer.size, BINARY_SNIFF_BYTES.toLong())
        for (i in 0L until sniffLimit) {
            if (sniffBuffer[i] == 0.toByte()) {
                stats.skippedBinaryFiles++
                return ScanOutcome(0, false)
            }
        }
        var lineNumber = 0
        while (true) {
            val bounded = readBoundedLine(source) ?: break
            lineNumber++
            if (lineNumber % LINE_SIGNAL_CHECK_INTERVAL == 0) {
                signal?.throwIfAborted()
                if (clock() >= deadlineMs) {
                    stats.timedOut = true
                    break
                }
            }
            val line = when (bounded) {
                BoundedLine.Binary -> {
                    binary = true
                    break
                }
                BoundedLine.TooLong -> {
                    fileSkippedLongLines++
                    afterRemaining = 0
                    continue
                }
                is BoundedLine.Text -> bounded.value
            }
            val hit = if (added < remaining) matches(line) else false
            if (contextLines == 0) {
                if (!hit) continue
                val (text, cut) = truncateLineText(line)
                if (cut) linesTruncated = true
                outputLines += "$displayPath:$lineNumber: $text"
                added++
                if (added >= remaining) break
            } else {
                if (hit) {
                    for ((pendingNumber, pendingLine) in ring) {
                        if (pendingNumber <= lastEmitted) continue
                        val (text, cut) = truncateLineText(pendingLine)
                        if (cut) linesTruncated = true
                        outputLines += "$displayPath-$pendingNumber- $text"
                        lastEmitted = pendingNumber
                    }
                    val (text, cut) = truncateLineText(line)
                    if (cut) linesTruncated = true
                    outputLines += "$displayPath:$lineNumber: $text"
                    lastEmitted = lineNumber
                    added++
                    afterRemaining = contextLines
                    if (added >= remaining && afterRemaining <= 0) break
                } else if (afterRemaining > 0) {
                    val (text, cut) = truncateLineText(line)
                    if (cut) linesTruncated = true
                    outputLines += "$displayPath-$lineNumber- $text"
                    lastEmitted = lineNumber
                    afterRemaining--
                    if (added >= remaining && afterRemaining <= 0) break
                } else if (added >= remaining) {
                    break
                }
                ring.addLast(lineNumber to line)
                while (ring.size > contextLines) ring.removeFirst()
            }
        }
    } catch (aborted: RequestAbortedException) {
        throw aborted
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        while (outputLines.size > startOutputSize) outputLines.removeAt(outputLines.size - 1)
        stats.unreadableFiles++
        return ScanOutcome(0, false)
    } finally {
        runCatching { source.close() }
    }
    if (binary) {
        while (outputLines.size > startOutputSize) outputLines.removeAt(outputLines.size - 1)
        stats.skippedBinaryFiles++
        return ScanOutcome(0, false)
    }
    stats.scannedFiles++
    stats.skippedLongLines += fileSkippedLongLines
    return ScanOutcome(added, linesTruncated)
}

private fun truncateLineText(line: String): Pair<String, Boolean> {
    if (line.length <= MAX_GREP_LINE_CHARS) return line to false
    return line.take(MAX_GREP_LINE_CHARS) + "..." to true
}

private fun isPureLiteralPattern(pattern: String): Boolean =
    pattern.none { it in "\\.*+?()[]{}|^$" }

private fun buildPatternMatcher(
    pattern: String,
    ignoreCase: Boolean,
    literal: Boolean,
): (String) -> Boolean {
    if (literal || isPureLiteralPattern(pattern)) {
        return { line -> line.contains(pattern, ignoreCase = ignoreCase) }
    }
    val flags = if (ignoreCase) Re2Pattern.CASE_INSENSITIVE else 0
    val compiled = try {
        Re2Pattern.compile(pattern, flags)
    } catch (error: Re2PatternSyntaxException) {
        throw IllegalArgumentException(
            "Invalid regex pattern '$pattern': ${error.message}. Set literal=true for literal string search.",
        )
    }
    val matcher = compiled.matcher("")
    return { line -> matcher.reset(line).find() }
}

private fun buildPathGlobMatcher(pattern: String): (String) -> Boolean {
    if (pattern.isEmpty()) return { false }
    val trimmed = pattern.removePrefix("./")
    if (!trimmed.contains('/')) {
        val regex = Regex("^" + simpleGlobToRegex(trimmed) + "$")
        return { path -> regex.matches(path.substringAfterLast('/')) }
    }
    val body = trimmed.removePrefix("/")
    val effective = if (trimmed.startsWith("/") || body.startsWith("**/") || body == "**") body else "**/$body"
    val regex = Regex("^" + simpleGlobToRegex(effective) + "$")
    return { path -> regex.matches(path.removePrefix("/")) }
}

private fun simpleGlobToRegex(glob: String): String {
    val sb = StringBuilder()
    var i = 0
    while (i < glob.length) {
        val ch = glob[i]
        when {
            ch == '*' && i + 1 < glob.length && glob[i + 1] == '*' -> {
                if (i + 2 < glob.length && glob[i + 2] == '/') {
                    sb.append("(?:.*/)?")
                    i += 3
                } else {
                    sb.append(".*")
                    i += 2
                }
            }
            ch == '*' -> {
                sb.append("[^/]*")
                i++
            }
            ch == '?' -> {
                sb.append("[^/]")
                i++
            }
            ch == '[' -> {
                val close = findCharClassClose(glob, i + 1)
                if (close < 0) {
                    sb.append("\\[")
                    i++
                } else {
                    var content = glob.substring(i + 1, close)
                    if (content.startsWith("!")) content = "^" + content.substring(1)
                    sb.append('[').append(content).append(']')
                    i = close + 1
                }
            }
            ch == '{' -> {
                val close = findBraceClose(glob, i + 1)
                if (close < 0) {
                    sb.append("\\{")
                    i++
                } else {
                    val alternatives = splitBraceAlternatives(glob.substring(i + 1, close))
                    sb.append("(?:")
                    alternatives.forEachIndexed { idx, part ->
                        if (idx > 0) sb.append('|')
                        sb.append(simpleGlobToRegex(part))
                    }
                    sb.append(')')
                    i = close + 1
                }
            }
            ch in ".^$+()|\\" -> {
                sb.append('\\').append(ch)
                i++
            }
            else -> {
                sb.append(ch)
                i++
            }
        }
    }
    return sb.toString()
}

private fun findCharClassClose(glob: String, start: Int): Int {
    var i = start
    if (i < glob.length && (glob[i] == '!' || glob[i] == '^')) i++
    if (i < glob.length && glob[i] == ']') i++
    while (i < glob.length) {
        if (glob[i] == '\\' && i + 1 < glob.length) {
            i += 2
            continue
        }
        if (glob[i] == ']') return i
        i++
    }
    return -1
}

private fun findBraceClose(glob: String, start: Int): Int {
    var depth = 1
    var i = start
    while (i < glob.length) {
        when (glob[i]) {
            '\\' -> i += 2
            '{' -> {
                depth++
                i++
            }
            '}' -> {
                depth--
                if (depth == 0) return i
                i++
            }
            else -> i++
        }
    }
    return -1
}

private fun splitBraceAlternatives(body: String): List<String> {
    val parts = mutableListOf<String>()
    var braceDepth = 0
    var bracketDepth = 0
    var start = 0
    var i = 0
    while (i < body.length) {
        when (body[i]) {
            '\\' -> i += 2
            '[' -> {
                bracketDepth++
                i++
            }
            ']' -> {
                if (bracketDepth > 0) bracketDepth--
                i++
            }
            '{' -> {
                if (bracketDepth == 0) braceDepth++
                i++
            }
            '}' -> {
                if (bracketDepth == 0 && braceDepth > 0) braceDepth--
                i++
            }
            ',' -> {
                if (braceDepth == 0 && bracketDepth == 0) {
                    parts += body.substring(start, i)
                    start = i + 1
                }
                i++
            }
            else -> i++
        }
    }
    parts += body.substring(start)
    return parts
}

private fun JsonObject.queryStringOrNull(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.queryRequiredString(name: String): String =
    queryStringOrNull(name)?.takeIf { it.isNotEmpty() }
        ?: throw IllegalArgumentException("Missing required argument: $name")

private fun JsonObject.queryIntOrNull(name: String): Int? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt()

private fun JsonObject.queryBooleanOrNull(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.booleanOrNull

private const val MAX_SPILL_FILES = 30
private const val MAX_SPILL_TOTAL_BYTES = 20L * 1024 * 1024

internal fun spillQueryOutput(spillDir: File?, toolName: String, content: String): String? {
    val dir = spillDir ?: return null
    return runCatching {
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) return null
        val file = File(dir, "$toolName-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.log")
        file.writeText(content, Charsets.UTF_8)
        pruneSpillDirectory(dir)
        file.absolutePath
    }.getOrNull()
}

private fun pruneSpillDirectory(dir: File) {
    val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }?.sortedByDescending { it.lastModified() }
        ?: return
    var totalBytes = 0L
    files.forEachIndexed { index, file ->
        totalBytes += file.length()
        if (index >= MAX_SPILL_FILES || totalBytes > MAX_SPILL_TOTAL_BYTES) {
            runCatching { file.delete() }
        }
    }
}
