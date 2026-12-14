package com.flowglass.demo.system.quicktile

import com.flowglass.demo.ui.Cmd
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Persistent configuration for one Quick Settings tile slot (1..9).
 *
 * Slots 1..3 default to enabled for zero-regression compatibility with existing user setups;
 * slots 4..9 default to disabled until enabled in-app so the system tile picker stays clean.
 */
@Serializable
internal data class QuickTileSlotConfig(
    val slot: Int,
    /** Whether the Android TileService component for this slot is enabled in the QS editor. */
    val enabled: Boolean = defaultEnabled(slot),
    /** Whether this tile is currently observed as added in the system Control Center. */
    val added: Boolean = false,
    /** Bound command ID, or 0L to emit the generic QUICK_SETTING trigger event. */
    val cmdId: Long = 0L,
    /** Optional custom tile title; blank falls back to bound command title or slot default. */
    val label: String = "",
    /** Optional Android 10+ second-line subtitle displayed beneath the tile label. */
    val subtitle: String = "",
    /** Optional IconCatalog icon ID; null inherits bound command's icon or app default. */
    val iconId: String? = null,
    /** Optional built-in [Ic] name chosen from the icon picker when no catalog icon is set. */
    val fallbackIc: String? = null,
    /** Optional global variable name whose truthiness drives Tile.STATE_ACTIVE / STATE_INACTIVE. */
    val stateVar: String = "",
    /** When true and [stateVar] is set, clicking the tile also toggles the boolean global variable. */
    val toggleStateVarOnClick: Boolean = false,
) {
    fun sanitized(): QuickTileSlotConfig = copy(
        slot = slot.coerceIn(MIN_SLOT, MAX_SLOT),
        added = added && enabled,
        cmdId = cmdId.coerceAtLeast(0L),
        label = label.trim().take(MAX_LABEL_LENGTH),
        subtitle = subtitle.trim().take(MAX_SUBTITLE_LENGTH),
        iconId = iconId?.trim()?.takeIf { it.isNotEmpty() },
        fallbackIc = fallbackIc?.trim()?.takeIf { it.isNotEmpty() },
        stateVar = stateVar.trim(),
        toggleStateVarOnClick = toggleStateVarOnClick && stateVar.trim().isNotEmpty(),
    )

    val isCustomized: Boolean
        get() = cmdId > 0L || label.isNotBlank() || subtitle.isNotBlank() ||
            !iconId.isNullOrBlank() || !fallbackIc.isNullOrBlank() || stateVar.isNotBlank()

    companion object {
        const val MIN_SLOT = 1
        const val MAX_SLOT = 9
        const val MAX_LABEL_LENGTH = 18
        const val MAX_SUBTITLE_LENGTH = 24
        val ALL_SLOTS: List<Int> = (MIN_SLOT..MAX_SLOT).toList()

        fun defaultEnabled(slot: Int): Boolean = slot in 1..3

        fun defaultLabel(slot: Int): String = if (slot == 1) "流光" else "流光 $slot"

        fun defaultFor(slot: Int): QuickTileSlotConfig = QuickTileSlotConfig(
            slot = slot.coerceIn(MIN_SLOT, MAX_SLOT),
            enabled = defaultEnabled(slot),
        )
    }
}

@Serializable
internal data class QuickTileStorageDocument(
    val version: Int = CURRENT_VERSION,
    val slots: List<QuickTileSlotConfig> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/** Resolved display & runtime status for a single Quick Settings tile slot. */
internal data class QuickTileResolvedState(
    val slot: Int,
    val enabled: Boolean,
    val title: String,
    val subtitle: String,
    val iconId: String?,
    val fallbackIc: com.flowglass.demo.ui.Ic,
    val active: Boolean,
    val boundCommand: Cmd?,
    val missingCommand: Boolean,
    val missingStateVar: Boolean,
    val stateVarCurrentValue: String?,
)

/**
 * Pure, side-effect-free visual and state resolver shared by both the live Android [TileService]
 * and the Compose settings/preview UI so the preview always matches the system control center.
 */
internal object QuickTileVisualResolver {

    fun isTruthy(value: JsonElement?): Boolean {
        val raw = value as? JsonPrimitive ?: return false
        return when {
            raw.booleanOrNull != null -> raw.booleanOrNull == true
            else -> raw.content.equals("true", ignoreCase = true) || raw.content == "1"
        }
    }

    fun formatValue(value: JsonElement?): String? {
        val raw = value as? JsonPrimitive ?: return null
        return raw.content
    }

    fun resolve(
        config: QuickTileSlotConfig,
        commandsById: Map<Long, Cmd>,
        globals: Map<String, JsonElement>,
    ): QuickTileResolvedState {
        val clean = config.sanitized()
        val boundCmd = if (clean.cmdId > 0L) commandsById[clean.cmdId] else null
        val missingCmd = clean.cmdId > 0L && boundCmd == null
        val hasVar = clean.stateVar.isNotBlank()
        val rawVar = if (hasVar) globals[clean.stateVar] else null
        val missingVar = hasVar && !globals.containsKey(clean.stateVar)
        val active = hasVar && isTruthy(rawVar)

        val resolvedTitle = when {
            clean.label.isNotBlank() -> clean.label
            boundCmd != null -> boundCmd.title.take(QuickTileSlotConfig.MAX_LABEL_LENGTH)
            else -> QuickTileSlotConfig.defaultLabel(clean.slot)
        }
        val resolvedSubtitle = clean.subtitle
        val resolvedIconId = clean.iconId ?: if (clean.fallbackIc != null) null else boundCmd?.iconId
        val resolvedFallback = clean.fallbackIc
            ?.let { name -> runCatching { com.flowglass.demo.ui.Ic.valueOf(name) }.getOrNull() }
            ?: boundCmd?.ic
            ?: com.flowglass.demo.ui.Ic.Grid

        return QuickTileResolvedState(
            slot = clean.slot,
            enabled = clean.enabled,
            title = resolvedTitle,
            subtitle = resolvedSubtitle,
            iconId = resolvedIconId,
            fallbackIc = resolvedFallback,
            active = active,
            boundCommand = boundCmd,
            missingCommand = missingCmd,
            missingStateVar = missingVar,
            stateVarCurrentValue = formatValue(rawVar),
        )
    }

    /** Human-readable single-line summary for the settings list row. */
    fun summaryLine(config: QuickTileSlotConfig, resolved: QuickTileResolvedState): String {
        val parts = mutableListOf<String>()
        if (!resolved.enabled) {
            return if (config.isCustomized) "未启用（已保留配置）· 点按重新启用" else "未启用 · 点按启用并配置此槽位"
        }
        if (config.added) {
            parts += "已添加到控制中心"
        }
        when {
            resolved.missingCommand -> parts += "绑定指令已删除"
            resolved.boundCommand != null -> {
                val kind = if (resolved.boundCommand.auto) "自动" else "一键"
                parts += "$kind · ${resolved.boundCommand.title}"
            }
            else -> parts += "默认事件"
        }
        if (config.stateVar.isNotBlank()) {
            val varDesc = when {
                resolved.missingStateVar -> "变量已删除"
                config.toggleStateVarOnClick -> "翻转：${config.stateVar}"
                else -> "高亮：${config.stateVar}"
            }
            parts += varDesc
        }
        if (resolved.subtitle.isNotBlank()) {
            parts += "副标：${resolved.subtitle}"
        }
        return parts.joinToString(" · ")
    }
}
