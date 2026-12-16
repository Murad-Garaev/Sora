package io.github.sadami3066.sora.ui.workspaces

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.data.AgentDocStore
import io.github.sadami3066.sora.data.SkillRepository
import io.github.sadami3066.sora.data.WorkspaceToolPolicy
import io.github.sadami3066.sora.data.WorkspaceToolPolicyStore
import io.github.sadami3066.sora.data.relay.DeviceFileSystemHandler
import io.github.sadami3066.sora.design.DdDropdown
import io.github.sadami3066.sora.design.DdGroupCard
import io.github.sadami3066.sora.design.DdIcon
import io.github.sadami3066.sora.design.DdIconButton
import io.github.sadami3066.sora.design.DdIcons
import io.github.sadami3066.sora.design.DdListRow
import io.github.sadami3066.sora.design.DdMenuItem
import io.github.sadami3066.sora.design.DdPageScaffold
import io.github.sadami3066.sora.design.DdRowDivider
import io.github.sadami3066.sora.design.DdSectionLabel
import io.github.sadami3066.sora.design.DdSheet
import io.github.sadami3066.sora.design.DdSheetHeader
import io.github.sadami3066.sora.design.DdSpacing
import io.github.sadami3066.sora.design.DdSwitch
import io.github.sadami3066.sora.design.DdTextField
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.LocalDdRowHorizontalPadding
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.plugin.manager.PluginManagerFacade
import io.github.sadami3066.sora.runtime.McpConfigStore
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.ProviderDirectory
import io.github.sadami3066.sora.runtime.RuntimeWorkspace
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.resolveThinkingLevel
import io.github.sadami3066.sora.ui.common.AvatarCropDialog
import io.github.sadami3066.sora.ui.common.BotAvatar
import io.github.sadami3066.sora.ui.common.BotAvatarPresets
import io.github.sadami3066.sora.ui.common.chat.ThinkingEffortSlider
import io.github.sadami3066.sora.ui.common.chat.thinkingLabel
import io.github.sadami3066.sora.ui.common.DeviceFolderPickerSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun WorkspaceSettingsScreen(
    workspace: RuntimeWorkspace,
    skillRepository: SkillRepository,
    agentDocStore: AgentDocStore,
    workspaceToolPolicies: WorkspaceToolPolicyStore,
    pluginManager: PluginManagerFacade,
    mcpConfigStore: McpConfigStore,
    providerCatalog: ProviderDirectory? = null,
    configuredProviderIds: Set<String> = emptySet(),
    globalModelConfig: ModelConfig = ModelConfig(),
    existingNames: List<String>,
    screenToolsReady: Boolean,
    onRename: (String) -> Unit,
    onAvatarPicked: (Bitmap?) -> Unit,
    onPresetAvatarPicked: ((String) -> Unit)? = null,
    onIntroChange: (String) -> Unit,
    onUpdateDefaultModel: (ModelConfig?) -> Unit = {},
    onUpdateSuperEnabled: (Boolean) -> Unit = {},
    selfDeviceId: String = "",
    localDeviceName: String = "",
    localDeviceFileSystem: DeviceFileSystemHandler? = null,
    onUpdateCustomCwd: ((String?) -> Unit)? = null,
    archiveCount: Int = 0,
    onOpenArchives: (() -> Unit)? = null,
    onArchiveAndReset: (() -> Unit)? = null,
    onDeleteBot: (() -> Unit)? = null,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = soraColors()
    val scope = rememberCoroutineScope()
    var reloadKey by remember(workspace.id) { mutableStateOf(0) }
    var showAgentsDoc by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var showAvatarSheet by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var cropSource by rememberSaveable(workspace.id) { mutableStateOf<String?>(null) }
    var nameDraft by rememberSaveable(workspace.id) { mutableStateOf(workspace.name) }
    var introDraft by rememberSaveable(workspace.id) { mutableStateOf(workspace.intro.orEmpty()) }
    var lastSavedName by remember(workspace.id) { mutableStateOf(workspace.name.trim()) }
    var lastSavedIntro by remember(workspace.id) { mutableStateOf(workspace.intro.orEmpty().trim()) }
    var savedHint by remember(workspace.id) { mutableStateOf(false) }
    val nameErrorRes = workspaceNameError(nameDraft, existingNames, preset = workspace.name.trim())
    var showArchiveResetDialog by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var showDefaultModelSheet by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var showBaseToolsSheet by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var showFolderPicker by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var capabilityKind by rememberSaveable(workspace.id) { mutableStateOf<WorkspaceCapabilityKind?>(null) }
    val availableBaseTools = remember {
        io.github.sadami3066.sora.runtime.BaseToolCatalog.availableFor(
            platform = io.github.sadami3066.sora.runtime.BaseToolPlatform.ANDROID,
        )
    }
    var agentsDocSet by remember(workspace.id) { mutableStateOf<Boolean?>(null) }
    var policy by remember(workspace.id) {
        mutableStateOf(WorkspaceToolPolicy(allCapabilities = workspace.isHome))
    }
    var policyLoaded by remember(workspace.id) { mutableStateOf(false) }
    var skillCount by remember(workspace.id) { mutableStateOf<Int?>(null) }
    var pluginCount by remember(workspace.id) { mutableStateOf<Int?>(null) }
    var mcpCount by remember(workspace.id) { mutableStateOf<Int?>(null) }
    var skillsLoaded by remember(workspace.id) { mutableStateOf(false) }
    var pluginsLoaded by remember(workspace.id) { mutableStateOf(false) }
    var mcpLoaded by remember(workspace.id) { mutableStateOf(false) }
    val pickAvatar = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) cropSource = uri.toString()
    }

    LaunchedEffect(workspace.id, reloadKey) {
        val loaded = withContext(Dispatchers.IO) {
            val current = effectivePolicy(workspace, workspaceToolPolicies)
            val skills = skillRepository.list().getOrNull().orEmpty()
            val plugins = pluginManager.state.value.plugins.filter { it.enabled }.mapTo(mutableSetOf()) { it.id }
            val mcpServers = runCatching { mcpConfigStore.load().servers.keys }.getOrDefault(emptySet())
            SettingsLoad(
                agentsDocSet = agentDocStore.read(workspace.cwd) != null,
                policy = current,
                skillCount = current.enabledSkills(skills.mapTo(mutableSetOf()) { it.name }).size,
                pluginCount = current.enabledPlugins(plugins).size,
                mcpCount = current.enabledMcpServers(mcpServers).size,
            )
        }
        policy = loaded.policy
        policyLoaded = true
        agentsDocSet = loaded.agentsDocSet
        skillCount = loaded.skillCount
        pluginCount = loaded.pluginCount
        mcpCount = loaded.mcpCount
        skillsLoaded = true
        pluginsLoaded = true
        mcpLoaded = true
    }

    fun updatePolicy(block: (WorkspaceToolPolicy) -> WorkspaceToolPolicy) {
        if (!policyLoaded) return
        val next = block(policy)
        policy = next
        scope.launch { workspaceToolPolicies.update(workspace.cwd, next) }
    }

    LaunchedEffect(nameDraft, introDraft, workspace.id) {
        val cleanName = nameDraft.trim()
        val cleanIntro = introDraft.trim()
        val nameDirty = nameErrorRes == null && cleanName != lastSavedName
        val introDirty = cleanIntro != lastSavedIntro
        if (!nameDirty && !introDirty) return@LaunchedEffect
        delay(450)
        if (nameErrorRes == null && cleanName != lastSavedName) {
            onRename(cleanName)
            lastSavedName = cleanName
            savedHint = true
        }
        if (cleanIntro != lastSavedIntro) {
            onIntroChange(cleanIntro)
            lastSavedIntro = cleanIntro
            savedHint = true
        }
    }

    val flushAndBack: () -> Unit = {
        val cleanName = nameDraft.trim()
        val cleanIntro = introDraft.trim()
        if (nameErrorRes == null && cleanName != lastSavedName) {
            onRename(cleanName)
            lastSavedName = cleanName
        }
        if (cleanIntro != lastSavedIntro) {
            onIntroChange(cleanIntro)
            lastSavedIntro = cleanIntro
        }
        onBack()
    }

    BackHandler(onBack = flushAndBack)

    DdPageScaffold(
        topBar = {
            DdIconButton(
                icon = DdIcons.ArrowLeft,
                onClick = flushAndBack,
                contentDescription = stringResource(R.string.workspace_settings_back),
                tint = colors.ink,
                iconSize = 21.dp,
            )
            if (savedHint) {
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(R.string.settings_autosave_saved),
                    style = DdType.micro,
                    color = colors.inkTertiary,
                    modifier = Modifier.padding(end = 16.dp),
                )
            }
        },
        modifier = modifier.testTag("workspace_settings"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            DdSectionLabel(stringResource(R.string.workspace_settings_label))
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                BotAvatar(workspace = workspace, size = 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = workspace.name,
                        style = DdType.pageTitle,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val intro = workspace.intro?.trim().orEmpty()
                    if (intro.isNotEmpty()) {
                        Text(
                            text = intro,
                            style = DdType.bodySmall,
                            color = colors.inkTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (workspace.isHome) {
                        Text(
                            text = stringResource(R.string.bot_default_badge),
                            style = DdType.bodySmall,
                            color = colors.inkTertiary,
                            maxLines = 1,
                        )
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            DdSectionLabel(stringResource(R.string.bot_identity))
            Spacer(Modifier.height(8.dp))
            DdGroupCard {
                DdListRow(
                    icon = DdIcons.Image,
                    title = stringResource(R.string.bot_avatar),
                    value = workspace.avatar
                        ?.takeIf { it.isNotBlank() }
                        ?.let { stringResource(R.string.bot_avatar_change) },
                    onClick = { showAvatarSheet = true },
                    showChevron = true,
                    modifier = Modifier.testTag("bot_settings_avatar"),
                )
                if (onUpdateCustomCwd != null && localDeviceFileSystem != null) {
                    DdRowDivider(leadingInset = 50.dp)
                    val boundCwd = workspace.customCwd?.takeIf { it.isNotBlank() }
                    DdListRow(
                        icon = DdIcons.Folder,
                        title = stringResource(R.string.bot_cwd_label),
                        value = boundCwd ?: stringResource(R.string.bot_cwd_default),
                        onClick = { showFolderPicker = true },
                        showChevron = boundCwd == null,
                        modifier = Modifier.testTag("bot_settings_cwd"),
                        trailing = if (boundCwd != null) {
                            {
                                DdIconButton(
                                    icon = DdIcons.Close,
                                    onClick = { onUpdateCustomCwd(null) },
                                    contentDescription = stringResource(R.string.bot_cwd_reset),
                                    iconSize = 16.dp,
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(DdSpacing.Xs)) {
                DdSectionLabel(stringResource(R.string.workspace_name_placeholder))
                DdTextField(
                    value = nameDraft,
                    onValueChange = { if (it.length <= MAX_WORKSPACE_NAME_LENGTH) nameDraft = it },
                    placeholder = stringResource(R.string.workspace_name_placeholder),
                    testTag = "bot_settings_name",
                )
                if (nameErrorRes != null) {
                    Text(
                        text = stringResource(nameErrorRes),
                        style = DdType.bodySmall,
                        color = colors.danger,
                        modifier = Modifier.padding(start = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(DdSpacing.Xs)) {
                DdSectionLabel(stringResource(R.string.bot_intro))
                DdTextField(
                    value = introDraft,
                    onValueChange = { if (it.length <= MAX_INTRO_LENGTH) introDraft = it },
                    placeholder = stringResource(R.string.bot_intro_placeholder),
                    testTag = "bot_settings_intro",
                )
            }
            Spacer(Modifier.height(20.dp))
            DdSectionLabel(stringResource(R.string.bot_capabilities))
            Spacer(Modifier.height(8.dp))
            DdGroupCard {
                DdListRow(
                    icon = DdIcons.Sparkles,
                    title = stringResource(R.string.bot_capabilities_skills),
                    value = capabilityValue(skillCount, skillsLoaded),
                    onClick = { capabilityKind = WorkspaceCapabilityKind.Skills },
                    showChevron = true,
                    modifier = Modifier.testTag("bot_capabilities_skills"),
                )
                DdRowDivider(leadingInset = 50.dp)
                DdListRow(
                    icon = DdIcons.Puzzle,
                    title = stringResource(R.string.bot_capabilities_plugins),
                    value = capabilityValue(pluginCount, pluginsLoaded),
                    onClick = { capabilityKind = WorkspaceCapabilityKind.Plugins },
                    showChevron = true,
                    modifier = Modifier.testTag("bot_capabilities_plugins"),
                )
                DdRowDivider(leadingInset = 50.dp)
                DdListRow(
                    icon = DdIcons.Plug,
                    title = stringResource(R.string.bot_capabilities_mcp),
                    value = capabilityValue(mcpCount, mcpLoaded),
                    onClick = { capabilityKind = WorkspaceCapabilityKind.Mcp },
                    showChevron = true,
                    modifier = Modifier.testTag("bot_capabilities_mcp"),
                )
            }
            Spacer(Modifier.height(20.dp))
            DdSectionLabel(stringResource(R.string.bot_tools))
            Spacer(Modifier.height(8.dp))
            DdGroupCard {
                DdListRow(
                    icon = DdIcons.ChatPreferences,
                    title = stringResource(R.string.bot_tools_base),
                    value = baseToolsSummaryValue(availableBaseTools, policy.disabledBaseTools, policyLoaded),
                    enabled = policyLoaded,
                    onClick = { showBaseToolsSheet = true },
                    showChevron = true,
                    modifier = Modifier.testTag("bot_tools_base"),
                )
                DdRowDivider(leadingInset = 50.dp)
                DdListRow(
                    icon = DdIcons.Desktop,
                    title = stringResource(R.string.bot_tools_screen),
                    enabled = policyLoaded,
                    onClick = { updatePolicy { it.copy(screenTools = !it.screenTools) } },
                    modifier = Modifier.testTag("bot_tools_screen"),
                    trailing = {
                        DdSwitch(
                            checked = policy.screenTools,
                            onCheckedChange = { checked -> updatePolicy { it.copy(screenTools = checked) } },
                            enabled = policyLoaded,
                        )
                    },
                )
                if (policyLoaded && policy.screenTools && !screenToolsReady) {
                    Text(
                        text = stringResource(R.string.bot_tools_screen_permission),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = DdType.bodySmall,
                        color = colors.danger,
                    )
                }
                DdRowDivider(leadingInset = 50.dp)
                DdListRow(
                    icon = DdIcons.Apps,
                    title = stringResource(R.string.bot_tools_miniapp),
                    enabled = policyLoaded,
                    onClick = { updatePolicy { it.copy(miniappTools = !it.miniappTools) } },
                    modifier = Modifier.testTag("bot_tools_miniapp"),
                    trailing = {
                        DdSwitch(
                            checked = policy.miniappTools,
                            onCheckedChange = { checked -> updatePolicy { it.copy(miniappTools = checked) } },
                            enabled = policyLoaded,
                        )
                    },
                )
            }
            Spacer(Modifier.height(20.dp))
            BotMemoryPolicySection(
                policy = policy,
                isHome = workspace.isHome,
                enabled = policyLoaded,
                useCardContainer = true,
                tagPrefix = "bot_memory",
                onSelectScope = { scope -> updatePolicy { it.copy(memoryScope = scope) } },
                onToggleDispatch = { checked -> updatePolicy { it.copy(memoryDispatch = checked) } },
            )
            Spacer(Modifier.height(20.dp))
            DdGroupCard {
                DdListRow(
                    icon = DdIcons.File,
                    title = stringResource(R.string.bot_instructions),
                    value = when (val set = agentsDocSet) {
                        null -> stringResource(R.string.workspace_settings_loading)
                        true -> stringResource(R.string.workspace_settings_agents_set)
                        else -> stringResource(R.string.workspace_settings_agents_unset)
                    },
                    onClick = { showAgentsDoc = true },
                    showChevron = true,
                    modifier = Modifier.testTag("bot_settings_agents"),
                )
            }
            if (providerCatalog != null) {
                Spacer(Modifier.height(20.dp))
                DdSectionLabel(stringResource(R.string.bot_model_section))
                Spacer(Modifier.height(8.dp))
                DdGroupCard {
                    DdListRow(
                        icon = DdIcons.Cloud,
                        title = stringResource(R.string.bot_default_model),
                        value = botDefaultModelLabel(workspace.defaultModel, providerCatalog),
                        onClick = { showDefaultModelSheet = true },
                        showChevron = true,
                        modifier = Modifier.testTag("bot_settings_default_model"),
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            DdSectionLabel(stringResource(R.string.super_team_title))
            Spacer(Modifier.height(8.dp))
            DdGroupCard {
                DdListRow(
                    icon = DdIcons.Sparkles,
                    title = stringResource(R.string.bot_super_dispatch_enabled),
                    onClick = { onUpdateSuperEnabled(!workspace.enabledInSuper) },
                    modifier = Modifier.testTag("bot_settings_super_enabled"),
                    trailing = {
                        DdSwitch(
                            checked = workspace.enabledInSuper,
                            onCheckedChange = onUpdateSuperEnabled,
                        )
                    },
                )
            }
            if (onOpenArchives != null || onArchiveAndReset != null) {
                Spacer(Modifier.height(20.dp))
                DdSectionLabel(stringResource(R.string.drawer_archived_title))
                Spacer(Modifier.height(8.dp))
                DdGroupCard {
                    var renderedRows = 0
                    if (onOpenArchives != null) {
                        DdListRow(
                            icon = DdIcons.Archive,
                            title = stringResource(R.string.bot_archives_view),
                            value = if (archiveCount > 0) "$archiveCount" else null,
                            onClick = onOpenArchives,
                            showChevron = true,
                            modifier = Modifier.testTag("bot_settings_archives"),
                        )
                        renderedRows += 1
                    }
                    if (onArchiveAndReset != null) {
                        if (renderedRows > 0) DdRowDivider(leadingInset = 50.dp)
                        DdListRow(
                            icon = DdIcons.Refresh,
                            title = stringResource(R.string.super_chat_menu_archive),
                            onClick = { showArchiveResetDialog = true },
                            modifier = Modifier.testTag("bot_settings_archive_reset"),
                        )
                    }
                }
            }
            if (!workspace.isHome && onDeleteBot != null) {
                Spacer(Modifier.height(20.dp))
                DdGroupCard {
                    DdListRow(
                        icon = DdIcons.Trash,
                        title = stringResource(R.string.workspace_delete_title),
                        onClick = { showDeleteDialog = true },
                        modifier = Modifier.testTag("bot_settings_delete"),
                    )
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }

    if (showAgentsDoc) {
        AgentsDocSheet(
            workspace = workspace,
            agentDocStore = agentDocStore,
            onSaved = { reloadKey += 1 },
            onDismiss = { showAgentsDoc = false },
        )
    }

    capabilityKind?.let { kind ->
        WorkspaceCapabilitySheet(
            workspace = workspace,
            kind = kind,
            store = workspaceToolPolicies,
            skillRepository = skillRepository,
            pluginManager = pluginManager,
            mcpConfigStore = mcpConfigStore,
            onDismiss = {
                capabilityKind = null
                reloadKey += 1
            },
        )
    }

    cropSource?.let { raw ->
        AvatarCropDialog(
            source = android.net.Uri.parse(raw),
            onDismiss = { cropSource = null },
            onCropped = {
                cropSource = null
                onAvatarPicked(it)
            },
        )
    }

    if (showAvatarSheet) {
        val currentPreset = BotAvatarPresets.detectPresetId(workspace.avatar)
            ?: if (workspace.avatar.isNullOrBlank()) BotAvatarPresets.defaultPresetId(workspace.name, workspace.isHome) else null
        BotAvatarSheet(
            hasCustomAvatar = !workspace.avatar.isNullOrBlank(),
            currentPresetId = currentPreset,
            onSelectPreset = onPresetAvatarPicked?.let { handler ->
                { presetId ->
                    showAvatarSheet = false
                    handler(presetId)
                }
            },
            onChooseImage = {
                showAvatarSheet = false
                pickAvatar.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onUseDefault = {
                showAvatarSheet = false
                onAvatarPicked(null)
            },
            onDismiss = { showAvatarSheet = false },
        )
    }

    if (showBaseToolsSheet) {
        BaseToolsSheet(
            availableTools = availableBaseTools,
            disabledBaseTools = policy.disabledBaseTools,
            onChangeDisabled = { next -> updatePolicy { it.copy(disabledBaseTools = next) } },
            onDismiss = { showBaseToolsSheet = false },
        )
    }

    if (showDefaultModelSheet && providerCatalog != null) {
        BotDefaultModelSheet(
            current = workspace.defaultModel,
            globalDefault = globalModelConfig,
            providerCatalog = providerCatalog,
            configuredProviderIds = configuredProviderIds,
            onSelect = onUpdateDefaultModel,
            onDismiss = { showDefaultModelSheet = false },
        )
    }

    if (showArchiveResetDialog && onArchiveAndReset != null) {
        ArchiveAndResetBotDialog(
            botName = workspace.name,
            onConfirm = {
                showArchiveResetDialog = false
                onArchiveAndReset()
            },
            onDismiss = { showArchiveResetDialog = false },
        )
    }

    if (showDeleteDialog && onDeleteBot != null) {
        DeleteWorkspaceDialog(
            name = workspace.name,
            isRemote = false,
            onConfirm = {
                showDeleteDialog = false
                onDeleteBot()
            },
            onDismiss = { showDeleteDialog = false },
        )
    }

    if (showFolderPicker && onUpdateCustomCwd != null && localDeviceFileSystem != null) {
        val localId = selfDeviceId.ifBlank { "local" }
        DeviceFolderPickerSheet(
            title = stringResource(R.string.bot_cwd_label),
            selfDeviceId = selfDeviceId,
            localDeviceName = localDeviceName,
            remoteDevices = emptyList(),
            localDeviceFileSystem = localDeviceFileSystem,
            remoteFileClient = null,
            initialDeviceId = localId,
            initialPath = workspace.customCwd,
            allowUnset = workspace.customCwd != null,
            lockedDeviceId = localId,
            onDismiss = { showFolderPicker = false },
            onSelect = { _, path ->
                showFolderPicker = false
                onUpdateCustomCwd(path)
            },
            onClear = {
                showFolderPicker = false
                onUpdateCustomCwd(null)
            },
        )
    }
}

@Composable
private fun botDefaultModelLabel(
    model: ModelConfig?,
    providerCatalog: ProviderDirectory,
): String {
    if (model == null) return stringResource(R.string.bot_default_model_global)
    val modelName = providerCatalog.models(model.providerId).firstOrNull { it.id == model.modelId }?.displayName
        ?: model.modelId
    return if (model.thinkingLevel == ThinkingLevel.OFF) {
        modelName
    } else {
        "$modelName · ${thinkingLabel(model.thinkingLevel)}"
    }
}

@Composable
private fun BotDefaultModelSheet(
    current: ModelConfig?,
    globalDefault: ModelConfig,
    providerCatalog: ProviderDirectory,
    configuredProviderIds: Set<String>,
    onSelect: (ModelConfig?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = soraColors()
    val providers = remember(providerCatalog, configuredProviderIds) {
        providerCatalog.summaries.filter { it.id in configuredProviderIds }
    }
    var selectedProviderId by remember(current, globalDefault, providers) {
        mutableStateOf(
            current?.providerId?.takeIf { id -> providers.any { it.id == id } }
                ?: globalDefault.providerId.takeIf { id -> providers.any { it.id == id } }
                ?: providers.firstOrNull()?.id.orEmpty(),
        )
    }
    val models = remember(providerCatalog, selectedProviderId) {
        if (selectedProviderId.isBlank()) emptyList() else providerCatalog.models(selectedProviderId)
    }
    val activeModelId = current?.takeIf { it.providerId == selectedProviderId }?.modelId
        ?: globalDefault.takeIf { it.providerId == selectedProviderId }?.modelId
        ?: models.firstOrNull()?.id.orEmpty()
    val activeOption = models.firstOrNull { it.id == activeModelId } ?: models.firstOrNull()
    val thinkingLevels = activeOption?.thinkingLevels.orEmpty().ifEmpty { listOf(ThinkingLevel.OFF) }
    var selectedThinking by remember(current, activeOption) {
        mutableStateOf(thinkingLevels.resolveThinkingLevel(current?.thinkingLevel ?: globalDefault.thinkingLevel))
    }
    var showProviders by remember { mutableStateOf(false) }

    DdSheet(onDismiss = onDismiss) {
        DdSheetHeader(
            title = stringResource(R.string.bot_default_model),
            onClose = onDismiss,
        )
        CompositionLocalProvider(LocalDdRowHorizontalPadding provides DdSpacing.Md) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = DdSpacing.Md),
            ) {
            Spacer(Modifier.height(DdSpacing.Sm))
            val globalLabel = providerCatalog.models(globalDefault.providerId)
                .firstOrNull { it.id == globalDefault.modelId }?.displayName ?: globalDefault.modelId
            DdListRow(
                title = stringResource(R.string.bot_default_model_global),
                subtitle = globalLabel,
                onClick = {
                    onSelect(null)
                    onDismiss()
                },
                trailing = {
                    if (current == null) {
                        DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 20.dp)
                    }
                },
                modifier = Modifier.testTag("bot_default_model_global"),
            )
            DdRowDivider()
            if (providers.isEmpty()) {
                DdListRow(
                    title = stringResource(R.string.assistant_model_unconfigured),
                    onClick = null,
                    enabled = false,
                )
            } else {
                val providerName = providers.firstOrNull { it.id == selectedProviderId }?.name ?: selectedProviderId
                DdDropdown(
                    expanded = showProviders,
                    onDismissRequest = { showProviders = false },
                    anchor = {
                        DdListRow(
                            title = stringResource(R.string.assistant_model_provider),
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = providerName,
                                        modifier = Modifier.widthIn(max = 160.dp),
                                        style = DdType.bodySmall,
                                        color = colors.inkTertiary,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    DdIcon(icon = DdIcons.ChevronDown, tint = colors.inkTertiary, size = 16.dp)
                                }
                            },
                            onClick = { showProviders = true },
                        )
                    },
                ) {
                    providers.forEach { provider ->
                        DdMenuItem(
                            text = provider.name,
                            onClick = {
                                showProviders = false
                                selectedProviderId = provider.id
                            },
                            selected = provider.id == selectedProviderId,
                            trailing = if (provider.id == selectedProviderId) {
                                { DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 16.dp) }
                            } else {
                                null
                            },
                        )
                    }
                }
                DdRowDivider()
                if (thinkingLevels.any { it != ThinkingLevel.OFF }) {
                    ThinkingEffortSlider(
                        levels = thinkingLevels,
                        value = selectedThinking,
                        onChange = { level ->
                            selectedThinking = level
                            if (current != null && current.providerId == selectedProviderId) {
                                onSelect(current.copy(thinkingLevel = level))
                            }
                        },
                    )
                    DdRowDivider()
                }
                if (models.isEmpty()) {
                    DdListRow(
                        title = stringResource(R.string.assistant_remote_models_empty),
                        onClick = null,
                        enabled = false,
                    )
                } else {
                    models.forEachIndexed { index, option ->
                        val selected = current != null &&
                            current.providerId == selectedProviderId &&
                            current.modelId == option.id
                        DdListRow(
                            title = option.displayName,
                            onClick = {
                                val resolvedThinking = option.thinkingLevels.resolveThinkingLevel(selectedThinking)
                                onSelect(ModelConfig(selectedProviderId, option.id, resolvedThinking))
                                onDismiss()
                            },
                            trailing = {
                                if (selected) {
                                    DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 20.dp)
                                }
                            },
                        )
                        if (index != models.lastIndex) DdRowDivider()
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
            }
        }
        Spacer(Modifier.height(DdSpacing.Xl))
    }
}

private data class SettingsLoad(
    val agentsDocSet: Boolean,
    val policy: WorkspaceToolPolicy,
    val skillCount: Int,
    val pluginCount: Int,
    val mcpCount: Int,
)

private fun effectivePolicy(workspace: RuntimeWorkspace, store: WorkspaceToolPolicyStore): WorkspaceToolPolicy {
    val stored = store.policyForCwd(workspace.cwd)
    return if (workspace.isHome) stored.copy(allCapabilities = true) else stored
}

@Composable
private fun capabilityValue(count: Int?, loaded: Boolean): String {
    if (!loaded || count == null) return stringResource(R.string.workspace_settings_loading)
    return if (count == 0) {
        stringResource(R.string.bot_capabilities_none)
    } else {
        stringResource(R.string.bot_capabilities_count, count)
    }
}
