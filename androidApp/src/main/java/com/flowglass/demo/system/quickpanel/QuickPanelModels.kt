package com.flowglass.demo.system.quickpanel

import kotlinx.serialization.Serializable

/** Supported square grid layouts for a Quick Panel preset. */
@Serializable
enum class QuickPanelGrid(
    val span: Int,
    val label: String,
    val defaultWidthPercent: Int,
) {
    GRID_2X2(2, "2×2", 68),
    GRID_3X3(3, "3×3", 82),
    GRID_4X4(4, "4×4", 90),
    GRID_5X5(5, "5×5", 94);

    val capacity: Int get() = span * span
}

/**
 * Normalized screen anchor inside the safe drawing area.
 * `(0.50f, 0.78f)` places the panel in the lower-middle thumb zone by default.
 */
@Serializable
data class QuickPanelPosition(
    val xPercent: Float = DEFAULT_X_PERCENT,
    val yPercent: Float = DEFAULT_Y_PERCENT,
) {
    fun clamped(): QuickPanelPosition = QuickPanelPosition(
        xPercent = xPercent.coerceIn(0f, 1f),
        yPercent = yPercent.coerceIn(0f, 1f),
    )

    fun summaryLabel(): String = when {
        kotlin.math.abs(xPercent - 0.50f) <= 0.04f && kotlin.math.abs(yPercent - 0.78f) <= 0.05f -> "中下"
        kotlin.math.abs(xPercent - 0.50f) <= 0.04f && kotlin.math.abs(yPercent - 0.50f) <= 0.05f -> "居中"
        xPercent <= 0.22f && yPercent >= 0.70f -> "左下"
        xPercent >= 0.78f && yPercent >= 0.70f -> "右下"
        kotlin.math.abs(xPercent - 0.50f) <= 0.04f && yPercent <= 0.30f -> "中上"
        else -> "${(xPercent * 100f).toInt()}% · ${(yPercent * 100f).toInt()}%"
    }

    companion object {
        const val DEFAULT_X_PERCENT = 0.50f
        const val DEFAULT_Y_PERCENT = 0.78f

        val LowerCenter = QuickPanelPosition(0.50f, 0.78f)
        val Center = QuickPanelPosition(0.50f, 0.50f)
        val BottomLeft = QuickPanelPosition(0.10f, 0.84f)
        val BottomRight = QuickPanelPosition(0.90f, 0.84f)
        val UpperCenter = QuickPanelPosition(0.50f, 0.22f)
    }
}

/**
 * Visual and behavior options for a Quick Panel. Surface styling follows the active app theme
 * (Miuix / Liquid Glass, light / dark); extra fields can be added safely later.
 */
@Serializable
data class QuickPanelBehavior(
    val closeOnAction: Boolean = true,
    val dimBackdrop: Boolean = true,
    val showLabels: Boolean = true,
    val widthPercent: Int = QuickPanelGrid.GRID_3X3.defaultWidthPercent,
) {
    fun sanitized(): QuickPanelBehavior = copy(
        widthPercent = widthPercent.coerceIn(MIN_WIDTH_PERCENT, MAX_WIDTH_PERCENT),
    )

    companion object {
        const val MIN_WIDTH_PERCENT = 64
        const val MAX_WIDTH_PERCENT = 96
    }
}

/**
 * One cell inside a Quick Panel grid. Slots are keyed by 0-based [index] up to 24 so shrinking
 * from 4×4 to 2×2 and expanding back does not destroy higher-index bindings.
 */
@Serializable
data class QuickPanelSlot(
    val index: Int,
    /** Bound one-tap command ID (`Cmd.id`), or `0L` when empty. */
    val cmdId: Long = 0L,
    /** Optional custom label; blank falls back to the bound one-tap command title. */
    val label: String = "",
    /** Optional catalog icon ID (`tabler:...` / `lucide:...`). */
    val iconId: String? = null,
    /** Optional built-in `Ic` enum name; null inherits the bound command's icon. */
    val fallbackIc: String? = null,
) {
    val isBound: Boolean get() = cmdId > 0L

    fun sanitized(): QuickPanelSlot = copy(
        index = index.coerceIn(0, MAX_SLOT_INDEX),
        cmdId = cmdId.coerceAtLeast(0L),
        label = label.trim().take(24),
        iconId = iconId?.trim()?.takeIf { it.isNotEmpty() },
        fallbackIc = fallbackIc?.trim()?.takeIf { it.isNotEmpty() },
    )

    companion object {
        const val MAX_SLOT_INDEX = 24
    }
}

/** One saved Quick Panel preset managed outside individual rules. */
@Serializable
data class QuickPanelPreset(
    val id: String,
    val name: String,
    val iconId: String? = null,
    val fallbackIc: String = "Grid",
    val grid: QuickPanelGrid = QuickPanelGrid.GRID_3X3,
    val position: QuickPanelPosition = QuickPanelPosition(),
    val behavior: QuickPanelBehavior = QuickPanelBehavior(),
    val slots: List<QuickPanelSlot> = emptyList(),
) {
    fun sanitized(): QuickPanelPreset {
        val cleanSlots = LinkedHashMap<Int, QuickPanelSlot>()
        for (slot in slots) {
            if (slot.index in 0..QuickPanelSlot.MAX_SLOT_INDEX) {
                val clean = slot.sanitized()
                if (clean.isBound || clean.label.isNotEmpty() || clean.iconId != null || clean.fallbackIc != null) {
                    cleanSlots[clean.index] = clean
                }
            }
        }
        return copy(
            id = id.trim(),
            name = name.trim().ifBlank { "快捷面板" }.take(32),
            iconId = iconId?.trim()?.takeIf { it.isNotEmpty() },
            fallbackIc = fallbackIc.trim().ifBlank { "Grid" },
            position = position.clamped(),
            behavior = behavior.sanitized(),
            slots = cleanSlots.values.sortedBy { it.index },
        )
    }

    /** Returns exactly `grid.capacity` cells ordered 0..capacity-1 for rendering or editing. */
    fun visibleSlots(): List<QuickPanelSlot> {
        val byIndex = slots.associateBy { it.index }
        return List(grid.capacity) { index -> byIndex[index] ?: QuickPanelSlot(index = index) }
    }

    fun boundCount(): Int = visibleSlots().count { it.isBound }

    /** Updates or clears one slot while preserving bindings in all other indices. */
    fun withSlot(updated: QuickPanelSlot): QuickPanelPreset {
        val clean = updated.sanitized()
        val remaining = slots.filterNot { it.index == clean.index }
        val next = if (clean.isBound) remaining + clean else remaining
        return copy(slots = next.sortedBy { it.index })
    }

    /** Switches grid dimensions without discarding bindings stored at higher indices. */
    fun withGrid(nextGrid: QuickPanelGrid): QuickPanelPreset {
        val nextWidth = if (behavior.widthPercent == grid.defaultWidthPercent) {
            nextGrid.defaultWidthPercent
        } else {
            behavior.widthPercent
        }
        return copy(
            grid = nextGrid,
            behavior = behavior.copy(widthPercent = nextWidth),
        )
    }
}

@Serializable
data class QuickPanelDocument(
    val version: Int = CURRENT_VERSION,
    val panels: List<QuickPanelPreset> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/** Shared positioning math used by both live overlay rendering and the editor position preview. */
internal object QuickPanelLayoutMath {
    fun computeOffsetPx(
        containerW: Int,
        containerH: Int,
        panelW: Int,
        panelH: Int,
        insetLeft: Int,
        insetTop: Int,
        insetRight: Int,
        insetBottom: Int,
        xPercent: Float,
        yPercent: Float,
    ): Pair<Int, Int> {
        val minX = insetLeft.coerceAtLeast(0)
        val maxX = (containerW - insetRight - panelW).coerceAtLeast(minX)
        val minY = insetTop.coerceAtLeast(0)
        val maxY = (containerH - insetBottom - panelH).coerceAtLeast(minY)
        val x = (minX + (maxX - minX) * xPercent.coerceIn(0f, 1f)).toInt()
        val y = (minY + (maxY - minY) * yPercent.coerceIn(0f, 1f)).toInt()
        return x to y
    }

    fun percentFromOffsetPx(
        containerW: Int,
        containerH: Int,
        panelW: Int,
        panelH: Int,
        insetLeft: Int,
        insetTop: Int,
        insetRight: Int,
        insetBottom: Int,
        offsetX: Float,
        offsetY: Float,
    ): QuickPanelPosition {
        val minX = insetLeft.coerceAtLeast(0).toFloat()
        val maxX = (containerW - insetRight - panelW).coerceAtLeast(insetLeft.coerceAtLeast(0)).toFloat()
        val minY = insetTop.coerceAtLeast(0).toFloat()
        val maxY = (containerH - insetBottom - panelH).coerceAtLeast(insetTop.coerceAtLeast(0)).toFloat()
        val spanX = (maxX - minX).coerceAtLeast(1f)
        val spanY = (maxY - minY).coerceAtLeast(1f)
        return QuickPanelPosition(
            xPercent = ((offsetX - minX) / spanX).coerceIn(0f, 1f),
            yPercent = ((offsetY - minY) / spanY).coerceIn(0f, 1f),
        )
    }
}
