package io.github.sadami3066.sora.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.data.ApkMirrors
import io.github.sadami3066.sora.data.DevBundle
import io.github.sadami3066.sora.data.DevBundleCustomization
import io.github.sadami3066.sora.data.DevPackageCatalog
import io.github.sadami3066.sora.data.DevPackagesState
import io.github.sadami3066.sora.data.label
import io.github.sadami3066.sora.design.DdGroupCard
import io.github.sadami3066.sora.design.DdIcon
import io.github.sadami3066.sora.design.DdIconButton
import io.github.sadami3066.sora.design.DdIcons
import io.github.sadami3066.sora.design.DdListRow
import io.github.sadami3066.sora.design.DdPrimaryButton
import io.github.sadami3066.sora.design.DdRowDivider
import io.github.sadami3066.sora.design.DdSectionLabel
import io.github.sadami3066.sora.design.DdShapes
import io.github.sadami3066.sora.design.DdSpacing
import io.github.sadami3066.sora.design.DdSpinner
import io.github.sadami3066.sora.design.DdTextAction
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.runtime.host.HostAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private enum class DevSheetMode { DETAIL, MIRRORS }

@Composable
internal fun DevPackagesSection(
    state: DevPackagesState,
    access: HostAccess,
    environmentReady: Boolean,
    onInstallBundle: (DevBundle) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = soraColors()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { DevBundleCustomizationStore(context) }
    var customization by remember { mutableStateOf(store.load()) }
    var openedBundle by remember { mutableStateOf<DevBundle?>(null) }
    var sheetMode by remember { mutableStateOf(DevSheetMode.DETAIL) }
    val operation = state.operation

    fun persist(next: DevBundleCustomization) {
        customization = next
        scope.launch(Dispatchers.IO) { store.save(next) }
    }

    fun selectMirror(mirrorId: String) {
        persist(customization.copy(mirrorId = mirrorId))
    }

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            DdSectionLabel(
                text = stringResource(
                    R.string.dev_bundles_title_access,
                    stringResource(accessLevelLabel(access)),
                ),
                modifier = Modifier.weight(1f).padding(start = DdSpacing.Xs),
            )
            DdTextAction(
                text = stringResource(R.string.dev_refresh),
                onClick = onRefresh,
                enabled = environmentReady && !state.busy && !state.checking,
            )
        }
        Spacer(Modifier.height(10.dp))
        DdGroupCard {
            if (!environmentReady) {
                Text(
                    text = stringResource(R.string.dev_linux_required),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = DdSpacing.RowHorizontal, vertical = DdSpacing.Lg),
                    style = DdType.bodySmall,
                    color = colors.inkTertiary,
                )
                DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
            }
            DevPackageCatalog.bundles.forEachIndexed { index, bundle ->
                val composed = composeBundle(bundle, customization)
                val title = stringResource(bundle.titleRes)
                val installing = operation?.label == title
                val installedCount = state.installedItemCount(composed)
                val totalCount = state.totalItemCount(composed)
                val installed = state.isBundleInstalled(composed)
                DdListRow(
                    title = title,
                    subtitle = bundle.bodyRes?.let { stringResource(it) },
                    subtitleMaxLines = 2,
                    onClick = {
                        sheetMode = DevSheetMode.DETAIL
                        openedBundle = bundle
                    },
                    showChevron = true,
                    modifier = Modifier.testTag("dev_bundle_${bundle.id}"),
                    trailing = {
                        when {
                            installing -> {
                                Column(
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(DdSpacing.Xs),
                                ) {
                                    DdSpinner(size = 16.dp, strokeWidth = 2.dp)
                                    operation?.stage?.let {
                                        Text(
                                            text = it,
                                            modifier = Modifier.widthIn(max = 120.dp),
                                            style = DdType.bodySmall,
                                            color = colors.inkTertiary,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }

                            else -> Text(
                                text = "$installedCount/$totalCount",
                                style = DdType.bodySmall,
                                color = if (installed) colors.inkSecondary else colors.inkTertiary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    },
                )
                if (index != DevPackageCatalog.bundles.lastIndex) DdRowDivider(leadingInset = DdSpacing.RowHorizontal)
            }
        }
        if (state.error != null) {
            Spacer(Modifier.height(DdSpacing.Md))
            Text(
                text = stringResource(R.string.dev_error, state.error),
                modifier = Modifier.padding(horizontal = DdSpacing.Xs),
                style = DdType.bodySmall,
                color = colors.danger,
            )
        }
    }

    val bundle = openedBundle ?: return
    val composed = composeBundle(bundle, customization)
    val title = stringResource(bundle.titleRes)
    val installing = operation?.label == title
    val handleBack: () -> Unit = {
        if (sheetMode != DevSheetMode.DETAIL) {
            sheetMode = DevSheetMode.DETAIL
        } else {
            openedBundle = null
        }
    }
    io.github.sadami3066.sora.ui.common.DdSubPageHost(
        title = title,
        onDismiss = handleBack,
        backContentDescription = stringResource(R.string.settings_back),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DdSpacing.ScreenHorizontal),
        ) {
            when (sheetMode) {
                DevSheetMode.DETAIL -> BundleForm(
                    bundle = bundle,
                    composed = composed,
                    mirrorId = customization.effectiveMirrorId(),
                    installedCount = state.installedItemCount(composed),
                    totalCount = state.totalItemCount(composed),
                    installedDownloads = state.installedDownloads,
                    installing = installing,
                    busy = state.busy,
                    environmentReady = environmentReady,
                    stage = operation?.takeIf { installing }?.stage,
                    onOpenMirrors = {
                        sheetMode = DevSheetMode.MIRRORS
                    },
                    onInstall = {
                        openedBundle = null
                        onInstallBundle(composed)
                    },
                )

                DevSheetMode.MIRRORS -> MirrorPicker(
                    selectedMirrorId = customization.effectiveMirrorId(),
                    environmentReady = environmentReady,
                    busy = state.busy,
                    onSelect = { selectMirror(it) },
                    onApply = {
                        val mirrorId = customization.effectiveMirrorId()
                        openedBundle = null
                        onInstallBundle(DevPackageCatalog.mirrorApplyBundle(mirrorId))
                    },
                )
            }
            Spacer(Modifier.height(DdSpacing.Md))
        }
    }
}

private fun composeBundle(bundle: DevBundle, customization: DevBundleCustomization): DevBundle =
    DevPackageCatalog.composeBundle(
        bundle = bundle,
        extraPackageIds = customization.extrasFor(bundle.id),
        overlayBundleIds = customization.overlaysFor(bundle.id),
        mirrorId = customization.effectiveMirrorId(),
    )

@Composable
private fun BundleForm(
    bundle: DevBundle,
    composed: DevBundle,
    mirrorId: String,
    installedCount: Int,
    totalCount: Int,
    installedDownloads: Set<String>,
    installing: Boolean,
    busy: Boolean,
    environmentReady: Boolean,
    stage: String?,
    onOpenMirrors: () -> Unit,
    onInstall: () -> Unit,
) {
    val colors = soraColors()
    val context = LocalContext.current
    val installed = totalCount > 0 && installedCount == totalCount
    Text(
        text = stringResource(bundle.titleRes),
        style = DdType.heading,
        color = colors.ink,
    )
    bundle.bodyRes?.let {
        Text(
            text = stringResource(it),
            modifier = Modifier.padding(top = DdSpacing.Xs),
            style = DdType.bodySmall,
            color = colors.inkSecondary,
        )
    }
    Spacer(Modifier.height(DdSpacing.Xl))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.dev_bundle_form_packages),
            modifier = Modifier.weight(1f),
            style = DdType.label,
            color = colors.ink,
        )
        Text(
            text = stringResource(R.string.dev_bundle_form_package_count, composed.packageIds.size),
            style = DdType.bodySmall,
            color = colors.inkTertiary,
        )
    }
    Spacer(Modifier.height(DdSpacing.Sm))
    Text(
        text = composed.packageIds
            .mapNotNull { DevPackageCatalog.packageById(it)?.label(context) }
            .joinToString(" · "),
        modifier = Modifier
            .fillMaxWidth()
            .clip(DdShapes.Segmented)
            .background(colors.wash)
            .padding(14.dp),
        style = DdType.bodySmall,
        color = colors.inkSecondary,
    )
    DdListRow(
        icon = DdIcons.Download,
        title = stringResource(R.string.dev_mirror_sheet_title),
        subtitle = apkMirrorSubtitle(mirrorId),
        subtitleMaxLines = 1,
        onClick = onOpenMirrors,
        showChevron = true,
        modifier = Modifier.fillMaxWidth(),
    )
    if (composed.downloads.isNotEmpty()) {
        Text(
            text = stringResource(R.string.dev_bundle_form_downloads),
            modifier = Modifier.padding(top = DdSpacing.Xl),
            style = DdType.label,
            color = colors.ink,
        )
        Text(
            text = stringResource(R.string.dev_bundle_form_downloads_body),
            modifier = Modifier.padding(top = DdSpacing.Xxs, bottom = 6.dp),
            style = DdType.bodySmall,
            color = colors.inkTertiary,
        )
        composed.downloads.forEach { download ->
            val downloadReady = download.id in installedDownloads
            DdListRow(
                title = stringResource(download.titleRes),
                value = if (downloadReady) stringResource(R.string.dev_bundle_form_installed) else download.sizeLabel,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    Spacer(Modifier.height(DdSpacing.Xl))
    if (installing && stage != null) {
        Text(
            text = stage,
            modifier = Modifier.padding(bottom = DdSpacing.Sm),
            style = DdType.bodySmall,
            color = colors.inkTertiary,
        )
    }
    when {
        !environmentReady -> Text(
            text = stringResource(R.string.dev_linux_required),
            style = DdType.bodySmall,
            color = colors.inkTertiary,
        )

        installed -> DdPrimaryButton(
            text = stringResource(R.string.dev_bundle_form_installed),
            onClick = {},
            modifier = Modifier.fillMaxWidth(),
            enabled = false,
        )

        else -> DdPrimaryButton(
            text = stringResource(
                if (installedCount > 0) R.string.dev_continue else R.string.dev_bundle_form_install,
            ),
            onClick = onInstall,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
        )
    }
}

@Composable
private fun apkMirrorSubtitle(mirrorId: String): String {
    val mirror = ApkMirrors.byId(mirrorId) ?: return stringResource(R.string.dev_mirror_auto_name)
    return stringResource(mirror.nameRes)
}

@Composable
private fun MirrorPicker(
    selectedMirrorId: String,
    environmentReady: Boolean,
    busy: Boolean,
    onSelect: (String) -> Unit,
    onApply: () -> Unit,
) {
    val colors = soraColors()
    Text(
        text = stringResource(R.string.dev_mirror_sheet_title),
        modifier = Modifier.padding(bottom = DdSpacing.Md),
        style = DdType.heading,
        color = colors.ink,
    )
    DdListRow(
        title = stringResource(R.string.dev_mirror_auto_name),
        onClick = { onSelect(ApkMirrors.AUTO_ID) },
        modifier = Modifier.fillMaxWidth(),
        trailing = {
            if (selectedMirrorId == ApkMirrors.AUTO_ID) {
                DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 18.dp)
            }
        },
    )
    for (mirror in ApkMirrors.all) {
        DdRowDivider()
        val selected = mirror.id == selectedMirrorId
        DdListRow(
            title = stringResource(mirror.nameRes),
            subtitle = mirror.baseUrl,
            subtitleMaxLines = 1,
            onClick = { onSelect(mirror.id) },
            modifier = Modifier.fillMaxWidth(),
            trailing = {
                if (selected) {
                    DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 18.dp)
                }
            },
        )
    }
    Spacer(Modifier.height(DdSpacing.Lg))
    if (!environmentReady) {
        Text(
            text = stringResource(R.string.dev_linux_required),
            style = DdType.bodySmall,
            color = colors.inkTertiary,
        )
    } else {
        DdPrimaryButton(
            text = stringResource(R.string.dev_mirror_apply),
            onClick = onApply,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
        )
    }
}
