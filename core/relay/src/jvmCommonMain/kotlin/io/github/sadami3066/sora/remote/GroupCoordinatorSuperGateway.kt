package io.github.sadami3066.sora.remote

import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.GroupDispatchMode
import io.github.sadami3066.sora.runtime.GroupLocalAttachment
import io.github.sadami3066.sora.runtime.GroupMessageImage
import io.github.sadami3066.sora.runtime.GroupReplyStatus
import io.github.sadami3066.sora.runtime.GroupRuntimeEvent
import io.github.sadami3066.sora.runtime.ProjectGroup
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.superagent.GroupSuperGateway
import io.github.sadami3066.sora.runtime.superagent.GroupSuperInspectResult
import io.github.sadami3066.sora.runtime.superagent.GroupSuperSendResult
import io.github.sadami3066.sora.runtime.superagent.GroupSuperUpdate
import io.github.sadami3066.sora.runtime.superagent.findGroupByQuery
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class GroupCoordinatorSuperGateway(
    private val coordinatorProvider: () -> GroupCoordinator,
    private val coordinatorInitialized: () -> Boolean = { true },
    private val selfDeviceIdProvider: () -> String = { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID },
    private val blueprintsProvider: () -> List<BotBlueprint> = { emptyList() },
    private val attachmentRootProvider: () -> File,
    private val artifactResolver: (suspend (String) -> File?)? = null,
    private val imageNormalizer: suspend (File) -> GroupMessageImage? = { null },
) : GroupSuperGateway {

    private val dispatchedMessageLock = Any()
    private val trackedMessageIds = object : LinkedHashSet<String>() {
        override fun add(element: String): Boolean {
            val added = super.add(element)
            while (size > MAX_TRACKED_GROUP_MESSAGES) {
                val it = iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            return added
        }
    }

    override val groupUpdates: Flow<GroupSuperUpdate> = flow {
        val coord = coordinatorProvider()
        val seenKeys = HashSet<String>()
        coord.events.collect { event ->
            val updated = event as? GroupRuntimeEvent.ReplyUpdated ?: return@collect
            val tracked = synchronized(dispatchedMessageLock) { updated.messageId in trackedMessageIds }
            if (!tracked) return@collect
            val reply = updated.reply
            val question = reply.pendingQuestion
            if (!reply.status.isTerminal && question == null) return@collect
            val dedupKey = "${reply.messageId}:${reply.botRef}:${reply.status.name}:${question?.requestId.orEmpty()}"
            if (!seenKeys.add(dedupKey)) return@collect
            if (seenKeys.size > MAX_TRACKED_GROUP_MESSAGES * 4) {
                seenKeys.clear()
                seenKeys.add(dedupKey)
            }
            val groupName = coord.groups.value.firstOrNull { it.id == updated.groupId }?.name ?: updated.groupId
            val cardTitles = reply.cards.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val tool = (obj["toolName"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                title ?: tool
            }
            emit(
                GroupSuperUpdate(
                    groupId = updated.groupId,
                    groupName = groupName,
                    messageId = updated.messageId,
                    botRef = reply.botRef,
                    botName = reply.botName,
                    status = reply.status,
                    summary = reply.text,
                    error = reply.error,
                    pendingQuestion = question,
                    cardTitles = cardTitles,
                    timestamp = reply.updatedAt,
                ),
            )
        }
    }

    override fun currentGroups(): List<ProjectGroup> =
        if (coordinatorInitialized()) coordinatorProvider().groups.value else emptyList()

    override suspend fun sendToGroup(
        groupQuery: String,
        message: String,
        mentionBotQueries: List<String>,
        attachmentPaths: List<String>,
    ): GroupSuperSendResult = dispatchToGroup(
        groupQuery = groupQuery,
        message = message,
        mentionBotQueries = mentionBotQueries,
        attachmentPaths = attachmentPaths,
        mode = GroupDispatchMode.QUEUE,
    )

    override suspend fun steerGroup(
        groupQuery: String,
        message: String,
        mentionBotQueries: List<String>,
        attachmentPaths: List<String>,
    ): GroupSuperSendResult = dispatchToGroup(
        groupQuery = groupQuery,
        message = message,
        mentionBotQueries = mentionBotQueries,
        attachmentPaths = attachmentPaths,
        mode = GroupDispatchMode.STEER,
    )

    private suspend fun dispatchToGroup(
        groupQuery: String,
        message: String,
        mentionBotQueries: List<String>,
        attachmentPaths: List<String>,
        mode: GroupDispatchMode,
    ): GroupSuperSendResult {
        val coord = coordinatorProvider()
        val group = resolveGroup(coord.groups.value, groupQuery)
        if (!group.enabledInSuper) {
            throw IllegalStateException(
                "Team '${group.name}' (${group.id}) is disabled for Sora dispatch.",
            )
        }
        val selfId = selfDeviceIdProvider().trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
        val resolvedMentions = resolveTargetRefs(group, mentionBotQueries, selfId)
        val (images, attachments) = stageAttachments(group.id, attachmentPaths)
        val created = coord.sendMessage(
            groupId = group.id,
            text = message,
            images = images,
            targetBotRefs = resolvedMentions,
            mode = mode,
            attachments = attachments,
        )
        synchronized(dispatchedMessageLock) {
            trackedMessageIds.add(created.id)
        }
        return GroupSuperSendResult(
            group = group,
            messageId = created.id,
            targetBotRefs = created.targetBotRefs,
            isBroadcast = created.isBroadcast,
        )
    }

    override suspend fun inspectGroup(groupQuery: String, tail: Int): GroupSuperInspectResult {
        val coord = coordinatorProvider()
        val group = resolveGroup(coord.groups.value, groupQuery)
        val page = coord.listMessages(group.id, limit = tail.coerceIn(1, 30))
        return GroupSuperInspectResult(group = group, recentMessages = page.messages)
    }

    override suspend fun stopGroup(groupQuery: String): Int = stopGroup(groupQuery, null)

    override suspend fun stopGroup(groupQuery: String, memberQuery: String?): Int {
        val coord = coordinatorProvider()
        val group = resolveGroup(coord.groups.value, groupQuery)
        val selfId = selfDeviceIdProvider().trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
        val memberRef = memberQuery?.trim()?.takeIf { it.isNotEmpty() }?.let { query ->
            resolveTargetRefs(group, listOf(query), selfId).first()
        }
        val activeCount = coord.listMessages(group.id, limit = 100).messages.sumOf { msg ->
            msg.replies.count { !it.status.isTerminal && (memberRef == null || it.botRef == memberRef) }
        }
        coord.stopGroup(groupId = group.id, botRef = memberRef, cancelQueued = true)
        return activeCount
    }

    override suspend fun answerGroupQuestion(
        groupQuery: String,
        messageId: String,
        memberQuery: String,
        requestId: String,
        answers: List<QuestionAnswer>,
    ) {
        val coord = coordinatorProvider()
        val group = resolveGroup(coord.groups.value, groupQuery)
        val selfId = selfDeviceIdProvider().trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
        val memberRef = resolveTargetRefs(group, listOf(memberQuery), selfId).first()
        coord.answerReplyQuestion(
            groupId = group.id,
            messageId = messageId.trim(),
            botRef = memberRef,
            requestId = requestId.trim(),
            answers = answers,
        )
    }

    override suspend fun dismissGroupQuestion(
        groupQuery: String,
        messageId: String,
        memberQuery: String,
        requestId: String,
    ) {
        val coord = coordinatorProvider()
        val group = resolveGroup(coord.groups.value, groupQuery)
        val selfId = selfDeviceIdProvider().trim().ifEmpty { SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
        val memberRef = resolveTargetRefs(group, listOf(memberQuery), selfId).first()
        coord.cancelReplyQuestion(
            groupId = group.id,
            messageId = messageId.trim(),
            botRef = memberRef,
            requestId = requestId.trim(),
        )
    }

    private fun resolveGroup(groups: List<ProjectGroup>, query: String): ProjectGroup =
        findGroupByQuery(groups, query)
            ?: throw IllegalArgumentException("Team '$query' not found.")

    private fun resolveTargetRefs(
        group: ProjectGroup,
        queries: List<String>,
        selfDeviceId: String,
    ): List<String> {
        if (queries.isEmpty()) return emptyList()
        val blueprints = blueprintsProvider()
        val out = ArrayList<String>(queries.size)
        for (raw in queries) {
            val clean = raw.trim().removePrefix("@").trim()
            if (clean.isEmpty()) continue
            val canonical = SuperRuntime.toCanonicalBotRef(clean, selfDeviceId)
            val matchedRef = group.memberBotRefs.firstOrNull { memberRef ->
                memberRef.equals(clean, ignoreCase = true) ||
                    memberRef.equals(canonical, ignoreCase = true) ||
                    memberRef.substringAfterLast(':', memberRef).equals(clean, ignoreCase = true) ||
                    blueprints.firstOrNull { it.ref == memberRef }?.let { bp ->
                        bp.name.equals(clean, ignoreCase = true) || bp.botId.equals(clean, ignoreCase = true)
                    } == true
            } ?: throw IllegalArgumentException("Member '$raw' does not belong to team '${group.name}'.")
            if (matchedRef !in out) out += matchedRef
        }
        return out
    }

    private suspend fun stageAttachments(
        groupId: String,
        paths: List<String>,
    ): Pair<List<GroupMessageImage>, List<GroupLocalAttachment>> {
        if (paths.isEmpty()) return emptyList<GroupMessageImage>() to emptyList()
        val images = mutableListOf<GroupMessageImage>()
        val attachments = mutableListOf<GroupLocalAttachment>()
        val stagedDir = File(attachmentRootProvider(), "super-staged/$groupId").apply { mkdirs() }
        for (raw in paths) {
            val clean = raw.trim().trim('<', '>', '"', '\'')
            if (clean.isEmpty()) continue
            val sourceFile = if (clean.startsWith("bot-artifact://")) {
                artifactResolver?.invoke(clean)
            } else {
                File(clean)
            }
            if (sourceFile == null || !sourceFile.isFile || !sourceFile.canRead()) {
                throw IllegalArgumentException("Attachment file not accessible: $clean")
            }
            if (sourceFile.length() > MAX_STAGE_ATTACHMENT_BYTES) {
                throw IllegalArgumentException("Attachment exceeds 50 MiB limit: $clean")
            }
            val mime = guessAttachmentMime(sourceFile.name)
            if (mime.startsWith("image/") && images.size < 6) {
                val normalized = imageNormalizer(sourceFile)
                if (normalized != null) {
                    images += normalized
                    continue
                }
            }
            val attId = "gatt_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val safeName = sourceFile.name.replace("..", "_").ifBlank { "attachment.bin" }
            val durable = File(stagedDir, "${attId}_$safeName")
            val (size, sha256) = withContext(Dispatchers.IO) {
                stagedDir.mkdirs()
                sourceFile.inputStream().buffered().use { input ->
                    durable.outputStream().buffered().use { output -> input.copyTo(output) }
                }
                durable.length() to sha256Hex(durable)
            }
            attachments += GroupLocalAttachment(
                id = attId,
                name = safeName,
                mimeType = mime,
                size = size,
                sha256 = sha256,
                localPath = durable.canonicalPath,
                kind = if (mime.startsWith("text/")) "text" else "file",
            )
        }
        return images to attachments
    }

    private fun sha256Hex(file: File): String {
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

    private fun guessAttachmentMime(name: String): String =
        when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "txt", "md", "log", "json", "csv", "xml", "yaml", "yml" -> "text/plain"
            "pdf" -> "application/pdf"
            else -> "application/octet-stream"
        }

    companion object {
        private const val MAX_STAGE_ATTACHMENT_BYTES = 50L * 1024 * 1024
        private const val MAX_TRACKED_GROUP_MESSAGES = 256
    }
}
