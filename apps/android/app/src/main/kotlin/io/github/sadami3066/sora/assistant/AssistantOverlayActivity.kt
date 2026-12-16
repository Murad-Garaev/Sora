package io.github.sadami3066.sora.assistant

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sadami3066.sora.SoraApplication
import io.github.sadami3066.sora.MainActivity
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.conversation.ConversationState
import io.github.sadami3066.sora.core.AssistantEntry
import io.github.sadami3066.sora.service.Diagnostics
import io.github.sadami3066.sora.core.resolveAttachmentRoot
import io.github.sadami3066.sora.data.AttachmentKind
import io.github.sadami3066.sora.data.AttachmentRef
import io.github.sadami3066.sora.data.ImageNormalizer
import io.github.sadami3066.sora.data.LanguagePreferences
import io.github.sadami3066.sora.data.OverlayEntryMode
import io.github.sadami3066.sora.data.activeGroupIdFromTarget
import io.github.sadami3066.sora.data.guessMime
import io.github.sadami3066.sora.data.relay.RelayLiveState
import io.github.sadami3066.sora.remote.RemoteFileClient
import io.github.sadami3066.sora.runtime.AgentRuntime
import io.github.sadami3066.sora.runtime.AgentRuntimeHost
import io.github.sadami3066.sora.runtime.GroupDispatchMode
import io.github.sadami3066.sora.runtime.GroupLocalAttachment
import io.github.sadami3066.sora.runtime.GroupMessage
import io.github.sadami3066.sora.runtime.GroupMessageImage
import io.github.sadami3066.sora.runtime.GroupReplyStatus
import io.github.sadami3066.sora.runtime.GroupRuntimeEvent
import io.github.sadami3066.sora.runtime.RuntimeActivity
import io.github.sadami3066.sora.runtime.RuntimeWorkspace
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.screen.ScreenCaptureResult
import io.github.sadami3066.sora.service.AgentService
import io.github.sadami3066.sora.theme.HostTheme
import io.github.sadami3066.sora.service.AppVisibility
import io.github.sadami3066.sora.service.NotificationCenter
import io.github.sadami3066.sora.ui.common.LocalSoraAvatarPresetId
import io.github.sadami3066.sora.ui.common.chat.AttachmentSource
import io.github.sadami3066.sora.ui.common.chat.AttachmentSourceSheet
import io.github.sadami3066.sora.ui.common.chat.CameraCaptureSheet
import io.github.sadami3066.sora.ui.common.chat.rememberAttachmentPickers
import io.github.sadami3066.sora.ui.common.isWorkspaceGrouped
import io.github.sadami3066.sora.ui.common.normalizedGroupedBotKeys
import io.github.sadami3066.sora.ui.common.chat.state.AttachmentImportFailure
import io.github.sadami3066.sora.ui.common.chat.state.AttachmentImporter
import io.github.sadami3066.sora.ui.common.chat.state.MAX_ATTACHMENTS
import io.github.sadami3066.sora.ui.common.shareChooser
import io.github.sadami3066.sora.ui.common.ProvideHostFiles
import io.github.sadami3066.sora.ui.common.chat.ProvidePluginManager
import io.github.sadami3066.sora.ui.groups.buildGroupMentionOptions
import io.github.sadami3066.sora.ui.common.canonicalBotRefForWorkspace
import io.github.sadami3066.sora.ui.groups.extractMentionTargets
import io.github.sadami3066.sora.ui.groups.groupFileSha256
import io.github.sadami3066.sora.ui.groups.mergeGroupMessages
import io.github.sadami3066.sora.ui.groups.resolveGroupAttachmentForPreview
import io.github.sadami3066.sora.ui.navigation.AppDestination
import io.github.sadami3066.sora.ui.shell.rememberShellConversationStrings
import io.github.sadami3066.sora.ui.superagent.SuperChatViewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext



class AssistantOverlayActivity : ComponentActivity() {
    private val graph by lazy { (application as SoraApplication).graph }
    private val draftStore by lazy {
        OverlayDraftStore(PreferencesOverlayDraftPersistence(this))
    }
    private var controller: AssistantOverlayController? = null
    private var requestedSessionId by mutableStateOf<String?>(null)
    private var entryGeneration by mutableIntStateOf(1)
    private var skipEntryBehavior by mutableStateOf(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LanguagePreferences.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableWindowTransitions()
        enableEdgeToEdge()
        AgentService.start(this)
        val initialIntentSessionId = intent.requestedSessionId()
        requestedSessionId = savedInstanceState?.getString(STATE_SESSION_ID)
            ?: initialIntentSessionId
        skipEntryBehavior = savedInstanceState == null && initialIntentSessionId != null
        requestedSessionId?.let { graph.activeSessionId.value = it }
        val language = LanguagePreferences(this).read()
        setContent {
            val chatUiStrings = rememberShellConversationStrings()
            val scope = rememberCoroutineScope()
            val uiPreferences by graph.appPreferences.preferences.collectAsStateWithLifecycle(
                initialValue = null,
            )
            val autoSpeak by graph.voicePreferences.autoSpeak.collectAsStateWithLifecycle(
                initialValue = false,
            )
            val overlayEntryMode by graph.overlayEntryPreferences.mode.collectAsStateWithLifecycle(
                initialValue = null,
            )
            val prefs = uiPreferences
            var selectedTarget by remember { mutableStateOf<OverlayTarget?>(null) }
            LaunchedEffect(requestedSessionId, prefs) {
                val req = requestedSessionId
                if (req != null) {
                    selectedTarget = when {
                        req == SuperRuntime.SUPER_THREAD_SESSION_ID -> OverlayTarget.Sora
                        req.startsWith("group:") -> OverlayTarget.Group(req.removePrefix("group:"))
                        else -> {
                            val botId = AgentRuntime.parseBotSessionId(req)
                                ?: SuperRuntime.parseCanonicalBotRef(req)?.second
                                ?: req
                            OverlayTarget.Bot(botId)
                        }
                    }
                } else if (selectedTarget == null && prefs != null) {
                    val activeGroupId = activeGroupIdFromTarget(prefs.activeChatTarget)
                    selectedTarget = when {
                        prefs.isSoraActive -> OverlayTarget.Sora
                        activeGroupId != null -> OverlayTarget.Group(activeGroupId)
                        else -> OverlayTarget.Bot("")
                    }
                }
            }
            val resolvedTarget = selectedTarget ?: OverlayTarget.Sora
            val isSuperOverlay = resolvedTarget is OverlayTarget.Sora
            val activeGroupId = (resolvedTarget as? OverlayTarget.Group)?.groupId
            val isBotOverlay = resolvedTarget is OverlayTarget.Bot
            val controller = remember {
                AssistantOverlayController(
                    runtime = graph.host,
                    store = graph.conversationStore,
                    activeSessionId = { graph.activeSessionId.value },
                    homeWorkspaceId = AgentRuntimeHost.HOME_ID,
                    scope = graph.appScope,
                    providers = graph.providerCatalog,
                    attachmentStore = graph.attachmentStore,
                    homeDir = graph.homeDir,
                    configuredProviders = { graph.configuredProviderIds() },
                    defaultModel = { graph.modelConfigStore.read() },
                    onSessionSelected = { sessionId -> graph.activeSessionId.value = sessionId },
                    initialSessionId = {
                        requestedSessionId?.takeUnless {
                            it == SuperRuntime.SUPER_THREAD_SESSION_ID || it.startsWith("group:")
                        }
                    },
                )
            }
            this.controller = controller
            LaunchedEffect(controller, prefs != null, isBotOverlay) {
                if (prefs == null) return@LaunchedEffect
                try {
                    graph.processRuntime.start()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Diagnostics.log(this@AssistantOverlayActivity, "overlay: process start failed", error)
                }
                controller.refreshLists()
                if (isBotOverlay) {
                    controller.start()
                }
            }
            val superDir = remember { File(graph.agentDir, "super") }
            val superRouterWorkspace = remember(superDir) { File(superDir, "router/workspace") }
            val superChatViewModel = remember(superDir, superRouterWorkspace, scope) {
                SuperChatViewModel(
                    superRuntime = graph.superRuntime,
                    providers = graph.providerCatalog,
                    configuredProviderIds = graph::configuredProviderIds,
                    attachmentStore = graph.attachmentStore,
                    superDir = superDir,
                    routerWorkspaceDir = superRouterWorkspace,
                    scope = scope,
                    strings = chatUiStrings,
                    groupsFlow = graph.groupCoordinator?.groups ?: MutableStateFlow(emptyList()),
                )
            }
            LaunchedEffect(chatUiStrings) {
                superChatViewModel.updateStrings(chatUiStrings)
            }
            LaunchedEffect(prefs != null, isSuperOverlay) {
                if (prefs != null && isSuperOverlay) {
                    try {
                        graph.superRuntime.ensureStarted()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Diagnostics.log(this@AssistantOverlayActivity, "overlay: super start failed", error)
                    }
                }
            }
            val normalState by controller.state.collectAsStateWithLifecycle()
            val superUiState by superChatViewModel.state.collectAsStateWithLifecycle()
            val groups by (graph.groupCoordinator?.groups ?: remember { MutableStateFlow(emptyList()) })
                .collectAsStateWithLifecycle()
            val relayState by graph.relayLive.state.collectAsStateWithLifecycle()
            val remoteDevices by graph.remoteTransport.devices.collectAsStateWithLifecycle()
            val selfDeviceId = graph.relayLive.currentAccount()?.deviceId?.takeIf { it.isNotBlank() }
                ?: superUiState.hostStatus.selfDeviceId
            val localDeviceName = graph.relayLive.currentAccount()?.deviceName?.takeIf { it.isNotBlank() }.orEmpty()
            val remoteDeviceNames = remember(remoteDevices) {
                remoteDevices.associate { it.deviceId to it.name }
            }
            val remoteServices = remember(relayState, remoteDevices, selfDeviceId, localDeviceName) {
                OverlayRemoteServices(
                    relayState = relayState,
                    remoteTransport = graph.remoteTransport,
                    remoteArtifactClient = graph.remoteArtifactClient,
                    remoteFileClient = graph.remoteFileClient,
                    selfDeviceId = selfDeviceId,
                    localDeviceName = localDeviceName,
                    remoteDeviceNames = remoteDeviceNames,
                )
            }
            val activeGroup = remember(activeGroupId, groups) {
                activeGroupId?.let { id -> groups.firstOrNull { it.id == id } }
            }
            val superTitle = NotificationCenter.SUPER_DISPLAY_TITLE
            val state = remember(
                resolvedTarget,
                activeGroup,
                normalState,
                superUiState,
                superTitle,
                superRouterWorkspace,
            ) {
                when (resolvedTarget) {
                    is OverlayTarget.Bot -> normalState
                    is OverlayTarget.Group -> normalState.copy(
                        sessionId = "group:${resolvedTarget.groupId}",
                        sessionTitle = activeGroup?.name.orEmpty(),
                        workspaceId = "",
                    )
                    is OverlayTarget.Sora -> {
                        val thread = superUiState.thread
                        val toolName = thread.activeToolText?.takeIf { it.isNotBlank() }
                        val activity = when {
                            !thread.busy -> null
                            toolName != null -> RuntimeActivity.RunningTool(toolName)
                            else -> RuntimeActivity.Thinking
                        }
                        val ws = RuntimeWorkspace(
                            id = SuperRuntime.SUPER_THREAD_SESSION_ID,
                            name = superTitle,
                            cwd = superRouterWorkspace.absolutePath,
                        )
                        val targetSessionId = SuperRuntime.SUPER_THREAD_SESSION_ID
                        val overlayError = when {
                            !thread.ready && thread.error != null -> AssistantOverlayError.StartFailed
                            superUiState.draft.localError == chatUiStrings.maxAttachments ->
                                AssistantOverlayError.AttachmentLimit
                            superUiState.draft.localError == chatUiStrings.attachmentTooLarge ->
                                AssistantOverlayError.AttachmentTooLarge
                            superUiState.draft.localError == chatUiStrings.attachmentFailed ->
                                AssistantOverlayError.AttachmentFailed
                            superUiState.error != null -> AssistantOverlayError.SendFailed
                            else -> null
                        }
                        val superProviders = superChatViewModel.configuredProviders()
                        val threadConfigured = thread.providerId.isNotBlank() &&
                            superProviders.any { it.id == thread.providerId }
                        AssistantOverlayState(
                            conversation = ConversationState(
                                messages = superUiState.messages,
                                loaded = thread.ready,
                                sending = thread.busy,
                                activity = activity,
                            ),
                            sessionId = targetSessionId,
                            sessionTitle = superTitle,
                            conversationCwd = superRouterWorkspace.absolutePath,
                            workspaceId = SuperRuntime.SUPER_THREAD_SESSION_ID,
                            workspaces = normalState.workspaces.ifEmpty { listOf(ws) },
                            providers = superProviders,
                            modelConfigured = threadConfigured,
                            providerId = if (threadConfigured) thread.providerId else "",
                            modelId = if (threadConfigured) thread.modelId else "",
                            modelLabel = if (threadConfigured) thread.modelLabel else "",
                            models = if (threadConfigured) superUiState.models else emptyList(),
                            thinkingLevel = if (threadConfigured) thread.thinkingLevel else io.github.sadami3066.sora.runtime.ThinkingLevel.OFF,
                            thinkingLevels = if (threadConfigured) superUiState.thinkingLevels else listOf(io.github.sadami3066.sora.runtime.ThinkingLevel.OFF),
                            attachments = superUiState.draft.attachments,
                            importingAttachment = superUiState.draft.importingAttachment,
                            error = overlayError,
                        )
                    }
                }
            }
            val pendingQuestions by graph.questionCenter.pending.collectAsStateWithLifecycle()
            val pendingBotQuestions by graph.superRuntime.pendingBotQuestions.collectAsStateWithLifecycle()
            val sessionQuestions = remember(isSuperOverlay, pendingQuestions, pendingBotQuestions, state.sessionId, superUiState) {
                if (!isSuperOverlay) {
                    pendingQuestions.filter { it.sessionId == state.sessionId }
                } else {
                    val superQ = superUiState.thread.pendingQuestion?.copy(
                        sessionId = SuperRuntime.SUPER_THREAD_SESSION_ID,
                    )
                    listOfNotNull(superQ) + pendingBotQuestions
                }
            }
            val context = LocalContext.current
            val resources = LocalResources.current
            val missingFileMessage = stringResource(R.string.assistant_attach_missing)
            val shareFailedMessage = stringResource(R.string.present_share_failed)
            val shareTitle = stringResource(R.string.assistant_attach_share)
            var preview by remember { mutableStateOf<AssistantOverlayPreview?>(null) }
            var attachSheetOpen by remember { mutableStateOf(false) }
            var cameraSheetOpen by remember { mutableStateOf(false) }

            val groupCoordinator = graph.groupCoordinator
            var groupMessages by remember(activeGroupId) { mutableStateOf<List<GroupMessage>>(emptyList()) }
            var groupLoading by remember(activeGroupId) { mutableStateOf(activeGroupId != null) }
            val groupStreamingTextByKey = remember(activeGroupId) { mutableStateMapOf<String, String>() }
            val groupAttachmentProgressByKey = remember(activeGroupId) {
                mutableStateMapOf<String, GroupRuntimeEvent.AttachmentTransferProgress>()
            }
            var groupDownloadingAttachmentId by remember(activeGroupId) { mutableStateOf<String?>(null) }
            var groupPendingAttachments by remember(activeGroupId) { mutableStateOf<List<AttachmentRef>>(emptyList()) }
            var groupImportingCount by remember(activeGroupId) { mutableIntStateOf(0) }
            var groupSending by remember(activeGroupId) { mutableStateOf(false) }
            var groupActionError by remember(activeGroupId) { mutableStateOf<String?>(null) }
            val groupAttachmentRoot = remember(context, activeGroupId) {
                File(context.filesDir, "group-artifacts/${activeGroupId ?: "default"}").apply { mkdirs() }
            }
            val workspaceByRef = remember(normalState.workspaces, selfDeviceId) {
                normalState.workspaces.associateBy { canonicalBotRefForWorkspace(it, selfDeviceId) }
            }
            val memberWorkspaces = remember(activeGroup?.memberBotRefs, workspaceByRef) {
                activeGroup?.memberBotRefs.orEmpty().mapNotNull { workspaceByRef[it] }
            }
            val mentionOptions = remember(memberWorkspaces, selfDeviceId, localDeviceName) {
                buildGroupMentionOptions(memberWorkspaces, selfDeviceId, localDeviceName)
            }
            val groupImporter = remember {
                AttachmentImporter(graph.attachmentStore, scope, Dispatchers.IO)
            }
            val attachGroupUri: (Uri) -> Unit = { uri ->
                val targetGroupId = activeGroup?.id
                if (targetGroupId != null) {
                    if (groupPendingAttachments.size >= MAX_ATTACHMENTS) {
                        groupActionError = chatUiStrings.maxAttachments
                    } else {
                        groupImporter.import(
                            sessionId = targetGroupId,
                            root = groupAttachmentRoot,
                            currentSession = { activeGroupId },
                            attachmentCount = { groupPendingAttachments.size },
                            load = { graph.attachmentStore.import(uri, groupAttachmentRoot) },
                            onStart = { groupImportingCount += 1 },
                            onImported = { ref ->
                                groupPendingAttachments = groupPendingAttachments + ref
                                groupActionError = null
                            },
                            onFailure = { failure ->
                                groupActionError = when (failure) {
                                    AttachmentImportFailure.LIMIT -> chatUiStrings.maxAttachments
                                    AttachmentImportFailure.TOO_LARGE -> chatUiStrings.attachmentTooLarge
                                    else -> chatUiStrings.attachmentFailed
                                }
                            },
                            onFinished = {
                                groupImportingCount = (groupImportingCount - 1).coerceAtLeast(0)
                            },
                        )
                    }
                }
            }

            LaunchedEffect(activeGroupId, groupCoordinator) {
                val gId = activeGroupId ?: return@LaunchedEffect
                val coord = groupCoordinator ?: run {
                    groupLoading = false
                    return@LaunchedEffect
                }
                groupLoading = true
                runCatching { coord.listMessages(gId, limit = 40) }
                    .onSuccess { page -> groupMessages = page.messages }
                    .onFailure { err -> groupActionError = err.message ?: chatUiStrings.requestFailed }
                groupLoading = false
                coord.events.collect { event ->
                    when (event) {
                        is GroupRuntimeEvent.MessageAdded -> {
                            if (event.groupId == gId) {
                                groupMessages = mergeGroupMessages(groupMessages, listOf(event.message))
                            }
                        }
                        is GroupRuntimeEvent.ReplyUpdated -> {
                            if (event.groupId != gId) return@collect
                            groupMessages = groupMessages.map { msg ->
                                if (msg.id == event.messageId) {
                                    val others = msg.replies.filterNot { it.botRef == event.reply.botRef }
                                    msg.copy(replies = others + event.reply)
                                } else {
                                    msg
                                }
                            }
                            val key = "${event.messageId}|${event.reply.botRef}|${event.reply.attempt}"
                            if (event.reply.status.isTerminal ||
                                event.reply.text.length >= (groupStreamingTextByKey[key]?.length ?: 0)
                            ) {
                                groupStreamingTextByKey.remove(key)
                            }
                        }
                        is GroupRuntimeEvent.ReplyTextDelta -> {
                            if (event.groupId != gId || event.delta.isEmpty()) return@collect
                            val existingReply = groupMessages.firstOrNull { it.id == event.messageId }
                                ?.replies?.firstOrNull { it.botRef == event.botRef }
                            if (existingReply?.status?.isTerminal == true) return@collect
                            val key = "${event.messageId}|${event.botRef}|${existingReply?.attempt ?: 1}"
                            val base = groupStreamingTextByKey[key] ?: existingReply?.text.orEmpty()
                            groupStreamingTextByKey[key] = base + event.delta
                        }
                        is GroupRuntimeEvent.AttachmentTransferProgress -> {
                            if (event.groupId == gId) {
                                groupAttachmentProgressByKey["${event.messageId}:${event.attachmentId}:${event.targetDeviceId}"] = event
                            }
                        }
                        else -> Unit
                    }
                }
            }

            val groupActiveReplyCount = remember(groupMessages) {
                groupMessages.sumOf { msg ->
                    msg.replies.count {
                        it.status == GroupReplyStatus.PENDING ||
                            it.status == GroupReplyStatus.QUEUED ||
                            it.status == GroupReplyStatus.RUNNING
                    }
                }
            }

            fun submitGroupMessage(raw: String, followUp: Boolean) {
                val coord = groupCoordinator ?: return
                val group = activeGroup ?: return
                val trimmed = raw.trim()
                val snapshotAtts = groupPendingAttachments
                if ((trimmed.isEmpty() && snapshotAtts.isEmpty()) || group.memberBotRefs.isEmpty()) return
                val targets = extractMentionTargets(trimmed, mentionOptions)
                val mode = if (followUp) GroupDispatchMode.STEER else GroupDispatchMode.QUEUE
                groupActionError = null
                groupSending = true
                scope.launch {
                    runCatching {
                        val (imgs, localAttachments) = withContext(Dispatchers.IO) {
                            val images = mutableListOf<GroupMessageImage>()
                            val stagedAtts = mutableListOf<GroupLocalAttachment>()
                            val stagedDir = File(groupAttachmentRoot, "staged").apply { mkdirs() }
                            for (ref in snapshotAtts) {
                                val file = graph.attachmentStore.file(ref, groupAttachmentRoot)
                                if (ref.kind == AttachmentKind.IMAGE) {
                                    val normalized = ImageNormalizer.normalize(file, ref.mime.ifBlank { guessMime(file.name) })
                                        ?: error(resources.getString(R.string.group_unsupported_attachment, ref.name))
                                    images += GroupMessageImage(normalized.data, normalized.mimeType, ref.name)
                                } else if (file.isFile) {
                                    val sizeBytes = file.length()
                                    if (sizeBytes > RemoteFileClient.MAX_TRANSFER_BYTES) {
                                        error(resources.getString(R.string.group_attachment_too_large, ref.name))
                                    }
                                    val attId = "gatt_${UUID.randomUUID().toString().replace("-", "").take(16)}"
                                    val safeName = ref.name.substringAfterLast('/').substringAfterLast('\\')
                                        .replace("..", "_").ifBlank { "attachment.bin" }
                                    val durable = File(stagedDir, "${attId}_$safeName")
                                    file.inputStream().use { input -> durable.outputStream().use { output -> input.copyTo(output) } }
                                    stagedAtts += GroupLocalAttachment(
                                        id = attId,
                                        name = safeName,
                                        mimeType = ref.mime.ifBlank { guessMime(safeName) },
                                        size = sizeBytes,
                                        sha256 = groupFileSha256(durable),
                                        localPath = durable.canonicalPath,
                                        kind = if (ref.kind == AttachmentKind.TEXT) "text" else "file",
                                    )
                                }
                            }
                            images.take(6) to stagedAtts.toList()
                        }
                        coord.sendMessage(
                            groupId = group.id,
                            text = trimmed,
                            images = imgs,
                            targetBotRefs = targets,
                            mode = mode,
                            attachments = localAttachments,
                        )
                    }.onSuccess {
                        groupPendingAttachments = emptyList()
                    }.onFailure { err ->
                        groupActionError = err.message ?: chatUiStrings.requestFailed
                    }
                    groupSending = false
                }
            }

            val groupUi = activeGroup?.let { group ->
                OverlayGroupUiState(
                    group = group,
                    messages = groupMessages,
                    loading = groupLoading,
                    streamingTextByKey = groupStreamingTextByKey.toMap(),
                    attachmentProgressByKey = groupAttachmentProgressByKey.toMap(),
                    downloadingAttachmentId = groupDownloadingAttachmentId,
                    workspaceByRef = workspaceByRef,
                    memberWorkspaces = memberWorkspaces,
                    mentionOptions = mentionOptions,
                    remoteServices = remoteServices,
                    attachmentRoot = groupAttachmentRoot,
                    pendingAttachments = groupPendingAttachments,
                    importingCount = groupImportingCount,
                    sending = groupSending,
                    activeReplyCount = groupActiveReplyCount,
                    canSend = groupCoordinator != null && group.memberBotRefs.isNotEmpty(),
                    onOpenGroupAttachment = { att ->
                        if (groupDownloadingAttachmentId != att.id) {
                            scope.launch {
                                groupActionError = null
                                groupDownloadingAttachmentId = att.id
                                runCatching {
                                    resolveGroupAttachmentForPreview(
                                        att = att,
                                        groupAttachmentRoot = groupAttachmentRoot,
                                        selfDeviceId = selfDeviceId,
                                        remoteFileClient = graph.remoteFileClient,
                                    )
                                }.onSuccess { (ref, file) ->
                                    preview = AssistantOverlayPreview(ref, file)
                                }.onFailure { err ->
                                    groupActionError = err.message ?: resources.getString(R.string.group_attachment_failed)
                                }
                                groupDownloadingAttachmentId = null
                            }
                        }
                    },
                    onPreviewGroupImage = { img, index, msgId ->
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    val bytes = Base64.decode(img.data, Base64.DEFAULT)
                                    val ext = when {
                                        img.mimeType.contains("png", ignoreCase = true) -> "png"
                                        img.mimeType.contains("webp", ignoreCase = true) -> "webp"
                                        img.mimeType.contains("gif", ignoreCase = true) -> "gif"
                                        else -> "jpg"
                                    }
                                    val previewDir = File(groupAttachmentRoot, "preview").apply { mkdirs() }
                                    val safeName = img.name?.takeIf { it.isNotBlank() } ?: "image_${index + 1}.$ext"
                                    val fileName = "img_${msgId}_$index.$ext"
                                    val outFile = File(previewDir, fileName)
                                    if (!outFile.exists() || outFile.length() != bytes.size.toLong()) {
                                        outFile.writeBytes(bytes)
                                    }
                                    AttachmentRef(
                                        id = "img_${msgId}_$index",
                                        name = safeName,
                                        mime = img.mimeType,
                                        size = bytes.size.toLong(),
                                        path = "preview/$fileName",
                                        kind = AttachmentKind.IMAGE,
                                    ) to outFile
                                }
                            }.onSuccess { (ref, file) ->
                                preview = AssistantOverlayPreview(ref, file)
                            }
                        }
                    },
                    onRetryReply = { msgId, botRef ->
                        scope.launch {
                            runCatching { groupCoordinator?.retryReply(group.id, msgId, botRef) }
                                .onFailure { err -> groupActionError = err.message }
                        }
                    },
                    onStopReply = { msgId, botRef ->
                        scope.launch {
                            runCatching {
                                groupCoordinator?.stopGroup(
                                    groupId = group.id,
                                    botRef = botRef,
                                    messageId = msgId,
                                    cancelQueued = false,
                                )
                            }.onFailure { err -> groupActionError = err.message }
                        }
                    },
                    onPromoteQueued = { msgId, botRef ->
                        scope.launch {
                            runCatching { groupCoordinator?.promoteQueuedReply(group.id, msgId, botRef) }
                                .onFailure { err -> groupActionError = err.message }
                        }
                    },
                    onCancelQueued = { msgId, botRef ->
                        scope.launch {
                            runCatching { groupCoordinator?.cancelQueuedReply(group.id, msgId, botRef) }
                                .onFailure { err -> groupActionError = err.message }
                        }
                    },
                    onAnswerReplyQuestion = { msgId, botRef, reqId, answers ->
                        scope.launch {
                            runCatching { groupCoordinator?.answerReplyQuestion(group.id, msgId, botRef, reqId, answers) }
                                .onFailure { err -> groupActionError = err.message }
                        }
                    },
                    onOpenMemberBot = { botId ->
                        selectedTarget = OverlayTarget.Bot(botId)
                        controller.selectBot(botId)
                    },
                    onRemoveGroupAttachment = { id ->
                        val removed = groupPendingAttachments.firstOrNull { it.id == id }
                        groupPendingAttachments = groupPendingAttachments.filterNot { it.id == id }
                        if (removed != null) {
                            scope.launch(Dispatchers.IO) {
                                runCatching { graph.attachmentStore.delete(removed, groupAttachmentRoot) }
                            }
                        }
                    },
                    onOpenGroupPendingAttachment = { ref ->
                        preview = AssistantOverlayPreview(ref, graph.attachmentStore.file(ref, groupAttachmentRoot))
                    },
                    onStopGroup = {
                        scope.launch {
                            runCatching { groupCoordinator?.stopGroup(group.id, cancelQueued = false) }
                                .onFailure { err -> groupActionError = err.message }
                        }
                    },
                )
            }

            val attachmentPickers = rememberAttachmentPickers { uri ->
                when (resolvedTarget) {
                    is OverlayTarget.Sora -> superChatViewModel.attach(uri)
                    is OverlayTarget.Group -> attachGroupUri(uri)
                    is OverlayTarget.Bot -> controller.attach(uri)
                }
            }
            val attachmentRoot = remember(resolvedTarget, state.conversationCwd, superRouterWorkspace, groupAttachmentRoot) {
                when (resolvedTarget) {
                    is OverlayTarget.Sora -> superRouterWorkspace
                    is OverlayTarget.Group -> groupAttachmentRoot
                    is OverlayTarget.Bot -> resolveAttachmentRoot(state.conversationCwd, graph.homeDir)
                }
            }

            val openFile: (String) -> Unit = { raw ->
                scope.launch {
                    if (isSuperOverlay) {
                        val resolved = superChatViewModel.resolveFile(raw)
                        if (resolved == null) {
                            Toast.makeText(context, missingFileMessage, Toast.LENGTH_SHORT).show()
                        } else {
                            preview = AssistantOverlayPreview(
                                attachment = resolved.first,
                                file = resolved.second,
                            )
                        }
                    } else {
                        val resolved = graph.attachmentStore.resolve(raw, attachmentRoot)
                        if (resolved == null) {
                            Toast.makeText(context, missingFileMessage, Toast.LENGTH_SHORT).show()
                        } else {
                            preview = AssistantOverlayPreview(
                                attachment = resolved,
                                file = graph.attachmentStore.file(resolved, attachmentRoot),
                            )
                        }
                    }
                }
            }
            val shareFile: (String) -> Unit = { raw ->
                scope.launch {
                    if (isSuperOverlay) {
                        val resolved = superChatViewModel.resolveFile(raw)
                        if (resolved == null) {
                            Toast.makeText(context, missingFileMessage, Toast.LENGTH_SHORT).show()
                        } else {
                            val intent = graph.attachmentStore.shareIntent(resolved.first, resolved.second.parentFile ?: attachmentRoot)
                            if (intent != null) {
                                context.startActivity(shareChooser(context, intent, shareTitle))
                            } else {
                                Toast.makeText(context, shareFailedMessage, Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else {
                        val resolved = graph.attachmentStore.resolve(raw, attachmentRoot)
                        if (resolved == null) {
                            Toast.makeText(context, missingFileMessage, Toast.LENGTH_SHORT).show()
                        } else {
                            val intent = graph.attachmentStore.shareIntent(resolved, attachmentRoot)
                            if (intent != null) {
                                context.startActivity(shareChooser(context, intent, shareTitle))
                            } else {
                                Toast.makeText(context, shareFailedMessage, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }

            HostTheme(controller = graph.themeController) {
                val resolvedEntryMode = overlayEntryMode
                if (prefs != null && resolvedEntryMode != null) {
                    ProvidePluginManager(graph.pluginManager) {
                        ProvideHostFiles(graph.hostFiles) {
                    CompositionLocalProvider(LocalSoraAvatarPresetId provides prefs.soraAvatarPresetId) {
                    val groupedBotKeys = remember(groups, selfDeviceId) {
                        normalizedGroupedBotKeys(groups, selfDeviceId)
                    }
                    val enabledSoraTeamCount = remember(
                        normalState.workspaces,
                        groups,
                        groupedBotKeys,
                        selfDeviceId,
                    ) {
                        normalState.workspaces.count { ws ->
                            ws.enabledInSuper && !isWorkspaceGrouped(ws, groupedBotKeys, selfDeviceId)
                        } + groups.count { it.enabledInSuper }
                    }
                    AssistantOverlayScreen(
                        state = state,
                        pendingQuestions = sessionQuestions,
                        preview = preview,
                        draftStore = draftStore,
                        config = AssistantOverlayConfig(
                            autoSpeak = autoSpeak,
                            entryMode = if (skipEntryBehavior) OverlayEntryMode.NONE else resolvedEntryMode,
                            entryGeneration = entryGeneration,
                            processDetail = prefs.processDetail,
                            chatFontScale = prefs.chatFontScale,
                            language = language,
                            attachmentRoot = attachmentRoot,
                            switcherVisible = true,
                        ),
                        switcherData = OverlaySwitcherData(
                            activeTarget = resolvedTarget,
                            soraBusy = superUiState.thread.busy,
                            enabledSoraTeamCount = enabledSoraTeamCount,
                            groups = groups,
                            relayOnline = relayState == RelayLiveState.Online,
                            localDeviceName = localDeviceName,
                            selfDeviceId = selfDeviceId,
                            onSelectSora = {
                                selectedTarget = OverlayTarget.Sora
                                scope.launch { runCatching { graph.superRuntime.ensureStarted() } }
                            },
                            onSelectGroup = { groupId ->
                                selectedTarget = OverlayTarget.Group(groupId)
                            },
                        ),
                        groupUi = groupUi,
                        remoteServices = remoteServices,
                        groupError = groupActionError,
                    actions = AssistantOverlayActions(
                        onDismiss = { finish() },
                        onOpenInApp = ::openInApp,
                        onSend = { text, followUp ->
                            when (resolvedTarget) {
                                is OverlayTarget.Sora -> superChatViewModel.sendDirect(text)
                                is OverlayTarget.Group -> {
                                    submitGroupMessage(text, followUp)
                                    true
                                }
                                is OverlayTarget.Bot -> controller.send(text, followUp)
                            }
                        },
                        onStop = {
                            when (resolvedTarget) {
                                is OverlayTarget.Sora -> superChatViewModel.stop()
                                is OverlayTarget.Group -> groupUi?.onStopGroup?.invoke()
                                is OverlayTarget.Bot -> controller.stop()
                            }
                        },
                        onRetry = { msgId ->
                            if (isSuperOverlay) superChatViewModel.retryMessage(msgId) else controller.retry(msgId)
                        },
                        onToggleStep = { msgId, stepId ->
                            if (isSuperOverlay) superChatViewModel.toggleStep(stepId) else controller.toggleStep(msgId, stepId)
                        },
                        onAnswerQuestion = { pending, answers ->
                            when {
                                pending.sessionId == SuperRuntime.SUPER_THREAD_SESSION_ID -> {
                                    superChatViewModel.answerSuperQuestion(pending.requestId, answers)
                                }

                                pendingQuestions.any { it.requestId == pending.requestId } -> {
                                    graph.questionCenter.answer(pending.requestId, answers)
                                }

                                else -> {
                                    val dispatch = graph.superRuntime.activeDispatches.value.firstOrNull {
                                        it.pendingQuestion?.requestId == pending.requestId ||
                                            it.botRef == pending.sessionId ||
                                            AgentRuntime.botSessionId(it.botId) == pending.sessionId
                                    }
                                    if (dispatch != null) {
                                        scope.launch {
                                            runCatching {
                                                graph.superRuntime.answerBotQuestion(dispatch.botRef, pending.requestId, answers)
                                            }
                                        }
                                    } else {
                                        graph.questionCenter.answer(pending.requestId, answers)
                                    }
                                }
                            }
                        },
                        onOpenPreview = { attachment ->
                            preview = AssistantOverlayPreview(
                                attachment = attachment,
                                file = graph.attachmentStore.file(attachment, attachmentRoot),
                            )
                        },
                        onPickAttachment = { attachSheetOpen = true },
                        onOpenCamera = { cameraSheetOpen = true },
                        onCaptureScreen = { graph.mainScreenCaptureService.capture() },
                        onAttachUri = { uri ->
                            when (resolvedTarget) {
                                is OverlayTarget.Sora -> superChatViewModel.attach(uri)
                                is OverlayTarget.Group -> attachGroupUri(uri)
                                is OverlayTarget.Bot -> controller.attach(uri)
                            }
                        },
                        onRemoveAttachment = { id ->
                            when (resolvedTarget) {
                                is OverlayTarget.Sora -> superChatViewModel.removeAttachment(id)
                                is OverlayTarget.Group -> groupUi?.onRemoveGroupAttachment?.invoke(id)
                                is OverlayTarget.Bot -> controller.removeAttachment(id)
                            }
                        },
                        onOpenFile = openFile,
                        onShareFile = shareFile,
                        onOpenMiniapp = { state.sessionId?.let(::openInApp) },
                        onOpenPluginPage = { pluginId, pageId ->
                            startActivity(
                                Intent(this@AssistantOverlayActivity, MainActivity::class.java)
                                    .setAction(Intent.ACTION_VIEW)
                                    .setData(Uri.parse("sora://plugins/$pluginId/${Uri.encode(pageId)}")),
                            )
                            finish()
                        },
                        onSelectBot = { botId ->
                            selectedTarget = OverlayTarget.Bot(botId)
                            controller.selectBot(botId)
                        },
                        onResetBot = { botId ->
                            selectedTarget = OverlayTarget.Bot(botId)
                            controller.resetBot(botId)
                        },
                        onRefreshLists = controller::refreshLists,
                        onSelectProvider = { providerId ->
                            if (isSuperOverlay) superChatViewModel.setProvider(providerId) else controller.selectProvider(providerId)
                        },
                        onSelectModel = { modelId ->
                            if (isSuperOverlay) superChatViewModel.setModel(modelId) else controller.selectModel(modelId)
                        },
                        onSelectThinking = { level ->
                            if (isSuperOverlay) superChatViewModel.setThinkingLevel(level) else controller.selectThinking(level)
                        },
                        onManageProviders = ::openProvidersSettings,
                        onClearQueue = controller::clearQueue,
                        onRemoveQueued = controller::removeQueued,
                        onSendQueued = controller::sendQueued,
                        onRetryStart = {
                            if (isSuperOverlay) superChatViewModel.retryLastError() else controller.start()
                        },
                        onDismissPreview = { preview = null },
                        onSharePreview = {
                            scope.launch {
                                preview?.let { current ->
                                    val intent = graph.attachmentStore.shareIntent(current.attachment, current.file.parentFile ?: attachmentRoot)
                                    if (intent != null) {
                                        context.startActivity(shareChooser(context, intent, shareTitle))
                                    } else {
                                        Toast.makeText(context, shareFailedMessage, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                    ),
                )
                    }
                if (attachSheetOpen) {
                    AttachmentSourceSheet(
                        onDismiss = { attachSheetOpen = false },
                        onPick = { source ->
                            attachSheetOpen = false
                            when (source) {
                                AttachmentSource.IMAGE -> attachmentPickers.pickImages()
                                AttachmentSource.FILE -> attachmentPickers.pickFiles()
                                AttachmentSource.CAMERA -> cameraSheetOpen = true
                            }
                        },
                    )
                }
                if (cameraSheetOpen) {
                    CameraCaptureSheet(
                        onDismiss = { cameraSheetOpen = false },
                        onCaptured = { uri ->
                            cameraSheetOpen = false
                            when (resolvedTarget) {
                                is OverlayTarget.Sora -> superChatViewModel.attach(uri)
                                is OverlayTarget.Group -> attachGroupUri(uri)
                                is OverlayTarget.Bot -> controller.attach(uri)
                            }
                        },
                    )
                }
                }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val sessionId = intent.requestedSessionId()
        skipEntryBehavior = sessionId != null
        entryGeneration += 1
        requestedSessionId = sessionId
        if (sessionId == null) return
        graph.activeSessionId.value = sessionId
        val isBotTarget = sessionId != SuperRuntime.SUPER_THREAD_SESSION_ID && !sessionId.startsWith("group:")
        if (isBotTarget) {
            controller?.openSession(sessionId)
        }
    }

    override fun onStart() {
        super.onStart()
        AppVisibility.overlayStarted()
        graph.notificationCenter.onAppForegrounded()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val preserved = requestedSessionId?.takeIf {
            it == SuperRuntime.SUPER_THREAD_SESSION_ID || it.startsWith("group:")
        }
        val toSave = preserved ?: controller?.state?.value?.sessionId
        toSave?.let { outState.putString(STATE_SESSION_ID, it) }
    }

    override fun onStop() {
        AppVisibility.overlayStopped()
        super.onStop()
    }

    override fun onDestroy() {
        controller?.reset()
        controller = null
        super.onDestroy()
    }

    override fun finish() {
        super.finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun disableWindowTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun openInApp(sessionId: String?) {
        val target = sessionId ?: return
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(NotificationCenter.EXTRA_SESSION_ID, target),
        )
        finish()
    }

    private fun openProvidersSettings() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_ROUTE, AppDestination.Providers.routeKey),
        )
        finish()
    }

    private companion object {
        const val STATE_SESSION_ID = "io.github.sadami3066.sora.extra.STATE_SESSION_ID"
    }
}

private fun Intent.requestedSessionId(): String? =
    getStringExtra(AssistantEntry.EXTRA_SESSION_ID)?.takeIf { it.isNotBlank() }
