package io.github.sadami3066.sora.runtime.superagent

import io.github.sadami3066.sora.runtime.GroupMessage
import io.github.sadami3066.sora.runtime.GroupReplyQuestion
import io.github.sadami3066.sora.runtime.GroupReplyStatus
import io.github.sadami3066.sora.runtime.ProjectGroup
import io.github.sadami3066.sora.runtime.QuestionAnswer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

data class GroupSuperSendResult(
    val group: ProjectGroup,
    val messageId: String,
    val targetBotRefs: List<String>,
    val isBroadcast: Boolean,
)

data class GroupSuperInspectResult(
    val group: ProjectGroup,
    val recentMessages: List<GroupMessage>,
)

data class GroupSuperUpdate(
    val groupId: String,
    val groupName: String,
    val messageId: String,
    val botRef: String,
    val botName: String,
    val status: GroupReplyStatus,
    val summary: String = "",
    val error: String? = null,
    val pendingQuestion: GroupReplyQuestion? = null,
    val cardTitles: List<String> = emptyList(),
    val timestamp: Long = 0L,
)

interface GroupSuperGateway {
    val groupUpdates: Flow<GroupSuperUpdate>
        get() = emptyFlow()

    fun currentGroups(): List<ProjectGroup> = emptyList()

    suspend fun sendToGroup(
        groupQuery: String,
        message: String,
        mentionBotQueries: List<String> = emptyList(),
        attachmentPaths: List<String> = emptyList(),
    ): GroupSuperSendResult

    suspend fun steerGroup(
        groupQuery: String,
        message: String,
        mentionBotQueries: List<String> = emptyList(),
        attachmentPaths: List<String> = emptyList(),
    ): GroupSuperSendResult {
        throw UnsupportedOperationException("Steer is not supported by this group gateway")
    }

    suspend fun inspectGroup(
        groupQuery: String,
        tail: Int = 10,
    ): GroupSuperInspectResult

    suspend fun stopGroup(groupQuery: String): Int

    suspend fun stopGroup(
        groupQuery: String,
        memberQuery: String?,
    ): Int {
        if (memberQuery == null) return stopGroup(groupQuery)
        throw UnsupportedOperationException("Single-member group stop is not supported by this group gateway")
    }

    suspend fun answerGroupQuestion(
        groupQuery: String,
        messageId: String,
        memberQuery: String,
        requestId: String,
        answers: List<QuestionAnswer>,
    ) {
        throw UnsupportedOperationException("Answering group member questions is not supported by this group gateway")
    }

    suspend fun dismissGroupQuestion(
        groupQuery: String,
        messageId: String,
        memberQuery: String,
        requestId: String,
    ) {
        throw UnsupportedOperationException("Dismissing group member questions is not supported by this group gateway")
    }
}

fun findGroupByQuery(groups: List<ProjectGroup>, query: String): ProjectGroup? {
    val clean = query.trim()
    if (clean.isEmpty()) return null
    groups.firstOrNull { it.id.equals(clean, ignoreCase = true) }?.let { return it }
    val exactName = groups.filter { it.name.trim().equals(clean, ignoreCase = true) }
    if (exactName.size == 1) return exactName.first()
    if (exactName.size > 1) {
        val ids = exactName.joinToString(", ") { "${it.name} (${it.id})" }
        throw IllegalArgumentException("Ambiguous group '$clean'. Use exact id: $ids")
    }
    val prefixMatches = groups.filter { it.name.trim().startsWith(clean, ignoreCase = true) }
    if (prefixMatches.size == 1) return prefixMatches.first()
    return null
}
