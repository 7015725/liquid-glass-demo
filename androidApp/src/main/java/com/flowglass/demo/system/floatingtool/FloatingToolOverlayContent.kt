package com.flowglass.demo.system.floatingtool

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.CommandGlyph
import com.flowglass.demo.ui.Corners
import com.flowglass.demo.ui.DarkPalette
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.ui.LightPalette
import com.flowglass.demo.ui.Palette
import com.flowglass.demo.ui.T
import com.flowglass.demo.ui.Type
import com.flowglass.engine.FloatingToolButton
import com.flowglass.engine.FloatingToolLayout
import com.flowglass.engine.FloatingToolSpec
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.hypot
import kotlin.math.min

/**
 * Shared renderer for both the live floating overlay window and the in-editor live preview.
 *
 * Gesture separation:
 * - Dragging the floating container background (or optional drag handle) moves the window.
 * - Tapping / long-pressing any button triggers its tap / long-press actions, and dragging past
 *   touch slop while pressing a button smoothly transitions into window drag so the user is never
 *   stuck even on a compact single-button tool.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FloatingToolOverlayContent(
    spec: FloatingToolSpec,
    previewMode: Boolean = false,
    onTapButton: (FloatingToolButton) -> Unit = {},
    onLongPressButton: (FloatingToolButton) -> Unit = {},
    onDragBy: (dx: Float, dy: Float) -> Unit = { _, _ -> },
    onDragEnd: () -> Unit = {},
) {
    val clean = spec.sanitized()
    val palette = resolveToolPalette(clean.appearance.style)
    val opacity = (clean.appearance.opacityPercent / 100f).coerceIn(0.3f, 1f)
    val surfaceAlpha = if (clean.appearance.style == "translucent") (opacity * 0.82f).coerceIn(0.28f, 0.92f) else opacity
    val containerBg = palette.card.copy(alpha = surfaceAlpha)
    val containerBorder = palette.divider.copy(alpha = 0.85f)
    val containerShape = containerShapeFor(clean.appearance.cornerStyle)
    val buttonShape = buttonShapeFor(clean.appearance.cornerStyle)
    val metrics = metricsFor(clean.appearance.size, clean.appearance.showLabel)
    val accent = accentColorFor(palette, clean.appearance.accentTone)
    val draggable = !previewMode && clean.behavior.draggable
    val haptic = LocalHapticFeedback.current

    val containerDragModifier = if (draggable) {
        Modifier.pointerInput(clean.behavior.draggable) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var prevX = down.position.x
                var prevY = down.position.y
                var dragging = false
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        if (dragging) onDragEnd()
                        break
                    }
                    val dx = change.position.x - prevX
                    val dy = change.position.y - prevY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) >= viewConfiguration.touchSlop) {
                        dragging = true
                    }
                    if (dragging) {
                        change.consume()
                        onDragBy(dx, dy)
                    }
                    prevX = change.position.x
                    prevY = change.position.y
                }
            }
        }
    } else {
        Modifier
    }

    val isHorizontal = clean.layout == FloatingToolLayout.HORIZONTAL
    val outerPadding = if (clean.appearance.showDragHandle) 8.dp else 6.dp

    Box(
        Modifier
            .clip(containerShape)
            .background(containerBg)
            .border(1.dp, containerBorder, containerShape)
            .then(containerDragModifier)
            .padding(outerPadding)
            .testTag("floating-tool-container"),
    ) {
        if (isHorizontal) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(metrics.gap),
            ) {
                if (clean.appearance.showDragHandle) {
                    DragGrip(vertical = true, color = palette.muted)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(metrics.gap),
                    verticalArrangement = Arrangement.spacedBy(metrics.gap),
                    modifier = Modifier.widthIn(max = 320.dp),
                ) {
                    clean.buttons.forEach { btn ->
                        FloatingToolButtonView(
                            button = btn,
                            palette = palette,
                            accent = accent,
                            shape = buttonShape,
                            metrics = metrics,
                            showLabel = clean.appearance.showLabel,
                            draggable = draggable,
                            previewMode = previewMode,
                            onTap = { onTapButton(btn) },
                            onLongPress = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onLongPressButton(btn)
                            },
                            onDragBy = onDragBy,
                            onDragEnd = onDragEnd,
                        )
                    }
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(metrics.gap),
            ) {
                if (clean.appearance.showDragHandle) {
                    DragGrip(vertical = false, color = palette.muted)
                }
                when (clean.layout) {
                    FloatingToolLayout.VERTICAL -> {
                        clean.buttons.forEach { btn ->
                            FloatingToolButtonView(
                                button = btn,
                                palette = palette,
                                accent = accent,
                                shape = buttonShape,
                                metrics = metrics,
                                showLabel = clean.appearance.showLabel,
                                draggable = draggable,
                                previewMode = previewMode,
                                onTap = { onTapButton(btn) },
                                onLongPress = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onLongPressButton(btn)
                                },
                                onDragBy = onDragBy,
                                onDragEnd = onDragEnd,
                            )
                        }
                    }
                    FloatingToolLayout.GRID -> {
                        val cols = min(clean.buttons.size.coerceAtLeast(1), clean.columns)
                        clean.buttons.chunked(cols).forEach { rowButtons ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(metrics.gap),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                rowButtons.forEach { btn ->
                                    FloatingToolButtonView(
                                        button = btn,
                                        palette = palette,
                                        accent = accent,
                                        shape = buttonShape,
                                        metrics = metrics,
                                        showLabel = clean.appearance.showLabel,
                                        draggable = draggable,
                                        previewMode = previewMode,
                                        onTap = { onTapButton(btn) },
                                        onLongPress = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onLongPressButton(btn)
                                        },
                                        onDragBy = onDragBy,
                                        onDragEnd = onDragEnd,
                                    )
                                }
                            }
                        }
                    }
                    FloatingToolLayout.HORIZONTAL -> Unit
                }
            }
        }
    }
}

@Composable
private fun DragGrip(vertical: Boolean, color: Color) {
    val dotColor = color.copy(alpha = 0.55f)
    if (vertical) {
        Column(
            Modifier.padding(horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            repeat(3) {
                Box(Modifier.size(3.dp).clip(CircleShape).background(dotColor))
            }
        }
    } else {
        Row(
            Modifier.padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) {
                Box(Modifier.size(3.dp).clip(CircleShape).background(dotColor))
            }
        }
    }
}

@Composable
private fun FloatingToolButtonView(
    button: FloatingToolButton,
    palette: Palette,
    accent: Color,
    shape: Shape,
    metrics: ToolMetrics,
    showLabel: Boolean,
    draggable: Boolean,
    previewMode: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onDragBy: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val (bg, fg) = buttonColorsFor(palette, accent, button.tone)
    val fallbackIc = runCatching { Ic.valueOf(button.fallbackIc) }.getOrDefault(Ic.Bolt)
    val label = button.label.ifBlank { "按钮" }

    val gestureModifier = if (!previewMode) {
        Modifier.pointerInput(button.id, draggable) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var prevX = down.position.x
                var prevY = down.position.y
                var totalDx = 0f
                var totalDy = 0f
                var dragging = false
                var longPressed = false
                var up = false
                val slop = viewConfiguration.touchSlop
                val longPressMs = viewConfiguration.longPressTimeoutMillis

                val beforeLongPress = withTimeoutOrNull(longPressMs) {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            up = true
                            break
                        }
                        val dx = change.position.x - prevX
                        val dy = change.position.y - prevY
                        totalDx += dx
                        totalDy += dy
                        if (draggable && !dragging && hypot(totalDx.toDouble(), totalDy.toDouble()) >= slop) {
                            dragging = true
                        }
                        if (dragging) {
                            change.consume()
                            onDragBy(dx, dy)
                        }
                        prevX = change.position.x
                        prevY = change.position.y
                    }
                }

                if (beforeLongPress == null && !dragging && !up) {
                    longPressed = true
                    onLongPress()
                    // Drain until finger lifts.
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                    }
                } else if (up && !dragging && !longPressed) {
                    onTap()
                } else if (dragging) {
                    onDragEnd()
                }
            }
        }
    } else {
        Modifier
    }

    Box(
        Modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, palette.divider.copy(alpha = 0.6f), shape)
            .then(gestureModifier)
            .padding(horizontal = metrics.padH, vertical = metrics.padV)
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .testTag("floating-tool-btn-${button.id}"),
        contentAlignment = Alignment.Center,
    ) {
        if (showLabel) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                CommandGlyph(
                    iconId = button.iconId,
                    fallback = fallbackIc,
                    color = fg,
                    size = metrics.iconSize,
                )
                T(
                    text = label,
                    size = Type.Caption,
                    weight = FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                    modifier = Modifier.widthIn(max = metrics.maxLabelWidth),
                )
            }
        } else {
            CommandGlyph(
                iconId = button.iconId,
                fallback = fallbackIc,
                color = fg,
                size = metrics.iconSize,
            )
        }
    }
}

private data class ToolMetrics(
    val iconSize: Dp,
    val padH: Dp,
    val padV: Dp,
    val gap: Dp,
    val maxLabelWidth: Dp,
)

private fun metricsFor(size: String, showLabel: Boolean): ToolMetrics = when (size) {
    "compact" -> ToolMetrics(
        iconSize = 16.dp,
        padH = if (showLabel) 8.dp else 9.dp,
        padV = if (showLabel) 6.dp else 9.dp,
        gap = 5.dp,
        maxLabelWidth = 64.dp,
    )
    "large" -> ToolMetrics(
        iconSize = 24.dp,
        padH = if (showLabel) 14.dp else 14.dp,
        padV = if (showLabel) 10.dp else 14.dp,
        gap = 8.dp,
        maxLabelWidth = 88.dp,
    )
    else -> ToolMetrics(
        iconSize = 20.dp,
        padH = if (showLabel) 11.dp else 11.dp,
        padV = if (showLabel) 8.dp else 11.dp,
        gap = 6.dp,
        maxLabelWidth = 76.dp,
    )
}

private fun resolveToolPalette(style: String): Palette = when (style) {
    "light" -> LightPalette
    "dark" -> DarkPalette
    else -> C.palette
}

private fun containerShapeFor(cornerStyle: String): Shape = when (cornerStyle) {
    "pill" -> Capsule()
    "square" -> RoundedRectangle(Corners.Md)
    else -> RoundedRectangle(Corners.Card)
}

private fun buttonShapeFor(cornerStyle: String): Shape = when (cornerStyle) {
    "pill" -> Capsule()
    else -> RoundedRectangle(Corners.Md)
}

private fun accentColorFor(palette: Palette, tone: String): Color = when (tone) {
    "good" -> palette.good
    "warn" -> palette.warnText
    "bad" -> palette.bad
    else -> palette.primary
}

private fun buttonColorsFor(palette: Palette, accent: Color, tone: String): Pair<Color, Color> = when (tone) {
    "primary" -> palette.primarySoft to accent
    "good" -> palette.goodSoft to palette.goodText
    "warn" -> palette.warnSoft to palette.warnText
    "bad" -> palette.badSoft to palette.bad
    else -> palette.tonal to palette.onSurface
}
