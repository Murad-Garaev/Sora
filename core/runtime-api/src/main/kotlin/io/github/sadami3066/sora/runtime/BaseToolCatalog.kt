package io.github.sadami3066.sora.runtime

import kotlinx.serialization.Serializable

enum class BaseToolTier {
    CORE_LOCKED,
    CONFIGURABLE,
}

enum class BaseToolGroup(val wire: String) {
    WEB("web"),
    PLANNING("planning"),
    DELIVERY("delivery"),
    PLATFORM("platform"),
    ;

    companion object {
        fun fromWire(raw: String?): BaseToolGroup? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
    }
}

enum class BaseToolPlatform(val wire: String) {
    ALL("all"),
    ANDROID("android"),
    DESKTOP("desktop"),
    ;

    fun matches(target: BaseToolPlatform): Boolean = this == ALL || this == target
}

enum class ToolKind(val wire: String) {
    READ("read"),
    WRITE("write"),
    EXECUTE("execute"),
    NETWORK("network"),
    PLANNING("planning"),
    INTERACTION("interaction"),
    PLATFORM("platform"),
}

enum class ToolRisk(val wire: String) {
    SAFE("safe"),
    MUTATING("mutating"),
    PRIVILEGED("privileged"),
}

@Serializable
data class BaseToolDescriptor(
    val id: String,
    val group: String,
    val tier: String,
    val kind: String,
    val risk: String,
    val platform: String = BaseToolPlatform.ALL.wire,
    val available: Boolean = true,
)

object BaseToolCatalog {
    /**
     * Tier-0 core tools are always enabled and cannot be turned off per bot.
     * Keeping these locked preserves file reading/editing, native search, shell execution,
     * interactive clarification, and prompt skill discovery.
     */
    val CORE_LOCKED_IDS: Set<String> = setOf(
        "read",
        "write",
        "edit",
        "ls",
        "grep",
        "find",
        "bash",
        "system_shell",
        "ask_user_question",
    )

    data class Spec(
        val id: String,
        val group: BaseToolGroup,
        val tier: BaseToolTier,
        val kind: ToolKind,
        val risk: ToolRisk,
        val platform: BaseToolPlatform = BaseToolPlatform.ALL,
    ) {
        fun toDescriptor(available: Boolean = true): BaseToolDescriptor = BaseToolDescriptor(
            id = id,
            group = group.wire,
            tier = tier.name.lowercase(),
            kind = kind.wire,
            risk = risk.wire,
            platform = platform.wire,
            available = available,
        )
    }

    val CORE_SPECS: List<Spec> = listOf(
        Spec("read", BaseToolGroup.DELIVERY, BaseToolTier.CORE_LOCKED, ToolKind.READ, ToolRisk.SAFE),
        Spec("ls", BaseToolGroup.DELIVERY, BaseToolTier.CORE_LOCKED, ToolKind.READ, ToolRisk.SAFE),
        Spec("grep", BaseToolGroup.DELIVERY, BaseToolTier.CORE_LOCKED, ToolKind.READ, ToolRisk.SAFE),
        Spec("find", BaseToolGroup.DELIVERY, BaseToolTier.CORE_LOCKED, ToolKind.READ, ToolRisk.SAFE),
        Spec("write", BaseToolGroup.DELIVERY, BaseToolTier.CORE_LOCKED, ToolKind.WRITE, ToolRisk.MUTATING),
        Spec("edit", BaseToolGroup.DELIVERY, BaseToolTier.CORE_LOCKED, ToolKind.WRITE, ToolRisk.MUTATING),
        Spec("bash", BaseToolGroup.DELIVERY, BaseToolTier.CORE_LOCKED, ToolKind.EXECUTE, ToolRisk.PRIVILEGED),
        Spec("system_shell", BaseToolGroup.PLATFORM, BaseToolTier.CORE_LOCKED, ToolKind.EXECUTE, ToolRisk.PRIVILEGED, BaseToolPlatform.ANDROID),
        Spec("ask_user_question", BaseToolGroup.DELIVERY, BaseToolTier.CORE_LOCKED, ToolKind.INTERACTION, ToolRisk.SAFE),
    )

    /**
     * Built-in tools that users can toggle per bot inside "基础工具配置".
     * Memory, Screen, Miniapp, and Browser already have dedicated first-class settings entries;
     * `system_shell` is core-locked and automatically provided by Android host permission tier (ADB/Root).
     */
    val CONFIGURABLE_SPECS: List<Spec> = listOf(
        Spec("web_search", BaseToolGroup.WEB, BaseToolTier.CONFIGURABLE, ToolKind.NETWORK, ToolRisk.SAFE),
        Spec("web_fetch", BaseToolGroup.WEB, BaseToolTier.CONFIGURABLE, ToolKind.NETWORK, ToolRisk.SAFE),
        Spec("todo_write", BaseToolGroup.PLANNING, BaseToolTier.CONFIGURABLE, ToolKind.PLANNING, ToolRisk.SAFE),
        Spec("goal", BaseToolGroup.PLANNING, BaseToolTier.CONFIGURABLE, ToolKind.PLANNING, ToolRisk.MUTATING),
        Spec("job", BaseToolGroup.PLANNING, BaseToolTier.CONFIGURABLE, ToolKind.EXECUTE, ToolRisk.MUTATING),
        Spec("timer", BaseToolGroup.PLANNING, BaseToolTier.CONFIGURABLE, ToolKind.PLANNING, ToolRisk.MUTATING),
        Spec("present", BaseToolGroup.DELIVERY, BaseToolTier.CONFIGURABLE, ToolKind.INTERACTION, ToolRisk.SAFE),
        Spec("calendar", BaseToolGroup.PLATFORM, BaseToolTier.CONFIGURABLE, ToolKind.PLATFORM, ToolRisk.MUTATING, BaseToolPlatform.ANDROID),
    )

    val CONFIGURABLE_IDS: Set<String> = CONFIGURABLE_SPECS.mapTo(LinkedHashSet()) { it.id }

    private val specsById: Map<String, Spec> = (CORE_SPECS + CONFIGURABLE_SPECS).associateBy { it.id }

    fun spec(toolId: String): Spec? = specsById[toolId.trim()]

    fun isCoreLocked(toolId: String): Boolean = toolId.trim() in CORE_LOCKED_IDS

    fun isConfigurable(toolId: String): Boolean = toolId.trim() in CONFIGURABLE_IDS

    fun sanitizeDisabled(raw: Iterable<String>): Set<String> =
        raw.asSequence()
            .map { it.trim() }
            .filter { it in CONFIGURABLE_IDS }
            .toCollection(LinkedHashSet())

    fun isEnabled(toolId: String, disabledBaseTools: Set<String>): Boolean {
        val normalized = toolId.trim()
        if (normalized in CORE_LOCKED_IDS) return true
        return normalized !in disabledBaseTools
    }

    fun availableFor(platform: BaseToolPlatform): List<BaseToolDescriptor> = buildList {
        for (spec in CONFIGURABLE_SPECS) {
            if (!spec.platform.matches(platform)) continue
            add(spec.toDescriptor(available = true))
        }
    }
}
