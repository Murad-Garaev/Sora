package io.github.sadami3066.sora.host.brand

import java.util.Properties

/**
 * Single source of truth for user-facing Host product naming, CLI command name, and home directory.
 * Internal Kotlin package names stay decoupled so renaming the product only touches this object.
 */
object AppBrand {
    const val CLI_NAME = "sora"
    const val DISPLAY_NAME = "Sora"
    const val HOME_DIR_NAME = ".sora"
    const val ENV_PREFIX = "SORA"
    const val ENV_HOME = "${ENV_PREFIX}_HOME"
    const val RELAY_PLATFORM_CLI = "cli"
    const val SETTINGS_SCHEMA_URL = "https://sadami3066.github.io/Sora/schemas/settings.schema.json"

    fun env(name: String): String? =
        System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }

    fun envByPrefix(suffix: String): String? =
        env("${ENV_PREFIX}_$suffix")

    val VERSION: String by lazy {
        val props = Properties()
        AppBrand::class.java.classLoader
            ?.getResourceAsStream("sora-build.properties")
            ?.use { props.load(it) }
        props.getProperty("version")?.takeIf { it.isNotBlank() } ?: "0.1.4"
    }
}
