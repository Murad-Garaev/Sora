package io.github.sadami3066.sora.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.data.CustomProviderEntry
import io.github.sadami3066.sora.data.CustomProviderModel
import io.github.sadami3066.sora.data.CustomProviderModelCost
import io.github.sadami3066.sora.data.CustomProviderProtocol
import io.github.sadami3066.sora.data.CustomProviderStore
import io.github.sadami3066.sora.data.DiscoveredModel
import io.github.sadami3066.sora.data.mergeDiscoveredModels
import io.github.sadami3066.sora.design.DdDialog
import io.github.sadami3066.sora.design.DdDropdown
import io.github.sadami3066.sora.design.DdGroupCard
import io.github.sadami3066.sora.design.DdIcon
import io.github.sadami3066.sora.design.DdIconButton
import io.github.sadami3066.sora.design.DdIcons
import io.github.sadami3066.sora.design.DdListRow
import io.github.sadami3066.sora.design.DdMenuItem
import io.github.sadami3066.sora.design.DdPageScaffold
import io.github.sadami3066.sora.design.DdPrimaryButton
import io.github.sadami3066.sora.design.DdRowDivider
import io.github.sadami3066.sora.design.DdSearchField
import io.github.sadami3066.sora.design.DdSectionLabel
import io.github.sadami3066.sora.design.DdSpacing
import io.github.sadami3066.sora.design.DdSwitch
import io.github.sadami3066.sora.design.DdTextAction
import io.github.sadami3066.sora.design.DdTextField
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.LocalDdRowHorizontalPadding
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.runtime.ThinkingLevel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val DEFAULT_DISCOVERED_THINKING_LEVELS = setOf(
    ThinkingLevel.OFF,
    ThinkingLevel.LOW,
    ThinkingLevel.MEDIUM,
    ThinkingLevel.HIGH,
)

private val compatJsonFormatter = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
}

internal data class HeaderEntryDraft(
    val id: String,
    val key: String = "",
    val value: String = "",
)

internal fun Map<String, String>.toHeaderDrafts(): List<HeaderEntryDraft> =
    entries.mapIndexed { idx, (k, v) -> HeaderEntryDraft(id = "hdr-$idx-$k", key = k, value = v) }

internal fun List<HeaderEntryDraft>.toHeadersMap(): Map<String, String> = buildMap {
    this@toHeadersMap.forEach { row ->
        val k = row.key.trim()
        val v = row.value.trim()
        if (k.isNotEmpty() && v.isNotEmpty()) put(k, v)
    }
}

internal fun parseCompatJsonObject(raw: String): Pair<JsonObject?, Boolean> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null to false
    val parsed = runCatching { compatJsonFormatter.parseToJsonElement(trimmed) }.getOrNull()
    val obj = parsed as? JsonObject ?: return null to true
    return obj to false
}

internal fun formatCompatJsonObject(obj: JsonObject?): String {
    if (obj == null || obj.isEmpty()) return ""
    return compatJsonFormatter.encodeToString(JsonObject.serializer(), obj)
}

internal fun updateCompatJsonKey(raw: String, key: String, value: JsonElement?): String {
    val (parsed, hasError) = parseCompatJsonObject(raw)
    if (hasError) return raw
    val next = LinkedHashMap<String, JsonElement>()
    parsed?.forEach { (k, v) -> next[k] = v }
    if (value == null) {
        next.remove(key)
    } else {
        next[key] = value
    }
    return if (next.isEmpty()) "" else formatCompatJsonObject(JsonObject(next))
}

internal fun compatStringValue(obj: JsonObject?, key: String): String =
    (obj?.get(key) as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }.orEmpty()

private data class ModelDraft(
    val id: String = "",
    val name: String = "",
    val contextWindow: String = "",
    val maxTokens: String = "",
    val supportsImages: Boolean = false,
    val reasoning: Boolean = false,
    val thinkingLevels: Set<ThinkingLevel> = emptySet(),
    val api: String? = null,
    val baseUrl: String? = null,
    val cost: CustomProviderModelCost? = null,
    val headers: Map<String, String> = emptyMap(),
    val compat: JsonObject? = null,
)

private data class ModelEditorRequest(val index: Int, val model: CustomProviderModel?)

private fun CustomProviderModel.toDraft(): ModelDraft = ModelDraft(
    id = id,
    name = name,
    contextWindow = contextWindow?.toString().orEmpty(),
    maxTokens = maxTokens?.toString().orEmpty(),
    supportsImages = supportsImages,
    reasoning = reasoning,
    thinkingLevels = thinkingLevels,
    api = api,
    baseUrl = baseUrl,
    cost = cost,
    headers = headers,
    compat = compat,
)

private fun DiscoveredModel.toDraft(): ModelDraft {
    val isReasoning = reasoning == true
    return ModelDraft(
        id = id,
        name = name.orEmpty(),
        contextWindow = contextWindow?.toString().orEmpty(),
        maxTokens = maxTokens?.toString().orEmpty(),
        supportsImages = supportsImages == true,
        reasoning = isReasoning,
        thinkingLevels = if (isReasoning) DEFAULT_DISCOVERED_THINKING_LEVELS else emptySet(),
        cost = cost,
    )
}

private fun ModelDraft.toModel(): CustomProviderModel = CustomProviderModel(
    id = id.trim(),
    name = name.trim().ifBlank { id.trim() },
    contextWindow = contextWindow.trim().toLongOrNull()?.takeIf { it > 0 },
    maxTokens = maxTokens.trim().toLongOrNull()?.takeIf { it > 0 },
    supportsImages = supportsImages,
    reasoning = reasoning,
    thinkingLevels = if (reasoning) thinkingLevels else emptySet(),
    api = api?.trim()?.takeIf { it.isNotEmpty() },
    baseUrl = baseUrl?.trim()?.takeIf { it.isNotEmpty() },
    cost = cost?.takeIf { !it.isZero() },
    headers = headers,
    compat = compat?.takeIf { it.isNotEmpty() },
)

private fun formatContextWindow(value: Long?): String? = when {
    value == null || value <= 0 -> null
    value >= 1_000_000 -> "${value / 1_000_000}M"
    value >= 1000 -> "${value / 1000}K"
    else -> value.toString()
}

@Composable
fun CustomProviderEditorScreen(
    entry: CustomProviderEntry?,
    onBack: () -> Unit,
    onSave: (CustomProviderEntry) -> Unit,
    onAutoSave: ((CustomProviderEntry) -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onDiscoverModels: (suspend (String, String, String, Map<String, String>, Boolean) -> Result<List<DiscoveredModel>>)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = soraColors()
    val isEditing = entry != null && onAutoSave != null
    var name by remember(entry?.id) { mutableStateOf(entry?.name.orEmpty()) }
    var protocolApi by remember(entry?.id) {
        mutableStateOf(entry?.api?.ifBlank { CustomProviderProtocol.OpenAiCompletions.value } ?: CustomProviderProtocol.OpenAiCompletions.value)
    }
    var baseUrl by remember(entry?.id) { mutableStateOf(entry?.baseUrl.orEmpty()) }
    var apiKey by remember(entry?.id) { mutableStateOf(entry?.apiKey.orEmpty()) }
    var committedApiKey by remember(entry?.id) { mutableStateOf(entry?.apiKey.orEmpty()) }
    var authHeader by remember(entry?.id) { mutableStateOf(entry?.authHeader ?: false) }
    val headerDrafts = remember(entry?.id) {
        mutableStateListOf<HeaderEntryDraft>().apply {
            addAll(entry?.headers.orEmpty().toHeaderDrafts())
        }
    }
    var compatJson by remember(entry?.id) { mutableStateOf(formatCompatJsonObject(entry?.compat)) }
    var advancedExpanded by remember(entry?.id) { mutableStateOf(false) }

    val models = remember(entry?.id) {
        mutableStateListOf<ModelDraft>().apply {
            entry?.models?.forEach { model -> add(model.toDraft()) }
        }
    }
    var protocolExpanded by remember { mutableStateOf(false) }
    var modelEditor by remember(entry?.id) { mutableStateOf<ModelEditorRequest?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var discovering by remember { mutableStateOf(false) }
    var discoverError by remember { mutableStateOf<Int?>(null) }
    var discoveredModels by remember { mutableStateOf<List<DiscoveredModel>?>(null) }
    var discoverQuery by remember { mutableStateOf("") }
    var discoverSelected by remember { mutableStateOf<Set<String>>(emptySet()) }
    val scope = rememberCoroutineScope()

    val trimmedName = name.trim()
    val trimmedBaseUrl = baseUrl.trim()
    val trimmedApiKey = apiKey.trim()
    val effectiveApiKey = if (isEditing) committedApiKey.trim() else trimmedApiKey
    val headersMap = headerDrafts.toList().toHeadersMap()
    val (compatObject, compatError) = parseCompatJsonObject(compatJson)

    val error = when {
        trimmedName.isEmpty() -> R.string.settings_custom_provider_error_name
        trimmedBaseUrl.isEmpty() -> R.string.settings_custom_provider_error_base_url
        !trimmedBaseUrl.startsWith("http://") && !trimmedBaseUrl.startsWith("https://") ->
            R.string.settings_custom_provider_error_base_url_scheme
        compatError -> R.string.settings_custom_provider_error_compat_json
        models.isEmpty() -> R.string.settings_custom_provider_error_models
        models.any { it.id.trim().isEmpty() } -> R.string.settings_custom_provider_error_model_id
        models.map { it.id.trim() }.filter { it.isNotEmpty() }.let { ids -> ids.size != ids.toSet().size } ->
            R.string.settings_custom_provider_error_duplicate_model_id
        else -> null
    }

    val modelSnapshot = models.map { it.toModel() }
    val validEntry = remember(
        entry?.id,
        trimmedName,
        protocolApi,
        trimmedBaseUrl,
        effectiveApiKey,
        modelSnapshot,
        headersMap,
        authHeader,
        compatObject,
        error,
    ) {
        if (error == null) {
            CustomProviderEntry(
                id = entry?.id ?: CustomProviderStore.newId(),
                name = trimmedName,
                api = protocolApi,
                baseUrl = trimmedBaseUrl,
                apiKey = effectiveApiKey,
                models = modelSnapshot,
                headers = headersMap,
                authHeader = authHeader,
                compat = compatObject,
            )
        } else {
            null
        }
    }

    var lastSavedEntry by remember(entry?.id) { mutableStateOf(entry) }
    var savedHint by remember(entry?.id) { mutableStateOf(false) }

    LaunchedEffect(validEntry, isEditing) {
        if (!isEditing || validEntry == null || validEntry == lastSavedEntry) return@LaunchedEffect
        val structureChanged = validEntry.api != lastSavedEntry?.api ||
            validEntry.models != lastSavedEntry?.models ||
            validEntry.apiKey != lastSavedEntry?.apiKey ||
            validEntry.authHeader != lastSavedEntry?.authHeader ||
            validEntry.headers != lastSavedEntry?.headers ||
            validEntry.compat != lastSavedEntry?.compat
        if (!structureChanged) delay(350)
        onAutoSave?.invoke(validEntry)
        lastSavedEntry = validEntry
        savedHint = true
    }

    val flushAndBack: () -> Unit = {
        if (isEditing && validEntry != null) {
            val pendingKey = trimmedApiKey.takeIf { it.isNotEmpty() && it != committedApiKey.trim() }
            if (pendingKey != null) {
                committedApiKey = pendingKey
                val withKey = validEntry.copy(apiKey = pendingKey)
                onAutoSave?.invoke(withKey)
                lastSavedEntry = withKey
            } else if (validEntry != lastSavedEntry) {
                onAutoSave?.invoke(validEntry)
                lastSavedEntry = validEntry
            }
        }
        onBack()
    }

    BackHandler(enabled = modelEditor == null, onBack = flushAndBack)

    fun save() {
        val built = validEntry ?: return
        onSave(built)
    }

    val editor = modelEditor
    if (editor != null) {
        val otherModelIds = models.mapIndexedNotNull { idx, item ->
            if (idx != editor.index) item.id.trim().takeIf { it.isNotEmpty() } else null
        }.toSet()
        CustomProviderModelScreen(
            model = editor.model,
            existingModelIds = otherModelIds,
            onBack = { modelEditor = null },
            onAutoUpdate = if (editor.model != null) {
                { updated ->
                    if (editor.index < models.size) {
                        models[editor.index] = updated.toDraft()
                    }
                }
            } else {
                null
            },
            onSave = { model ->
                if (editor.index < models.size) {
                    models[editor.index] = model.toDraft()
                } else {
                    models.add(model.toDraft())
                }
                modelEditor = null
            },
            onDelete = if (editor.index < models.size) {
                {
                    models.removeAt(editor.index)
                    modelEditor = null
                }
            } else {
                null
            },
        )
        return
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
            Text(
                text = stringResource(
                    if (entry == null) {
                        R.string.settings_custom_provider_new
                    } else {
                        R.string.settings_custom_provider_edit
                    },
                ),
                style = DdType.pageTitle,
                color = colors.ink,
            )
            Spacer(Modifier.height(DdSpacing.Lg))
            FormField(
                label = stringResource(R.string.settings_custom_provider_name),
                value = name,
                onValueChange = { name = it },
                placeholder = stringResource(R.string.settings_custom_provider_name_hint),
            )
            Text(
                text = stringResource(R.string.settings_custom_provider_protocol),
                style = DdType.bodySmall,
                color = colors.inkTertiary,
            )
            Spacer(Modifier.height(6.dp))
            DdGroupCard {
                ProtocolRow(
                    selectedApi = protocolApi,
                    expanded = protocolExpanded,
                    onExpandedChange = { protocolExpanded = it },
                    onSelect = { selected ->
                        protocolApi = selected
                        protocolExpanded = false
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
            FormField(
                label = stringResource(R.string.settings_custom_provider_base_url),
                value = baseUrl,
                onValueChange = { baseUrl = it },
                placeholder = stringResource(R.string.settings_custom_provider_base_url_hint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            if (trimmedBaseUrl.startsWith("http://", ignoreCase = true)) {
                Text(
                    text = stringResource(R.string.settings_custom_provider_base_url_cleartext),
                    style = DdType.bodySmall,
                    color = colors.inkTertiary,
                )
                Spacer(Modifier.height(12.dp))
            }
            FormField(
                label = stringResource(R.string.settings_custom_provider_api_key),
                value = apiKey,
                onValueChange = { apiKey = it },
                placeholder = stringResource(R.string.settings_custom_provider_api_key_optional_hint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                visualTransformation = PasswordVisualTransformation(),
            )
            if (isEditing && trimmedApiKey != committedApiKey.trim()) {
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.weight(1f))
                    DdTextAction(
                        text = stringResource(
                            if (trimmedApiKey.isEmpty()) {
                                R.string.settings_custom_provider_clear_key
                            } else {
                                R.string.settings_custom_provider_save_key
                            },
                        ),
                        onClick = { committedApiKey = trimmedApiKey },
                        color = if (trimmedApiKey.isEmpty()) colors.danger else colors.accent,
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
                    DdListRow(
                        title = stringResource(R.string.settings_custom_provider_auth_header),
                        onClick = { authHeader = !authHeader },
                        trailing = {
                            DdSwitch(checked = authHeader, onCheckedChange = { authHeader = it })
                        },
                    )
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                    HeadersEditorRows(
                        rows = headerDrafts,
                        onAdd = {
                            headerDrafts.add(
                                HeaderEntryDraft(id = "hdr-${System.nanoTime()}"),
                            )
                        },
                        onUpdate = { idx, next ->
                            if (idx in headerDrafts.indices) headerDrafts[idx] = next
                        },
                        onRemove = { idx ->
                            if (idx in headerDrafts.indices) headerDrafts.removeAt(idx)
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

            Spacer(Modifier.height(DdSpacing.Md))
            DdSectionLabel(
                stringResource(R.string.settings_custom_provider_models),
                Modifier.padding(start = DdSpacing.Xs),
            )
            Spacer(Modifier.height(10.dp))
            DdGroupCard {
                models.forEachIndexed { index, model ->
                    DdListRow(
                        title = model.name.trim().ifBlank {
                            model.id.trim().ifBlank { stringResource(R.string.settings_custom_provider_model_untitled) }
                        },
                        subtitle = modelCapabilitySummary(model),
                        onClick = { modelEditor = ModelEditorRequest(index, model.toModel()) },
                        showChevron = true,
                    )
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                }
                DdListRow(
                    title = stringResource(R.string.settings_custom_provider_model_add),
                    icon = DdIcons.Plus,
                    onClick = { modelEditor = ModelEditorRequest(models.size, null) },
                )
                if (onDiscoverModels != null) {
                    DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                    DdListRow(
                        title = stringResource(
                            if (discovering) {
                                R.string.settings_custom_provider_discovering
                            } else {
                                R.string.settings_custom_provider_discover
                            },
                        ),
                        icon = DdIcons.Search,
                        enabled = !discovering,
                        onClick = {
                            discoverError = null
                            if (trimmedBaseUrl.isEmpty()) {
                                discoverError = R.string.settings_custom_provider_discover_missing_url
                            } else {
                                discovering = true
                                scope.launch {
                                    val keyForDiscover = trimmedApiKey.ifEmpty { effectiveApiKey }
                                    val result = onDiscoverModels(
                                        trimmedBaseUrl,
                                        keyForDiscover,
                                        protocolApi,
                                        headersMap,
                                        authHeader,
                                    )
                                    discovering = false
                                    result.fold(
                                        onSuccess = { discovered ->
                                            if (discovered.isEmpty()) {
                                                discoverError = R.string.settings_custom_provider_discover_empty
                                            } else {
                                                discoveredModels = discovered
                                                discoverQuery = ""
                                                discoverSelected = emptySet()
                                            }
                                        },
                                        onFailure = {
                                            discoverError = R.string.settings_custom_provider_discover_failed
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            }
            if (discoverError != null) {
                Spacer(Modifier.height(DdSpacing.Md))
                Text(
                    text = stringResource(discoverError!!),
                    style = DdType.bodySmall,
                    color = colors.danger,
                )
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
                    text = stringResource(R.string.settings_custom_provider_create),
                    onClick = ::save,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = error == null,
                )
            }
            if (onDelete != null) {
                Spacer(Modifier.height(DdSpacing.Lg))
                DdGroupCard {
                    DdListRow(
                        title = stringResource(R.string.settings_custom_provider_delete),
                        icon = DdIcons.Trash,
                        onClick = { confirmDelete = true },
                    )
                }
            }
            Spacer(Modifier.height(DdSpacing.Huge))
        }
    }

    val pickerList = discoveredModels
    if (pickerList != null) {
        val q = discoverQuery.trim()
        val filtered = pickerList.filter { item ->
            q.isEmpty() ||
                item.id.contains(q, ignoreCase = true) ||
                item.name.orEmpty().contains(q, ignoreCase = true)
        }
        val existingIds = models.map { it.id.trim() }.toSet()
        val addedLabel = stringResource(R.string.settings_custom_provider_discover_added)
        DdDialog(
            onDismissRequest = { discoveredModels = null },
            title = stringResource(R.string.settings_custom_provider_discover_title),
            content = {
                DdSearchField(
                    query = discoverQuery,
                    onQueryChange = { discoverQuery = it },
                    placeholder = stringResource(R.string.settings_custom_provider_discover_search),
                    clearContentDescription = stringResource(R.string.settings_custom_provider_discover_clear),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DdTextAction(
                        text = stringResource(R.string.settings_custom_provider_discover_select_all),
                        onClick = { discoverSelected = filtered.map { it.id }.toSet() },
                        color = colors.accent,
                    )
                    DdTextAction(
                        text = stringResource(R.string.settings_custom_provider_discover_clear),
                        onClick = { discoverSelected = emptySet() },
                        color = colors.inkSecondary,
                    )
                }
                Spacer(Modifier.height(6.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                ) {
                    items(filtered, key = { it.id }) { item ->
                        val checked = item.id in discoverSelected
                        val alreadyAdded = item.id in existingIds
                        val subtitleParts = buildList {
                            if (!item.name.isNullOrBlank() && item.name != item.id) add(item.id)
                            formatContextWindow(item.contextWindow)?.let(this::add)
                            if (alreadyAdded) add(addedLabel)
                        }
                        DdListRow(
                            title = item.name?.takeIf { it.isNotBlank() } ?: item.id,
                            subtitle = subtitleParts.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                            onClick = {
                                discoverSelected = if (checked) {
                                    discoverSelected - item.id
                                } else {
                                    discoverSelected + item.id
                                }
                            },
                            trailing = if (checked) {
                                { DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 18.dp) }
                            } else {
                                null
                            },
                        )
                        DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
                    }
                }
            },
            actions = {
                DdTextAction(
                    text = stringResource(R.string.settings_custom_provider_cancel),
                    onClick = { discoveredModels = null },
                    color = colors.inkSecondary,
                )
                DdTextAction(
                    text = stringResource(R.string.settings_custom_provider_discover_import, discoverSelected.size),
                    onClick = {
                        val chosen = pickerList.filter { it.id in discoverSelected }
                        if (chosen.isNotEmpty()) {
                            val merged = mergeDiscoveredModels(
                                existing = models.toList(),
                                discovered = chosen,
                                idOf = { model -> model.id },
                                create = { model -> model.toDraft() },
                            )
                            models.clear()
                            models.addAll(merged)
                        }
                        discoveredModels = null
                    },
                    enabled = discoverSelected.isNotEmpty(),
                    color = colors.accent,
                )
            },
        )
    }

    if (confirmDelete && onDelete != null) {
        DdDialog(
            onDismissRequest = { confirmDelete = false },
            title = stringResource(R.string.settings_custom_provider_delete),
            content = {
                Text(
                    text = stringResource(R.string.settings_custom_provider_delete_confirm, entry?.name.orEmpty()),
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
internal fun HeadersEditorRows(
    rows: List<HeaderEntryDraft>,
    onAdd: () -> Unit,
    onUpdate: (Int, HeaderEntryDraft) -> Unit,
    onRemove: (Int) -> Unit,
) {
    val colors = soraColors()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LocalDdRowHorizontalPadding.current, vertical = DdSpacing.Md),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_custom_provider_headers),
                style = DdType.bodySmall,
                color = colors.inkTertiary,
                modifier = Modifier.weight(1f),
            )
            DdTextAction(
                text = stringResource(R.string.settings_custom_provider_header_add),
                onClick = onAdd,
                color = colors.accent,
            )
        }
        rows.forEachIndexed { index, row ->
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DdTextField(
                    value = row.key,
                    onValueChange = { onUpdate(index, row.copy(key = it)) },
                    placeholder = stringResource(R.string.settings_custom_provider_header_name_hint),
                    modifier = Modifier.weight(1f),
                )
                DdTextField(
                    value = row.value,
                    onValueChange = { onUpdate(index, row.copy(value = it)) },
                    placeholder = stringResource(R.string.settings_custom_provider_header_value_hint),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(2.dp))
                DdIconButton(
                    icon = DdIcons.Trash,
                    onClick = { onRemove(index) },
                    contentDescription = stringResource(R.string.settings_custom_provider_delete_action),
                    tint = colors.inkTertiary,
                    iconSize = 18.dp,
                )
            }
        }
    }
}

@Composable
private fun modelCapabilitySummary(model: ModelDraft): String? {
    val parts = mutableListOf<String>()
    formatContextWindow(model.contextWindow.trim().toLongOrNull())?.let(parts::add)
    if (model.supportsImages) parts.add(stringResource(R.string.settings_custom_provider_capability_image))
    if (model.reasoning) {
        parts.add(
            if (model.thinkingLevels.isEmpty()) {
                stringResource(R.string.settings_custom_provider_capability_thinking)
            } else {
                stringResource(
                    R.string.settings_custom_provider_capability_thinking_levels,
                    thinkingLevelsSummary(model.thinkingLevels),
                )
            },
        )
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
private fun thinkingLevelsSummary(levels: Set<ThinkingLevel>): String = buildString {
    ThinkingLevel.entries.forEach { level ->
        if (level in levels) {
            if (isNotEmpty()) append('/')
            append(thinkingLevelLabel(level))
        }
    }
}

@Composable
internal fun ProtocolRow(
    selectedApi: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
    allowInherit: Boolean = false,
) {
    val colors = soraColors()
    val displayLabel = if (allowInherit && selectedApi.isBlank()) {
        stringResource(R.string.settings_custom_provider_model_inherit)
    } else {
        protocolApiLabel(selectedApi)
    }
    DdDropdown(
        expanded = expanded,
        onDismissRequest = { onExpandedChange(false) },
        anchor = {
            DdListRow(
                title = displayLabel,
                onClick = { onExpandedChange(true) },
                trailing = {
                    DdIcon(icon = DdIcons.ChevronDown, tint = colors.inkTertiary, size = 16.dp)
                },
            )
        },
    ) {
        if (allowInherit) {
            DdMenuItem(
                text = stringResource(R.string.settings_custom_provider_model_inherit),
                onClick = { onSelect("") },
                selected = selectedApi.isBlank(),
                trailing = if (selectedApi.isBlank()) {
                    { DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 18.dp) }
                } else {
                    null
                },
            )
        }
        CustomProviderProtocol.entries.forEach { option ->
            val selected = option.value == selectedApi
            DdMenuItem(
                text = protocolLabel(option),
                onClick = { onSelect(option.value) },
                selected = selected,
                trailing = if (selected) {
                    {
                        DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 18.dp)
                    }
                } else {
                    null
                },
            )
        }
        if (selectedApi.isNotBlank() && CustomProviderProtocol.fromValue(selectedApi) == null) {
            DdMenuItem(
                text = selectedApi,
                onClick = { onSelect(selectedApi) },
                selected = true,
                trailing = {
                    DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 18.dp)
                },
            )
        }
    }
}

@Composable
internal fun protocolApiLabel(api: String): String {
    val protocol = CustomProviderProtocol.fromValue(api)
    return if (protocol != null) protocolLabel(protocol) else api
}

@Composable
private fun protocolLabel(protocol: CustomProviderProtocol): String = stringResource(
    when (protocol) {
        CustomProviderProtocol.OpenAiCompletions -> R.string.settings_custom_provider_protocol_openai_completions
        CustomProviderProtocol.OpenAiResponses -> R.string.settings_custom_provider_protocol_openai_responses
        CustomProviderProtocol.AnthropicMessages -> R.string.settings_custom_provider_protocol_anthropic
        CustomProviderProtocol.GoogleGenerativeAi -> R.string.settings_custom_provider_protocol_google
        CustomProviderProtocol.MistralConversations -> R.string.settings_custom_provider_protocol_mistral
    },
)

@Composable
internal fun FormField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    Text(
        text = label,
        style = DdType.bodySmall,
        color = soraColors().inkTertiary,
    )
    Spacer(Modifier.height(6.dp))
    DdTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = placeholder,
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
    )
    Spacer(Modifier.height(12.dp))
}
