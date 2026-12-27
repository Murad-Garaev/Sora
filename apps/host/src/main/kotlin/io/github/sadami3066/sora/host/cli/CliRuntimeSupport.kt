package io.github.sadami3066.sora.host.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.requireObject
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import io.github.sadami3066.sora.host.server.BotDto
import io.github.sadami3066.sora.host.server.DaemonApiClient
import io.github.sadami3066.sora.host.server.DaemonApiException
import io.github.sadami3066.sora.host.server.ImageAttachmentDto
import io.github.sadami3066.sora.host.server.ProjectGroupDto
import java.io.File
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object CliExitCodes {
    const val OK = 0
    const val RUNTIME_ERROR = 1
    const val USAGE_ERROR = 2
    const val UNAVAILABLE_OR_CONFLICT = 3
    const val TIMEOUT = 4
    const val QUESTION_REQUIRED = 5
}

enum class CliDaemonMode {
    AUTO,
    ATTACH,
    STANDALONE,
    ;

    companion object {
        fun parse(raw: String?): CliDaemonMode? {
            if (raw.isNullOrBlank()) return AUTO
            return when (raw.trim().lowercase()) {
                "auto" -> AUTO
                "attach", "daemon" -> ATTACH
                "standalone", "local", "no-daemon" -> STANDALONE
                else -> null
            }
        }
    }
}

enum class DaemonOrigin {
    ATTACHED,
    EPHEMERAL,
}

object CliOutputGuard {
    inline fun <T> withCleanStdout(
        enabled: Boolean,
        out: PrintStream,
        err: PrintStream,
        block: () -> T,
    ): T {
        if (!enabled || out !== System.out) return block()
        val original = System.out
        System.setOut(err)
        return try {
            block()
        } finally {
            System.setOut(original)
        }
    }
}

internal object CliJson {
    val codec: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun <T> print(out: PrintStream, serializer: SerializationStrategy<T>, value: T) {
        synchronized(out) {
            out.println(codec.encodeToString(serializer, value))
            out.flush()
        }
    }

    fun printElement(out: PrintStream, element: JsonElement) {
        synchronized(out) {
            out.println(element.toString())
            out.flush()
        }
    }

    fun emitError(
        err: PrintStream,
        jsonMode: Boolean,
        message: String,
        code: String? = null,
        exitCode: Int = CliExitCodes.RUNTIME_ERROR,
    ) {
        synchronized(err) {
            if (jsonMode) {
                val obj = buildJsonObject {
                    put("error", message)
                    if (!code.isNullOrBlank()) put("code", code)
                    put("exitCode", exitCode)
                }
                err.println(obj.toString())
            } else {
                err.println("Error: $message")
            }
            err.flush()
        }
    }
}

internal object CliStdin {
    fun hasPipedInput(hasArgs: Boolean): Boolean {
        if (System.console() != null) return false
        val fd0 = Path.of("/proc/self/fd/0")
        if (Files.exists(fd0)) {
            val target = runCatching { Files.readSymbolicLink(fd0).toString() }.getOrDefault("")
            if (target == "/dev/null") return false
            if (target.startsWith("pipe:")) return true
            val attrs = runCatching { Files.readAttributes(fd0, BasicFileAttributes::class.java) }.getOrNull()
            if (attrs != null && attrs.isRegularFile) return true
            if (target.startsWith("/dev/pts/") || target.startsWith("/dev/tty")) return false
        }
        return !hasArgs || runCatching { System.`in`.available() > 0 }.getOrDefault(false)
    }

    fun readPipedText(hasArgs: Boolean): String {
        if (!hasPipedInput(hasArgs)) return ""
        return System.`in`.bufferedReader(Charsets.UTF_8).readText().trim()
    }
}

internal object CliAttachments {
    private const val MAX_SINGLE_IMAGE_BYTES = 10L * 1024L * 1024L
    private const val MAX_TOTAL_IMAGE_BYTES = 20L * 1024L * 1024L
    private const val MAX_IMAGES = 8

    data class ExpandedPromptArgs(
        val text: String,
        val images: List<File>,
        val attachments: List<File>,
    )

    fun expandPromptTokens(
        args: List<String>,
        baseDir: File,
        explicitImages: List<File>,
        explicitAttachments: List<File>,
    ): ExpandedPromptArgs {
        val images = explicitImages.toMutableList()
        val attachments = explicitAttachments.toMutableList()
        val textParts = ArrayList<String>()
        for (raw in args) {
            if (raw.startsWith("@") && raw.length > 1) {
                val candidatePath = raw.substring(1)
                val file = File(candidatePath).let { if (it.isAbsolute) it else File(baseDir, candidatePath) }
                if (file.isFile && file.canRead()) {
                    if (isImageFile(file)) {
                        images.add(file)
                    } else {
                        attachments.add(file)
                    }
                    continue
                }
            }
            textParts.add(raw)
        }
        return ExpandedPromptArgs(
            text = textParts.joinToString(" ").trim(),
            images = images,
            attachments = attachments,
        )
    }

    fun isImageFile(file: File): Boolean = guessImageMime(file) != null

    fun guessImageMime(file: File): String? {
        val ext = file.extension.lowercase()
        val mime = when (ext) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> return null
        }
        if (!file.isFile || !file.canRead()) return mime
        val header = ByteArray(12)
        val read = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(0)
        if (read < 3) return null
        return if (matchesMagic(mime, header, read)) mime else null
    }

    fun encodeImages(files: List<File>): List<ImageAttachmentDto> {
        if (files.isEmpty()) return emptyList()
        if (files.size > MAX_IMAGES) {
            throw IllegalArgumentException("At most $MAX_IMAGES images can be attached per message.")
        }
        var totalBytes = 0L
        return files.map { file ->
            if (!file.isFile || !file.canRead()) {
                throw IllegalArgumentException("Image file not found or unreadable: ${file.path}")
            }
            val size = file.length()
            if (size <= 0L || size > MAX_SINGLE_IMAGE_BYTES) {
                throw IllegalArgumentException("Image must be between 1 B and 10 MB: ${file.path}")
            }
            totalBytes += size
            if (totalBytes > MAX_TOTAL_IMAGE_BYTES) {
                throw IllegalArgumentException("Total attached images exceed 20 MB limit.")
            }
            val bytes = file.readBytes()
            val mime = detectImageMimeFromBytes(file.extension.lowercase(), bytes)
                ?: throw IllegalArgumentException("Unsupported or invalid image file: ${file.path}")
            ImageAttachmentDto(
                data = Base64.getEncoder().encodeToString(bytes),
                mimeType = mime,
                name = file.name,
            )
        }
    }

    fun guessMime(file: File): String = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "pdf" -> "application/pdf"
        "json" -> "application/json"
        "txt", "log", "md", "csv", "yaml", "yml", "xml", "kt", "ts", "tsx", "js", "py", "sh" -> "text/plain"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }

    private fun detectImageMimeFromBytes(ext: String, bytes: ByteArray): String? {
        val candidate = when (ext) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> when {
                matchesMagic("image/png", bytes, bytes.size) -> "image/png"
                matchesMagic("image/jpeg", bytes, bytes.size) -> "image/jpeg"
                matchesMagic("image/gif", bytes, bytes.size) -> "image/gif"
                matchesMagic("image/webp", bytes, bytes.size) -> "image/webp"
                else -> return null
            }
        }
        return if (matchesMagic(candidate, bytes, bytes.size)) candidate else null
    }

    private fun matchesMagic(mime: String, bytes: ByteArray, len: Int): Boolean = when (mime) {
        "image/png" -> len >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        "image/jpeg" -> len >= 3 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        "image/gif" -> len >= 6 &&
            bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte()
        "image/webp" -> len >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        else -> false
    }
}

internal fun resolveBotSelector(client: DaemonApiClient, selector: String): BotDto {
    val clean = selector.trim()
    val bots = client.listBots()
    bots.firstOrNull { it.id == clean }?.let { return it }
    val remoteMatches = bots.filter { it.remoteBotId == clean }
    if (remoteMatches.size == 1) return remoteMatches.first()
    if (remoteMatches.size > 1) {
        val hints = remoteMatches.joinToString(", ") { "${it.id} (${it.deviceName ?: "remote"})" }
        throw IllegalArgumentException("Ambiguous remote bot '$clean'. Matches: $hints")
    }
    val nameMatches = bots.filter { it.name.equals(clean, ignoreCase = true) }
    if (nameMatches.size == 1) return nameMatches.first()
    if (nameMatches.size > 1) {
        val hints = nameMatches.joinToString(", ") { "${it.id} (${it.deviceName ?: "local"})" }
        throw IllegalArgumentException("Ambiguous bot name '$clean'. Use one of: $hints")
    }
    throw IllegalArgumentException("Bot not found: $clean")
}

internal fun resolveGroupSelector(
    client: DaemonApiClient,
    selector: String,
    refresh: Boolean = false,
): ProjectGroupDto {
    val clean = selector.trim()
    val groups = client.listGroups(refresh = refresh)
    groups.firstOrNull { it.id == clean }?.let { return it }
    val nameMatches = groups.filter { it.name.equals(clean, ignoreCase = true) }
    if (nameMatches.size == 1) return nameMatches.first()
    if (nameMatches.size > 1) {
        val hints = nameMatches.joinToString(", ") { it.id }
        throw IllegalArgumentException("Ambiguous group name '$clean'. Use one of: $hints")
    }
    throw IllegalArgumentException("Group not found: $clean")
}

internal abstract class SoraSubcommand(name: String) : CliktCommand(name = name) {
    protected val holder by requireObject<ControllerHolder>()
    private val localJson by option("--json", help = "Emit machine-readable JSON output")
        .flag(default = false)

    protected val isJson: Boolean
        get() = localJson || holder.jsonFlag

    protected fun out(): PrintStream = holder.env.out
    protected fun err(): PrintStream = holder.env.err

    protected fun runApi(
        needsRelay: Boolean = false,
        block: suspend (DaemonApiClient, DaemonOrigin) -> Int,
    ) {
        val code = CliOutputGuard.withCleanStdout(isJson, out(), err()) {
            try {
                runBlocking {
                    holder.withApiClient(needsRelay = needsRelay) { client, origin ->
                        block(client, origin)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (result: ProgramResult) {
                result.statusCode
            } catch (err: DaemonApiException) {
                val exit = err.toCliExitCode()
                CliJson.emitError(err(), isJson, err.message, code = err.code, exitCode = exit)
                exit
            } catch (err: IllegalArgumentException) {
                CliJson.emitError(
                    err(),
                    isJson,
                    err.message ?: "Invalid argument",
                    code = "invalid_argument",
                    exitCode = CliExitCodes.USAGE_ERROR,
                )
                CliExitCodes.USAGE_ERROR
            } catch (err: IOException) {
                CliJson.emitError(
                    err(),
                    isJson,
                    err.message ?: "I/O error",
                    code = "io_error",
                    exitCode = CliExitCodes.RUNTIME_ERROR,
                )
                CliExitCodes.RUNTIME_ERROR
            } catch (err: Exception) {
                CliJson.emitError(
                    err(),
                    isJson,
                    err.message ?: err::class.java.simpleName,
                    code = "runtime_error",
                    exitCode = CliExitCodes.RUNTIME_ERROR,
                )
                CliExitCodes.RUNTIME_ERROR
            }
        }
        if (code != 0) throw ProgramResult(code)
    }

    internal fun failUsage(message: String): Nothing {
        CliJson.emitError(err(), isJson, message, code = "usage_error", exitCode = CliExitCodes.USAGE_ERROR)
        throw ProgramResult(CliExitCodes.USAGE_ERROR)
    }

    internal fun failRuntime(message: String, code: String = "runtime_error", exitCode: Int = CliExitCodes.RUNTIME_ERROR): Nothing {
        CliJson.emitError(err(), isJson, message, code = code, exitCode = exitCode)
        throw ProgramResult(exitCode)
    }
}
