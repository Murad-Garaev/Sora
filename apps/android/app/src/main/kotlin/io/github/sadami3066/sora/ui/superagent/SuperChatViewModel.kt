package io.github.sadami3066.sora.ui.superagent

import android.net.Uri
import io.github.sadami3066.sora.conversation.ConversationStrings
import io.github.sadami3066.sora.data.AttachmentImport
import io.github.sadami3066.sora.data.AttachmentKind
import io.github.sadami3066.sora.data.AttachmentRef
import io.github.sadami3066.sora.data.AttachmentStore
import io.github.sadami3066.sora.data.ImageNormalizer
import io.github.sadami3066.sora.data.NormalizedImage
import io.github.sadami3066.sora.data.attachmentFile
import io.github.sadami3066.sora.data.attachmentKind
import io.github.sadami3066.sora.data.encodeAttachmentBlock
import io.github.sadami3066.sora.data.guessMime
import io.github.sadami3066.sora.design.markdownToPlainText
import io.github.sadami3066.sora.plugin.api.Cards
import io.github.sadami3066.sora.runtime.AgentRuntime
import io.github.sadami3066.sora.runtime.AssistantMessage
import io.github.sadami3066.sora.runtime.AssistantRole
import io.github.sadami3066.sora.runtime.AssistantStep
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.DispatchedCardRef
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.ModelOption
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.ProjectGroup
import io.github.sadami3066.sora.runtime.ProviderDirectory
import io.github.sadami3066.sora.runtime.ProviderSummary
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperHostStatus
import io.github.sadami3066.sora.runtime.SuperModelCatalog
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperSwitchHostResult
import io.github.sadami3066.sora.runtime.SuperThreadState
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.ToolActivityStatus
import io.github.sadami3066.sora.runtime.ToolResultPayload
import io.github.sadami3066.sora.runtime.ToolTrace
import io.github.sadami3066.sora.runtime.isActive
import io.github.sadami3066.sora.runtime.resolveThinkingLevel
import io.github.sadami3066.sora.ui.common.isBlueprintGrouped
import io.github.sadami3066.sora.ui.common.normalizedGroupedBotKeys
import io.github.sadami3066.sora.ui.common.chat.PresentedCardRef
import io.github.sadami3066.sora.ui.common.chat.PresentedItemType
import io.github.sadami3066.sora.ui.common.chat.QuotedMessage
import io.github.sadami3066.sora.ui.common.chat.parsePresentedItems
import io.github.sadami3066.sora.ui.common.chat.presentedCardLookup
import io.github.sadami3066.sora.ui.common.chat.state.MAX_ATTACHMENTS
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal data class SuperComposerDraftState(
    val input: String = "",
    val quote: QuotedMessage? = null,
    val attachments: List<AttachmentRef> = emptyList(),
    val importingAttachment: Boolean = false,
    val modelsOpen: Boolean = false,
    val takingOverHost: Boolean = false,
    val localError: String? = null,
)

internal data class PendingBotQuestionView(
    val botRef: String,
    val botId: String,
    val botName: String,
    val botAvatar: String? = null,
    val deviceId: String = SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
    val deviceName: String = "",
    val summaryText: String = "",
    val question: PendingQuestion,
)

internal data class SuperChatUiState(
    val thread: SuperThreadState = SuperThreadState(),
    val hostStatus: SuperHostStatus = SuperHostStatus(),
    val messages: List<AssistantMessage> = emptyList(),
    val activeDispatches: List<BotDispatchRecord> = emptyList(),
    val pendingBotQuestions: List<PendingBotQuestionView> = emptyList(),
    val enabledTeamCount: Int = 0,
    val presentedCards: Map<String, PresentedCardRef> = emptyMap(),
    val draft: SuperComposerDraftState = SuperComposerDraftState(),
    val models: List<ModelOption> = emptyList(),
    val remoteProviders: List<ProviderSummary>? = null,
    val thinkingLevels: List<ThinkingLevel> = listOf(ThinkingLevel.OFF),
    val error: String? = null,
)

internal class SuperChatViewModel(
    private val superRuntime: SuperRuntime,
    private val providers: ProviderDirectory,
    private val configuredProviderIds: () -> Set<String>,
    private val attachmentStore: AttachmentStore,
    private val superDir: File,
    private val routerWorkspaceDir: File,
    private val scope: CoroutineScope,
    @Volatile private var strings: ConversationStrings = ConversationStrings.fallback(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val normalizeImage: suspend (File, String) -> NormalizedImage? = { file, mime ->
        ImageNormalizer.normalize(file, mime)
    },
    private val switchSuperHost: (suspend (targetDeviceId: String, abortIfBusy: Boolean) -> SuperSwitchHostResult)? = null,
    private val groupsFlow: StateFlow<List<ProjectGroup>> = MutableStateFlow(emptyList()),
) {
    private val draftState = MutableStateFlow(SuperComposerDraftState())
    private val expandedStepIds = MutableStateFlow<Set<Long>>(emptySet())
    private val modelRefreshTick = MutableStateFlow(0L)
    private val remoteCatalog = MutableStateFlow<SuperModelCatalog?>(null)

    init {
        scope.launch {
            superRuntime.hostStatus.collect { status ->
                if (status.mode == SuperHostMode.REMOTE_CLIENT) {
                    val catalog = runCatching { superRuntime.listSuperModels() }.getOrNull()
                    if (catalog != null) remoteCatalog.value = catalog
                } else {
                    remoteCatalog.value = null
                }
            }
        }
    }

    val state: StateFlow<SuperChatUiState> = combine(
        superRuntime.threadState,
        combine(superRuntime.activeDispatches, superRuntime.pendingBotQuestions) { dispatches, botQuestions ->
            dispatches to botQuestions
        },
        superRuntime.blueprints,
        draftState,
        combine(
            expandedStepIds,
            modelRefreshTick,
            superRuntime.hostStatus,
            remoteCatalog,
            groupsFlow,
        ) { expanded, tick, hostStatus, catalog, groups ->
            UiExtras(expanded, tick, hostStatus, catalog, groups)
        },
    ) { thread, dispatchPair, blueprints, draft, extras ->
        buildUiState(
            thread = thread,
            dispatches = dispatchPair.first,
            botQuestions = dispatchPair.second,
            blueprints = blueprints,
            draft = draft,
            expanded = extras.expanded,
            hostStatus = extras.hostStatus,
            remoteCatalog = extras.remoteCatalog,
            groups = extras.groups,
        )
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, SuperChatUiState())

    private data class UiExtras(
        val expanded: Set<Long>,
        val tick: Long,
        val hostStatus: SuperHostStatus,
        val remoteCatalog: SuperModelCatalog?,
        val groups: List<ProjectGroup>,
    )

    fun updateStrings(next: ConversationStrings) {
        strings = next
    }

    fun refreshModelCatalog() {
        if (superRuntime.hostStatus.value.mode == SuperHostMode.REMOTE_CLIENT) {
            scope.launch {
                runCatching { superRuntime.listSuperModels() }.getOrNull()?.let { catalog ->
                    remoteCatalog.value = catalog
                }
            }
        }
        modelRefreshTick.update { it + 1L }
    }

    fun configuredProviders(): List<ProviderSummary> {
        if (state.value.hostStatus.mode == SuperHostMode.REMOTE_CLIENT) {
            return remoteCatalog.value?.providers.orEmpty()
        }
        val configured = configuredProviderIds()
        return providers.summaries.filter { it.id in configured }
    }

    fun onInputChange(value: String) {
        draftState.update { it.copy(input = value, localError = null) }
    }

    fun setModelsOpen(open: Boolean) {
        draftState.update { it.copy(modelsOpen = open) }
    }

    fun toggleStep(stepId: Long) {
        expandedStepIds.update { current ->
            if (stepId in current) current - stepId else current + stepId
        }
    }

    fun quote(messageId: Long, text: String) {
        val excerpt = superQuoteExcerpt(text)
        if (excerpt.isEmpty()) return
        draftState.update { it.copy(quote = QuotedMessage(messageId, excerpt)) }
    }

    fun clearQuote() {
        draftState.update { if (it.quote == null) it else it.copy(quote = null) }
    }

    fun attach(uri: Uri) {
        launchSuperAttachmentImport(
            uri = uri,
            targetDir = routerWorkspaceDir,
            attachmentStore = attachmentStore,
            strings = strings,
            draftState = draftState,
            scope = scope,
            ioDispatcher = ioDispatcher,
        )
    }

    fun removeAttachment(id: String) {
        draftState.update { latest ->
            latest.copy(attachments = latest.attachments.filterNot { it.id == id })
        }
    }

    fun send() {
        sendDirect(state.value.draft.input)
    }

    fun sendDirect(rawText: String): Boolean {
        val snapshot = state.value
        val draft = snapshot.draft
        if (snapshot.hostStatus.isReadOnlyOffline) return false
        if (!snapshot.thread.ready || draft.importingAttachment) return false
        val clean = rawText.trim()
        if (clean.isEmpty() && draft.attachments.isEmpty()) return false
        if (clean == "/compact" && draft.attachments.isEmpty()) {
            draftState.update { it.copy(input = "", localError = null) }
            compact()
            return true
        }
        val allAttachments = draft.attachments
        val quote = draft.quote
        val imageRefs = allAttachments.filter { it.kind == AttachmentKind.IMAGE }
        val nonImageRefs = allAttachments.filter { it.kind != AttachmentKind.IMAGE }
        val isRemoteClient = snapshot.hostStatus.mode == SuperHostMode.REMOTE_CLIENT
        val wasBusy = snapshot.thread.busy
        draftState.update {
            it.copy(
                input = "",
                quote = null,
                attachments = emptyList(),
                localError = null,
            )
        }
        superRuntime.dismissError()
        scope.launch {
            try {
                val images = normalizeSuperImages(
                    refs = imageRefs,
                    root = routerWorkspaceDir,
                    attachmentStore = attachmentStore,
                    normalizeImage = normalizeImage,
                    ioDispatcher = ioDispatcher,
                )
                val prompt = if (isRemoteClient && nonImageRefs.isNotEmpty()) {
                    val uploadedLines = nonImageRefs.map { ref ->
                        val localFile = attachmentStore.materialize(ref, routerWorkspaceDir)
                            ?: throw IllegalStateException("Attachment ${ref.name} not found")
                        val remotePath = superRuntime.stageClientAttachment(ref.name, localFile)
                        if (remotePath.isNullOrBlank()) {
                            throw IllegalStateException("Failed to upload attachment ${ref.name}")
                        }
                        """<file path="$remotePath" name="${ref.name}" />"""
                    }
                    buildString {
                        quote?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { q ->
                            append(q.lines().joinToString("\n") { "> $it" })
                            append("\n\n")
                        }
                        if (uploadedLines.isNotEmpty()) {
                            append("<attachments>\n")
                            uploadedLines.forEach { append(it).append('\n') }
                            append("</attachments>")
                            if (clean.isNotEmpty()) append("\n\n")
                        }
                        append(clean)
                    }
                } else {
                    buildSuperPrompt(quote, allAttachments, routerWorkspaceDir, clean)
                }
                if (wasBusy) {
                    superRuntime.steer(prompt, images)
                } else {
                    superRuntime.send(prompt, images)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                draftState.update { currentDraft ->
                    currentDraft.copy(
                        input = currentDraft.input.ifBlank { draft.input },
                        quote = currentDraft.quote ?: quote,
                        attachments = currentDraft.attachments.ifEmpty { allAttachments },
                        localError = error.message?.takeIf { it.isNotBlank() } ?: strings.requestFailed,
                    )
                }
            }
        }
        return true
    }

    fun retryHostConnection() {
        launchAction(strings.requestFailed) {
            superRuntime.retryHostConnection()
        }
    }

    fun forceTakeoverWithoutSnapshot() {
        launchAction(strings.requestFailed) {
            superRuntime.forceTakeoverWithoutSnapshot()
        }
    }

    val canTakeOverLocally: Boolean
        get() = switchSuperHost != null && state.value.hostStatus.selfDeviceId.isNotBlank()

    fun takeOverAsLocalHost() {
        val switcher = switchSuperHost ?: return
        val selfDeviceId = state.value.hostStatus.selfDeviceId.takeIf { it.isNotBlank() } ?: return
        if (draftState.value.takingOverHost) return
        draftState.update { it.copy(takingOverHost = true, localError = null) }
        scope.launch {
            try {
                when (val result = switcher(selfDeviceId, false)) {
                    is SuperSwitchHostResult.Switched -> Unit
                    is SuperSwitchHostResult.NeedsBusyConfirmation -> {
                        val forced = switcher(selfDeviceId, true)
                        if (forced is SuperSwitchHostResult.Failed) {
                            draftState.update {
                                it.copy(localError = forced.message.ifBlank { strings.requestFailed })
                            }
                        }
                    }
                    is SuperSwitchHostResult.Failed -> {
                        draftState.update {
                            it.copy(localError = result.message.ifBlank { strings.requestFailed })
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                draftState.update {
                    it.copy(localError = error.message?.takeIf { msg -> msg.isNotBlank() } ?: strings.requestFailed)
                }
            } finally {
                draftState.update { it.copy(takingOverHost = false) }
            }
        }
    }

    fun dismissHostNotice() {
        superRuntime.dismissHostNotice()
    }

    fun stop() {
        superRuntime.abortSuper()
    }

    fun compact() {
        val current = state.value
        if (!current.thread.ready || current.thread.busy) return
        dismissError()
        launchAction(strings.compactionFailed) {
            superRuntime.compactSuper()
        }
    }

    fun retryMessage(messageId: Long) {
        val current = state.value
        if (current.thread.busy) return
        val targetIndex = current.messages.indexOfFirst { it.id == messageId }
        val sourceMessages = if (targetIndex >= 0) current.messages.take(targetIndex + 1) else current.messages
        val lastUser = sourceMessages.lastOrNull { it.role == AssistantRole.USER } ?: return
        val text = lastUser.text.trim()
        if (text.isEmpty()) return
        dismissError()
        launchAction(strings.requestFailed) {
            superRuntime.send(text)
        }
    }

    fun retryLastError() {
        val current = state.value
        if (current.thread.busy) {
            dismissError()
            return
        }
        val lastUser = current.messages.lastOrNull { it.role == AssistantRole.USER }
        if (lastUser == null || lastUser.text.isBlank()) {
            dismissError()
            launchAction(strings.requestFailed) {
                superRuntime.ensureStarted()
            }
            return
        }
        dismissError()
        launchAction(strings.requestFailed) {
            superRuntime.send(lastUser.text)
        }
    }

    fun dismissError() {
        draftState.update { it.copy(localError = null) }
        superRuntime.dismissError()
    }

    fun setProvider(providerId: String) {
        val thread = superRuntime.threadState.value
        if (providerId == thread.providerId) return
        val options = remoteCatalog.value?.modelsByProvider?.get(providerId) ?: providers.models(providerId)
        val target = options.firstOrNull { it.id == thread.modelId } ?: options.firstOrNull() ?: return
        val thinking = target.thinkingLevels.resolveThinkingLevel(thread.thinkingLevel)
        launchAction(strings.switchModelFailed) {
            superRuntime.changeSuperModel(providerId, target.id, thinking)
        }
    }

    fun setModel(modelId: String) {
        val thread = superRuntime.threadState.value
        val options = remoteCatalog.value?.modelsByProvider?.get(thread.providerId) ?: providers.models(thread.providerId)
        val target = options.firstOrNull { it.id == modelId } ?: return
        val providerId = thread.providerId.ifBlank { target.providerId }
        val thinking = target.thinkingLevels.resolveThinkingLevel(thread.thinkingLevel)
        launchAction(strings.switchModelFailed) {
            superRuntime.changeSuperModel(providerId, target.id, thinking)
        }
    }

    fun setThinkingLevel(level: ThinkingLevel) {
        val thread = superRuntime.threadState.value
        if (thread.thinkingLevel == level) return
        launchAction(strings.switchThinkingFailed) {
            superRuntime.changeSuperThinking(level)
        }
    }

    fun answerSuperQuestion(requestId: String, answers: List<QuestionAnswer>) {
        launchAction(strings.requestFailed) {
            superRuntime.answerSuperQuestion(requestId, answers)
        }
    }

    fun answerBotQuestion(botRef: String, requestId: String, answers: List<QuestionAnswer>) {
        launchAction(strings.requestFailed) {
            superRuntime.answerBotQuestion(botRef, requestId, answers)
        }
    }

    fun dismissBotQuestion(botRef: String, requestId: String) {
        launchAction(strings.requestFailed) {
            superRuntime.dismissBotQuestion(botRef, requestId)
        }
    }

    fun stopDispatchedBot(botRef: String) {
        launchAction(strings.requestFailed) {
            superRuntime.stopDispatchedBot(botRef)
        }
    }

    fun archiveAndReset() {
        draftState.update {
            it.copy(
                input = "",
                quote = null,
                attachments = emptyList(),
                localError = null,
            )
        }
        expandedStepIds.value = emptySet()
        launchAction(strings.requestFailed) {
            superRuntime.archiveAndResetSuper()
        }
    }

    private fun launchAction(fallbackError: String, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                draftState.update {
                    it.copy(localError = error.message?.takeIf { msg -> msg.isNotBlank() } ?: fallbackError)
                }
            }
        }
    }

    suspend fun resolveFile(raw: String): Pair<AttachmentRef, File>? =
        resolveSuperAttachment(raw, superRuntime, attachmentStore, superDir, routerWorkspaceDir, ioDispatcher)

    private fun buildUiState(
        thread: SuperThreadState,
        dispatches: List<BotDispatchRecord>,
        botQuestions: List<PendingQuestion>,
        blueprints: List<BotBlueprint>,
        draft: SuperComposerDraftState,
        expanded: Set<Long>,
        hostStatus: SuperHostStatus,
        remoteCatalog: SuperModelCatalog?,
        groups: List<ProjectGroup>,
    ): SuperChatUiState {
        val displayMessages = applyExpandedStepOverrides(thread.messages, expanded)
        val mergedCards = mergePresentedCards(
            messages = displayMessages,
            lookupById = superRuntime::cardById,
        )
        val activeDispatches = dispatches.filter { it.status.isActive }.sortedByDescending { it.updatedAt }
        val dispatchQuestions = buildPendingBotQuestions(dispatches, botQuestions, blueprints, hostStatus.selfDeviceId)
        val models = if (thread.providerId.isNotBlank()) {
            remoteCatalog?.modelsByProvider?.get(thread.providerId) ?: providers.models(thread.providerId)
        } else {
            emptyList()
        }
        val thinkingLevels = models.firstOrNull { it.id == thread.modelId }?.thinkingLevels
            ?.takeIf { it.isNotEmpty() }
            ?: thread.thinkingLevels
        val groupedKeys = normalizedGroupedBotKeys(groups, hostStatus.selfDeviceId)
        val standaloneEnabledCount = blueprints.count {
            it.enabledInSuper && !isBlueprintGrouped(it, groupedKeys, hostStatus.selfDeviceId)
        }
        val enabledGroupsCount = groups.count { it.enabledInSuper }
        return SuperChatUiState(
            thread = thread,
            hostStatus = hostStatus,
            messages = displayMessages,
            activeDispatches = activeDispatches,
            pendingBotQuestions = dispatchQuestions,
            enabledTeamCount = standaloneEnabledCount + enabledGroupsCount,
            presentedCards = mergedCards,
            draft = draft,
            models = models,
            remoteProviders = remoteCatalog?.providers?.takeIf { it.isNotEmpty() },
            thinkingLevels = thinkingLevels,
            error = draft.localError ?: thread.error,
        )
    }
}

private fun buildPendingBotQuestions(
    dispatches: List<BotDispatchRecord>,
    botQuestions: List<PendingQuestion>,
    blueprints: List<BotBlueprint>,
    selfDeviceId: String,
): List<PendingBotQuestionView> {
    val result = LinkedHashMap<String, PendingBotQuestionView>()
    fun register(question: PendingQuestion, dispatch: BotDispatchRecord?) {
        if (question.requestId in result) return
        val matchedDispatch = dispatch ?: dispatches.firstOrNull {
            it.pendingQuestion?.requestId == question.requestId ||
                it.botRef == question.sessionId ||
                AgentRuntime.botSessionId(it.botId) == question.sessionId
        }
        val parsedRef = SuperRuntime.parseAnyBotRef(
            matchedDispatch?.botRef ?: question.sessionId,
            selfDeviceId,
        )
        val botId = matchedDispatch?.botId
            ?: parsedRef?.second
            ?: AgentRuntime.parseBotSessionId(question.sessionId)
            ?: question.sessionId
        val deviceId = matchedDispatch?.deviceId ?: parsedRef?.first ?: selfDeviceId
        val blueprint = blueprints.firstOrNull { it.ref == matchedDispatch?.botRef || (it.botId == botId && it.deviceId == deviceId) }
        val botRef = matchedDispatch?.botRef ?: blueprint?.ref ?: SuperRuntime.canonicalBotRef(deviceId, botId)
        result[question.requestId] = PendingBotQuestionView(
            botRef = botRef,
            botId = botId,
            botName = matchedDispatch?.botName ?: blueprint?.name ?: botId,
            botAvatar = matchedDispatch?.botAvatar ?: blueprint?.avatar,
            deviceId = deviceId,
            deviceName = matchedDispatch?.deviceName ?: blueprint?.deviceName.orEmpty(),
            summaryText = matchedDispatch?.promptPreview.orEmpty(),
            question = question,
        )
    }
    dispatches.forEach { d -> d.pendingQuestion?.let { q -> register(q, d) } }
    botQuestions.forEach { q -> register(q, null) }
    return result.values.toList()
}

internal fun superQuoteExcerpt(text: String): String {
    val plain = markdownToPlainText(text.take(4000))
        .lineSequence()
        .map { it.replace(Regex("[ \\t]+"), " ").trim() }
        .filter { it.isNotEmpty() }
        .take(3)
        .joinToString("\n")
    return if (plain.length <= 240) plain else plain.take(240).trimEnd() + "…"
}

internal fun launchSuperAttachmentImport(
    uri: Uri,
    targetDir: File,
    attachmentStore: AttachmentStore,
    strings: ConversationStrings,
    draftState: MutableStateFlow<SuperComposerDraftState>,
    scope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher,
) {
    val current = draftState.value
    if (current.attachments.size >= MAX_ATTACHMENTS) {
        draftState.update { it.copy(localError = strings.maxAttachments) }
        return
    }
    scope.launch {
        draftState.update { it.copy(importingAttachment = true, localError = null) }
        try {
            targetDir.mkdirs()
            val result = withContext(ioDispatcher) {
                attachmentStore.import(uri, targetDir)
            }
            when (result) {
                is AttachmentImport.Imported -> draftState.update { latest ->
                    if (latest.attachments.size >= MAX_ATTACHMENTS) {
                        latest.copy(localError = strings.maxAttachments)
                    } else {
                        latest.copy(attachments = latest.attachments + result.ref, localError = null)
                    }
                }

                AttachmentImport.TooLarge ->
                    draftState.update { it.copy(localError = strings.attachmentTooLarge) }

                AttachmentImport.InsufficientSpace ->
                    draftState.update { it.copy(localError = strings.insufficientSpace) }

                AttachmentImport.UnsupportedImage ->
                    draftState.update { it.copy(localError = strings.unsupportedImage) }

                AttachmentImport.Failed ->
                    draftState.update { it.copy(localError = strings.attachmentFailed) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            draftState.update { it.copy(localError = strings.attachmentFailed) }
        } finally {
            draftState.update { it.copy(importingAttachment = false) }
        }
    }
}

internal fun buildSuperPrompt(
    quote: QuotedMessage?,
    attachments: List<AttachmentRef>,
    root: File,
    body: String,
    remote: Boolean = false,
): String = buildString {
    if (quote != null) {
        append(quote.text.lineSequence().joinToString("\n") { "> $it" })
        if (body.isNotEmpty() || attachments.isNotEmpty()) append("\n\n")
    }
    if (attachments.isNotEmpty()) {
        if (!remote) {
            root.mkdirs()
            append(encodeAttachmentBlock(attachments, root))
            if (body.isNotEmpty()) append("\n\n")
        } else {
            val nonImages = attachments.filter { it.kind != AttachmentKind.IMAGE }
            if (nonImages.isNotEmpty()) {
                append("<attachments>\n")
                nonImages.forEach { ref ->
                    val file = attachmentFile(ref, root)
                    val inlineText = if (file.isFile && file.canRead() && file.length() in 1L..MAX_REMOTE_INLINE_BYTES) {
                        runCatching {
                            val bytes = file.readBytes()
                            if (bytes.any { b -> b == 0.toByte() }) null else bytes.toString(Charsets.UTF_8)
                        }.getOrNull()
                    } else {
                        null
                    }
                    if (inlineText != null) {
                        append("<attached_file name=\"${ref.name}\">\n")
                        append(inlineText)
                        append("\n</attached_file>\n")
                    } else {
                        append("""<attached_file name="${ref.name}" note="File on controller device (${ref.size} bytes) was not transferred" />""")
                        append('\n')
                    }
                }
                append("</attachments>")
                if (body.isNotEmpty()) append("\n\n")
            }
        }
    }
    append(body)
}

internal suspend fun normalizeSuperImages(
    refs: List<AttachmentRef>,
    root: File,
    attachmentStore: AttachmentStore,
    normalizeImage: suspend (File, String) -> NormalizedImage?,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): List<ImagePart> {
    if (refs.isEmpty()) return emptyList()
    return withContext(ioDispatcher) {
        refs.mapNotNull { ref ->
            val source = attachmentStore.materialize(ref, root) ?: return@mapNotNull null
            val normalized = runCatching { normalizeImage(source, ref.mime) }.getOrNull() ?: return@mapNotNull null
            ImagePart(normalized.data, normalized.mimeType, source.absolutePath)
        }
    }
}

private const val MAX_REMOTE_INLINE_BYTES = 32_768L

internal fun applyExpandedStepOverrides(
    messages: List<AssistantMessage>,
    expandedStepIds: Set<Long>,
): List<AssistantMessage> = messages.map { message ->
    if (message.steps.isEmpty()) {
        message
    } else {
        val updatedSteps = message.steps.map { step ->
            when (step) {
                is AssistantStep.Reasoning ->
                    if (step.id in expandedStepIds) step.copy(expanded = !step.expanded) else step

                is AssistantStep.Tool ->
                    if (step.id in expandedStepIds) {
                        AssistantStep.Tool(step.trace.copy(expanded = !step.trace.expanded))
                    } else {
                        step
                    }

                else -> step
            }
        }
        message.copy(steps = updatedSteps)
    }
}

internal fun mergePresentedCards(
    messages: List<AssistantMessage>,
    lookupById: (String) -> DispatchedCardRef? = { null },
): Map<String, PresentedCardRef> {
    val map = LinkedHashMap(presentedCardLookup(messages))
    messages.forEach { msg ->
        msg.steps.forEach { step ->
            if (step is AssistantStep.Tool && step.trace.name == "present") {
                parsePresentedItems(step.trace).orEmpty()
                    .filter { it.type == PresentedItemType.CARD && !it.id.isNullOrBlank() }
                    .forEach { item ->
                        val cardId = item.id.orEmpty()
                        if (cardId !in map) {
                            lookupById(cardId)?.let(::dispatchedCardToPresentedCardRef)?.let { ref ->
                                map[cardId] = ref
                            }
                        }
                    }
            }
        }
    }
    return map
}

internal fun dispatchedCardToPresentedCardRef(card: DispatchedCardRef): PresentedCardRef? {
    val detailsObj = card.detailsJson.trim().takeIf { it.isNotEmpty() }?.let { raw ->
        runCatching { CARD_JSON.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    }
    val descriptor = detailsObj?.get(Cards.KEY) as? JsonObject
    if (descriptor != null) {
        val customType = descriptor.stringOrNull("customType")
        val payload = descriptor["payload"] as? JsonObject
        if (customType != null && payload != null) {
            return PresentedCardRef.Payload(
                customType = customType,
                payload = payload,
                title = descriptor.stringOrNull("title") ?: card.title,
            )
        }
    }
    val rawArgs = card.argsJson.trim().takeIf { it.isNotEmpty() }?.let { raw ->
        runCatching { CARD_JSON.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    }
    val displayArgs = parseDisplayArguments(rawArgs)
    val trace = ToolTrace(
        id = card.cardId.hashCode().toLong(),
        name = card.toolName,
        arguments = displayArgs,
        status = ToolActivityStatus.DONE,
        output = card.outputText.takeIf { it.isNotBlank() },
        toolCallId = card.cardId,
        startedAt = card.createdAt,
        rawArguments = rawArgs,
        resultPayload = ToolResultPayload.Text(card.outputText),
        resultDetails = detailsObj,
    )
    return PresentedCardRef.Tool(trace)
}

internal fun parseDisplayArguments(args: JsonObject?): Map<String, String> =
    args?.entries?.associate { (key, value) ->
        val clean = if (value is JsonPrimitive && value.isString) value.content else value.toString()
        key to clean
    }.orEmpty()

internal suspend fun resolveSuperAttachment(
    raw: String,
    superRuntime: SuperRuntime,
    attachmentStore: AttachmentStore,
    superDir: File,
    routerWorkspaceDir: File,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Pair<AttachmentRef, File>? = withContext(ioDispatcher) {
    val artifactFile = runCatching { superRuntime.resolveArtifactFile(raw) }.getOrNull()
    if (artifactFile != null && artifactFile.isFile) {
        val resolved = attachmentStore.resolve(artifactFile.absolutePath, superDir)
            ?: superArtifactAttachmentRef(artifactFile)
        return@withContext resolved to artifactFile
    }
    val direct = attachmentStore.resolve(raw, routerWorkspaceDir)
        ?: attachmentStore.resolve(raw, superDir)
    if (direct != null) {
        val root = if (raw.startsWith(routerWorkspaceDir.absolutePath)) routerWorkspaceDir else superDir
        return@withContext direct to attachmentStore.file(direct, root)
    }
    null
}

internal fun superArtifactAttachmentRef(file: File): AttachmentRef {
    val mime = guessMime(file.name)
    return AttachmentRef(
        id = file.absolutePath,
        name = file.name,
        mime = mime,
        size = file.length(),
        path = file.absolutePath,
        kind = attachmentKind(mime, file.name),
    )
}

private fun JsonObject.stringOrNull(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private val CARD_JSON = Json { ignoreUnknownKeys = true }
