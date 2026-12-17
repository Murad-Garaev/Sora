package io.github.sadami3066.sora.ui.settings

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.data.AppLanguage
import io.github.sadami3066.sora.data.LanguagePreferences
import io.github.sadami3066.sora.data.crash.CrashLogStore
import io.github.sadami3066.sora.design.DdDropdown
import io.github.sadami3066.sora.design.DdGroupCard
import io.github.sadami3066.sora.design.DdHairline
import io.github.sadami3066.sora.design.DdRowDivider
import io.github.sadami3066.sora.design.DdIcon
import io.github.sadami3066.sora.design.DdIconButton
import io.github.sadami3066.sora.design.DdIcons
import io.github.sadami3066.sora.design.DdListRow
import io.github.sadami3066.sora.design.DdMenuItem
import io.github.sadami3066.sora.design.DdPageScaffold
import io.github.sadami3066.sora.design.DdPressable
import io.github.sadami3066.sora.design.DdSegmentedControl
import io.github.sadami3066.sora.design.DdSpacing
import io.github.sadami3066.sora.design.DdSpinner
import io.github.sadami3066.sora.design.DdTextAction
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.soraColors
import io.github.sadami3066.sora.ui.common.AvatarBadge
import io.github.sadami3066.sora.ui.common.DdSubPageHost
import io.github.sadami3066.sora.ui.common.rememberRelativeTime
import io.github.sadami3066.sora.ui.common.shareChooser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TABLER_ICONS_URL = "https://github.com/tabler/tabler-icons"
private const val PROVIDER_LOGOS_URL = "https://github.com/lobehub/lobe-icons"
private const val MANROPE_URL = "https://fonts.google.com/specimen/Manrope"
private const val LORA_URL = "https://github.com/cyrealtype/Lora-Cyrillic"
private const val OPEN_RUNDE_URL = "https://github.com/lauridskern/open-runde"
private const val FREDOKA_URL = "https://fonts.google.com/specimen/Fredoka"

@Composable
fun SettingsScreen(
    nickname: String,
    avatar: ImageBitmap? = null,
    providerName: String?,
    modelName: String?,
    configured: Boolean,
    themeLabel: String,
    versionName: String,
    fontLabel: String,
    onBack: () -> Unit,
    onOpenTheme: () -> Unit,
    onOpenChatSettings: () -> Unit,
    onOpenScan: () -> Unit = {},
    onOpenProviders: () -> Unit,
    onOpenAccess: () -> Unit = {},
    accessLabel: String? = null,
    onOpenAgentSettings: () -> Unit = {},
    onOpenSuperSettings: () -> Unit = {},
    onOpenMemorySettings: () -> Unit = {},
    onOpenAndroidSettings: () -> Unit = {},
    onOpenPersonalization: () -> Unit,
    onOpenFonts: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onLanguageChange: () -> Unit = {},
    updateVersion: String? = null,
    onOpenUpdate: () -> Unit = {},
    crashLogs: CrashLogStore? = null,
    modifier: Modifier = Modifier,
) {
    val colors = soraColors()
    val context = LocalContext.current
    val languagePreferences = remember(context) { LanguagePreferences(context) }
    var showLicenses by remember { mutableStateOf(false) }
    var showCrashLog by remember { mutableStateOf(false) }
    var crashRevision by remember { mutableStateOf(0) }
    val crashEntry = remember(crashLogs, crashRevision) { crashLogs?.latest() }
    var language by remember { mutableStateOf(languagePreferences.read()) }
    val activeModel = if (configured) {
        listOfNotNull(
            providerName?.takeIf { it.isNotBlank() },
            modelName?.takeIf { it.isNotBlank() },
        ).joinToString(" · ").ifBlank { stringResource(R.string.settings_account_no_model) }
    } else {
        stringResource(R.string.settings_account_no_model)
    }
    val providerLabel = if (configured) {
        providerName?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.settings_status_unconfigured)
    } else {
        stringResource(R.string.settings_status_unconfigured)
    }

    DdPageScaffold(
        topBar = {
            DdIconButton(
                icon = DdIcons.ArrowLeft,
                onClick = onBack,
                contentDescription = stringResource(R.string.settings_back),
                tint = colors.ink,
                iconSize = 21.dp,
            )
        },
        modifier = modifier,
    ) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_title),
                style = DdType.pageTitle,
                color = colors.ink,
            )
            Spacer(Modifier.height(16.dp))
            AccountCard(
                userName = nickname,
                avatar = avatar,
                activeModel = activeModel,
                configured = configured,
                onClick = onOpenPersonalization,
            )

            SettingsSectionLabel(stringResource(R.string.settings_group_ai))
            DdGroupCard {
                DdListRow(
                    icon = DdIcons.Cloud,
                    title = stringResource(R.string.settings_provider),
                    value = providerLabel,
                    onClick = onOpenProviders,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_provider"),
                )
                DdRowDivider(leadingInset = SettingsDividerInset)
                DdListRow(
                    icon = DdIcons.Sparkles,
                    title = stringResource(R.string.settings_agent),
                    onClick = onOpenAgentSettings,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_agent"),
                )
                DdRowDivider(leadingInset = SettingsDividerInset)
                DdListRow(
                    icon = DdIcons.ChatPreferences,
                    title = stringResource(R.string.settings_chat),
                    onClick = onOpenChatSettings,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_chat"),
                )
                DdRowDivider(leadingInset = SettingsDividerInset)
                DdListRow(
                    icon = DdIcon(R.drawable.ic_sora_constellation),
                    title = stringResource(R.string.settings_super),
                    onClick = onOpenSuperSettings,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_super"),
                )
                DdRowDivider(leadingInset = SettingsDividerInset)
                DdListRow(
                    icon = DdIcons.Brain,
                    title = stringResource(R.string.memory_settings_title),
                    onClick = onOpenMemorySettings,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_memory"),
                )
            }

            SettingsSectionLabel(stringResource(R.string.settings_group_system))
            DdGroupCard {
                DdListRow(
                    icon = DdIcons.Shield,
                    title = stringResource(R.string.settings_access),
                    value = accessLabel,
                    onClick = onOpenAccess,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_access"),
                )
                DdRowDivider(leadingInset = SettingsDividerInset)
                DdListRow(
                    icon = DdIcons.Phone,
                    title = stringResource(R.string.settings_android),
                    onClick = onOpenAndroidSettings,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_android"),
                )
                DdRowDivider(leadingInset = SettingsDividerInset)
                DdListRow(
                    icon = DdIcons.Scan,
                    title = stringResource(R.string.scan_settings_title),
                    onClick = onOpenScan,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_scan"),
                )
            }

            SettingsSectionLabel(stringResource(R.string.settings_group_appearance))
            DdGroupCard {
                DdListRow(
                    icon = DdIcons.Theme,
                    title = stringResource(R.string.settings_theme),
                    value = themeLabel,
                    onClick = onOpenTheme,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_theme"),
                )
                DdRowDivider(leadingInset = SettingsDividerInset)
                DdListRow(
                    icon = DdIcons.Font,
                    title = stringResource(R.string.settings_font),
                    value = fontLabel,
                    onClick = onOpenFonts,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_font"),
                )
                DdRowDivider(leadingInset = SettingsDividerInset)
                LanguageRow(
                    language = language,
                    onLanguageChange = { selected ->
                        if (selected != language) {
                            language = selected
                            languagePreferences.save(selected)
                            onLanguageChange()
                            Handler(Looper.getMainLooper()).post {
                                context.findActivity()?.recreate()
                            }
                        }
                    },
                )
            }

            SettingsSectionLabel(stringResource(R.string.settings_group_support))
            DdGroupCard {
                NotificationRow()
                DdRowDivider(leadingInset = SettingsDividerInset)
                DdListRow(
                    icon = DdIcons.Download,
                    title = stringResource(R.string.settings_update),
                    value = if (updateVersion == null) versionName else null,
                    trailing = if (updateVersion != null) {
                        {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(colors.signal),
                                )
                                Text(
                                    text = stringResource(R.string.settings_update_available, updateVersion),
                                    style = DdType.bodySmall,
                                    color = colors.inkSecondary,
                                    modifier = Modifier.widthIn(max = 140.dp),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    } else {
                        null
                    },
                    onClick = onOpenUpdate,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_update"),
                )
                if (crashEntry != null) {
                    DdRowDivider(leadingInset = SettingsDividerInset)
                    DdListRow(
                        icon = DdIcons.Info,
                        title = stringResource(R.string.settings_crash_log),
                        value = rememberRelativeTime(crashEntry.recordedAt),
                        onClick = { showCrashLog = true },
                        showChevron = true,
                        modifier = Modifier.testTag("settings_crash_log"),
                    )
                }
                DdRowDivider(leadingInset = SettingsDividerInset)
                DdListRow(
                    icon = DdIcons.Privacy,
                    title = stringResource(R.string.settings_privacy_agreement),
                    onClick = onOpenPrivacy,
                    showChevron = true,
                    modifier = Modifier.testTag("settings_privacy_agreement"),
                )
                DdRowDivider(leadingInset = SettingsDividerInset)
                DdListRow(
                    icon = DdIcons.License,
                    title = stringResource(R.string.settings_license),
                    onClick = { showLicenses = true },
                    showChevron = true,
                )
            }

            Spacer(Modifier.height(40.dp))
        }
    }

    if (showLicenses) {
        LicenseSheet(onClose = { showLicenses = false })
    }

    if (showCrashLog && crashLogs != null && crashEntry != null) {
        CrashLogSheet(
            store = crashLogs,
            entry = crashEntry,
            onClose = { showCrashLog = false },
            onCleared = {
                showCrashLog = false
                crashRevision += 1
            },
        )
    }

}

@Composable
private fun CrashLogSheet(
    store: CrashLogStore,
    entry: CrashLogStore.Entry,
    onClose: () -> Unit,
    onCleared: () -> Unit,
) {
    val colors = soraColors()
    val context = LocalContext.current
    val relativeTime = rememberRelativeTime(entry.recordedAt)
    val shareLabel = stringResource(R.string.settings_crash_log_share)
    var loading by remember(entry) { mutableStateOf(true) }
    var text by remember(entry) { mutableStateOf("") }
    LaunchedEffect(entry) {
        loading = true
        text = withContext(Dispatchers.IO) { store.read(entry) }
        loading = false
    }
    DdSubPageHost(
        title = stringResource(R.string.settings_crash_log_title),
        subtitle = stringResource(R.string.settings_crash_log_subtitle, relativeTime),
        onDismiss = onClose,
        backContentDescription = stringResource(R.string.settings_back),
        bottomBar = {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                DdTextAction(
                    text = stringResource(R.string.settings_crash_log_copy),
                    enabled = text.isNotBlank(),
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("Sora crash", text))
                    },
                )
                DdTextAction(
                    text = shareLabel,
                    enabled = text.isNotBlank(),
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(shareChooser(context, send, shareLabel))
                    },
                )
                Spacer(Modifier.weight(1f))
                DdTextAction(
                    text = stringResource(R.string.settings_crash_log_clear),
                    color = colors.danger,
                    onClick = {
                        store.clear()
                        onCleared()
                    },
                )
            }
        },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 24.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.codeBackground)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            if (loading) {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = DdSpacing.Xl),
                    contentAlignment = Alignment.Center,
                ) {
                    DdSpinner(size = 20.dp, strokeWidth = 2.dp)
                }
            } else {
                Text(
                    text = text.ifBlank { stringResource(R.string.settings_crash_log_empty) },
                    style = DdType.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = colors.inkSecondary,
                )
            }
        }
    }
}

private val SettingsDividerInset = 50.dp

@Composable
private fun SettingsSectionLabel(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(start = 4.dp, top = 22.dp, bottom = 8.dp),
        style = DdType.micro,
        color = soraColors().inkTertiary,
    )
}

@Composable
private fun AccountCard(
    userName: String,
    avatar: ImageBitmap?,
    activeModel: String,
    configured: Boolean,
    onClick: () -> Unit,
) {
    val colors = soraColors()
    val noModel = stringResource(R.string.settings_account_no_model)
    val modelLabel = if (activeModel.isBlank()) noModel else activeModel
    DdGroupCard {
        DdPressable(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            shape = RectangleShape,
            contentDescription = userName,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = DdSpacing.RowHorizontal, vertical = DdSpacing.Lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AvatarBadge(avatar = avatar, name = userName, size = 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = userName,
                        style = DdType.body,
                        color = colors.ink,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = modelLabel,
                        style = DdType.bodySmall,
                        color = colors.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                StatusPill(
                    text = stringResource(
                        if (configured) R.string.settings_status_configured else R.string.settings_status_unconfigured,
                    ),
                    active = configured,
                )
            }
        }
    }
}

@Composable
private fun NotificationRow() {
    val context = LocalContext.current
    var health by remember { mutableStateOf(io.github.sadami3066.sora.service.NotificationCenter.inspectHealth(context)) }
    LifecycleResumeEffect(Unit) {
        health = io.github.sadami3066.sora.service.NotificationCenter.inspectHealth(context)
        onPauseOrDispose {}
    }
    val valueText = when (health.status) {
        io.github.sadami3066.sora.service.NotificationHealthStatus.HEALTHY ->
            stringResource(R.string.settings_notifications_on)
        io.github.sadami3066.sora.service.NotificationHealthStatus.CHANNELS_MUTED ->
            stringResource(R.string.settings_notifications_partial)
        io.github.sadami3066.sora.service.NotificationHealthStatus.PERMISSION_MISSING,
        io.github.sadami3066.sora.service.NotificationHealthStatus.APP_DISABLED,
        -> stringResource(R.string.settings_notifications_off)
    }
    DdListRow(
        icon = DdIcons.Volume,
        title = stringResource(R.string.settings_notifications),
        value = valueText,
        onClick = {
            val mutedChannel = health.mutedChannelId
            val intent = if (mutedChannel != null) {
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, mutedChannel)
            } else {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            runCatching { context.startActivity(intent) }.onFailure {
                val fallback = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                runCatching { context.startActivity(fallback) }
            }
        },
        showChevron = true,
        modifier = Modifier.testTag("settings_notifications"),
    )
}

@Composable
private fun LanguageRow(
    language: AppLanguage,
    onLanguageChange: (AppLanguage) -> Unit,
) {
    val colors = soraColors()
    var expanded by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<AppLanguage?>(null) }
    LaunchedEffect(pending) {
        val selected = pending ?: return@LaunchedEffect
        withFrameNanos { }
        onLanguageChange(selected)
        pending = null
    }
    DdDropdown(
        expanded = expanded,
        onDismissRequest = { expanded = false },
        anchor = {
            DdListRow(
                icon = DdIcons.Globe,
                title = stringResource(R.string.settings_language),
                onClick = { expanded = true },
                modifier = Modifier.testTag("settings_language"),
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = languageLabel(language),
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
            )
        },
    ) {
        AppLanguage.entries.forEach { option ->
            DdMenuItem(
                text = languageLabel(option),
                onClick = {
                    expanded = false
                    if (option != language) pending = option
                },
                selected = option == language,
                trailing = if (option == language) {
                    {
                        DdIcon(icon = DdIcons.Check, tint = colors.accent, size = 18.dp)
                    }
                } else {
                    null
                },
            )
        }
    }
}

@Composable
private fun languageLabel(language: AppLanguage): String = stringResource(
    when (language) {
        AppLanguage.SYSTEM -> R.string.settings_language_system
        AppLanguage.CHINESE -> R.string.settings_language_chinese
        AppLanguage.ENGLISH -> R.string.settings_language_english
        AppLanguage.RUSSIAN -> R.string.settings_language_russian
    },
)

private fun Context.findActivity(): Activity? {
    var current = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

@Composable
private fun LicenseSheet(onClose: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    DdSubPageHost(
        title = stringResource(R.string.settings_license_title),
        onDismiss = onClose,
        backContentDescription = stringResource(R.string.settings_back),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DdSpacing.Xxl),
        ) {
            Spacer(Modifier.height(8.dp))
            LicenseRow(
                title = stringResource(R.string.settings_license_open_runde),
                subtitle = stringResource(R.string.settings_license_ofl),
                onClick = { uriHandler.openUri(OPEN_RUNDE_URL) },
            )
            DdRowDivider()
            LicenseRow(
                title = stringResource(R.string.settings_license_fredoka),
                subtitle = stringResource(R.string.settings_license_ofl),
                onClick = { uriHandler.openUri(FREDOKA_URL) },
            )
            DdRowDivider()
            LicenseRow(
                title = stringResource(R.string.settings_license_manrope),
                subtitle = stringResource(R.string.settings_license_ofl),
                onClick = { uriHandler.openUri(MANROPE_URL) },
            )
            DdRowDivider()
            LicenseRow(
                title = stringResource(R.string.settings_license_lora),
                subtitle = stringResource(R.string.settings_license_ofl),
                onClick = { uriHandler.openUri(LORA_URL) },
            )
            DdRowDivider()
            LicenseRow(
                title = stringResource(R.string.settings_license_icons),
                subtitle = stringResource(R.string.settings_license_mit),
                onClick = { uriHandler.openUri(TABLER_ICONS_URL) },
            )
            DdRowDivider()
            LicenseRow(
                title = stringResource(R.string.settings_license_provider_icons),
                subtitle = stringResource(R.string.settings_license_provider_icons_body),
                onClick = { uriHandler.openUri(PROVIDER_LOGOS_URL) },
            )
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun LicenseRow(title: String, subtitle: String, onClick: () -> Unit) {
    val colors = soraColors()
    DdListRow(
        title = title,
        subtitle = subtitle,
        subtitleMaxLines = 2,
        onClick = onClick,
        trailing = {
            DdIcon(icon = DdIcons.External, tint = colors.inkTertiary, size = 16.dp)
        },
    )
}
