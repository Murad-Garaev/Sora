package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.TextContent
import io.github.sadami3066.sora.sdk.coding.tools.DEFAULT_MAX_BYTES
import io.github.sadami3066.sora.sdk.coding.tools.formatSize
import io.github.sadami3066.sora.sdk.coding.tools.truncateHead
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Caps oversized text results at 50KB and writes complete output to a spill file so
 * large tool responses do not bloat the conversation transcript or context window.
 */
internal class ToolOutputSpillGuard(
    private val spillDir: File?,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
) : ToolExecutionHooks {
    override suspend fun afterToolResult(context: ToolResultContext): ToolResultDecision {
        val textBlocks = context.result.content.filterIsInstance<TextContent>()
        if (textBlocks.isEmpty()) return ToolResultDecision.Keep
        val combinedText = textBlocks.joinToString("\n") { it.text }
        val totalBytes = combinedText.encodeToByteArray().size
        val triggerLimit = if (context.toolName in SELF_BOUNDED_TOOLS) {
            maxBytes + SELF_BOUNDED_ALLOWANCE_BYTES
        } else {
            maxBytes
        }
        if (totalBytes <= triggerLimit) return ToolResultDecision.Keep

        val truncated = truncateHead(combinedText, maxLines = Int.MAX_VALUE, maxBytes = maxBytes)
        val preview = if (truncated.text.isEmpty()) {
            decodeUtf8Head(combinedText.encodeToByteArray(), maxBytes)
        } else {
            truncated.text
        }
        val spillPath = writeSpillFile(spillDir, context.toolName, combinedText)
        val notice = if (spillPath != null) {
            "[Output truncated to ${formatSize(maxBytes)} (was ${formatSize(totalBytes)}). Full output saved to $spillPath; inspect with read(offset/limit) or grep.]"
        } else {
            "[Output truncated to ${formatSize(maxBytes)} (was ${formatSize(totalBytes)}).]"
        }
        val newText = if (preview.isEmpty()) notice else "$preview\n\n$notice"
        val nonText = context.result.content.filter { it !is TextContent }
        val existingDetails = context.result.details as? JsonObject ?: JsonObject(emptyMap())
        val updatedDetails = if (spillPath != null) {
            JsonObject(existingDetails + ("fullOutputPath" to JsonPrimitive(spillPath)))
        } else {
            context.result.details
        }
        return ToolResultDecision.Replace(
            AgentToolResult(
                content = listOf(TextContent(newText)) + nonText,
                details = updatedDetails,
                structuredContent = context.result.structuredContent,
                usage = context.result.usage,
                isError = context.result.isError,
                terminate = context.result.terminate,
            ),
        )
    }

    private fun writeSpillFile(dir: File?, toolName: String, content: String): String? {
        if (dir == null) return null
        val safeTool = toolName.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "tool" }
        return runCatching {
            if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) return null
            val file = File(dir, "$safeTool-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.log")
            file.writeText(content, Charsets.UTF_8)
            pruneSpillFiles(dir)
            file.absolutePath
        }.getOrNull()
    }

    private fun pruneSpillFiles(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        var totalBytes = 0L
        files.forEachIndexed { index, file ->
            totalBytes += file.length()
            if (index >= MAX_SPILL_FILES || totalBytes > MAX_SPILL_TOTAL_BYTES) {
                runCatching { file.delete() }
            }
        }
    }

    private fun decodeUtf8Head(bytes: ByteArray, limit: Int): String {
        var end = minOf(bytes.size, limit).coerceAtLeast(0)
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
        return bytes.decodeToString(0, end)
    }

    companion object {
        private const val SELF_BOUNDED_ALLOWANCE_BYTES = 12 * 1024
        private const val MAX_SPILL_FILES = 30
        private const val MAX_SPILL_TOTAL_BYTES = 20L * 1024 * 1024
        private val SELF_BOUNDED_TOOLS = setOf("read", "bash", "grep", "ls", "find", "group_dir_read")
    }
}
