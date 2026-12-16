package io.github.sadami3066.sora.ui.workspaces

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.design.DdGroupCard
import io.github.sadami3066.sora.design.DdIcon
import io.github.sadami3066.sora.design.DdIcons
import io.github.sadami3066.sora.design.DdListRow
import io.github.sadami3066.sora.design.DdRowDivider
import io.github.sadami3066.sora.design.DdSectionLabel
import io.github.sadami3066.sora.design.DdSpacing
import io.github.sadami3066.sora.design.DdSwitch
import io.github.sadami3066.sora.design.DdTextAction
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.LocalDdRowHorizontalPadding
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.runtime.BaseToolCatalog
import io.github.sadami3066.sora.runtime.BaseToolDescriptor
import io.github.sadami3066.sora.runtime.BaseToolGroup
import io.github.sadami3066.sora.ui.common.DdSubPageHost

@Composable
internal fun baseToolsSummaryValue(
    availableTools: List<BaseToolDescriptor>,
    disabledBaseTools: Set<String>,
    loaded: Boolean,
): String {
    if (!loaded) return stringResource(R.string.workspace_settings_loading)
    val configurable = availableTools.filter { it.available }
    if (configurable.isEmpty()) return stringResource(R.string.bot_base_tools_all_on)
    val enabledCount = configurable.count { it.id !in disabledBaseTools }
    return if (enabledCount >= configurable.size) {
        stringResource(R.string.bot_base_tools_all_on)
    } else {
        stringResource(R.string.bot_base_tools_ratio, enabledCount, configurable.size)
    }
}

@Composable
internal fun BaseToolsSheet(
    availableTools: List<BaseToolDescriptor>,
    disabledBaseTools: Set<String>,
    saving: Boolean = false,
    onChangeDisabled: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = soraColors()
    val grouped = BaseToolGroup.entries.mapNotNull { group ->
        val items = availableTools.filter { it.group.equals(group.wire, ignoreCase = true) }
        if (items.isEmpty()) null else group to items
    }
    val hasDisabled = availableTools.any { it.available && it.id in disabledBaseTools }

    DdSubPageHost(
        title = stringResource(R.string.bot_tools_base),
        onDismiss = onDismiss,
        modifier = Modifier.testTag("base_tools_sheet"),
        backContentDescription = stringResource(R.string.workspace_settings_back),
    ) {
        CompositionLocalProvider(LocalDdRowHorizontalPadding provides DdSpacing.Md) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = DdSpacing.Md),
            ) {
                if (hasDisabled) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        DdTextAction(
                            text = stringResource(R.string.bot_base_tools_enable_all),
                            enabled = !saving,
                            onClick = { onChangeDisabled(emptySet()) },
                        )
                    }
                }
                grouped.forEach { (group, items) ->
                    Spacer(Modifier.height(14.dp))
                    DdSectionLabel(baseToolGroupLabel(group))
                    Spacer(Modifier.height(8.dp))
                    DdGroupCard {
                        items.forEachIndexed { index, descriptor ->
                            if (index > 0) DdRowDivider(leadingInset = 50.dp)
                            val enabled = descriptor.available && descriptor.id !in disabledBaseTools
                            val rowEnabled = descriptor.available && !saving
                            val toggle: (Boolean) -> Unit = { checked ->
                                val next = if (checked) {
                                    disabledBaseTools - descriptor.id
                                } else {
                                    BaseToolCatalog.sanitizeDisabled(disabledBaseTools + descriptor.id)
                                }
                                onChangeDisabled(next)
                            }
                            DdListRow(
                                icon = baseToolIcon(descriptor.id),
                                title = baseToolTitle(descriptor.id),
                                enabled = rowEnabled,
                                onClick = { toggle(!enabled) },
                                modifier = Modifier.testTag("base_tool_row_${descriptor.id}"),
                                trailing = {
                                    DdSwitch(
                                        checked = enabled,
                                        enabled = rowEnabled,
                                        onCheckedChange = toggle,
                                    )
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun baseToolGroupLabel(group: BaseToolGroup): String = stringResource(
    when (group) {
        BaseToolGroup.WEB -> R.string.bot_base_tools_group_web
        BaseToolGroup.PLANNING -> R.string.bot_base_tools_group_planning
        BaseToolGroup.DELIVERY -> R.string.bot_base_tools_group_delivery
        BaseToolGroup.PLATFORM -> R.string.bot_base_tools_group_platform
    },
)

private fun baseToolIcon(toolId: String): DdIcon = when (toolId) {
    "web_search" -> DdIcons.Search
    "web_fetch" -> DdIcons.Globe
    "todo_write" -> DdIcons.Check
    "goal" -> DdIcons.Target
    "job" -> DdIcons.Play
    "timer" -> DdIcons.Clock
    "present" -> DdIcons.File
    "calendar" -> DdIcons.Calendar
    "system_shell" -> DdIcons.Terminal
    else -> DdIcons.ChatPreferences
}

@Composable
private fun baseToolTitle(toolId: String): String = stringResource(
    when (toolId) {
        "web_search" -> R.string.bot_base_tool_web_search_title
        "web_fetch" -> R.string.bot_base_tool_web_fetch_title
        "todo_write" -> R.string.bot_base_tool_todo_title
        "goal" -> R.string.bot_base_tool_goal_title
        "job" -> R.string.bot_base_tool_job_title
        "timer" -> R.string.bot_base_tool_timer_title
        "present" -> R.string.bot_base_tool_present_title
        "calendar" -> R.string.bot_base_tool_calendar_title
        "system_shell" -> R.string.bot_base_tool_system_shell_title
        else -> R.string.bot_tools_base
    },
)
