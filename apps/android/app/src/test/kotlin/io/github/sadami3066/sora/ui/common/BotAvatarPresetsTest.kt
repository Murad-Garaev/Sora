package io.github.sadami3066.sora.ui.common

import java.io.File
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotAvatarPresetsTest {
    @Test
    fun bundlesSingleBrandedPreset() {
        val assetsDir = listOf(
            File("src/main/assets/bots"),
            File("apps/android/app/src/main/assets/bots"),
        ).firstOrNull { it.isDirectory } ?: error("Could not locate Android assets/bots directory")

        assertEquals(1, BotAvatarPresets.ALL.size)
        assertEquals("01-star", BotAvatarPresets.DEFAULT_SORA_PRESET_ID)
        for (preset in BotAvatarPresets.ALL) {
            for (variant in listOf("aether", "astra")) {
                val file = File(assetsDir, "${preset.id}-$variant.png")
                assertTrue("Missing ${file.path}", file.isFile)
                val bytes = file.readBytes()
                val dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)
                assertTrue("Data URL exceeds 48000 chars for ${file.name}", dataUrl.length <= 48_000)
                assertEquals(preset.id, BotAvatarPresets.detectPresetId("/data/bot-avatars/preset-${preset.id}-$variant.png"))
            }
        }
    }

    @Test
    fun collapsesLegacyPresetIdsToBrandLogo() {
        assertEquals("01-star", BotAvatarPresets.defaultPresetId("Sora", isHome = true))
        assertEquals("01-star", BotAvatarPresets.defaultPresetId("Frontend Architect"))
        assertEquals("01-star", BotAvatarPresets.detectPresetId("preset:03-house"))
        assertEquals("01-star", BotAvatarPresets.normalizeSoraPresetId("02-star"))
        assertEquals("01-star", BotAvatarPresets.normalizeSoraPresetId("15-rainbow"))
        assertNull(BotAvatarPresets.detectPresetId("data:image/png;base64,not-a-preset"))
        assertNull(BotAvatarPresets.detectPresetId(null))
    }
}
