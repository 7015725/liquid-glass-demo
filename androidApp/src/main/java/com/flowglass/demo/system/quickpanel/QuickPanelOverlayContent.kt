package com.flowglass.demo.system.quickpanel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandGlyph
import com.flowglass.demo.ui.Corners
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.ui.LineIcon
import com.flowglass.demo.ui.T
import com.flowglass.demo.ui.Type
import com.flowglass.demo.ui.UiStyle
import com.kyant.shapes.RoundedRectangle

internal fun resolveQuickPanelIc(name: String?, default: Ic = Ic.Grid): Ic =
    name?.let { runCatching { Ic.valueOf(it) }.getOrNull() } ?: default

/**
 * Full-screen floating overlay container that positions the Quick Panel card according to
 * [preset.position] inside the safe area and follows the active Miuix / Liquid Glass theme.
 */
@Composable
internal fun QuickPanelOverlayContent(
    preset: QuickPanelPreset,
    commandsById: Map<Long, Cmd>,
    onTriggerSlot: (QuickPanelSlot) -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val layoutDir = LocalLayoutDirection.current
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val marginPx = with(density) { 12.dp.roundToPx() }
    val insetLeft = with(density) { safe.calculateLeftPadding(layoutDir).roundToPx() } + marginPx
    val insetRight = with(density) { safe.calculateRightPadding(layoutDir).roundToPx() } + marginPx
    val insetTop = with(density) { safe.calculateTopPadding().roundToPx() } + marginPx
    val insetBottom = with(density) { safe.calculateBottomPadding().roundToPx() } + marginPx

    var panelSize by remember { mutableStateOf(IntSize.Zero) }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(if (preset.behavior.dimBackdrop) C.ScrimSubtle else Color.Transparent)
            .testTag("quick-panel-backdrop")
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        val containerW = constraints.maxWidth
        val containerH = constraints.maxHeight
        val widthFraction = (preset.behavior.widthPercent.coerceIn(
            QuickPanelBehavior.MIN_WIDTH_PERCENT,
            QuickPanelBehavior.MAX_WIDTH_PERCENT,
        ) / 100f)
        val targetWidth = (maxWidth * widthFraction).coerceIn(220.dp, 460.dp)
        val estimatedW = if (panelSize.width > 0) panelSize.width else with(density) { targetWidth.roundToPx() }
        val estimatedH = if (panelSize.height > 0) panelSize.height else estimatedW
        val (offsetX, offsetY) = QuickPanelLayoutMath.computeOffsetPx(
            containerW = containerW,
            containerH = containerH,
            panelW = estimatedW,
            panelH = estimatedH,
            insetLeft = insetLeft,
            insetTop = insetTop,
            insetRight = insetRight,
            insetBottom = insetBottom,
            xPercent = preset.position.xPercent,
            yPercent = preset.position.yPercent,
        )

        val panelShape = RoundedRectangle(Corners.Card)
        val panelBg = if (AppStyle.current.usesGlassBackdrop) C.Card.copy(alpha = 0.94f) else C.Card
        val slots = remember(preset) { preset.visibleSlots() }
        val span = preset.grid.span
        val compact = span >= 4
        val cellGap = if (span >= 5) 5.dp else 6.dp

        Column(
            Modifier
                .offset { IntOffset(offsetX, offsetY) }
                .width(targetWidth)
                .onSizeChanged { panelSize = it }
                .shadow(elevation = 16.dp, shape = panelShape)
                .clip(panelShape)
                .background(panelBg)
                .border(1.dp, C.Divider, panelShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("quick-panel-card"),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CommandGlyph(
                    iconId = preset.iconId,
                    fallback = resolveQuickPanelIc(preset.fallbackIc, Ic.Grid),
                    color = C.OnSurfaceVar,
                    size = 20.dp,
                )
                Spacer(Modifier.width(8.dp))
                T(
                    preset.name,
                    Type.CardTitle,
                    FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedRectangle(Corners.Md))
                        .clickable(role = Role.Button, onClick = onDismiss)
                        .semantics { contentDescription = "关闭快捷面板" },
                    contentAlignment = Alignment.Center,
                ) {
                    LineIcon(Ic.Close, C.Muted, 16.dp)
                }
            }
            Spacer(Modifier.height(8.dp))

            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(cellGap),
            ) {
                for (rowIdx in 0 until span) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(cellGap),
                    ) {
                        for (colIdx in 0 until span) {
                            val slot = slots[rowIdx * span + colIdx]
                            QuickPanelGridCell(
                                slot = slot,
                                boundCmd = if (slot.isBound) commandsById[slot.cmdId] else null,
                                compact = compact,
                                veryCompact = span >= 5,
                                showLabels = preset.behavior.showLabels,
                                onClick = { onTriggerSlot(slot) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickPanelGridCell(
    slot: QuickPanelSlot,
    boundCmd: Cmd?,
    compact: Boolean,
    veryCompact: Boolean,
    showLabels: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedRectangle(Corners.Md)
    val missing = slot.isBound && boundCmd == null
    val tileHeight = when {
        veryCompact && !showLabels -> 44.dp
        veryCompact -> 54.dp
        compact && !showLabels -> 50.dp
        compact -> 64.dp
        !showLabels -> 56.dp
        else -> 72.dp
    }
    val iconSize = if (compact) 20.dp else 24.dp
    val displayTitle = when {
        !slot.isBound -> ""
        missing -> slot.label.ifBlank { "已删除" }
        slot.label.isNotBlank() -> slot.label
        else -> boundCmd?.title.orEmpty()
    }
    val resolvedIconId = slot.iconId ?: boundCmd?.iconId
    val resolvedFallback = slot.fallbackIc?.let { resolveQuickPanelIc(it, Ic.Tap) }
        ?: boundCmd?.ic
        ?: Ic.Tap
    val containerColor = when {
        !slot.isBound -> C.Field.copy(alpha = 0.45f)
        missing -> C.Field
        else -> C.Tonal
    }
    val iconColor = when {
        missing -> C.Muted
        else -> C.OnSurface
    }
    val textColor = when {
        missing -> C.Muted
        else -> C.OnSurface
    }

    Box(
        modifier
            .height(tileHeight)
            .clip(shape)
            .background(containerColor)
            .then(
                if (slot.isBound) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier.border(1.dp, C.Divider, shape)
                },
            )
            .semantics {
                if (displayTitle.isNotEmpty()) contentDescription = displayTitle
            }
            .testTag("quick-panel-slot-${slot.index}"),
        contentAlignment = Alignment.Center,
    ) {
        if (slot.isBound) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (veryCompact) 4.dp else 6.dp, vertical = 4.dp),
            ) {
                CommandGlyph(
                    iconId = resolvedIconId,
                    fallback = resolvedFallback,
                    color = iconColor,
                    size = iconSize,
                )
                if (showLabels && displayTitle.isNotEmpty()) {
                    Spacer(Modifier.height(if (veryCompact) 2.dp else 4.dp))
                    T(
                        displayTitle,
                        Type.Caption,
                        color = textColor,
                        maxLines = if (compact) 1 else 2,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            Box(
                Modifier
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(C.Muted.copy(alpha = 0.28f)),
            )
        }
    }
}
