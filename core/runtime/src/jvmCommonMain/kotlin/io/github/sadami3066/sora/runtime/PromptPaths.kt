package io.github.sadami3066.sora.runtime

data class StorageMountInfo(
    val name: String,
    val description: String,
    val path: String,
)

internal fun buildPathsSection(
    skillsDir: String,
    appDataDir: String,
    sharedStorage: Boolean,
    mounts: List<StorageMountInfo>,
    readOnly: Boolean = false,
    sharedStorageRoot: String? = PUBLIC_STORAGE_ROOT,
    extraSkillDirs: List<String> = emptyList(),
): String = buildString {
    val extraSkillsSuffix = if (extraSkillDirs.isEmpty()) {
        ""
    } else {
        " (also checks: ${extraSkillDirs.joinToString(", ")})"
    }
    if (!readOnly) {
        appendLine("Skills: $skillsDir$extraSkillsSuffix.")
        appendLine("App data: $appDataDir. Shell and file tools use these real paths.")
    } else {
        if (extraSkillDirs.isNotEmpty()) {
            appendLine("Cross-harness skill directories: ${extraSkillDirs.joinToString(", ")}.")
        }
        appendLine("App data: $appDataDir. Read-only query tools (read, ls, grep, find) use explicit absolute paths.")
    }
    if (sharedStorage && !sharedStorageRoot.isNullOrBlank()) {
        if (readOnly) {
            appendLine("Shared storage: $sharedStorageRoot — user files are readable.")
        } else {
            appendLine(
                "Shared storage: $sharedStorageRoot — all user files are readable and writable. " +
                    "Do not delete or overwrite user files unless the user asks.",
            )
        }
    }
    if (mounts.isNotEmpty()) {
        appendLine("Mounted directories:")
        mounts.forEach { mount ->
            append("- ")
            append(mount.name)
            append(" (")
            append(mount.path)
            append(")")
            val description = mount.description.trim()
            if (description.isNotEmpty()) {
                append(": ")
                append(description)
            }
            appendLine()
        }
    }
}.trim()

internal const val PUBLIC_STORAGE_ROOT = "/storage/emulated/0"
