package io.github.sadami3066.sora.ui.settings

import io.github.sadami3066.sora.data.ApkMirrors
import io.github.sadami3066.sora.data.DevBundleCustomization
import org.junit.Assert.assertEquals
import org.junit.Test

class DevBundleCustomizationStoreTest {
    @Test
    fun roundTripsExtrasOverlaysAndMirrorId() {
        val customization = DevBundleCustomization(
            extras = mapOf("base" to listOf("tesseract-ocr", "qpdf")),
            overlays = mapOf("base" to listOf("dev")),
            mirrorId = "tuna",
        )
        assertEquals(customization, decodeCustomization(encodeCustomization(customization)))
    }

    @Test
    fun dropsUnknownPackagesBundlesAndInvalidMirrorId() {
        val decoded = decodeCustomization(
            """
            {
              "extras": {"base": ["tesseract-ocr", "not-a-package", "tesseract-ocr"]},
              "overlays": {"base": ["dev", "not-a-bundle"]},
              "mirrorId": "not-a-mirror"
            }
            """.trimIndent(),
        )
        assertEquals(mapOf("base" to listOf("tesseract-ocr")), decoded.extras)
        assertEquals(mapOf("base" to listOf("dev")), decoded.overlays)
        assertEquals(ApkMirrors.AUTO_ID, decoded.mirrorId)
    }

    @Test
    fun migratesLegacyMirrorsArrayToSingleSelectionOrAuto() {
        val singleLegacy = decodeCustomization("""{"mirrors":["tuna","not-a-mirror","tuna"]}""")
        assertEquals("tuna", singleLegacy.mirrorId)

        val multiLegacy = decodeCustomization("""{"mirrors":["tuna","aliyun"]}""")
        assertEquals(ApkMirrors.AUTO_ID, multiLegacy.mirrorId)

        val emptyLegacy = decodeCustomization("""{"mirrors":[]}""")
        assertEquals(ApkMirrors.AUTO_ID, emptyLegacy.mirrorId)
    }

    @Test
    fun fallsBackToAutoCustomization() {
        assertEquals(DevBundleCustomization(), decodeCustomization(null))
        assertEquals(DevBundleCustomization(), decodeCustomization(""))
        assertEquals(DevBundleCustomization(), decodeCustomization("not json"))
        assertEquals(DevBundleCustomization(), decodeCustomization("{}"))
        assertEquals(ApkMirrors.AUTO_ID, DevBundleCustomization().effectiveMirrorId())
        assertEquals("ustc", DevBundleCustomization(mirrorId = "ustc").effectiveMirrorId())
    }
}
