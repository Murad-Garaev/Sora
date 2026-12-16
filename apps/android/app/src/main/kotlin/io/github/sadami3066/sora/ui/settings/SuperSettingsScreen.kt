package io.github.sadami3066.sora.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.data.SUPER_COALESCE_WINDOW_OPTIONS_MS
import io.github.sadami3066.sora.data.SUPER_QUESTION_TIMEOUT_OPTIONS_MINUTES
import io.github.sadami3066.sora.data.SUPER_RECEIPT_CHARS_OPTIONS
import io.github.sadami3066.sora.data.SUPER_STALL_TIMEOUT_OPTIONS_MINUTES
import io.github.sadami3066.sora.data.UiPreferences
import io.github.sadami3066.sora.design.DdDialog
import io.github.sadami3066.sora.design.DdGroupCard
import io.github.sadami3066.sora.design.DdIcon
import io.github.sadami3066.sora.design.DdIconButton
import io.github.sadami3066.sora.design.DdIcons
import io.github.sadami3066.sora.design.DdInfoTooltip
import io.github.sadami3066.sora.design.DdListRow
import io.github.sadami3066.sora.design.DdNoticeBar
import io.github.sadami3066.sora.design.DdNoticeTone
import io.github.sadami3066.sora.design.DdPageScaffold
import io.github.sadami3066.sora.design.DdRowDivider
import io.github.sadami3066.sora.design.DdSectionLabel
import io.github.sadami3066.sora.design.DdSpacing
import io.github.sadami3066.sora.design.DdSpinner
import io.github.sadami3066.sora.design.DdText
import io.github.sadami3066.sora.design.DdTextAction
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.runtime.SuperHostCandidate
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperHostStatus
import io.github.sadami3066.sora.ui.common.BotAvatarPresets
import io.github.sadami3066.sora.ui.common.BotPresetAvatarGrid

@Composable
fun SuperSettingsScreen(
    preferences: UiPreferences,
    onStallTimeoutMinutesChange: (Int) -> Unit,
    onQuestionTimeoutMinutesChange: (Int) -> Unit,
    onCoalesceWindowMsChange: (Long) -> Unit,
    onReceiptMaxCharsChange: (Int) -> Unit,
    onResetDefaults: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSoraAvatarPresetChange: (String) -> Unit = {},
    onOpenInstructions: (() -> Unit)? = null,
    onOpenTeam: (() -> Unit)? = null,
    hostStatus: SuperHostStatus = SuperHostStatus(),
    hostCandidates: List<SuperHostCandidate> = emptyList(),
    switchingHost: Boolean = false,
    hostError: String? = null,
    onDismissHostError: () -> Unit = {},
    onSwitchHost: (targetDeviceId: String, abortIfBusy: Boolean) -> Unit = { _, _ -> },
    busyConfirmTarget: Pair<SuperHostCandidate, String>? = null,
    onDismissBusyConfirm: () -> Unit = {},
    readOnlyControls: Boolean = false,
) {
    val colors = soraColors()
    var stallMenu by remember { mutableStateOf(false) }
    var questionTimeoutMenu by remember { mutableStateOf(false) }
    var coalesceMenu by remember { mutableStateOf(false) }
    var receiptCharsMenu by remember { mutableStateOf(false) }
    var resetConfirmOpen by remember { mutableStateOf(false) }
    var hostPickerOpen by remember { mutableStateOf(false) }
    var offlineTakeoverTarget by remember { mutableStateOf<SuperHostCandidate?>(null) }
    val controlsEnabled = !readOnlyControls && !hostStatus.isReadOnlyOffline

    DdPageScaffold(
        topBar = {
            DdIconButton(
                icon = DdIcons.ArrowLeft,
                onClick = onBack,
                contentDescription = stringResource(R.string.settings_back),
                tint = colors.ink,
                iconSize = 21.dp,
            )
            Spacer(Modifier.weight(1f))
            DdTextAction(
                text = stringResource(R.string.super_settings_reset),
                onClick = { resetConfirmOpen = true },
                enabled = controlsEnabled,
                color = colors.inkSecondary,
                modifier = Modifier.testTag("super_settings_reset"),
            )
        },
        modifier = modifier.testTag("super_settings"),
    ) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DdSpacing.ScreenHorizontal),
        ) {
            Text(
                text = stringResource(R.string.super_settings_title),
                style = DdType.pageTitle,
                color = colors.ink,
            )
            Spacer(Modifier.height(DdSpacing.Xl))

            if (hostCandidates.isNotEmpty()) {
                val currentCandidate = hostCandidates.firstOrNull { it.isCurrentHost }
                val selfTag = stringResource(R.string.super_host_self_tag)
                val baseHostName = hostStatus.hostDeviceName.ifBlank { currentCandidate?.name.orEmpty() }
                val hostDisplayValue = when {
                    baseHostName.isBlank() -> null
                    currentCandidate?.isSelf == true -> "$baseHostName ($selfTag)"
                    else -> baseHostName
                }
                Row(
                    modifier = Modifier.padding(start = DdSpacing.Xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DdSectionLabel(stringResource(R.string.super_host_section_title))
                    DdInfoTooltip(text = stringResource(R.string.super_host_row_subtitle))
                }
                DdGroupCard {
                    DdListRow(
                        icon = DdIcons.Monitor,
                        title = stringResource(R.string.super_host_row_title),
                        subtitle = if (switchingHost) {
                            stringResource(R.string.super_host_switching)
                        } else {
                            null
                        },
                        value = if (switchingHost) null else hostDisplayValue,
                        enabled = !switchingHost,
                        onClick = { hostPickerOpen = true },
                        showChevron = !switchingHost,
                        trailing = if (switchingHost) {
                            {
                                DdSpinner(
                                    modifier = Modifier.size(18.dp),
                                    color = colors.accent,
                                )
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.testTag("super_settings_host"),
                    )
                }
                if (hostError != null) {
                    Spacer(Modifier.height(DdSpacing.Sm))
                    DdNoticeBar(
                        text = hostError,
                        tone = DdNoticeTone.DANGER,
                        actionLabel = stringResource(R.string.relay_pair_close),
                        onAction = onDismissHostError,
                    )
                }
                Spacer(Modifier.height(24.dp))
            }

            if (onOpenTeam != null || onOpenInstructions != null) {
                DdGroupCard {
                    if (onOpenTeam != null) {
                        DdListRow(
                            icon = DdIcons.Sparkles,
                            title = stringResource(R.string.super_drawer_team),
                            enabled = controlsEnabled,
                            onClick = onOpenTeam,
                            showChevron = true,
                            modifier = Modifier.testTag("super_settings_team"),
                        )
                        if (onOpenInstructions != null) {
                            DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                        }
                    }
                    if (onOpenInstructions != null) {
                        DdListRow(
                            icon = DdIcons.Pen,
                            title = stringResource(R.string.super_settings_instructions),
                            enabled = controlsEnabled,
                            onClick = onOpenInstructions,
                            showChevron = true,
                            modifier = Modifier.testTag("super_settings_instructions"),
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
            }

            DdGroupCard {
                SettingsDropdownRow(
                    title = stringResource(R.string.super_settings_stall_title),
                    infoText = stringResource(R.string.super_settings_stall_desc),
                    value = formatStallTimeoutLabel(preferences.superStallTimeoutMinutes),
                    expanded = stallMenu,
                    onExpandedChange = { stallMenu = it },
                    options = SUPER_STALL_TIMEOUT_OPTIONS_MINUTES,
                    selected = preferences.superStallTimeoutMinutes,
                    optionLabel = { mins -> formatStallTimeoutLabel(mins) },
                    onSelect = onStallTimeoutMinutesChange,
                    rowTag = "super_stall_timeout",
                    optionTag = { mins -> "super_stall_$mins" },
                    enabled = controlsEnabled,
                )
                DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                SettingsDropdownRow(
                    title = stringResource(R.string.super_settings_question_timeout_title),
                    infoText = stringResource(R.string.super_settings_question_timeout_desc),
                    value = formatQuestionTimeoutLabel(preferences.superQuestionTimeoutMinutes),
                    expanded = questionTimeoutMenu,
                    onExpandedChange = { questionTimeoutMenu = it },
                    options = SUPER_QUESTION_TIMEOUT_OPTIONS_MINUTES,
                    selected = preferences.superQuestionTimeoutMinutes,
                    optionLabel = { mins -> formatQuestionTimeoutLabel(mins) },
                    onSelect = onQuestionTimeoutMinutesChange,
                    rowTag = "super_question_timeout",
                    optionTag = { mins -> "super_question_timeout_$mins" },
                    enabled = controlsEnabled,
                )
                DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                SettingsDropdownRow(
                    title = stringResource(R.string.super_settings_coalesce_title),
                    infoText = stringResource(R.string.super_settings_coalesce_desc),
                    value = formatCoalesceWindowLabel(preferences.superCoalesceWindowMs),
                    expanded = coalesceMenu,
                    onExpandedChange = { coalesceMenu = it },
                    options = SUPER_COALESCE_WINDOW_OPTIONS_MS,
                    selected = preferences.superCoalesceWindowMs,
                    optionLabel = { ms -> formatCoalesceWindowLabel(ms) },
                    onSelect = onCoalesceWindowMsChange,
                    rowTag = "super_coalesce_window",
                    optionTag = { ms -> "super_coalesce_$ms" },
                    enabled = controlsEnabled,
                )
                DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                SettingsDropdownRow(
                    title = stringResource(R.string.super_settings_receipt_chars_title),
                    subtitle = null,
                    value = stringResource(R.string.super_settings_chars_count, preferences.superReceiptMaxChars),
                    expanded = receiptCharsMenu,
                    onExpandedChange = { receiptCharsMenu = it },
                    options = SUPER_RECEIPT_CHARS_OPTIONS,
                    selected = preferences.superReceiptMaxChars,
                    optionLabel = { chars -> stringResource(R.string.super_settings_chars_count, chars) },
                    onSelect = onReceiptMaxCharsChange,
                    rowTag = "super_receipt_chars",
                    optionTag = { chars -> "super_receipt_chars_$chars" },
                    enabled = controlsEnabled,
                )
            }
            Spacer(Modifier.height(24.dp))

            DdSectionLabel(
                text = stringResource(R.string.super_app_icon_section),
                modifier = Modifier.padding(start = DdSpacing.Xs),
            )
            DdGroupCard {
                BotPresetAvatarGrid(
                    selectedPresetId = BotAvatarPresets.normalizeSoraPresetId(preferences.soraAvatarPresetId),
                    onSelect = onSoraAvatarPresetChange,
                    title = "",
                    modifier = Modifier.padding(
                        horizontal = DdSpacing.RowHorizontal,
                        vertical = DdSpacing.Md,
                    ),
                )
            }
            Spacer(Modifier.height(DdSpacing.Huge))
        }
    }

    if (resetConfirmOpen) {
        DdDialog(
            onDismissRequest = { resetConfirmOpen = false },
            title = stringResource(R.string.super_settings_reset_title),
            content = {
                DdText(
                    text = stringResource(R.string.super_settings_reset_body),
                    style = DdType.body,
                    color = colors.inkSecondary,
                )
            },
            actions = {
                DdTextAction(
                    text = stringResource(R.string.super_worker_cancel),
                    onClick = { resetConfirmOpen = false },
                )
                DdTextAction(
                    text = stringResource(R.string.super_settings_reset_confirm),
                    color = colors.danger,
                    onClick = {
                        resetConfirmOpen = false
                        onResetDefaults()
                    },
                )
            },
        )
    }

    if (hostPickerOpen && hostCandidates.isNotEmpty()) {
        val selfTag = stringResource(R.string.super_host_self_tag)
        DdDialog(
            onDismissRequest = { hostPickerOpen = false },
            title = stringResource(R.string.super_host_dialog_title),
            content = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    hostCandidates.forEachIndexed { index, candidate ->
                        if (index > 0) DdRowDivider()
                        val selectable = candidate.online && candidate.supportsSuperHost && !switchingHost
                        val title = if (candidate.isSelf) {
                            "${candidate.name} ($selfTag)"
                        } else {
                            candidate.name
                        }
                        val subtitle = when {
                            candidate.isCurrentHost -> stringResource(R.string.super_host_current_tag)
                            !candidate.online -> stringResource(R.string.super_host_need_online)
                            candidate.remoteAccessDisabled -> stringResource(R.string.super_host_remote_disabled)
                            !candidate.supportsSuperHost -> stringResource(R.string.super_host_need_update)
                            else -> stringResource(R.string.super_host_online)
                        }
                        DdListRow(
                            title = title,
                            subtitle = subtitle,
                            subtitleMaxLines = 2,
                            enabled = candidate.isCurrentHost || selectable,
                            onClick = if (candidate.isCurrentHost) {
                                { hostPickerOpen = false }
                            } else if (selectable) {
                                {
                                    hostPickerOpen = false
                                    if (hostStatus.mode == SuperHostMode.REMOTE_OFFLINE) {
                                        offlineTakeoverTarget = candidate
                                    } else {
                                        onSwitchHost(candidate.deviceId, false)
                                    }
                                }
                            } else {
                                null
                            },
                            trailing = if (candidate.isCurrentHost) {
                                {
                                    DdIcon(
                                        icon = DdIcons.Check,
                                        tint = colors.accent,
                                        size = 18.dp,
                                    )
                                }
                            } else {
                                null
                            },
                            modifier = Modifier.testTag("super_host_candidate_${candidate.deviceId}"),
                        )
                    }
                }
            },
            actions = {
                DdTextAction(
                    text = stringResource(R.string.super_worker_cancel),
                    onClick = { hostPickerOpen = false },
                    color = colors.inkSecondary,
                )
            },
        )
    }

    val pendingTakeover = offlineTakeoverTarget
    if (pendingTakeover != null) {
        DdDialog(
            onDismissRequest = { offlineTakeoverTarget = null },
            title = stringResource(R.string.super_host_offline_takeover_title),
            content = {
                DdText(
                    text = stringResource(R.string.super_host_offline_takeover_body, pendingTakeover.name),
                    style = DdType.body,
                    color = colors.inkSecondary,
                )
            },
            actions = {
                DdTextAction(
                    text = stringResource(R.string.super_worker_cancel),
                    onClick = { offlineTakeoverTarget = null },
                    color = colors.inkSecondary,
                )
                DdTextAction(
                    text = stringResource(R.string.super_host_confirm_switch),
                    color = colors.accent,
                    onClick = {
                        offlineTakeoverTarget = null
                        onSwitchHost(pendingTakeover.deviceId, true)
                    },
                )
            },
        )
    }

    val pendingBusy = busyConfirmTarget
    if (pendingBusy != null) {
        DdDialog(
            onDismissRequest = onDismissBusyConfirm,
            title = stringResource(R.string.super_host_busy_title),
            content = {
                DdText(
                    text = stringResource(R.string.super_host_busy_body, pendingBusy.second),
                    style = DdType.body,
                    color = colors.inkSecondary,
                )
            },
            actions = {
                DdTextAction(
                    text = stringResource(R.string.super_worker_cancel),
                    onClick = onDismissBusyConfirm,
                    color = colors.inkSecondary,
                )
                DdTextAction(
                    text = stringResource(R.string.super_host_confirm_switch),
                    color = colors.danger,
                    onClick = {
                        val targetId = pendingBusy.first.deviceId
                        onDismissBusyConfirm()
                        onSwitchHost(targetId, true)
                    },
                )
            },
        )
    }
}

@Composable
private fun formatStallTimeoutLabel(minutes: Int): String = if (minutes <= 0) {
    stringResource(R.string.super_settings_off)
} else {
    stringResource(R.string.super_settings_minutes, minutes)
}

@Composable
private fun formatQuestionTimeoutLabel(minutes: Int): String = if (minutes <= 0) {
    stringResource(R.string.super_settings_never_handoff)
} else {
    stringResource(R.string.super_settings_minutes, minutes)
}

@Composable
private fun formatCoalesceWindowLabel(ms: Long): String = when {
    ms <= 0L -> stringResource(R.string.super_settings_immediate)
    ms % 1_000L == 0L -> stringResource(R.string.super_settings_seconds_int, (ms / 1_000L).toInt())
    else -> stringResource(R.string.super_settings_seconds_decimal, ms / 1_000f)
}
