package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.sdk.ai.RequestAbortedException
import io.github.sadami3066.sora.sdk.coding.tools.CodingTool
import io.github.sadami3066.sora.sdk.coding.tools.textResult
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okio.FileSystem
import okio.Path.Companion.toPath

private const val MAX_PRESENTED_ITEMS = 4

private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "avif")
private val HTML_EXTENSIONS = setOf("html", "htm")
private val VIDEO_EXTENSIONS = setOf("mp4", "mov", "webm", "mkv", "m4v", "3gp")

data class PresentedMiniapp(
    val id: String,
    val name: String,
    val icon: String = "",
    val version: String = "",
    val entryPath: String? = null,
)

fun miniappLookup(store: MiniappStore): suspend (String) -> PresentedMiniapp? = { id ->
    when (val entry = store.load(id)) {
        is MiniappEntry.Valid -> entry.creation.let { creation ->
            PresentedMiniapp(
                id = creation.manifest.id,
                name = creation.manifest.name,
                icon = creation.manifest.icon,
                version = creation.manifest.version,
                entryPath = File(creation.directory, creation.manifest.entry)
                    .takeIf { it.isFile }
                    ?.absolutePath,
            )
        }

        else -> null
    }
}

private fun buildPresentParameters(miniappsEnabled: Boolean): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        putJsonObject("items") {
            put("type", "array")
            put("minItems", 1)
            put("maxItems", MAX_PRESENTED_ITEMS)
            put("description", "One to four finished works to deliver to the user")
            putJsonObject("items") {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("type") {
                        put("type", "string")
                        putJsonArray("enum") {
                            add(JsonPrimitive("file"))
                            add(JsonPrimitive("image"))
                            add(JsonPrimitive("video"))
                            add(JsonPrimitive("html"))
                            if (miniappsEnabled) add(JsonPrimitive("miniapp"))
                            add(JsonPrimitive("card"))
                        }
                        put(
                            "description",
                            if (miniappsEnabled) {
                                "file: any generated file; image: picture shown inline; video: clip shown with a cover and player; html: web page shown inline; miniapp: installed mini app; card: a card produced by a tool, shown when it adds value"
                            } else {
                                "file: any generated file; image: picture shown inline; video: clip shown with a cover and player; html: web page shown inline; card: a card produced by a tool, shown when it adds value"
                            },
                        )
                    }
                    putJsonObject("path") {
                        put("type", "string")
                        put(
                            "description",
                            "For file, image, video and html: explicit absolute filesystem path or bot-artifact:// URI",
                        )
                    }
                    putJsonObject("id") {
                        put("type", "string")
                        put(
                            "description",
                            if (miniappsEnabled) {
                                "For miniapp: miniapp id, from miniapp_load. For card: the card id shown in a tool result"
                            } else {
                                "For card: the card id shown in a tool result"
                            },
                        )
                    }
                    putJsonObject("title") {
                        put("type", "string")
                        put("description", "Optional display title")
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("type")) }
            }
        }
    }
    put("required", buildJsonArray { add(JsonPrimitive("items")) })
}

private val presentParametersAll: JsonObject = buildPresentParameters(miniappsEnabled = true)
private val presentParametersDesktop: JsonObject = buildPresentParameters(miniappsEnabled = false)

fun presentTool(
    miniappLookup: (suspend (String) -> PresentedMiniapp?)? = null,
    cardExists: ((String) -> Boolean)? = null,
    artifactResolver: (suspend (String) -> File?)? = null,
    miniappsEnabled: Boolean = true,
    fs: FileSystem = FileSystem.SYSTEM,
    session: () -> BoundSession?,
): CodingTool = CodingTool(
    name = "present",
    description = if (miniappsEnabled) {
        "Deliver finished work to the user: files, images, videos, web pages, installed miniapps, or a card produced by a tool. Use type=card with the id shown in a tool result when showing that card helps the answer; skip cards that add nothing to the text."
    } else {
        "Deliver finished work to the user: files, images, videos, web pages, or a card produced by a tool. Use type=card with the id shown in a tool result when showing that card helps the answer; skip cards that add nothing to the text."
    },
    parameters = if (miniappsEnabled) presentParametersAll else presentParametersDesktop,
    label = "present",
    promptSnippet = if (miniappsEnabled) {
        "Deliver finished work to the user: files, images, pages, miniapps, or cards from tool results"
    } else {
        "Deliver finished work to the user: files, images, pages, or cards from tool results"
    },
    execute = { _, args, signal, _ ->
        signal?.throwIfAborted()
        val bound = session()
        if (bound == null) {
            textResult("Session is not bound", isError = true)
        } else {
            try {
                val effectiveMiniappLookup = if (miniappsEnabled) miniappLookup else null
                val items = parsePresentedItems(args, File(bound.cwd), effectiveMiniappLookup, cardExists, artifactResolver, miniappsEnabled, fs)
                textResult(presentedItemsJson(items).toString())
            } catch (error: RequestAbortedException) {
                throw error
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                textResult(error.message ?: "invalid present arguments", isError = true)
            }
        }
    },
)

private suspend fun parsePresentedItems(
    args: JsonObject,
    cwd: File,
    miniappLookup: (suspend (String) -> PresentedMiniapp?)?,
    cardExists: ((String) -> Boolean)?,
    artifactResolver: (suspend (String) -> File?)?,
    miniappsEnabled: Boolean = true,
    fs: FileSystem = FileSystem.SYSTEM,
): List<JsonObject> {
    val items = args["items"] as? JsonArray
        ?: throw IllegalArgumentException("items must be an array")
    if (items.size !in 1..MAX_PRESENTED_ITEMS) {
        throw IllegalArgumentException("items needs 1..$MAX_PRESENTED_ITEMS entries")
    }
    return items.mapIndexed { index, element ->
        normalizeItem(index, element, cwd, miniappLookup, cardExists, artifactResolver, miniappsEnabled, fs)
    }
}

private suspend fun normalizeItem(
    index: Int,
    element: JsonElement,
    cwd: File,
    miniappLookup: (suspend (String) -> PresentedMiniapp?)?,
    cardExists: ((String) -> Boolean)?,
    artifactResolver: (suspend (String) -> File?)?,
    miniappsEnabled: Boolean = true,
    fs: FileSystem = FileSystem.SYSTEM,
): JsonObject {
    val item = element as? JsonObject
        ?: throw IllegalArgumentException("items[$index] must be an object")
    val type = item.argumentString("type")?.lowercase(Locale.US)
        ?: throw IllegalArgumentException("items[$index].type is required")
    val title = item.argumentString("title")
    return when (type) {
        "file" -> fileItem(index, item, cwd, title, PresentKind.FILE, artifactResolver, fs)
        "image" -> fileItem(index, item, cwd, title, PresentKind.IMAGE, artifactResolver, fs)
        "video" -> fileItem(index, item, cwd, title, PresentKind.VIDEO, artifactResolver, fs)
        "html" -> fileItem(index, item, cwd, title, PresentKind.HTML, artifactResolver, fs)
        "miniapp" -> if (miniappsEnabled) {
            miniappItem(index, item, title, miniappLookup)
        } else {
            throw IllegalArgumentException("presenting miniapp items is not available on this platform")
        }
        "card" -> cardItem(index, item, cardExists)
        else -> throw IllegalArgumentException(
            if (miniappsEnabled) {
                "items[$index].type must be one of file, image, video, html, miniapp, card"
            } else {
                "items[$index].type must be one of file, image, video, html, card"
            },
        )
    }
}

private fun cardItem(index: Int, item: JsonObject, cardExists: ((String) -> Boolean)?): JsonObject {
    val id = item.argumentString("id")
        ?: throw IllegalArgumentException("items[$index].id is required for card")
    if (cardExists != null && !cardExists(id)) {
        throw IllegalArgumentException(
            "card not found in this session: $id (use a tool call id from a completed tool result)",
        )
    }
    return buildJsonObject {
        put("type", "card")
        put("id", id)
        item.argumentString("title")?.let { put("title", it) }
    }
}

private enum class PresentKind(val json: String) {
    FILE("file"),
    IMAGE("image"),
    VIDEO("video"),
    HTML("html"),
}

private suspend fun fileItem(
    index: Int,
    item: JsonObject,
    cwd: File,
    title: String?,
    kind: PresentKind,
    artifactResolver: (suspend (String) -> File?)?,
    fs: FileSystem = FileSystem.SYSTEM,
): JsonObject {
    val rawPath = item.argumentString("path")
        ?: throw IllegalArgumentException("items[$index].path is required")
    val file = if (rawPath.startsWith(SuperRuntime.BOT_ARTIFACT_SCHEME)) {
        artifactResolver?.invoke(rawPath)
            ?: throw IllegalArgumentException("artifact not found: $rawPath")
    } else {
        artifactResolver?.invoke(rawPath) ?: resolvePresentedFile(rawPath, cwd)
    }
    val okioPath = file.absolutePath.toPath()
    val meta = runCatching { fs.metadataOrNull(okioPath) }.getOrNull()
    if (kind != PresentKind.FILE) {
        val extension = file.extension.lowercase(Locale.US)
        if (kind == PresentKind.IMAGE && extension !in IMAGE_EXTENSIONS) {
            throw IllegalArgumentException("items[$index].path is not an image: $rawPath")
        }
        if (kind == PresentKind.VIDEO && extension !in VIDEO_EXTENSIONS) {
            throw IllegalArgumentException("items[$index].path is not a video: $rawPath")
        }
        if (kind == PresentKind.HTML && extension !in HTML_EXTENSIONS) {
            throw IllegalArgumentException("items[$index].path is not an html page: $rawPath")
        }
        if (meta == null) {
            throw IllegalArgumentException("items[$index].path does not exist: $rawPath")
        }
    }
    if (meta == null) throw IllegalArgumentException("path does not exist: $rawPath")
    if (meta.isDirectory) {
        throw IllegalArgumentException("items[$index].path is a directory: $rawPath")
    }
    if (!meta.isRegularFile) {
        throw IllegalArgumentException("items[$index].path is not a regular file: $rawPath")
    }
    if (fs === FileSystem.SYSTEM && !file.canRead()) {
        throw IllegalArgumentException("path is not readable: $rawPath")
    }
    return buildJsonObject {
        put("type", kind.json)
        put("path", file.absolutePath)
        put("name", file.name.ifBlank { rawPath.substringAfterLast('/') })
        put("mime", mimeOf(file.name))
        title?.let { put("title", it) }
    }
}

private suspend fun miniappItem(
    index: Int,
    item: JsonObject,
    title: String?,
    miniappLookup: (suspend (String) -> PresentedMiniapp?)?,
): JsonObject {
    val id = item.argumentString("id")
        ?: throw IllegalArgumentException("items[$index].id is required for miniapp")
    if (miniappLookup == null) {
        throw IllegalArgumentException("presenting miniapp items is not available")
    }
    val miniapp = miniappLookup(id)
        ?: throw IllegalArgumentException("miniapp not found: $id")
    return buildJsonObject {
        put("type", "miniapp")
        put("id", miniapp.id)
        put("name", miniapp.name.ifBlank { id })
        miniapp.icon.trim().takeIf { it.isNotEmpty() }?.let { put("icon", it) }
        miniapp.version.trim().takeIf { it.isNotEmpty() }?.let { put("version", it) }
        miniapp.entryPath?.let { put("path", it) }
        title?.let { put("title", it) }
    }
}

private fun resolvePresentedFile(rawPath: String, cwd: File): File {
    return File(requireAbsolutePath(rawPath))
}

private fun presentedItemsJson(items: List<JsonObject>): JsonObject = buildJsonObject {
    putJsonArray("items") {
        items.forEach { item -> add(item) }
    }
}

private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    "bmp" -> "image/bmp"
    "heic" -> "image/heic"
    "heif" -> "image/heif"
    "avif" -> "image/avif"
    "txt", "log" -> "text/plain"
    "md", "markdown" -> "text/markdown"
    "json" -> "application/json"
    "xml" -> "application/xml"
    "yaml", "yml" -> "application/x-yaml"
    "toml" -> "application/toml"
    "csv" -> "text/csv"
    "html", "htm" -> "text/html"
    "css" -> "text/css"
    "js" -> "application/javascript"
    "pdf" -> "application/pdf"
    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    "mp4" -> "video/mp4"
    "mov" -> "video/quicktime"
    "webm" -> "video/webm"
    "mkv" -> "video/x-matroska"
    "m4v" -> "video/x-m4v"
    "3gp" -> "video/3gpp"
    "mp3" -> "audio/mpeg"
    else -> "application/octet-stream"
}

private fun JsonObject.argumentString(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
