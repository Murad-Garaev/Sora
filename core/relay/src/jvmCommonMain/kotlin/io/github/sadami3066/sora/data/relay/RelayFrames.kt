package io.github.sadami3066.sora.data.relay

import io.github.sadami3066.sora.runtime.GroupFeedPage
import io.github.sadami3066.sora.runtime.GroupMessage
import io.github.sadami3066.sora.runtime.GroupReply
import io.github.sadami3066.sora.runtime.GroupStore
import io.github.sadami3066.sora.runtime.ProjectGroup
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.QuestionOption
import io.github.sadami3066.sora.runtime.UserQuestion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal val RELAY_CAPABILITIES = listOf(
    "remote-bot",
    "bot-images",
    "bot-approval",
    "bot-live-sync",
    "bot-manage",
    "workspace-files",
    "bot-controls",
    "sync-events",
    "bot-capabilities",
    "bot-timers",
    "present-artifacts",
    "groups-v1",
    "memory-v3",
    "super-host",
    "mesh-v2",
    "device-fs",
    "remote-terminal",
)

internal val RELAY_CAPABILITIES_READONLY = listOf(
    "remote-bot",
    "bot-images",
    "bot-approval",
    "bot-live-sync",
    "sync-events",
    "groups-v1",
    "memory-v3",
    "mesh-v2",
)

data class RelayBotCapabilities(
    val skills: List<String> = emptyList(),
    val plugins: List<String> = emptyList(),
    val mcpServers: List<String> = emptyList(),
    val screenTools: Boolean = false,
    val miniappTools: Boolean = false,
    val browserTools: Boolean = false,
    val memoryScope: String? = null,
    val memoryDispatch: Boolean? = null,
    val disabledBaseTools: List<String> = emptyList(),
    val systemShell: String? = null,
)

data class RelayBot(
    val id: String,
    val name: String,
    val avatar: String? = null,
    val intro: String = "",
    val enabledInSuper: Boolean? = null,
    val busy: Boolean? = null,
    val lastMessagePreview: String? = null,
    val lastMessageAt: Long? = null,
    val capabilities: RelayBotCapabilities? = null,
    val customCwd: String? = null,
)

data class RelayDevice(
    val deviceId: String,
    val name: String,
    val platform: String,
    val online: Boolean,
    val lastSeen: Long,
    val bots: List<RelayBot>,
    val capabilities: List<String> = emptyList(),
)

data class RouteImagePart(
    val data: String,
    val mimeType: String,
)

data class ArchivedSessionSummaryDto(
    val archiveId: String,
    val archivedAt: Long,
    val messageCount: Int = 0,
    val preview: String = "",
)

data class RemoteFileEntryDto(
    val name: String,
    val path: String,
    val type: String,
    val size: Long,
    val modifiedAt: Long,
    val mimeType: String? = null,
    val sha256: String? = null,
)

data class RelaySyncEvent(
    val deviceId: String = "",
    val kind: String,
    val botId: String,
    val sessionId: String? = null,
    val busy: Boolean? = null,
    val pendingApprovals: Int? = null,
    val provider: String? = null,
    val modelId: String? = null,
    val thinkingLevel: String? = null,
    val lastMessagePreview: String? = null,
    val lastMessageAt: Long? = null,
    val ts: Long = System.currentTimeMillis(),
)

data class RemoteHistoryDto(
    val sessionId: String,
    val title: String?,
    val busy: Boolean,
    val messages: List<JsonObject>,
    val seq: Long?,
    val providerId: String? = null,
    val modelId: String? = null,
    val thinkingLevel: String? = null,
    val usage: io.github.sadami3066.sora.runtime.SessionUsage? = null,
)

sealed interface RelayServerFrame {
    data class HelloOk(
        val accountId: String,
        val devices: List<RelayDevice>,
        val memoryVersion: Long,
        val capabilities: List<String> = emptyList(),
        val superHost: RelaySuperHostInfo? = null,
        val profile: RelayUserProfile? = null,
        val groups: List<ProjectGroup>? = null,
    ) : RelayServerFrame

    data class Presence(
        val deviceId: String,
        val online: Boolean,
        val lastSeen: Long,
        val bots: List<RelayBot>?,
        val capabilities: List<String>? = null,
        val name: String? = null,
        val platform: String = "",
        val reconnected: Boolean = false,
    ) : RelayServerFrame

    data class DeviceRemoved(
        val deviceId: String,
        val reason: String,
        val replacedByDeviceId: String? = null,
    ) : RelayServerFrame

    data class Route(
        val id: String,
        val from: String,
        val method: String,
        val params: JsonObject,
    ) : RelayServerFrame

    data class RouteOk(
        val id: String,
        val result: JsonObject?,
    ) : RelayServerFrame

    data class RouteError(
        val id: String,
        val code: String,
        val message: String,
    ) : RelayServerFrame

    data class RouteEvent(
        val id: String,
        val seq: Long,
        val event: JsonObject,
    ) : RelayServerFrame

    data class MemoryChanged(val version: Long) : RelayServerFrame

    data class SuperHostChanged(
        val superHost: RelaySuperHostInfo?,
        val reason: String,
    ) : RelayServerFrame

    data class ProfileChanged(
        val profile: RelayUserProfile,
    ) : RelayServerFrame

    data class GroupsChanged(
        val groups: List<ProjectGroup>,
    ) : RelayServerFrame

    data class GroupMessageChanged(
        val groupId: String,
        val message: GroupMessage,
    ) : RelayServerFrame

    data class GroupReplyChanged(
        val groupId: String,
        val messageId: String,
        val reply: GroupReply,
    ) : RelayServerFrame

    data class SyncEvent(
        val deviceId: String,
        val kind: String,
        val botId: String,
        val sessionId: String? = null,
        val busy: Boolean? = null,
        val pendingApprovals: Int? = null,
        val provider: String? = null,
        val modelId: String? = null,
        val thinkingLevel: String? = null,
        val lastMessagePreview: String? = null,
        val lastMessageAt: Long? = null,
        val ts: Long = 0L,
    ) : RelayServerFrame {
        fun toEvent(): RelaySyncEvent = RelaySyncEvent(
            deviceId = deviceId,
            kind = kind,
            botId = botId,
            sessionId = sessionId,
            busy = busy,
            pendingApprovals = pendingApprovals,
            provider = provider,
            modelId = modelId,
            thinkingLevel = thinkingLevel,
            lastMessagePreview = lastMessagePreview,
            lastMessageAt = lastMessageAt,
            ts = ts,
        )
    }

    data object Pong : RelayServerFrame

    data class Unknown(val type: String) : RelayServerFrame
}

object RelayFrames {
    private const val PROTOCOL_VERSION = 2
    const val MAX_IMAGES = 4
    const val MAX_IMAGE_BASE64_CHARS = 2_000_000
    const val MAX_IMAGES_TOTAL_BASE64_CHARS = 2_900_000
    const val MAX_RELATIVE_PATH_LENGTH = 512
    const val MAX_DEVICE_PATH_LENGTH = 4096
    const val MAX_FILE_CHUNK_BYTES = 256 * 1024
    const val MAX_FILE_CHUNK_BASE64_CHARS = 360_000
    const val MAX_FILE_TRANSFER_BYTES = 50L * 1024L * 1024L
    const val MAX_AVATAR_DATA_URL_LENGTH = 65_536
    const val MAX_BOT_INTRO_LENGTH = 256
    private const val MAX_BOT_CAPABILITY_ITEMS = 64
    private const val MAX_BOT_CAPABILITY_NAME_LENGTH = 128
    val SYNC_EVENT_KINDS = setOf("sessions_changed", "bot_activity", "approval_changed", "model_changed", "capabilities_changed", "super_changed")
    private val ALLOWED_IMAGE_MIME_TYPES = setOf(
        "image/jpeg",
        "image/png",
        "image/webp",
        "image/gif",
    )

    fun hello(
        deviceId: String,
        platform: String,
        appVersion: String,
        bots: List<RelayBot>,
        capabilities: List<String> = RELAY_CAPABILITIES,
    ): JsonObject = buildJsonObject {
        put("type", "hello")
        put("protocolVersion", PROTOCOL_VERSION)
        put("deviceId", deviceId)
        put("platform", platform)
        put("appVersion", appVersion)
        put("bots", botsArray(bots))
        put("capabilities", stringsArray(capabilities))
    }

    fun route(id: String, to: String, method: String, params: JsonObject): JsonObject = buildJsonObject {
        put("type", "route")
        put("id", id)
        put("to", to)
        put("method", method)
        put("params", params)
    }

    fun routeOk(id: String, result: JsonObject): JsonObject = buildJsonObject {
        put("type", "route_ok")
        put("id", id)
        put("result", result)
    }

    fun routeError(id: String, code: String, message: String): JsonObject = buildJsonObject {
        put("type", "route_error")
        put("id", id)
        put("code", code)
        put("message", message)
    }

    fun routeEvent(id: String, seq: Long, event: JsonObject): JsonObject = buildJsonObject {
        put("type", "route_event")
        put("id", id)
        put("seq", seq)
        put("event", event)
    }

    fun terminalEvent(
        terminalId: String,
        kind: String,
        data: String? = null,
        exitCode: Int? = null,
    ): JsonObject = buildJsonObject {
        put("type", "terminal_event")
        put("terminalId", terminalId)
        put("kind", kind)
        data?.let { put("data", it) }
        exitCode?.let { put("exitCode", it) }
    }

    fun dispatchEvent(
        dispatchId: String,
        kind: String,
        payload: JsonObject? = null,
    ): JsonObject = buildJsonObject {
        put("type", "dispatch_event")
        put("dispatchId", dispatchId)
        put("kind", kind)
        payload?.let { put("payload", it) }
    }

    fun ping(): JsonObject = buildJsonObject { put("type", "ping") }

    fun syncEvent(
        kind: String,
        botId: String,
        sessionId: String? = null,
        busy: Boolean? = null,
        pendingApprovals: Int? = null,
        provider: String? = null,
        modelId: String? = null,
        thinkingLevel: String? = null,
        lastMessagePreview: String? = null,
        lastMessageAt: Long? = null,
        ts: Long = System.currentTimeMillis(),
    ): JsonObject = buildJsonObject {
        put("type", "sync_event")
        put("kind", kind)
        put("botId", botId)
        sessionId?.takeIf { it.isNotBlank() }?.let { put("sessionId", it) }
        busy?.let { put("busy", it) }
        pendingApprovals?.let { put("pendingApprovals", it) }
        provider?.takeIf { it.isNotBlank() }?.let { put("provider", it) }
        modelId?.takeIf { it.isNotBlank() }?.let { put("modelId", it) }
        thinkingLevel?.takeIf { it.isNotBlank() }?.let { put("thinkingLevel", it) }
        lastMessagePreview?.trim()?.take(120)?.takeIf { it.isNotEmpty() }?.let { put("lastMessagePreview", it) }
        lastMessageAt?.takeIf { it > 0L }?.let { put("lastMessageAt", it) }
        put("ts", ts)
    }

    fun validateRelativeWorkspacePath(raw: String, allowEmpty: Boolean = false): String {
        if (raw.isEmpty()) {
            if (allowEmpty) return ""
            throw IllegalArgumentException("path must not be empty")
        }
        if (raw.length > MAX_RELATIVE_PATH_LENGTH) {
            throw IllegalArgumentException("path exceeds maximum length")
        }
        if ('\u0000' in raw) {
            throw IllegalArgumentException("path contains null byte")
        }
        if ('\\' in raw) {
            throw IllegalArgumentException("path must use forward slashes")
        }
        if (':' in raw) {
            throw IllegalArgumentException("path must not contain colon")
        }
        if (raw.startsWith('/') || raw.endsWith('/')) {
            throw IllegalArgumentException("path must be relative without leading or trailing slash")
        }
        for (segment in raw.split('/')) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                throw IllegalArgumentException("path contains invalid segment")
            }
        }
        return raw
    }

    fun validateAbsoluteDevicePath(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("path must not be empty")
        }
        if (trimmed.length > MAX_DEVICE_PATH_LENGTH) {
            throw IllegalArgumentException("path exceeds maximum length")
        }
        if ('\u0000' in trimmed) {
            throw IllegalArgumentException("path contains null byte")
        }
        val slashNormalized = trimmed.replace('\\', '/')
        val winDriveMatch = WINDOWS_DRIVE_PATH_REGEX.matchEntire(slashNormalized)
        if (winDriveMatch != null) {
            val drive = winDriveMatch.groupValues[1].uppercase()
            val rest = winDriveMatch.groupValues[2]
            val segments = rest.split('/').filter { it.isNotEmpty() }
            for (segment in segments) {
                if (segment == "." || segment == "..") {
                    throw IllegalArgumentException("path traversal is not allowed")
                }
            }
            return if (segments.isEmpty()) "$drive:/" else "$drive:/${segments.joinToString("/")}"
        }
        if (!slashNormalized.startsWith('/')) {
            throw IllegalArgumentException("path must be absolute")
        }
        val segments = slashNormalized.split('/').filter { it.isNotEmpty() }
        for (segment in segments) {
            if (segment == "." || segment == "..") {
                throw IllegalArgumentException("path traversal is not allowed")
            }
        }
        return if (segments.isEmpty()) "/" else "/${segments.joinToString("/")}"
    }

    private val WINDOWS_DRIVE_PATH_REGEX = Regex("^([A-Za-z]):(?:/(.*))?$")

    fun detectImageMime(bytes: ByteArray): String? {
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return "image/jpeg"
        }
        if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) {
            return "image/png"
        }
        if (bytes.size >= 12 &&
            bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte() &&
            bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() && bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte()
        ) {
            return "image/webp"
        }
        return null
    }

    fun parse(raw: String): RelayServerFrame? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val json = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        return when (json.string("type")) {
            "hello_ok" -> RelayServerFrame.HelloOk(
                accountId = json.string("accountId").orEmpty(),
                devices = json["devices"].let(::parseDevices),
                memoryVersion = json["memoryVersion"]?.jsonPrimitive?.longOrNull ?: 0L,
                capabilities = parseStrings(json["capabilities"]),
                superHost = parseSuperHostInfo(json["superHost"]),
                profile = parseUserProfile(json["profile"]),
                groups = (json["groups"] as? JsonArray)?.let(::parseGroupsArray),
            )

            "presence" -> RelayServerFrame.Presence(
                deviceId = json.string("deviceId") ?: return null,
                online = json["online"]?.jsonPrimitive?.booleanOrNull ?: false,
                lastSeen = json["lastSeen"]?.jsonPrimitive?.longOrNull ?: 0L,
                bots = json["bots"]?.let(::parseBots),
                capabilities = json["capabilities"]?.let(::parseStrings),
                name = json.string("name")?.trim()?.takeIf { it.isNotEmpty() },
                platform = json.string("platform")?.trim().orEmpty(),
                reconnected = json["reconnected"]?.jsonPrimitive?.booleanOrNull ?: false,
            )

            "device_removed" -> RelayServerFrame.DeviceRemoved(
                deviceId = json.string("deviceId") ?: return null,
                reason = json.string("reason") ?: "revoked",
                replacedByDeviceId = json.string("replacedByDeviceId"),
            )

            "route" -> RelayServerFrame.Route(
                id = json.string("id") ?: return null,
                from = json.string("from").orEmpty(),
                method = json.string("method") ?: return null,
                params = json["params"] as? JsonObject ?: JsonObject(emptyMap()),
            )

            "route_ok" -> RelayServerFrame.RouteOk(
                id = json.string("id") ?: return null,
                result = json["result"] as? JsonObject,
            )

            "route_error" -> RelayServerFrame.RouteError(
                id = json.string("id") ?: return null,
                code = json.string("code").orEmpty(),
                message = json.string("message").orEmpty(),
            )

            "route_event" -> RelayServerFrame.RouteEvent(
                id = json.string("id") ?: return null,
                seq = json["seq"]?.jsonPrimitive?.longOrNull ?: 0L,
                event = json["event"] as? JsonObject ?: return null,
            )

            "memory_changed" -> RelayServerFrame.MemoryChanged(
                version = json["version"]?.jsonPrimitive?.longOrNull ?: 0L,
            )

            "super_host_changed" -> RelayServerFrame.SuperHostChanged(
                superHost = parseSuperHostInfo(json["superHost"]),
                reason = json.string("reason") ?: "switch",
            )

            "profile_changed" -> {
                val parsed = parseUserProfile(json["profile"]) ?: return null
                RelayServerFrame.ProfileChanged(profile = parsed)
            }

            "groups_changed" -> {
                val arr = json["groups"] as? JsonArray ?: return null
                RelayServerFrame.GroupsChanged(groups = parseGroupsArray(arr))
            }

            "group_message_changed" -> {
                val groupId = json.string("groupId") ?: return null
                val msgObj = json["message"] as? JsonObject ?: return null
                val msg = GroupStore.decodeMessage(msgObj) ?: return null
                RelayServerFrame.GroupMessageChanged(groupId = groupId, message = msg)
            }

            "group_reply_changed" -> {
                val groupId = json.string("groupId") ?: return null
                val messageId = json.string("messageId") ?: return null
                val replyObj = json["reply"] as? JsonObject ?: return null
                val reply = GroupStore.decodeReply(replyObj) ?: return null
                RelayServerFrame.GroupReplyChanged(groupId = groupId, messageId = messageId, reply = reply)
            }

            "sync_event" -> {
                val deviceId = json.string("deviceId") ?: return null
                val kind = json.string("kind")?.takeIf { it in SYNC_EVENT_KINDS } ?: return null
                val botId = json.string("botId") ?: return null
                RelayServerFrame.SyncEvent(
                    deviceId = deviceId,
                    kind = kind,
                    botId = botId,
                    sessionId = json.string("sessionId"),
                    busy = json["busy"]?.jsonPrimitive?.booleanOrNull,
                    pendingApprovals = json["pendingApprovals"]?.jsonPrimitive?.intOrNull,
                    provider = json.string("provider"),
                    modelId = json.string("modelId"),
                    thinkingLevel = json.string("thinkingLevel"),
                    lastMessagePreview = json.string("lastMessagePreview")?.take(120),
                    lastMessageAt = json["lastMessageAt"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L },
                    ts = json["ts"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }

            "pong" -> RelayServerFrame.Pong
            else -> RelayServerFrame.Unknown(json.string("type").orEmpty())
        }
    }

    fun parseSuperHostInfo(element: JsonElement?): RelaySuperHostInfo? {
        val obj = element as? JsonObject ?: return null
        val deviceId = obj.string("deviceId") ?: return null
        val epoch = obj["epoch"]?.jsonPrimitive?.longOrNull?.takeIf { it >= 1L } ?: return null
        return RelaySuperHostInfo(
            deviceId = deviceId,
            epoch = epoch,
            updatedAt = obj["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L,
            updatedBy = obj.string("updatedBy"),
            snapshotRevision = obj["snapshotRevision"]?.jsonPrimitive?.longOrNull,
            snapshotUpdatedAt = obj["snapshotUpdatedAt"]?.jsonPrimitive?.longOrNull,
        )
    }

    fun parseGroupsArray(array: JsonArray): List<ProjectGroup> =
        array.mapNotNull { el -> (el as? JsonObject)?.let(GroupStore::decodeGroup) }

    fun parseUserProfile(element: JsonElement?): RelayUserProfile? {
        val obj = element as? JsonObject ?: return null
        val rawNickname = (obj["nickname"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.take(64)
            ?: return null
        val rawAvatar = (obj["avatarDataUrl"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
        val avatar = rawAvatar?.takeIf {
            it.isNotEmpty() &&
                it.startsWith("data:image/") &&
                it.length <= MAX_AVATAR_DATA_URL_LENGTH
        }
        val updatedAt = obj["updatedAt"]?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L
        return RelayUserProfile(
            nickname = rawNickname,
            avatarDataUrl = avatar,
            updatedAt = updatedAt,
        )
    }

    private fun parseDevices(element: JsonElement?): List<RelayDevice> {
        if (element !is JsonArray) return emptyList()
        return element.mapNotNull { item ->
            val json = item as? JsonObject ?: return@mapNotNull null
            val deviceId = json.string("deviceId") ?: return@mapNotNull null
            RelayDevice(
                deviceId = deviceId,
                name = json.string("name") ?: deviceId,
                platform = json.string("platform").orEmpty(),
                online = json["online"]?.jsonPrimitive?.booleanOrNull ?: false,
                lastSeen = json["lastSeen"]?.jsonPrimitive?.longOrNull ?: 0L,
                bots = json["bots"]?.let(::parseBots).orEmpty(),
                capabilities = parseStrings(json["capabilities"]),
            )
        }
    }

    private fun parseStrings(element: JsonElement?): List<String> {
        if (element !is JsonArray) return emptyList()
        return element.mapNotNull { item ->
            (item as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    private fun stringsArray(values: List<String>): JsonArray = JsonArray(
        values.mapNotNull { value -> value.trim().takeIf { it.isNotEmpty() }?.let(::JsonPrimitive) },
    )

    fun parseArchivedSessions(result: JsonObject?): List<ArchivedSessionSummaryDto> {
        val array = result?.get("archives") as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            val json = item as? JsonObject ?: return@mapNotNull null
            val id = json.string("archiveId") ?: json.string("id") ?: return@mapNotNull null
            ArchivedSessionSummaryDto(
                archiveId = id,
                archivedAt = json["archivedAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                messageCount = json["messageCount"]?.jsonPrimitive?.intOrNull ?: 0,
                preview = json.string("preview").orEmpty(),
            )
        }
    }

    fun parseRemoteBot(element: JsonElement?): RelayBot? {
        val json = element as? JsonObject ?: return null
        return parseBot(json)
    }

    fun parseRemoteFileEntry(element: JsonElement?): RemoteFileEntryDto? {
        val json = element as? JsonObject ?: return null
        val name = json.string("name") ?: return null
        val path = json.string("path") ?: return null
        val type = json.string("type")?.takeIf { it == "file" || it == "directory" } ?: return null
        return RemoteFileEntryDto(
            name = name,
            path = path,
            type = type,
            size = json["size"]?.jsonPrimitive?.longOrNull ?: 0L,
            modifiedAt = json["modifiedAt"]?.jsonPrimitive?.longOrNull ?: 0L,
            mimeType = json.string("mimeType"),
        )
    }

    fun parseRemoteFileList(result: JsonObject?): Pair<String, List<RemoteFileEntryDto>>? {
        val json = result ?: return null
        val array = json["entries"] as? JsonArray ?: return null
        val path = (json["path"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
        val entries = array.mapNotNull(::parseRemoteFileEntry)
        return path to entries
    }

    fun parseRemoteHistory(result: JsonObject?): RemoteHistoryDto? {
        val json = result ?: return null
        val sessionId = json.string("sessionId") ?: return null
        val messages = (json["messages"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            .orEmpty()
        val modelObj = json["model"] as? JsonObject
        val providerId = modelObj?.string("provider")
            ?.takeIf { it.isNotBlank() && !it.equals("remote", ignoreCase = true) }
        val modelId = (modelObj?.string("id") ?: modelObj?.string("modelId"))
            ?.takeIf { it.isNotBlank() && !it.equals("remote", ignoreCase = true) }
        val thinkingLevel = json.string("thinkingLevel")?.takeIf { it.isNotBlank() }
        val usage = io.github.sadami3066.sora.remote.RemoteBotControlClient.parseUsage(json["usage"] as? JsonObject)
        return RemoteHistoryDto(
            sessionId = sessionId,
            title = json.string("title"),
            busy = json["busy"]?.jsonPrimitive?.booleanOrNull ?: false,
            messages = messages,
            seq = json["seq"]?.jsonPrimitive?.longOrNull,
            providerId = providerId,
            modelId = modelId,
            thinkingLevel = thinkingLevel,
            usage = usage,
        )
    }

    fun parseImages(params: JsonObject): List<RouteImagePart> {
        val array = params["images"] as? JsonArray ?: return emptyList()
        val out = ArrayList<RouteImagePart>(minOf(array.size, MAX_IMAGES))
        var totalChars = 0
        for (item in array) {
            if (out.size >= MAX_IMAGES) break
            val json = item as? JsonObject ?: continue
            val data = json.string("data") ?: continue
            val mimeType = json.string("mimeType")?.lowercase() ?: continue
            if (mimeType !in ALLOWED_IMAGE_MIME_TYPES) continue
            if (data.isEmpty() || data.length > MAX_IMAGE_BASE64_CHARS) continue
            if (totalChars + data.length > MAX_IMAGES_TOTAL_BASE64_CHARS) continue
            totalChars += data.length
            out += RouteImagePart(data = data, mimeType = mimeType)
        }
        return out
    }

    fun imagesArray(images: List<RouteImagePart>): JsonArray {
        val out = ArrayList<JsonObject>(minOf(images.size, MAX_IMAGES))
        var totalChars = 0
        for (image in images) {
            if (out.size >= MAX_IMAGES) break
            val data = image.data.trim()
            val mimeType = image.mimeType.trim().lowercase()
            if (data.isEmpty() || mimeType !in ALLOWED_IMAGE_MIME_TYPES || data.length > MAX_IMAGE_BASE64_CHARS) {
                continue
            }
            if (totalChars + data.length > MAX_IMAGES_TOTAL_BASE64_CHARS) {
                continue
            }
            totalChars += data.length
            out += buildJsonObject {
                put("data", data)
                put("mimeType", mimeType)
            }
        }
        return JsonArray(out)
    }

    fun parseQuestions(element: JsonElement?): List<UserQuestion> {
        val array = element as? JsonArray ?: return emptyList()
        val out = mutableListOf<UserQuestion>()
        val usedIds = HashSet<String>()
        array.take(16).forEachIndexed { index, rawItem ->
            val json = rawItem as? JsonObject ?: return@forEachIndexed
            val prompt = json.string("question")?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEachIndexed
            var id = json.string("id")?.trim()?.takeIf { it.isNotEmpty() } ?: "q${index + 1}"
            while (!usedIds.add(id)) id = "${id}_${index + 1}"
            val header = json.string("header")?.trim()?.takeIf { it.isNotEmpty() }
            val multiSelect = (json["multiSelect"] as? JsonPrimitive)?.booleanOrNull ?: false
            val options = (json["options"] as? JsonArray)?.take(16)?.mapNotNull { optRaw ->
                val optJson = optRaw as? JsonObject ?: return@mapNotNull null
                val label = optJson.string("label")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val desc = optJson.string("description")?.trim()?.takeIf { it.isNotEmpty() }
                QuestionOption(label = label, description = desc)
            }.orEmpty()
            out += UserQuestion(
                id = id,
                header = header,
                question = prompt,
                options = options,
                multiSelect = multiSelect,
            )
        }
        return out
    }

    fun questionsArray(questions: List<UserQuestion>): JsonArray = buildJsonArray {
        for (q in questions) {
            addJsonObject {
                put("id", q.id)
                q.header?.takeIf { it.isNotBlank() }?.let { put("header", it) }
                put("question", q.question)
                if (q.multiSelect) put("multiSelect", true)
                if (q.options.isNotEmpty()) {
                    put(
                        "options",
                        buildJsonArray {
                            for (opt in q.options) {
                                addJsonObject {
                                    put("label", opt.label)
                                    opt.description?.takeIf { it.isNotBlank() }?.let { put("description", it) }
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    fun questionAnswersArray(answers: List<QuestionAnswer>): JsonArray = buildJsonArray {
        for (answer in answers) {
            addJsonObject {
                put("id", answer.questionId)
                if (answer.selected.isNotEmpty()) put("selected", stringsArray(answer.selected))
                answer.custom?.takeIf { it.isNotBlank() }?.let { put("custom", it) }
                if (answer.skipped) put("skipped", true)
            }
        }
    }

    fun parseQuestionAnswers(element: JsonElement?): List<QuestionAnswer> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { rawItem ->
            val json = rawItem as? JsonObject ?: return@mapNotNull null
            val id = json.string("id") ?: json.string("questionId") ?: return@mapNotNull null
            QuestionAnswer(
                questionId = id,
                selected = parseStrings(json["selected"]),
                custom = json.string("custom"),
                skipped = json["skipped"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }
    }

    private fun parseBots(element: JsonElement?): List<RelayBot> {
        if (element !is JsonArray) return emptyList()
        return element.mapNotNull { item -> (item as? JsonObject)?.let(::parseBot) }
    }

    private fun parseBot(json: JsonObject): RelayBot? {
        val id = json.string("id") ?: return null
        return RelayBot(
            id = id,
            name = json.string("name") ?: id,
            avatar = json.string("avatar")?.takeIf { it.isNotBlank() },
            intro = json.string("intro")?.trim()?.take(MAX_BOT_INTRO_LENGTH).orEmpty(),
            enabledInSuper = json["enabledInSuper"]?.jsonPrimitive?.booleanOrNull,
            busy = json["busy"]?.jsonPrimitive?.booleanOrNull,
            lastMessagePreview = json.string("lastMessagePreview")?.take(120),
            lastMessageAt = json["lastMessageAt"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L },
            capabilities = parseBotCapabilities(json["capabilities"]),
            customCwd = json.string("customCwd")?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    private fun parseBotCapabilities(element: JsonElement?): RelayBotCapabilities? {
        val json = element as? JsonObject ?: return null
        fun boundedStrings(key: String): List<String> =
            parseStrings(json[key])
                .take(MAX_BOT_CAPABILITY_ITEMS)
                .map { it.take(MAX_BOT_CAPABILITY_NAME_LENGTH) }
        return RelayBotCapabilities(
            skills = boundedStrings("skills"),
            plugins = boundedStrings("plugins"),
            mcpServers = boundedStrings("mcpServers"),
            screenTools = json["screenTools"]?.jsonPrimitive?.booleanOrNull ?: false,
            miniappTools = json["miniappTools"]?.jsonPrimitive?.booleanOrNull ?: false,
            browserTools = json["browserTools"]?.jsonPrimitive?.booleanOrNull ?: false,
            memoryScope = json.string("memoryScope")?.take(32),
            memoryDispatch = json["memoryDispatch"]?.jsonPrimitive?.booleanOrNull,
            disabledBaseTools = boundedStrings("disabledBaseTools"),
            systemShell = json.string("systemShell")?.take(16),
        )
    }

    private fun botsArray(bots: List<RelayBot>): JsonArray = JsonArray(
        bots.map { bot ->
            buildJsonObject {
                put("id", bot.id)
                put("name", bot.name)
                bot.customCwd?.trim()?.takeIf { it.isNotEmpty() }?.let { put("customCwd", it) }
                bot.avatar?.takeIf { it.isNotBlank() }?.let { put("avatar", it) }
                bot.intro.trim().take(MAX_BOT_INTRO_LENGTH).takeIf { it.isNotEmpty() }?.let { put("intro", it) }
                bot.enabledInSuper?.let { put("enabledInSuper", it) }
                bot.busy?.let { put("busy", it) }
                bot.lastMessagePreview?.trim()?.take(120)?.takeIf { it.isNotEmpty() }?.let {
                    put("lastMessagePreview", it)
                }
                bot.lastMessageAt?.takeIf { it > 0L }?.let { put("lastMessageAt", it) }
                bot.capabilities?.let { cap ->
                    put(
                        "capabilities",
                        buildJsonObject {
                            put(
                                "skills",
                                stringsArray(
                                    cap.skills.take(MAX_BOT_CAPABILITY_ITEMS).map { it.take(MAX_BOT_CAPABILITY_NAME_LENGTH) },
                                ),
                            )
                            put(
                                "plugins",
                                stringsArray(
                                    cap.plugins.take(MAX_BOT_CAPABILITY_ITEMS).map { it.take(MAX_BOT_CAPABILITY_NAME_LENGTH) },
                                ),
                            )
                            put(
                                "mcpServers",
                                stringsArray(
                                    cap.mcpServers.take(MAX_BOT_CAPABILITY_ITEMS).map { it.take(MAX_BOT_CAPABILITY_NAME_LENGTH) },
                                ),
                            )
                            put("screenTools", cap.screenTools)
                            put("miniappTools", cap.miniappTools)
                            put("browserTools", cap.browserTools)
                            cap.memoryScope?.takeIf { it.isNotBlank() }?.let { put("memoryScope", it) }
                            cap.memoryDispatch?.let { put("memoryDispatch", it) }
                            cap.systemShell?.takeIf { it.isNotBlank() }?.let { put("systemShell", it) }
                            if (cap.disabledBaseTools.isNotEmpty()) {
                                put(
                                    "disabledBaseTools",
                                    stringsArray(
                                        cap.disabledBaseTools.take(MAX_BOT_CAPABILITY_ITEMS).map { it.take(MAX_BOT_CAPABILITY_NAME_LENGTH) },
                                    ),
                                )
                            }
                        },
                    )
                }
            }
        },
    )

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }

    fun intOrNull(element: JsonElement?): Int? =
        element?.jsonPrimitive?.intOrNull

    fun encodeDevices(devices: List<RelayDevice>): String = relayDevicesArray(devices).toString()

    fun parseDeviceList(raw: String): List<RelayDevice>? {
        val element = runCatching { Json.parseToJsonElement(raw.trim()) }.getOrNull() ?: return null
        if (element !is JsonArray) return null
        return parseDevices(element)
    }

    private fun relayDevicesArray(devices: List<RelayDevice>): JsonArray = JsonArray(
        devices.map { device ->
            buildJsonObject {
                put("deviceId", device.deviceId)
                put("name", device.name)
                put("platform", device.platform)
                put("online", device.online)
                put("lastSeen", device.lastSeen)
                put("bots", botsArray(device.bots))
                if (device.capabilities.isNotEmpty()) {
                    put("capabilities", stringsArray(device.capabilities))
                }
            }
        },
    )
}
