package io.github.sadami3066.sora.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.data.CustomProviderModel
import io.github.sadami3066.sora.data.CustomProviderModelCost
import io.github.sadami3066.sora.design.DdChip
import io.github.sadami3066.sora.design.DdDialog
import io.github.sadami3066.sora.design.DdDropdown
import io.github.sadami3066.sora.design.DdGroupCard
import io.github.sadami3066.sora.design.DdIcon
import io.github.sadami3066.sora.design.DdIconButton
import io.github.sadami3066.sora.design.DdIcons
import io.github.sadami3066.sora.design.DdInfoTooltip
import io.github.sadami3066.sora.design.DdListRow
import io.github.sadami3066.sora.design.DdMenuItem
import io.github.sadami3066.sora.design.DdPageScaffold
import io.github.sadami3066.sora.design.DdPrimaryButton
import io.github.sadami3066.sora.design.DdRowDivider
import io.github.sadami3066.sora.design.DdSpacing
import io.github.sadami3066.sora.design.DdSwitch
import io.github.sadami3066.sora.design.DdTextAction
import io.github.sadami3066.sora.design.DdTextField
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.LocalDdRowHorizontalPadding
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.runtime.ThinkingLevel
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive

private val DEFAULT_REASONING_LEVELS = setOf(
    ThinkingLevel.OFF,
    ThinkingLevel.LOW,
    ThinkingLevel.MEDIUM,
    ThinkingLevel.HIGH,
)

private val THINKING_FORMAT_OPTIONS = listOf(
    "openai",
    "openrouter",
    "deepseek",
    "together",
    "baseten",
    "zai",
    "qwen",
    "chat-template",
    "qwen-chat-template",
    "string-thinking",
    "ant-ling",
)

private val MAX_TOKENS_FIELD_OPTIONS = listOf(
    "max_completion_tokens",
    "max_tokens",
)

@Composable
fun CustomProviderModelScreen(
    model: CustomProviderModel?,
    onBack: () -> Unit,
    onSave: (CustomProviderModel) -> Unit,
    onAutoUpdate: ((CustomProviderModel) -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    existingModelIds: Set<String> = emptySet(),
    modifier: Modifier = Modifier,
) {
    val colors = soraColors()
    val isEditing = model != null && onAutoUpdate != null
    var id by remember(model?.id) { mutableStateOf(model?.id.orEmpty()) }
    var name by remember(model?.id) { mutableStateOf(model?.name.orEmpty()) }
    var contextWindow by remember(model?.id) { mutableStateOf(model?.contextWindow?.toString().orEmpty()) }
    var maxTokens by remember(model?.id) { mutableStateOf(model?.maxTokens?.toString().orEmpty()) }
    var supportsImages by remember(model?.id) { mutableStateOf(model?.supportsImages ?: false) }
    var reasoning by remember(model?.id) { mutableStateOf(model?.reasoning ?: false) }
    var thinkingLevels by remember(model?.id) { mutableStateOf(model?.thinkingLevels.orEmpty()) }

    var advancedExpanded by remember(model?.id) { mutableStateOf(false) }
    var apiOverride by remember(model?.id) { mutableStateOf(model?.api.orEmpty()) }
    var apiOverrideExpanded by remember { mutableStateOf(false) }
    var baseUrlOverride by remember(model?.id) { mutableStateOf(model?.baseUrl.orEmpty()) }
    var costInput by remember(model?.id) { mutableStateOf(model?.cost?.input?.takeIf { it > 0.0 }?.toString().orEmpty()) }
    var costOutput by remember(model?.id) { mutableStateOf(model?.cost?.output?.takeIf { it > 0.0 }?.toString().orEmpty()) }
    var costCacheRead by remember(model?.id) { mutableStateOf(model?.cost?.cacheRead?.takeIf { it > 0.0 }?.toString().orEmpty()) }
    var costCacheWrite by remember(model?.id) { mutableStateOf(model?.cost?.cacheWrite?.takeIf { it > 0.0 }?.toString().orEmpty()) }
    val headerDrafts = remember(model?.id) {
        mutableStateListOf<HeaderEntryDraft>().apply {
            addAll(model?.headers.orEmpty().toHeaderDrafts())
        }
    }
    var compatJson by remember(model?.id) { mutableStateOf(formatCompatJsonObject(model?.compat)) }
    var thinkingFormatExpanded by remember { mutableStateOf(false) }
    var maxTokensFieldExpanded by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    val trimmedId = id.trim()
    val contextValue = contextWindow.trim().toLongOrNull()
    val maxTokensValue = maxTokens.trim().toLongOrNull()
    val trimmedBaseUrlOverride = baseUrlOverride.trim()
    val headersMap = headerDrafts.toList().toHeadersMap()
    val (compatObject, compatError) = parseCompatJsonObject(compatJson)

    val costValue = remember(costInput, costOutput, costCacheRead, costCacheWrite) {
        fun parsePrice(raw: String): Double {
            val v = raw.trim().toDoubleOrNull() ?: return 0.0
            return if (v.isFinite() && v > 0.0) v else 0.0
        }
        CustomProviderModelCost(
            input = parsePrice(costInput),
            output = parsePrice(costOutput),
            cacheRead = parsePrice(costCacheRead),
            cacheWrite = parsePrice(costCacheWrite),
        ).takeIf { !it.isZero() }
    }

    val error = when {
        trimmedId.isEmpty() -> R.string.settings_custom_provider_error_model_id
        trimmedId in existingModelIds -> R.string.settings_custom_provider_error_duplicate_model_id
        contextWindow.isNotBlank() && (contextValue == null || contextValue <= 0) ->
            R.string.settings_custom_provider_model_error_context
        maxTokens.isNotBlank() && (maxTokensValue == null || maxTokensValue <= 0) ->
            R.string.settings_custom_provider_model_error_max_tokens
        trimmedBaseUrlOverride.isNotEmpty() &&
            !trimmedBaseUrlOverride.startsWith("http://") &&
            !trimmedBaseUrlOverride.startsWith("https://") ->
            R.string.settings_custom_provider_model_error_base_url
        compatError -> R.string.settings_custom_provider_error_compat_json
        else -> null
    }
    val missingThinkingLevel = reasoning && thinkingLevels.isEmpty()

    val validDraft = remember(
        trimmedId,
        name,
        contextValue,
        maxTokensValue,
        supportsImages,
        reasoning,
        thinkingLevels,
        apiOverride,
        trimmedBaseUrlOverride,
        costValue,
        headersMap,
        compatObject,
        error,
        missingThinkingLevel,
    ) {
        if (error == null && !missingThinkingLevel) {
            CustomProviderModel(
                id = trimmedId,
                name = name.trim().ifBlank { trimmedId },
                contextWindow = contextValue,
                maxTokens = maxTokensValue,
                supportsImages = supportsImages,
                reasoning = reasoning,
                thinkingLevels = if (reasoning) thinkingLevels else emptySet(),
                api = apiOverride.trim().takeIf { it.isNotEmpty() },
                baseUrl = trimmedBaseUrlOverride.takeIf { it.isNotEmpty() },
                cost = costValue,
                headers = headersMap,
                compat = compatObject,
            )
        } else {
            null
        }
    }

    var lastEmitted by remember(model?.id) { mutableStateOf(model) }
    var savedHint by remember(model?.id) { mutableStateOf(false) }

    LaunchedEffect(validDraft, isEditing) {
        if (!isEditing || validDraft == null || validDraft == lastEmitted) return@LaunchedEffect
        delay(280)
        onAutoUpdate?.invoke(validDraft)
        lastEmitted = validDraft
        savedHint = true
    }

    val flushAndBack: () -> Unit = {
        if (isEditing && validDraft != null && validDraft != lastEmitted) {
            onAutoUpdate?.invoke(validDraft)
            lastEmitted = validDraft
        }
        onBack()
    }

    BackHandler(onBack = flushAndBack)

    fun save() {
        val draft = validDraft ?: return
        onSave(draft)
    }

    DdPageScaffold(
        topBar = {
            DdIconButton(
                icon = DdIcons.ArrowLeft,
                onClick = flushAndBack,
                contentDescription = stringResource(R.string.settings_back),
                tint = colors.ink,
                iconSize = 21.dp,
            )
            if (isEditing && savedHint) {
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(R.string.settings_autosave_saved),
                    style = DdType.micro,
                    color = colors.inkTertiary,
                    modifier = Modifier.padding(end = DdSpacing.Md),
                )
            }
        },
        modifier = modifier,
    ) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DdSpacing.ScreenHorizontal),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(
                        if (model == null) {
                            R.string.settings_custom_provider_model_new
                        } else {
                            R.string.settings_custom_provider_model_edit
                        },
                    ),
                    modifier = Modifier.weight(1f),
                    style = DdType.pageTitle,
                    color = colors.ink,
                )
                DdInfoTooltip(text = stringResource(R.string.settings_custom_provider_model_hint))
            }
            Spacer(Modifier.height(DdSpacing.Lg))
            FormField(
                label = stringResource(R.string.settings_custom_provider_model_id),
                value = id,
                onValueChange = { id = it },
                placeholder = stringResource(R.string.settings_custom_provider_model_id_hint),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )
            FormField(
                label = stringResource(R.string.settings_custom_provider_model_name),
                value = name,
                onValueChange = { name = it },
                placeholder = stringResource(R.string.settings_custom_provider_model_name_hint),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )
            FormField(
                label = stringResource(R.string.settings_custom_provider_model_context),
                value = contextWindow,
                onValueChange = { contextWindow = it.filter { value -> value.isDigit() } },
                placeholder = stringResource(R.string.settings_custom_provider_model_context_hint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
            )
            FormField(
                label = stringResource(R.string.settings_custom_provider_model_max_tokens),
                value = maxTokens,
                onValueChange = { maxTokens = it.filter { value -> value.isDigit() } },
                placeholder = stringResource(R.string.settings_custom_provider_model_max_tokens_hint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            )
            Spacer(Modifier.height(DdSpacing.Md))
            DdGroupCard {
                DdListRow(
                    title = stringResource(R.string.settings_custom_provider_model_images),
                    onClick = { supportsImages = !supportsImages },
                    trailing = {
                        DdSwitch(checked = supportsImages, onCheckedChange = { supportsImages = it })
                    },
                )
                DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                DdListRow(
                    title = stringResource(R.string.settings_custom_provider_model_reasoning),
                    onClick = {
                        val next = !reasoning
                        reasoning = next
                        if (next && thinkingLevels.isEmpty()) thinkingLevels = DEFAULT_REASONING_LEVELS
                    },
                    trailing = {
                        DdSwitch(
                            checked = reasoning,
                            onCheckedChange = { next ->
                                reasoning = next
                                if (next && thinkingLevels.isEmpty()) thinkingLevels = DEFAULT_REASONING_LEVELS
                            },
                        )
                    },
                )
                if (reasoning) {
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                    ThinkingLevelPicker(
                        selected = thinkingLevels,
                        onToggle = { level ->
                            thinkingLevels = if (level in thinkingLevels) {
                                thinkingLevels - level
                            } else {
                                thinkingLevels + level
                            }
                        },
                        showError = missingThinkingLevel,
                    )
                }
            }

            Spacer(Modifier.height(DdSpacing.Md))
            DdGroupCard {
                DdListRow(
                    title = stringResource(R.string.settings_custom_provider_advanced),
                    onClick = { advancedExpanded = !advancedExpanded },
                    trailing = {
                        DdIcon(
                            icon = if (advancedExpanded) DdIcons.ChevronDown else DdIcons.ChevronRight,
                            tint = colors.inkTertiary,
                            size = 16.dp,
                        )
                    },
                )
                if (advancedExpanded) {
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LocalDdRowHorizontalPadding.current, vertical = DdSpacing.Md),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_custom_provider_model_protocol_override),
                            style = DdType.bodySmall,
                            color = colors.inkTertiary,
                        )
                        Spacer(Modifier.height(6.dp))
                        ProtocolRow(
                            selectedApi = apiOverride,
                            expanded = apiOverrideExpanded,
                            onExpandedChange = { apiOverrideExpanded = it },
                            onSelect = {
                                apiOverride = it
                                apiOverrideExpanded = false
                            },
                            allowInherit = true,
                        )
                        Spacer(Modifier.height(12.dp))
                        FormField(
                            label = stringResource(R.string.settings_custom_provider_model_base_url_override),
                            value = baseUrlOverride,
                            onValueChange = { baseUrlOverride = it },
                            placeholder = stringResource(R.string.settings_custom_provider_base_url_hint),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                        )
                        Text(
                            text = stringResource(R.string.settings_custom_provider_model_pricing),
                            style = DdType.bodySmall,
                            color = colors.inkTertiary,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DdTextField(
                                value = costInput,
                                onValueChange = { costInput = it },
                                placeholder = stringResource(R.string.settings_custom_provider_model_cost_input),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f),
                            )
                            DdTextField(
                                value = costOutput,
                                onValueChange = { costOutput = it },
                                placeholder = stringResource(R.string.settings_custom_provider_model_cost_output),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DdTextField(
                                value = costCacheRead,
                                onValueChange = { costCacheRead = it },
                                placeholder = stringResource(R.string.settings_custom_provider_model_cost_cache_read),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f),
                            )
                            DdTextField(
                                value = costCacheWrite,
                                onValueChange = { costCacheWrite = it },
                                placeholder = stringResource(R.string.settings_custom_provider_model_cost_cache_write),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                    HeadersEditorRows(
                        rows = headerDrafts,
                        onAdd = {
                            headerDrafts.add(HeaderEntryDraft(id = "mhdr-${System.nanoTime()}"))
                        },
                        onUpdate = { idx, next ->
                            if (idx in headerDrafts.indices) headerDrafts[idx] = next
                        },
                        onRemove = { idx ->
                            if (idx in headerDrafts.indices) headerDrafts.removeAt(idx)
                        },
                    )
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                    CompatOptionRow(
                        label = "thinkingFormat",
                        currentValue = compatStringValue(compatObject, "thinkingFormat"),
                        options = THINKING_FORMAT_OPTIONS,
                        expanded = thinkingFormatExpanded,
                        onExpandedChange = { thinkingFormatExpanded = it },
                        onSelect = { selected ->
                            compatJson = updateCompatJsonKey(
                                compatJson,
                                "thinkingFormat",
                                selected.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive),
                            )
                            thinkingFormatExpanded = false
                        },
                    )
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                    CompatOptionRow(
                        label = "maxTokensField",
                        currentValue = compatStringValue(compatObject, "maxTokensField"),
                        options = MAX_TOKENS_FIELD_OPTIONS,
                        expanded = maxTokensFieldExpanded,
                        onExpandedChange = { maxTokensFieldExpanded = it },
                        onSelect = { selected ->
                            compatJson = updateCompatJsonKey(
                                compatJson,
                                "maxTokensField",
                                selected.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive),
                            )
                            maxTokensFieldExpanded = false
                        },
                    )
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LocalDdRowHorizontalPadding.current, vertical = DdSpacing.Md),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_custom_provider_compat_json),
                            style = DdType.bodySmall,
                            color = colors.inkTertiary,
                        )
                        Spacer(Modifier.height(6.dp))
                        DdTextField(
                            value = compatJson,
                            onValueChange = { compatJson = it },
                            placeholder = "{}",
                            singleLine = false,
                        )
                    }
                }
            }

            if (error != null) {
                Spacer(Modifier.height(DdSpacing.Md))
                Text(
                    text = stringResource(error),
                    style = DdType.bodySmall,
                    color = colors.danger,
                )
            }
            if (!isEditing) {
                Spacer(Modifier.height(DdSpacing.Lg))
                DdPrimaryButton(
                    text = stringResource(R.string.settings_custom_provider_save),
                    onClick = ::save,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = error == null && !missingThinkingLevel,
                )
            }
            if (onDelete != null) {
                Spacer(Modifier.height(DdSpacing.Lg))
                DdGroupCard {
                    DdListRow(
                        title = stringResource(R.string.settings_custom_provider_model_delete),
                        icon = DdIcons.Trash,
                        onClick = { confirmDelete = true },
                    )
                }
            }
            Spacer(Modifier.height(DdSpacing.Huge))
        }
    }

    if (confirmDelete && onDelete != null) {
        DdDialog(
            onDismissRequest = { confirmDelete = false },
            title = stringResource(R.string.settings_custom_provider_model_delete),
            content = {
                Text(
                    text = stringResource(
                        R.string.settings_custom_provider_delete_confirm,
                        name.trim().ifBlank { id.trim() },
                    ),
                    style = DdType.body,
                    color = colors.ink,
                )
            },
            actions = {
                DdTextAction(
                    text = stringResource(R.string.settings_custom_provider_cancel),
                    onClick = { confirmDelete = false },
                    color = colors.inkSecondary,
                )
                DdTextAction(
                    text = stringResource(R.string.settings_custom_provider_delete_action),
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                    color = colors.danger,
                )
            },
        )
    }
}

@Composable
private fun CompatOptionRow(
    label: String,
    currentValue: String,
    options: List<String>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
) {
    val colors = soraColors()
    val display = currentValue.ifBlank { stringResource(R.string.settings_custom_provider_model_auto) }
    DdDropdown(
        expanded = expanded,
        onDismissRequest = { onExpandedChange(false) },
        anchor = {
            DdListRow(
                title = label,
                subtitle = display,
                onClick = { onExpandedChange(true) },
                trailing = {
                    DdIcon(icon = DdIcons.ChevronDown, tint = colors.inkTertiary, size = 16.dp)
                },
            )
        },
    ) {
        DdMenuItem(
            text = stringResource(R.string.settings_custom_provider_model_auto),
            onClick = { onSelect("") },
            selected = currentValue.isBlank(),
            trailing = if (currentValue.isBlank()) {
                { DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 18.dp) }
            } else {
                null
            },
        )
        options.forEach { opt ->
            DdMenuItem(
                text = opt,
                onClick = { onSelect(opt) },
                selected = opt == currentValue,
                trailing = if (opt == currentValue) {
                    { DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 18.dp) }
                } else {
                    null
                },
            )
        }
    }
}

@Composable
private fun ThinkingLevelPicker(
    selected: Set<ThinkingLevel>,
    onToggle: (ThinkingLevel) -> Unit,
    showError: Boolean,
) {
    val colors = soraColors()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LocalDdRowHorizontalPadding.current)
            .padding(top = 14.dp, bottom = DdSpacing.Md),
    ) {
        Text(
            text = stringResource(R.string.settings_custom_provider_model_thinking_levels),
            style = DdType.bodySmall,
            color = colors.inkTertiary,
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(DdSpacing.Sm),
            verticalArrangement = Arrangement.spacedBy(DdSpacing.Sm),
        ) {
            ThinkingLevel.entries.forEach { level ->
                DdChip(
                    text = thinkingLevelLabel(level),
                    onClick = { onToggle(level) },
                    selected = level in selected,
                )
            }
        }
        if (showError) {
            Spacer(Modifier.height(DdSpacing.Sm))
            Text(
                text = stringResource(R.string.settings_custom_provider_model_error_thinking_levels),
                style = DdType.bodySmall,
                color = colors.danger,
            )
        }
    }
}

@Composable
internal fun thinkingLevelLabel(level: ThinkingLevel): String = stringResource(
    when (level) {
        ThinkingLevel.OFF -> R.string.settings_custom_provider_model_level_off
        ThinkingLevel.LOW -> R.string.settings_custom_provider_model_level_low
        ThinkingLevel.MEDIUM -> R.string.settings_custom_provider_model_level_medium
        ThinkingLevel.HIGH -> R.string.settings_custom_provider_model_level_high
        ThinkingLevel.XHIGH -> R.string.settings_custom_provider_model_level_xhigh
        ThinkingLevel.MAX -> R.string.settings_custom_provider_model_level_max
    },
)
