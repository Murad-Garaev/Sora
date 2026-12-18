package io.github.sadami3066.sora.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.design.DdType
import io.github.sadami3066.sora.design.soraColors
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class BotAvatarPreset(
    val id: String,
    val labelZh: String,
    val labelEn: String,
    val launcherAlias: String,
)

internal fun squircleShape(size: Dp): RoundedCornerShape =
    RoundedCornerShape((size * 0.26f).coerceAtLeast(5.dp))

internal object BotAvatarPresets {
    const val DEFAULT_SORA_PRESET_ID = "01-star"

    val ALL: List<BotAvatarPreset> = listOf(
        BotAvatarPreset("01-star", "N&M", "N&M", "LauncherStar"),
    )

    private val PRESET_IDS: Set<String> = ALL.mapTo(HashSet()) { it.id }

    // Все прежние аниме-пресеты сведены к единственному логотипу N&M.
    private val LEGACY_PRESET_REMAP: Map<String, String> = mapOf(
        "01-cloud" to "01-star",
        "02-star" to "01-star",
        "03-house" to "01-star",
        "04-moon" to "01-star",
        "05-raindrop" to "01-star",
        "06-flower" to "01-star",
        "07-heart" to "01-star",
        "08-umbrella" to "01-star",
        "09-bell" to "01-star",
        "10-sailboat" to "01-star",
        "11-balloon" to "01-star",
        "12-leaf" to "01-star",
        "02-cloud" to "01-star",
        "03-star2" to "01-star",
        "04-cute" to "01-star",
        "05-terminal" to "01-star",
        "06-bird" to "01-star",
        "07-balloon" to "01-star",
        "08-evil" to "01-star",
        "09-leaf" to "01-star",
        "10-lunar" to "01-star",
        "11-solar" to "01-star",
        "12-aurora" to "01-star",
        "13-lightning" to "01-star",
        "14-meteor" to "01-star",
        "15-rainbow" to "01-star",
        "16-snow" to "01-star",
    )

    // Прежние data-url аватары апстрима также сведены к логотипу N&M.
    private val DATA_URL_HASH_TO_ID: Map<String, String> = emptyMap()

    private val FILE_OR_URL_REGEX = Regex("""(?:^|[/\\])(?:preset-)?(\d{2}-[a-z0-9]+)-(?:aether|astra)\.png(?:$|\?)""", RegexOption.IGNORE_CASE)
    private val bitmapCache = ConcurrentHashMap<String, ImageBitmap>()

    private fun fnv1a32(input: String): UInt {
        var h = 0x811c9dc5u
        for (i in input.indices) {
            h = h xor input[i].code.toUInt()
            h *= 16777619u
        }
        return h
    }

    internal fun fnv1aHex(input: String): String =
        fnv1a32(input).toString(16).padStart(8, '0')

    fun normalizeSoraPresetId(id: String?): String {
        val clean = id?.trim().orEmpty()
        if (clean in PRESET_IDS) return clean
        return LEGACY_PRESET_REMAP[clean] ?: DEFAULT_SORA_PRESET_ID
    }

    fun assetPath(presetId: String, dark: Boolean): String =
        "bots/$presetId-${if (dark) "astra" else "aether"}.png"

    fun defaultPresetId(name: String, isHome: Boolean = false): String = DEFAULT_SORA_PRESET_ID

    fun detectPresetId(avatar: String?): String? {
        val clean = avatar?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (clean.startsWith("preset:")) {
            val id = clean.removePrefix("preset:")
            if (id in PRESET_IDS) return id
            return LEGACY_PRESET_REMAP[id]
        }
        val match = FILE_OR_URL_REGEX.find(clean)
        if (match != null) {
            val rawId = match.groupValues[1].lowercase(Locale.ROOT)
            if (rawId in PRESET_IDS) return rawId
            return LEGACY_PRESET_REMAP[rawId]
        }
        if (clean.startsWith("data:image/png;base64,")) {
            return DATA_URL_HASH_TO_ID[fnv1aHex(clean)]
        }
        return null
    }

    fun loadAssetBytes(context: Context, presetId: String, dark: Boolean): ByteArray? =
        runCatching {
            context.applicationContext.assets.open(assetPath(presetId, dark)).use { it.readBytes() }
        }.getOrNull()

    fun loadAssetDataUrl(context: Context, presetId: String, dark: Boolean): String? {
        val bytes = loadAssetBytes(context, presetId, dark) ?: return null
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)
    }

    fun loadAssetAndroidBitmap(context: Context, presetId: String, dark: Boolean): Bitmap? {
        val bytes = loadAssetBytes(context, presetId, dark) ?: return null
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
    }

    fun cachedImageBitmap(presetId: String, dark: Boolean): ImageBitmap? =
        bitmapCache["$presetId:${if (dark) "astra" else "aether"}"]

    suspend fun loadAssetImageBitmap(context: Context, presetId: String, dark: Boolean): ImageBitmap? {
        val key = "$presetId:${if (dark) "astra" else "aether"}"
        bitmapCache[key]?.let { return it }
        return withContext(Dispatchers.IO) {
            val decoded = loadAssetAndroidBitmap(context, presetId, dark)?.asImageBitmap()
            if (decoded != null) bitmapCache[key] = decoded
            decoded
        }
    }
}

@Composable
internal fun BotPresetAvatarGrid(
    selectedPresetId: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    columns: Int = 8,
) {
    if (BotAvatarPresets.ALL.size < 2) return
    val colors = soraColors()
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isZh = (configuration.locales.get(0) ?: Locale.getDefault()).language.equals("zh", ignoreCase = true)
    val rows = BotAvatarPresets.ALL.chunked(columns.coerceAtLeast(4))

    Column(modifier = modifier.fillMaxWidth()) {
        val headerText = title ?: stringResource(R.string.bot_avatar_presets)
        if (headerText.isNotBlank()) {
            Text(
                text = headerText,
                style = DdType.bodySmall,
                color = colors.inkTertiary,
            )
            Spacer(Modifier.height(8.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rows.forEach { rowPresets ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rowPresets.forEach { preset ->
                        val isSelected = selectedPresetId == preset.id
                        val label = if (isZh) preset.labelZh else preset.labelEn
                        val img by produceState<ImageBitmap?>(
                            initialValue = remember(preset.id, colors.dark) {
                                BotAvatarPresets.cachedImageBitmap(preset.id, colors.dark)
                            },
                            preset.id,
                            colors.dark,
                        ) {
                            value = BotAvatarPresets.loadAssetImageBitmap(context, preset.id, colors.dark)
                        }
                        val thumbSize = if (columns >= 8) 34.dp else 40.dp
                        val thumbShape = squircleShape(thumbSize)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(if (columns >= 8) 44.dp else 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) colors.accentSoft else Color.Transparent)
                                .border(
                                    width = if (isSelected) 1.5.dp else 0.dp,
                                    color = if (isSelected) colors.accent else Color.Transparent,
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .semantics {
                                    contentDescription = label
                                    selected = isSelected
                                }
                                .clickable(role = Role.Button) { onSelect(preset.id) }
                                .testTag("bot_avatar_preset_${preset.id}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (img != null) {
                                val imageMod = Modifier
                                    .size(thumbSize)
                                    .clip(thumbShape)
                                    .then(
                                        if (!colors.dark) {
                                            Modifier.border(0.5.dp, colors.hairline, thumbShape)
                                        } else {
                                            Modifier
                                        },
                                    )
                                Image(
                                    bitmap = img!!,
                                    contentDescription = null,
                                    modifier = imageMod,
                                    contentScale = ContentScale.Crop,
                                )
                            }
                        }
                    }
                    repeat((columns - rowPresets.size).coerceAtLeast(0)) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
