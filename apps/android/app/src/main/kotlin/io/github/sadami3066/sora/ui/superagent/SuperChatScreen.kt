package io.github.sadami3066.sora.ui.superagent

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.data.AppLanguage
import io.github.sadami3066.sora.data.AttachmentExport
import io.github.sadami3066.sora.data.AttachmentKind
import io.github.sadami3066.sora.data.AttachmentRef
import io.github.sadami3066.sora.data.AttachmentStore
import io.github.sadami3066.sora.data.COMPACTION_TRIGGER_DEFAULT
import io.github.sadami3066.sora.data.ProcessDetail
import io.github.sadami3066.sora.data.exportShareIntent
import io.github.sadami3066.sora.design.DdDialog
import io.github.sadami3066.sora.design.DdIcon
import io.github.sadami3066.sora.design.DdIcons
import io.github.sadami3066.sora.design.DdMotion
import io.github.sadami3066.sora.design.DdPressable
import io.github.sadami3066.sora.design.DdSpacing
import io.github.sadami3066.sora.design.DdSpinner
import io.github.sadami3066.sora.design.DdText
import io.github.sadami3066.sora.design.DdTextAction
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.LocalDdMotionEnabled
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.runtime.ProviderSummary
import io.github.sadami3066.sora.ui.common.BotAvatar
import io.github.sadami3066.sora.ui.common.PiBrandMark
import io.github.sadami3066.sora.ui.common.SoraAtmosphereSurface
import io.github.sadami3066.sora.ui.common.chat.UsageSheet
import io.github.sadami3066.sora.ui.common.shareChooser
import io.github.sadami3066.sora.ui.common.chat.AskQuestionCard
import io.github.sadami3066.sora.ui.common.chat.AttachmentPreviewDialog
import io.github.sadami3066.sora.ui.common.chat.AttachmentSource
import io.github.sadami3066.sora.ui.common.chat.AttachmentSourceSheet
import io.github.sadami3066.sora.ui.common.chat.CameraCaptureSheet
import io.github.sadami3066.sora.ui.common.chat.ChatComposer
import io.github.sadami3066.sora.ui.common.chat.ChatComposerActions
import io.github.sadami3066.sora.ui.common.chat.ChatComposerState
import io.github.sadami3066.sora.ui.common.chat.ChatErrorNoticeBar
import io.github.sadami3066.sora.ui.common.chat.ChatScrollFollowEffect
import io.github.sadami3066.sora.ui.common.chat.LoadEarlierPill
import io.github.sadami3066.sora.ui.common.chat.rememberChatHistoryWindow
import io.github.sadami3066.sora.ui.common.chat.ChatTurn
import io.github.sadami3066.sora.ui.common.chat.copyToClipboard
import io.github.sadami3066.sora.ui.common.chat.exportResolvedAttachment
import io.github.sadami3066.sora.ui.common.chat.rememberAttachmentPickers
import io.github.sadami3066.sora.ui.common.chat.rememberChatScrollController
import io.github.sadami3066.sora.ui.common.chat.rememberSuperEmptyCopy
import io.github.sadami3066.sora.ui.common.chat.rememberSuperWindowInsets
import io.github.sadami3066.sora.ui.common.chat.shareResolvedAttachment
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun SuperChatScreen(
    viewModel: SuperChatViewModel,
    attachmentStore: AttachmentStore,
    superDir: File,
    attachmentRoot: File,
    configuredProviders: List<ProviderSummary>,
    processDetail: ProcessDetail,
    chatFontScale: Float,
    voiceLanguage: AppLanguage,
    onOpenDrawer: () -> Unit,
    onOpenTeam: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenBot: (botId: String, deviceId: String) -> Unit,
    onManageProviders: () -> Unit,
    onOpenMiniapp: (String) -> Unit,
    onOpenPluginPage: (String, String) -> Unit,
    modifier: Modifier = Modifier,
    nickname: String = "",
    compactionTriggerPercent: Int = COMPACTION_TRIGGER_DEFAULT,
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val colors = soraColors()
    val motionEnabled = LocalDdMotionEnabled.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val listState = rememberLazyListState()
    val scrollController = rememberChatScrollController(listState)
    val density = LocalDensity.current
    val chatDensity = remember(density, chatFontScale) {
        Density(density = density.density, fontScale = density.fontScale * chatFontScale)
    }

    val imeInsets = WindowInsets.ime
    val insetsState = rememberSuperWindowInsets()
    val stableStatusTopPx = insetsState.statusTopPx
    val bottomInset = insetsState.bottomInset

    var overlayHeightPx by remember { mutableIntStateOf(0) }
    var archiveConfirmOpen by rememberSaveable { mutableStateOf(false) }
    var takeoverConfirmOpen by rememberSaveable { mutableStateOf(false) }
    var forceTakeoverConfirmOpen by rememberSaveable { mutableStateOf(false) }
    var usageSheetOpen by remember { mutableStateOf(false) }
    var pendingLocalSend by remember { mutableStateOf(false) }
    var attachmentSheetOpen by remember { mutableStateOf(false) }
    var cameraSheetOpen by remember { mutableStateOf(false) }
    var previewTarget by remember { mutableStateOf<Pair<AttachmentRef, File>?>(null) }

    val attachmentPickers = rememberAttachmentPickers { uri -> viewModel.attach(uri) }
    val copiedMessage = stringResource(R.string.assistant_copied)
    val missingMessage = stringResource(R.string.assistant_attach_missing)
    val openFailedMessage = stringResource(R.string.present_open_failed)
    val shareFailedMessage = stringResource(R.string.present_share_failed)
    val shareChooserTitle = stringResource(R.string.assistant_attach_share)
    val exportDone = stringResource(R.string.files_export_done)
    val exportDonePathFormat = stringResource(R.string.files_export_done_path)

    fun copyText(text: String) {
        if (copyToClipboard(context, text)) {
            Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
        }
    }

    fun openFileRef(raw: String) {
        scope.launch {
            handleOpenSuperFileRef(
                context = context,
                resolveFile = viewModel::resolveFile,
                raw = raw,
                attachmentStore = attachmentStore,
                superDir = superDir,
                attachmentRoot = attachmentRoot,
                missingMessage = missingMessage,
                openFailedMessage = openFailedMessage,
                onPreview = { previewTarget = it },
            )
        }
    }

    fun shareFileRef(raw: String) {
        scope.launch {
            handleShareSuperFileRef(
                context = context,
                resolveFile = viewModel::resolveFile,
                raw = raw,
                attachmentStore = attachmentStore,
                superDir = superDir,
                attachmentRoot = attachmentRoot,
                missingMessage = missingMessage,
                shareTitle = shareChooserTitle,
                shareFailedMessage = shareFailedMessage,
                exportDone = exportDone,
                exportDonePathFormat = exportDonePathFormat,
            )
        }
    }

    var knownMessageCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(ui.messages.size, pendingLocalSend) {
        if (ui.messages.isNotEmpty() && (scrollController.following || pendingLocalSend)) {
            val shouldAnimate = motionEnabled && (knownMessageCount > 0 || pendingLocalSend)
            scrollController.jumpToBottom(animate = shouldAnimate)
            pendingLocalSend = false
        }
        knownMessageCount = ui.messages.size
    }

    ChatScrollFollowEffect(
        controller = scrollController,
        sessionKey = "super-router",
        sending = ui.thread.busy,
        smooth = motionEnabled,
    )

    LaunchedEffect(scrollController, imeInsets) {
        snapshotFlow { imeInsets.getBottom(density) to overlayHeightPx }.collect {
            scrollController.anchorToBottom()
        }
    }

    LaunchedEffect(ui.thread.pendingQuestion?.requestId) {
        if (ui.thread.pendingQuestion != null) {
            delay(60)
            scrollController.jumpToBottom(animate = true)
        }
    }

    val effectiveProviders = ui.remoteProviders ?: configuredProviders
    val threadConfigured = remember(ui.thread.providerId, effectiveProviders) {
        ui.thread.providerId.isNotBlank() &&
            effectiveProviders.any { it.id == ui.thread.providerId }
    }
    val historyWindow = rememberChatHistoryWindow(
        sessionKey = "super-chat-${ui.thread.archivedCount}",
        messages = ui.messages,
        listState = listState,
    )
    val superRemoteContext = if (
        ui.hostStatus.mode == io.github.sadami3066.sora.runtime.SuperHostMode.REMOTE_CLIENT ||
        ui.hostStatus.mode == io.github.sadami3066.sora.runtime.SuperHostMode.REMOTE_OFFLINE
    ) {
        remember(ui.hostStatus.hostDeviceId, ui.hostStatus.hostDeviceName, ui.hostStatus.mode) {
            object : io.github.sadami3066.sora.ui.common.chat.RemotePresentContext {
                override val deviceName: String =
                    ui.hostStatus.hostDeviceName.ifBlank { ui.hostStatus.hostDeviceId.orEmpty() }
                override val supportsArtifacts: Boolean = false
                override val supportsPathFallback: Boolean = true
                override fun cachedFile(artifactId: String, name: String, size: Long?): File? = null
                override fun cachedFileByPath(path: String, name: String): File? =
                    File(path.trim()).takeIf { it.isFile }
                override suspend fun fetch(
                    artifactId: String,
                    name: String,
                    size: Long?,
                    onProgress: (Long, Long) -> Unit,
                ): Result<File> = Result.failure(IllegalStateException(openFailedMessage))
                override suspend fun fetchByPath(
                    path: String,
                    name: String,
                    onProgress: (Long, Long) -> Unit,
                ): Result<File> {
                    val resolved = viewModel.resolveFile(path)?.second
                    return if (resolved != null && resolved.isFile) {
                        Result.success(resolved)
                    } else {
                        Result.failure(IllegalStateException(openFailedMessage))
                    }
                }
            }
        }
    } else {
        null
    }

    SoraAtmosphereSurface(modifier = modifier.fillMaxSize()) {
    Column(
        Modifier
            .fillMaxSize()
            .then(bottomInset)
            .testTag("super_chat_screen"),
    ) {
        SuperTopBar(
            onOpenDrawer = {
                keyboard?.hide()
                onOpenDrawer()
            },
            onOpenTeam = {
                keyboard?.hide()
                onOpenTeam()
            },
            onRequestArchiveAndReset = {
                keyboard?.hide()
                archiveConfirmOpen = true
            },
            modifier = Modifier.padding(top = with(density) { stableStatusTopPx.toDp() }),
            usage = ui.thread.usage,
            archiveEnabled = !ui.hostStatus.isReadOnlyOffline && !ui.thread.busy,
            onOpenUsage = {
                keyboard?.hide()
                usageSheetOpen = true
            },
            onOpenSettings = {
                keyboard?.hide()
                onOpenSettings()
            },
        )
        if (ui.hostStatus.mode == io.github.sadami3066.sora.runtime.SuperHostMode.REMOTE_OFFLINE) {
            val takingOver = ui.draft.takingOverHost
            val canTakeOver = viewModel.canTakeOverLocally
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface)
                    .padding(horizontal = DdSpacing.ScreenHorizontal, vertical = DdSpacing.Sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DdSpacing.Sm),
            ) {
                Text(
                    text = stringResource(
                        R.string.super_host_offline_banner,
                        ui.hostStatus.hostDeviceName,
                    ),
                    style = DdType.bodySmall,
                    color = colors.ink,
                    modifier = Modifier.weight(1f),
                )
                DdTextAction(
                    text = stringResource(R.string.super_host_retry),
                    onClick = viewModel::retryHostConnection,
                    enabled = !takingOver,
                    color = colors.inkSecondary,
                )
                if (takingOver) {
                    DdSpinner(size = 14.dp, strokeWidth = 1.8.dp, color = colors.accent)
                } else if (canTakeOver) {
                    DdTextAction(
                        text = stringResource(R.string.super_host_takeover_local),
                        onClick = { takeoverConfirmOpen = true },
                        color = colors.accent,
                    )
                } else {
                    DdTextAction(
                        text = stringResource(R.string.super_host_switch_action),
                        onClick = onOpenSettings,
                        color = colors.accent,
                    )
                }
            }
        } else if (ui.hostStatus.mode == io.github.sadami3066.sora.runtime.SuperHostMode.HANDOVER_SWITCHING) {
            if (ui.hostStatus.noticeKind == io.github.sadami3066.sora.runtime.SuperHostNoticeKind.SYNC_FAILED) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .padding(horizontal = DdSpacing.ScreenHorizontal, vertical = DdSpacing.Sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DdSpacing.Sm),
                ) {
                    Text(
                        text = stringResource(R.string.super_host_sync_failed),
                        style = DdType.bodySmall,
                        color = colors.ink,
                        modifier = Modifier.weight(1f),
                    )
                    DdTextAction(
                        text = stringResource(R.string.super_host_retry),
                        onClick = viewModel::retryHostConnection,
                        color = colors.inkSecondary,
                    )
                    DdTextAction(
                        text = stringResource(R.string.super_host_force_takeover),
                        onClick = { forceTakeoverConfirmOpen = true },
                        color = colors.accent,
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .padding(horizontal = DdSpacing.ScreenHorizontal, vertical = DdSpacing.Sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DdSpacing.Sm),
                ) {
                    DdSpinner(size = 14.dp, strokeWidth = 1.8.dp, color = colors.accent)
                    Text(
                        text = stringResource(
                            if (ui.hostStatus.noticeKind == io.github.sadami3066.sora.runtime.SuperHostNoticeKind.SYNCING_SNAPSHOT) {
                                R.string.super_host_syncing_snapshot
                            } else {
                                R.string.super_host_switching
                            },
                        ),
                        style = DdType.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
            }
        } else if (!ui.hostStatus.notice.isNullOrBlank()) {
            val noticeText = when (ui.hostStatus.noticeKind) {
                io.github.sadami3066.sora.runtime.SuperHostNoticeKind.MODEL_FALLBACK ->
                    stringResource(
                        R.string.super_host_model_fallback,
                        ui.hostStatus.noticeArg ?: ui.hostStatus.notice.orEmpty(),
                    )
                io.github.sadami3066.sora.runtime.SuperHostNoticeKind.MESH_UPGRADE ->
                    stringResource(
                        R.string.super_host_mesh_upgrade_notice,
                        ui.hostStatus.noticeArg.orEmpty(),
                    )
                else -> ui.hostStatus.notice.orEmpty()
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface)
                    .padding(horizontal = DdSpacing.ScreenHorizontal, vertical = DdSpacing.Sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DdSpacing.Sm),
            ) {
                Text(
                    text = noticeText,
                    style = DdType.bodySmall,
                    color = colors.inkSecondary,
                    modifier = Modifier.weight(1f),
                )
                DdTextAction(
                    text = stringResource(R.string.super_chat_error_dismiss),
                    onClick = viewModel::dismissHostNotice,
                    color = colors.accent,
                )
            }
        }
        ActiveDispatchesStrip(
            dispatches = ui.activeDispatches,
            selfDeviceId = ui.hostStatus.selfDeviceId,
            onOpenBot = onOpenBot,
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!ui.thread.ready && ui.messages.isEmpty() && ui.error == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    DdSpinner(size = 20.dp, strokeWidth = 2.dp, color = colors.inkTertiary)
                }
            } else if (ui.messages.isEmpty()) {
                SuperEmptyState(
                    sessionKey = ui.thread.archivedCount,
                    nickname = nickname,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = with(density) { overlayHeightPx.toDp() }),
                )
            } else {
                CompositionLocalProvider(LocalDensity provides chatDensity) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTapGestures {
                                    focusManager.clearFocus()
                                    keyboard?.hide()
                                }
                            },
                        contentPadding = PaddingValues(
                            start = 14.dp,
                            end = 14.dp,
                            top = 14.dp,
                            bottom = with(chatDensity) {
                                (overlayHeightPx + DdSpacing.Md.roundToPx()).toDp()
                            },
                        ),
                        verticalArrangement = Arrangement.spacedBy(DdSpacing.Xxl),
                    ) {
                        if (historyWindow.hiddenMessageCount > 0) {
                            item(key = "history-load-earlier", contentType = "history-load-earlier") {
                                Box(
                                    Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    LoadEarlierPill(
                                        hiddenCount = historyWindow.hiddenMessageCount,
                                        onClick = historyWindow.loadEarlier,
                                    )
                                }
                            }
                        }
                        items(
                            items = historyWindow.visibleMessages,
                            key = { it.id },
                            contentType = { it.role },
                        ) { message ->
                            Box(
                                Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                Box(Modifier.widthIn(max = 780.dp).fillMaxWidth()) {
                                    ChatTurn(
                                        message = message,
                                        onToggleStep = { stepId -> viewModel.toggleStep(stepId) },
                                        onCopyOutput = ::copyText,
                                        onQuote = viewModel::quote,
                                        onOpenAttachment = { ref ->
                                            val file = attachmentStore.file(ref, attachmentRoot)
                                            previewTarget = ref to file
                                        },
                                        onOpenFile = ::openFileRef,
                                        onRetry = viewModel::retryMessage,
                                        attachmentRoot = attachmentRoot,
                                        processDetail = processDetail,
                                        pendingQuestions = emptyList(),
                                        onAnswerQuestion = { pending, answers ->
                                            viewModel.answerSuperQuestion(pending.requestId, answers)
                                        },
                                        onOpenPresentFile = ::openFileRef,
                                        onSharePresentFile = ::shareFileRef,
                                        onOpenMiniapp = onOpenMiniapp,
                                        presentedCards = ui.presentedCards,
                                        remotePresentContext = superRemoteContext,
                                    )
                                }
                            }
                        }
                        ui.thread.pendingQuestion?.let { pending ->
                            item(key = "super-question-${pending.requestId}", contentType = "pending-question") {
                                Box(
                                    Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.TopCenter,
                                ) {
                                    Box(Modifier.widthIn(max = 780.dp).fillMaxWidth()) {
                                        AskQuestionCard(
                                            questions = pending.questions,
                                            answers = null,
                                            submitted = false,
                                            onAnswer = { answers ->
                                                viewModel.answerSuperQuestion(pending.requestId, answers)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                val showTopFade by remember(listState) {
                    derivedStateOf { listState.canScrollBackward }
                }
                val topFadeAlpha by animateFloatAsState(
                    targetValue = if (showTopFade) 1f else 0f,
                    animationSpec = if (motionEnabled) tween(DdMotion.FAST, easing = DdMotion.EaseOut) else snap(),
                    label = "super-chat-top-fade",
                )
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(14.dp)
                        .graphicsLayer { alpha = topFadeAlpha }
                        .background(Brush.verticalGradient(listOf(colors.paper, colors.paper.copy(alpha = 0f)))),
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
            ) {
                val jumpSpec = if (motionEnabled) tween<Float>(DdMotion.FAST, easing = DdMotion.EaseOut) else snap()
                AnimatedVisibility(
                    visible = scrollController.showJumpToBottom,
                    enter = fadeIn(jumpSpec) + scaleIn(
                        initialScale = if (motionEnabled) 0.92f else 1f,
                        animationSpec = jumpSpec,
                    ),
                    exit = fadeOut(jumpSpec) + scaleOut(
                        targetScale = if (motionEnabled) 0.92f else 1f,
                        animationSpec = jumpSpec,
                    ),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(bottom = DdSpacing.Xs),
                        contentAlignment = Alignment.Center,
                    ) {
                        SuperJumpToBottomChip(
                            onClick = { scope.launch { scrollController.jumpToBottom(animate = true) } },
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { overlayHeightPx = it.height },
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(24.dp)
                            .background(Brush.verticalGradient(listOf(colors.paper.copy(alpha = 0f), colors.paper))),
                    )
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(colors.paper),
                    ) {
                        ui.error?.takeIf { it.isNotBlank() }?.let { errText ->
                            ChatErrorNoticeBar(
                                error = errText,
                                onRetry = viewModel::retryLastError,
                                onDismiss = viewModel::dismissError,
                            )
                        }
                        ui.pendingBotQuestions.firstOrNull()?.let { pendingItem ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = DdSpacing.Md, vertical = DdSpacing.Xs),
                                contentAlignment = Alignment.Center,
                            ) {
                                PendingBotQuestionBanner(
                                    item = pendingItem,
                                    selfDeviceId = ui.hostStatus.selfDeviceId,
                                    onOpenBot = onOpenBot,
                                    onAnswer = { answers ->
                                        viewModel.answerBotQuestion(
                                            pendingItem.botRef,
                                            pendingItem.question.requestId,
                                            answers,
                                        )
                                    },
                                    onDismiss = {
                                        viewModel.dismissBotQuestion(
                                            pendingItem.botRef,
                                            pendingItem.question.requestId,
                                        )
                                    },
                                )
                            }
                        }
                        ChatComposer(
                            state = ChatComposerState(
                                value = ui.draft.input,
                                ready = ui.thread.ready && !ui.hostStatus.isReadOnlyOffline,
                                sending = ui.thread.busy,
                                configured = threadConfigured,
                                modelLabel = if (threadConfigured) ui.thread.modelLabel else "",
                                modelId = ui.thread.modelId,
                                models = ui.models,
                                providerId = ui.thread.providerId,
                                providers = effectiveProviders,
                                thinkingLevel = ui.thread.thinkingLevel,
                                thinkingLevels = ui.thinkingLevels,
                                quote = ui.draft.quote,
                                attachments = ui.draft.attachments,
                                attachmentRoot = attachmentRoot,
                                queuedInputs = emptyList(),
                                importingAttachment = ui.draft.importingAttachment,
                                modelsOpen = ui.draft.modelsOpen,
                            ),
                            actions = ChatComposerActions(
                                onValueChange = viewModel::onInputChange,
                                onSend = {
                                    if (!ui.thread.busy) {
                                        keyboard?.hide()
                                        focusManager.clearFocus()
                                    }
                                    pendingLocalSend = true
                                    viewModel.send()
                                },
                                onStop = viewModel::stop,
                                onModelChange = viewModel::setModel,
                                onProviderChange = viewModel::setProvider,
                                onThinkingLevelChange = viewModel::setThinkingLevel,
                                onClearQuote = viewModel::clearQuote,
                                onPickAttachment = { attachmentSheetOpen = true },
                                onRemoveAttachment = viewModel::removeAttachment,
                                onOpenAttachment = { ref ->
                                    previewTarget = ref to attachmentStore.file(ref, attachmentRoot)
                                },
                                onManageProviders = onManageProviders,
                                onRemoveQueued = {},
                                onSendQueued = {},
                                onModelsOpenChange = viewModel::setModelsOpen,
                                onOpenPluginPage = onOpenPluginPage,
                            ),
                            voiceLanguage = voiceLanguage,
                            modifier = Modifier.padding(top = 6.dp, bottom = DdSpacing.Sm),
                        )
                    }
                }
            }
        }
    }
    }

    if (usageSheetOpen) {
        val currentUsage = ui.thread.usage
        if (currentUsage != null) {
            val canCompact = !ui.hostStatus.isReadOnlyOffline && ui.thread.ready && !ui.thread.busy && ui.messages.isNotEmpty()
            UsageSheet(
                usage = currentUsage,
                compactionTriggerPercent = compactionTriggerPercent,
                onDismiss = { usageSheetOpen = false },
                onCompact = if (canCompact) {
                    {
                        usageSheetOpen = false
                        viewModel.compact()
                    }
                } else {
                    null
                },
            )
        }
    }

    SuperAttachmentOverlays(
        attachmentSheetOpen = attachmentSheetOpen,
        onDismissSheet = { attachmentSheetOpen = false },
        cameraSheetOpen = cameraSheetOpen,
        onDismissCamera = { cameraSheetOpen = false },
        onPickImages = attachmentPickers.pickImages,
        onPickFiles = attachmentPickers.pickFiles,
        onOpenCamera = { cameraSheetOpen = true },
        onAttachUri = viewModel::attach,
        previewTarget = previewTarget,
        onDismissPreview = { previewTarget = null },
        attachmentStore = attachmentStore,
        superDir = superDir,
        attachmentRoot = attachmentRoot,
        shareChooserTitle = shareChooserTitle,
        shareFailedMessage = shareFailedMessage,
        exportDone = exportDone,
        exportDonePathFormat = exportDonePathFormat,
    )

    if (takeoverConfirmOpen) {
        val selfLabel = stringResource(R.string.super_host_self_tag)
        DdDialog(
            onDismissRequest = { takeoverConfirmOpen = false },
            title = stringResource(R.string.super_host_offline_takeover_title),
            content = {
                DdText(
                    text = stringResource(R.string.super_host_offline_takeover_body, selfLabel),
                    style = DdType.body,
                    color = colors.inkSecondary,
                )
            },
            actions = {
                DdTextAction(
                    text = stringResource(R.string.super_worker_cancel),
                    onClick = { takeoverConfirmOpen = false },
                )
                DdTextAction(
                    text = stringResource(R.string.super_host_takeover_local),
                    color = colors.accent,
                    onClick = {
                        takeoverConfirmOpen = false
                        viewModel.takeOverAsLocalHost()
                    },
                )
            },
        )
    }

    if (forceTakeoverConfirmOpen) {
        DdDialog(
            onDismissRequest = { forceTakeoverConfirmOpen = false },
            title = stringResource(R.string.super_host_force_takeover_title),
            content = {
                DdText(
                    text = stringResource(R.string.super_host_force_takeover_body),
                    style = DdType.body,
                    color = colors.inkSecondary,
                )
            },
            actions = {
                DdTextAction(
                    text = stringResource(R.string.super_worker_cancel),
                    onClick = { forceTakeoverConfirmOpen = false },
                )
                DdTextAction(
                    text = stringResource(R.string.super_host_force_takeover),
                    color = colors.accent,
                    onClick = {
                        forceTakeoverConfirmOpen = false
                        viewModel.forceTakeoverWithoutSnapshot()
                    },
                )
            },
        )
    }

    if (archiveConfirmOpen) {
        DdDialog(
            onDismissRequest = { archiveConfirmOpen = false },
            title = stringResource(R.string.super_chat_archive_title),
            content = {
                DdText(
                    text = stringResource(R.string.super_chat_archive_body),
                    style = DdType.body,
                    color = colors.inkSecondary,
                )
            },
            actions = {
                DdTextAction(
                    text = stringResource(R.string.super_worker_cancel),
                    onClick = { archiveConfirmOpen = false },
                )
                DdTextAction(
                    text = stringResource(R.string.super_chat_archive_confirm),
                    color = colors.danger,
                    onClick = {
                        archiveConfirmOpen = false
                        viewModel.archiveAndReset()
                    },
                )
            },
        )
    }
}

@Composable
private fun SuperEmptyState(
    sessionKey: Any?,
    nickname: String,
    modifier: Modifier = Modifier,
) {
    val colors = soraColors()
    val emptyCopy = rememberSuperEmptyCopy(sessionKey = sessionKey, nickname = nickname)
    val motionEnabled = LocalDdMotionEnabled.current
    var shown by remember { mutableStateOf(!motionEnabled) }
    LaunchedEffect(Unit) { shown = true }
    Box(
        modifier = modifier.padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(
            visible = shown,
            enter = if (motionEnabled) {
                fadeIn(tween(300, easing = DdMotion.EaseOut)) +
                    slideInVertically(
                        animationSpec = tween(300, easing = DdMotion.EaseOut),
                        initialOffsetY = { it / 40 },
                    )
            } else {
                fadeIn(snap())
            },
            exit = ExitTransition.None,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PiBrandMark(
                    size = 76.dp,
                    contentDescription = "Sora",
                    modifier = Modifier.testTag("super_home_avatar"),
                )
                Spacer(Modifier.height(DdSpacing.Lg))
                Text(
                    text = emptyCopy.greeting,
                    modifier = Modifier.testTag("super_home_greeting"),
                    style = DdType.heading,
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
internal fun SuperJumpToBottomChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = soraColors()
    val label = stringResource(R.string.assistant_jump_bottom)
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .semantics { contentDescription = label }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(36.dp)
                .clip(CircleShape)
                .background(colors.surface)
                .border(1.dp, colors.hairline.copy(alpha = 0.65f), CircleShape)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            DdIcon(icon = DdIcons.ChevronDown, tint = colors.inkSecondary, size = 13.dp)
            Text(
                text = label,
                style = DdType.chip,
                color = colors.inkSecondary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
internal fun SuperAttachmentOverlays(
    attachmentSheetOpen: Boolean,
    onDismissSheet: () -> Unit,
    cameraSheetOpen: Boolean,
    onDismissCamera: () -> Unit,
    onPickImages: () -> Unit,
    onPickFiles: () -> Unit,
    onOpenCamera: () -> Unit,
    onAttachUri: (Uri) -> Unit,
    previewTarget: Pair<AttachmentRef, File>?,
    onDismissPreview: () -> Unit,
    attachmentStore: AttachmentStore,
    superDir: File,
    attachmentRoot: File,
    shareChooserTitle: String,
    shareFailedMessage: String,
    exportDone: String,
    exportDonePathFormat: String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (attachmentSheetOpen) {
        AttachmentSourceSheet(
            onDismiss = onDismissSheet,
            onPick = { source ->
                onDismissSheet()
                when (source) {
                    AttachmentSource.IMAGE -> onPickImages()
                    AttachmentSource.FILE -> onPickFiles()
                    AttachmentSource.CAMERA -> onOpenCamera()
                }
            },
        )
    }
    if (cameraSheetOpen) {
        CameraCaptureSheet(
            onDismiss = onDismissCamera,
            onCaptured = { uri ->
                onDismissCamera()
                onAttachUri(uri)
            },
        )
    }
    previewTarget?.let { (ref, file) ->
        AttachmentPreviewDialog(
            attachment = ref,
            file = file,
            onDismiss = onDismissPreview,
            onShare = {
                scope.launch {
                    val root = if (file.absolutePath.startsWith(attachmentRoot.absolutePath)) attachmentRoot else superDir
                    shareResolvedAttachment(
                        context = context,
                        attachmentStore = attachmentStore,
                        ref = ref,
                        root = root,
                        shareTitle = shareChooserTitle,
                        shareFailedMessage = shareFailedMessage,
                        exportDone = exportDone,
                        exportDonePathFormat = exportDonePathFormat,
                    )
                }
            },
            onExport = {
                scope.launch {
                    val root = if (file.absolutePath.startsWith(attachmentRoot.absolutePath)) attachmentRoot else superDir
                    exportResolvedAttachment(
                        context = context,
                        attachmentStore = attachmentStore,
                        ref = ref,
                        root = root,
                        shareTitle = shareChooserTitle,
                        exportDonePathFormat = exportDonePathFormat,
                    )
                }
            },
        )
    }
}

internal suspend fun handleOpenSuperFileRef(
    context: Context,
    resolveFile: suspend (String) -> Pair<AttachmentRef, File>?,
    raw: String,
    attachmentStore: AttachmentStore,
    superDir: File,
    attachmentRoot: File,
    missingMessage: String,
    openFailedMessage: String,
    onPreview: (Pair<AttachmentRef, File>) -> Unit,
) {
    val pair = resolveFile(raw)
    if (pair == null) {
        Toast.makeText(context, missingMessage, Toast.LENGTH_SHORT).show()
        return
    }
    val (ref, file) = pair
    if (ref.kind != AttachmentKind.OTHER || ref.mime.startsWith("video/")) {
        onPreview(ref to file)
    } else {
        val root = if (file.absolutePath.startsWith(attachmentRoot.absolutePath)) attachmentRoot else superDir
        val intent = attachmentStore.viewIntent(ref, root)
        val opened = intent != null && runCatching { context.startActivity(intent) }.isSuccess
        if (!opened) {
            Toast.makeText(context, openFailedMessage, Toast.LENGTH_SHORT).show()
        }
    }
}

internal suspend fun handleShareSuperFileRef(
    context: Context,
    resolveFile: suspend (String) -> Pair<AttachmentRef, File>?,
    raw: String,
    attachmentStore: AttachmentStore,
    superDir: File,
    attachmentRoot: File,
    missingMessage: String,
    shareTitle: String,
    shareFailedMessage: String,
    exportDone: String,
    exportDonePathFormat: String,
) {
    val pair = resolveFile(raw)
    if (pair == null) {
        Toast.makeText(context, missingMessage, Toast.LENGTH_SHORT).show()
        return
    }
    val (ref, file) = pair
    shareResolvedAttachment(
        context = context,
        attachmentStore = attachmentStore,
        ref = ref,
        root = if (file.absolutePath.startsWith(attachmentRoot.absolutePath)) attachmentRoot else superDir,
        shareTitle = shareTitle,
        shareFailedMessage = shareFailedMessage,
        exportDone = exportDone,
        exportDonePathFormat = exportDonePathFormat,
    )
}
