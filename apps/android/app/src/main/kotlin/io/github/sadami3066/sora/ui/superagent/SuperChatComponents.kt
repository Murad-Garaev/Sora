package io.github.sadami3066.sora.ui.superagent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.design.DdAlpha
import io.github.sadami3066.sora.design.DdIconButton
import io.github.sadami3066.sora.design.DdIcons
import io.github.sadami3066.sora.design.DdMenu
import io.github.sadami3066.sora.design.DdMenuItem
import io.github.sadami3066.sora.design.DdPressable
import io.github.sadami3066.sora.design.DdRowDivider
import io.github.sadami3066.sora.design.DdShapes
import io.github.sadami3066.sora.design.DdSpacing
import io.github.sadami3066.sora.design.DdSpinner
import io.github.sadami3066.sora.design.DdTextAction
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.SoraColors
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotDispatchStatus
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.SessionUsage
import io.github.sadami3066.sora.ui.common.BotAvatar
import io.github.sadami3066.sora.ui.common.PiBrandMark
import io.github.sadami3066.sora.ui.common.chat.AskQuestionCard
import io.github.sadami3066.sora.ui.common.chat.ContextMeter
import io.github.sadami3066.sora.ui.common.chat.TopBarLayout

@Composable
internal fun SuperTopBar(
    onOpenDrawer: () -> Unit,
    onOpenTeam: () -> Unit,
    onRequestArchiveAndReset: () -> Unit,
    modifier: Modifier = Modifier,
    usage: SessionUsage? = null,
    archiveEnabled: Boolean = true,
    onOpenUsage: () -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
) {
    val colors = soraColors()
    var menuOpen by remember { mutableStateOf(false) }
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(58.dp),
    ) {
        val compact = maxWidth < 370.dp || LocalDensity.current.fontScale > 1.15f
        TopBarLayout(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp),
            leading = {
                DdIconButton(
                    icon = DdIcons.Menu,
                    onClick = onOpenDrawer,
                    contentDescription = stringResource(R.string.assistant_menu),
                    modifier = Modifier.testTag("super_menu"),
                    size = 44.dp,
                    iconSize = 20.dp,
                    tint = colors.inkSecondary,
                )
            },
            center = {
                Row(
                    modifier = Modifier.padding(horizontal = DdSpacing.Sm, vertical = DdSpacing.Xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    PiBrandMark(
                        size = 24.dp,
                        contentDescription = "Sora",
                    )
                    Text(
                        text = "Sora",
                        style = DdType.label.copy(fontSize = 16.sp),
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (usage != null && usage.contextWindow > 0L) {
                        ContextMeter(
                            usedTokens = usage.contextTokens,
                            windowTokens = usage.contextWindow,
                            onClick = onOpenUsage,
                            showPercent = !compact,
                        )
                    }
                    Box {
                        DdIconButton(
                            icon = DdIcons.DotsVertical,
                            onClick = { menuOpen = true },
                            contentDescription = stringResource(R.string.assistant_more),
                            modifier = Modifier.testTag("super_more"),
                            size = 44.dp,
                            iconSize = 19.dp,
                            tint = colors.inkSecondary,
                        )
                        DdMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                            menuWidth = 176.dp,
                        ) {
                            DdMenuItem(
                                text = stringResource(R.string.super_chat_menu_team),
                                icon = DdIcons.Sparkles,
                                onClick = {
                                    menuOpen = false
                                    onOpenTeam()
                                },
                                testTag = "super_menu_team",
                            )
                            if (onOpenSettings != null) {
                                DdMenuItem(
                                    text = stringResource(R.string.super_settings_title),
                                    icon = DdIcons.Settings,
                                    onClick = {
                                        menuOpen = false
                                        onOpenSettings()
                                    },
                                    testTag = "super_menu_settings",
                                )
                            }
                            if (archiveEnabled) {
                                DdRowDivider()
                                DdMenuItem(
                                    text = stringResource(R.string.super_chat_menu_archive),
                                    icon = DdIcons.Archive,
                                    onClick = {
                                        menuOpen = false
                                        onRequestArchiveAndReset()
                                    },
                                    testTag = "super_menu_archive",
                                )
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
internal fun ActiveDispatchesStrip(
    dispatches: List<BotDispatchRecord>,
    selfDeviceId: String = io.github.sadami3066.sora.runtime.SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
    onOpenBot: (botId: String, deviceId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (dispatches.isEmpty()) return
    val colors = soraColors()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = DdSpacing.Md, end = DdSpacing.Md, top = DdSpacing.Xs, bottom = DdSpacing.Sm)
                .testTag("super_active_dispatches_strip"),
            horizontalArrangement = Arrangement.spacedBy(DdSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            dispatches.forEach { dispatch ->
                val stepOrStatus = if (dispatch.linkOffline) {
                    dispatchStatusLabel(dispatch.status, linkOffline = true)
                } else {
                    dispatch.activeStepText
                        ?.takeIf { it.isNotBlank() }
                        ?: dispatchStatusLabel(dispatch.status)
                }
                val label = buildString {
                    append(dispatch.botName)
                    if (!dispatch.isOnDevice(selfDeviceId) && dispatch.deviceName.isNotBlank()) {
                        append(" · ")
                        append(dispatch.deviceName)
                    }
                }
                DdPressable(
                    onClick = { onOpenBot(dispatch.botId, dispatch.deviceId) },
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .testTag("super_strip_dispatch_${dispatch.botRef}"),
                    shape = CircleShape,
                    background = Color.Transparent,
                    contentDescription = "$label: $stepOrStatus",
                ) {
                    Row(
                        modifier = Modifier
                            .height(36.dp)
                            .clip(CircleShape)
                            .background(colors.surface)
                            .border(1.dp, colors.hairline.copy(alpha = DdAlpha.Secondary), CircleShape)
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        BotAvatar(
                            name = dispatch.botName,
                            avatar = dispatch.botAvatar,
                            size = 22.dp,
                            isHome = dispatch.botId == "home",
                        )
                        if (dispatch.status == BotDispatchStatus.RUNNING && !dispatch.linkOffline) {
                            DdSpinner(
                                color = colors.accent,
                                size = 11.dp,
                                strokeWidth = 1.5.dp,
                            )
                        } else {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dispatchStatusColor(dispatch.status, colors, linkOffline = dispatch.linkOffline)),
                            )
                        }
                        Text(
                            text = label,
                            style = DdType.chip.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 132.dp),
                        )
                        Text(
                            text = stepOrStatus,
                            style = DdType.chip,
                            color = colors.inkTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 110.dp),
                        )
                    }
                }
            }
        }
        DdRowDivider(color = colors.hairline.copy(alpha = 0.45f))
    }
}

@Composable
internal fun PendingBotQuestionBanner(
    item: PendingBotQuestionView,
    selfDeviceId: String = io.github.sadami3066.sora.runtime.SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
    onOpenBot: (botId: String, deviceId: String) -> Unit,
    onAnswer: (List<QuestionAnswer>) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = soraColors()
    val botLabel = buildString {
        append(item.botName)
        if (item.deviceId != selfDeviceId && item.deviceName.isNotBlank()) {
            append(" · ")
            append(item.deviceName)
        }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 780.dp)
            .clip(DdShapes.Card)
            .background(colors.raised)
            .border(1.dp, colors.hairline.copy(alpha = DdAlpha.Secondary), DdShapes.Card)
            .padding(DdSpacing.Md)
            .testTag("super_bot_question_${item.botRef}"),
        verticalArrangement = Arrangement.spacedBy(DdSpacing.Sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DdSpacing.Sm),
        ) {
            BotAvatar(
                name = item.botName,
                avatar = item.botAvatar,
                size = 24.dp,
                isHome = item.botId == "home",
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.super_chat_worker_approval_title, botLabel),
                    style = DdType.label,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.summaryText.isNotBlank()) {
                    Text(
                        text = item.summaryText,
                        style = DdType.bodySmall,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DdTextAction(
                text = stringResource(R.string.super_chat_worker_approval_open),
                onClick = { onOpenBot(item.botId, item.deviceId) },
            )
            DdTextAction(
                text = stringResource(R.string.super_chat_worker_approval_dismiss),
                onClick = onDismiss,
                color = colors.inkTertiary,
            )
        }
        AskQuestionCard(
            questions = item.question.questions,
            answers = null,
            submitted = false,
            onAnswer = onAnswer,
        )
    }
}

@Composable
internal fun dispatchStatusLabel(status: BotDispatchStatus, linkOffline: Boolean = false): String =
    if (linkOffline) {
        stringResource(R.string.super_worker_status_reconnecting)
    } else {
        stringResource(
            when (status) {
                BotDispatchStatus.QUEUED -> R.string.super_worker_status_queued
                BotDispatchStatus.RUNNING -> R.string.super_worker_status_running
                BotDispatchStatus.WAITING_INPUT -> R.string.super_worker_status_waiting
                BotDispatchStatus.STALLED -> R.string.super_worker_status_stalled
            },
        )
    }

internal fun dispatchStatusColor(status: BotDispatchStatus, colors: SoraColors, linkOffline: Boolean = false): Color =
    if (linkOffline) {
        colors.warning
    } else {
        when (status) {
            BotDispatchStatus.QUEUED,
            BotDispatchStatus.RUNNING,
            BotDispatchStatus.WAITING_INPUT,
            -> colors.accent

            BotDispatchStatus.STALLED -> colors.warning
        }
    }
