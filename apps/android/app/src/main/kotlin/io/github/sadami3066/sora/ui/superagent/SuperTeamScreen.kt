package io.github.sadami3066.sora.ui.superagent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.design.DdEmptyState
import io.github.sadami3066.sora.design.DdGroupCard
import io.github.sadami3066.sora.design.DdIconButton
import io.github.sadami3066.sora.design.DdIcons
import io.github.sadami3066.sora.design.DdNoticeBar
import io.github.sadami3066.sora.design.DdNoticeTone
import io.github.sadami3066.sora.design.DdPageScaffold
import io.github.sadami3066.sora.design.DdRowDivider
import io.github.sadami3066.sora.design.DdSectionLabel
import io.github.sadami3066.sora.design.DdSpacing
import io.github.sadami3066.sora.design.DdSpinner
import io.github.sadami3066.sora.design.DdSwitch
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.remote.GroupCoordinator
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.ProjectGroup
import io.github.sadami3066.sora.runtime.RuntimeWorkspace
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.ui.common.BotAvatar
import io.github.sadami3066.sora.ui.common.GroupAvatar
import io.github.sadami3066.sora.ui.common.isBlueprintGrouped
import io.github.sadami3066.sora.ui.common.normalizedGroupedBotKeys
import io.github.sadami3066.sora.ui.common.resolveGroupMemberWorkspaces
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@Composable
internal fun SuperTeamScreen(
    superRuntime: SuperRuntime,
    groupCoordinator: GroupCoordinator? = null,
    workspaces: List<RuntimeWorkspace> = emptyList(),
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = soraColors()
    val scope = rememberCoroutineScope()
    val blueprints by superRuntime.blueprints.collectAsStateWithLifecycle()
    val groupsFlow = remember(groupCoordinator) {
        groupCoordinator?.groups ?: MutableStateFlow(emptyList<ProjectGroup>())
    }
    val groups by groupsFlow.collectAsStateWithLifecycle()
    val hostStatus by superRuntime.hostStatus.collectAsStateWithLifecycle()
    val switchesEditable = hostStatus.mode != SuperHostMode.REMOTE_OFFLINE &&
        hostStatus.mode != SuperHostMode.HANDOVER_SWITCHING
    var refreshing by remember { mutableStateOf(false) }
    var refreshError by remember { mutableStateOf<String?>(null) }
    val refreshFailedMessage = stringResource(R.string.super_team_refresh_failed)

    fun toggleBotEnabled(ref: String, enabled: Boolean) {
        if (!switchesEditable) return
        scope.launch {
            try {
                superRuntime.setBotEnabledInSuper(ref, enabled)
                refreshError = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                refreshError = err.message?.takeIf { it.isNotBlank() } ?: refreshFailedMessage
            }
        }
    }

    fun toggleGroupEnabled(groupId: String, enabled: Boolean) {
        if (!switchesEditable || groupCoordinator == null) return
        scope.launch {
            try {
                groupCoordinator.updateGroup(groupId = groupId, enabledInSuper = enabled)
                refreshError = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                refreshError = err.message?.takeIf { it.isNotBlank() } ?: refreshFailedMessage
            }
        }
    }

    suspend fun refreshBlueprintsNow() {
        if (refreshing) return
        refreshing = true
        try {
            superRuntime.refreshBlueprints()
            refreshError = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            refreshError = err.message?.takeIf { it.isNotBlank() } ?: refreshFailedMessage
        } finally {
            refreshing = false
        }
    }

    LaunchedEffect(Unit) {
        refreshBlueprintsNow()
    }

    val selfId = hostStatus.selfDeviceId
    val hostId = hostStatus.hostDeviceId
    val hostBadge = stringResource(R.string.relay_super_host_badge)
    val thisPhoneLabel = stringResource(R.string.super_drawer_this_device)
    val fallbackLocalTitle = stringResource(R.string.super_team_device_local)
    val groupedBotKeys = remember(groups, selfId) {
        normalizedGroupedBotKeys(groups, selfId)
    }
    val groupedDevices = remember(blueprints, selfId, groupedBotKeys) {
        blueprints
            .filterNot { bp -> isBlueprintGrouped(bp, groupedBotKeys, selfId) }
            .groupBy { bp ->
                bp.deviceId.takeIf { it.isNotBlank() && it != SuperRuntime.DEFAULT_LOCAL_DEVICE_ID }
                    ?: selfId
            }
            .entries
            .sortedBy { (devId, _) -> if (devId == selfId) 0 else 1 }
    }

    DdPageScaffold(
        topBar = {
            DdIconButton(
                icon = DdIcons.ArrowLeft,
                onClick = onBack,
                contentDescription = stringResource(R.string.super_team_back),
                modifier = Modifier.testTag("super_team_back"),
                tint = colors.ink,
                iconSize = 21.dp,
            )
            Spacer(Modifier.width(DdSpacing.Xs))
            Text(
                text = stringResource(R.string.super_team_title),
                modifier = Modifier.weight(1f),
                style = DdType.heading,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (refreshing) {
                Box(
                    modifier = Modifier.padding(end = DdSpacing.Md),
                    contentAlignment = Alignment.Center,
                ) {
                    DdSpinner(size = 18.dp, strokeWidth = 2.dp, color = colors.inkTertiary)
                }
            } else {
                DdIconButton(
                    icon = DdIcons.Refresh,
                    onClick = { scope.launch { refreshBlueprintsNow() } },
                    contentDescription = stringResource(R.string.super_team_refresh),
                    modifier = Modifier.testTag("super_team_refresh"),
                    tint = colors.inkSecondary,
                    iconSize = 20.dp,
                )
            }
        },
        modifier = modifier.testTag("super_team_screen"),
    ) {
        if (!switchesEditable) {
            DdNoticeBar(
                text = stringResource(R.string.super_team_readonly_offline),
                tone = DdNoticeTone.WARNING,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DdSpacing.ScreenHorizontal, vertical = DdSpacing.Xs),
            )
        }
        refreshError?.let { err ->
            DdNoticeBar(
                text = err,
                tone = DdNoticeTone.DANGER,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DdSpacing.ScreenHorizontal, vertical = DdSpacing.Xs),
                actionLabel = stringResource(R.string.super_team_refresh),
                onAction = { scope.launch { refreshBlueprintsNow() } },
            )
        }
        if (groups.isEmpty() && groupedDevices.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                DdEmptyState(
                    text = stringResource(R.string.super_team_empty),
                    icon = DdIcons.Sparkles,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    horizontal = DdSpacing.ScreenHorizontal,
                    vertical = DdSpacing.Md,
                ),
                verticalArrangement = Arrangement.spacedBy(DdSpacing.Xl),
            ) {
                if (groups.isNotEmpty()) {
                    item(key = "team_groups_section") {
                        TeamGroupsSection(
                            groups = groups,
                            workspaces = workspaces,
                            selfDeviceId = selfId,
                            switchesEditable = switchesEditable && groupCoordinator != null,
                            onToggle = ::toggleGroupEnabled,
                        )
                    }
                }
                groupedDevices.forEach { (deviceId, bots) ->
                    item(key = "team_group_$deviceId") {
                        val first = bots.first()
                        val isSelfDevice = deviceId == selfId
                        val isHostDevice = !hostId.isNullOrBlank() && deviceId == hostId
                        val baseName = if (isSelfDevice) {
                            val name = first.deviceName.takeIf { it.isNotBlank() }
                            if (name != null) "$name（$thisPhoneLabel）" else fallbackLocalTitle
                        } else {
                            first.deviceName.ifBlank { deviceId }
                        }
                        val groupTitle = if (isHostDevice) "$baseName · $hostBadge" else baseName
                        TeamDeviceGroup(
                            title = groupTitle,
                            online = isSelfDevice || bots.any { it.online },
                            switchesEditable = switchesEditable,
                            bots = bots,
                            onToggle = ::toggleBotEnabled,
                        )
                    }
                }
                item {
                    Spacer(Modifier.height(DdSpacing.Xl))
                }
            }
        }
    }
}

@Composable
private fun TeamDeviceGroup(
    title: String,
    online: Boolean,
    switchesEditable: Boolean,
    bots: List<BotBlueprint>,
    onToggle: (String, Boolean) -> Unit,
) {
    val header = if (online) {
        title
    } else {
        "$title · ${stringResource(R.string.super_team_device_offline)}"
    }
    Column(Modifier.fillMaxWidth()) {
        DdSectionLabel(
            text = header,
            modifier = Modifier.padding(start = DdSpacing.Xs),
        )
        Spacer(Modifier.height(DdSpacing.Sm))
        DdGroupCard {
            bots.forEachIndexed { index, blueprint ->
                if (index > 0) {
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal + 48.dp)
                }
                TeamBlueprintRow(
                    blueprint = blueprint,
                    switchesEditable = switchesEditable,
                    onToggle = { checked -> onToggle(blueprint.ref, checked) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TeamBlueprintRow(
    blueprint: BotBlueprint,
    switchesEditable: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val colors = soraColors()
    val capabilityTags = buildList {
        if (blueprint.capabilities.skills.isNotEmpty()) {
            add(stringResource(R.string.super_team_cap_skills, blueprint.capabilities.skills.size))
        }
        if (blueprint.capabilities.plugins.isNotEmpty()) {
            add(stringResource(R.string.super_team_cap_plugins, blueprint.capabilities.plugins.size))
        }
        if (blueprint.capabilities.mcpServers.isNotEmpty()) {
            add(stringResource(R.string.super_team_cap_mcp, blueprint.capabilities.mcpServers.size))
        }
        if (blueprint.capabilities.screenTools) {
            add(stringResource(R.string.super_team_cap_screen))
        }
        if (blueprint.capabilities.miniappTools) {
            add(stringResource(R.string.super_team_cap_miniapp))
        }
        if (blueprint.capabilities.browserTools) {
            add(stringResource(R.string.super_team_cap_browser))
        }
        if (blueprint.busy) {
            add(stringResource(R.string.super_worker_status_running))
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DdSpacing.RowHorizontal, vertical = DdSpacing.Md)
            .testTag("team_bot_${blueprint.ref}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DdSpacing.Md),
    ) {
        BotAvatar(
            name = blueprint.name,
            avatar = blueprint.avatar,
            size = 36.dp,
            isHome = blueprint.botId == "home",
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(DdSpacing.Xs),
        ) {
            Text(
                text = blueprint.name,
                style = DdType.body,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (blueprint.intro.isNotBlank()) {
                Text(
                    text = blueprint.intro,
                    style = DdType.bodySmall,
                    color = colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (capabilityTags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(DdSpacing.Sm),
                    verticalArrangement = Arrangement.spacedBy(DdSpacing.Xxs),
                ) {
                    capabilityTags.forEach { tag ->
                        Text(
                            text = tag,
                            style = DdType.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                            color = colors.inkTertiary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        DdSwitch(
            checked = blueprint.enabledInSuper,
            onCheckedChange = onToggle,
            enabled = switchesEditable,
            stateDescription = blueprint.name,
            modifier = Modifier.testTag("team_switch_${blueprint.ref}"),
        )
    }
}

@Composable
private fun TeamGroupsSection(
    groups: List<ProjectGroup>,
    workspaces: List<RuntimeWorkspace>,
    selfDeviceId: String,
    switchesEditable: Boolean,
    onToggle: (String, Boolean) -> Unit,
) {
    val colors = soraColors()
    Column(Modifier.fillMaxWidth()) {
        DdSectionLabel(
            text = stringResource(R.string.super_team_groups),
            modifier = Modifier.padding(start = DdSpacing.Xs),
        )
        Spacer(Modifier.height(DdSpacing.Sm))
        DdGroupCard {
            groups.forEachIndexed { index, group ->
                if (index > 0) {
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal + 48.dp)
                }
                val memberWorkspaces = remember(group, workspaces, selfDeviceId) {
                    resolveGroupMemberWorkspaces(group, workspaces, selfDeviceId)
                }
                val countText = if (group.memberBotRefs.size == 1) {
                    stringResource(R.string.group_member_count_one)
                } else {
                    stringResource(R.string.group_member_count, group.memberBotRefs.size)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = DdSpacing.RowHorizontal, vertical = DdSpacing.Md)
                        .testTag("team_group_${group.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DdSpacing.Md),
                ) {
                    GroupAvatar(
                        members = memberWorkspaces,
                        size = 36.dp,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(DdSpacing.Xxs),
                    ) {
                        Text(
                            text = group.name,
                            style = DdType.body,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = countText,
                            style = DdType.bodySmall,
                            color = colors.inkTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DdSwitch(
                        checked = group.enabledInSuper,
                        onCheckedChange = { checked -> onToggle(group.id, checked) },
                        enabled = switchesEditable,
                        stateDescription = group.name,
                        modifier = Modifier.testTag("team_group_switch_${group.id}"),
                    )
                }
            }
        }
    }
}
