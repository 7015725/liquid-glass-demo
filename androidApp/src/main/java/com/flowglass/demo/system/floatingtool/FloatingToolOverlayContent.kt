package com.flowglass.demo.system.floatingtool

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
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
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.CommandGlyph
import com.flowglass.demo.ui.Corners
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.ui.MotionTokens
import com.flowglass.demo.ui.Palette
import com.flowglass.demo.ui.T
import com.flowglass.demo.ui.Type
import com.flowglass.engine.FloatingToolButton
import com.flowglass.engine.FloatingToolLayout
import com.flowglass.engine.FloatingToolSpec
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlin.math.min

/**
 * Shared renderer for both the live floating overlay window and the in-editor live preview.
 *
 * Dragging is handled at the native `OverlayDragContainer` layer using screen-space `rawX/rawY`
 * coordinates so moving the window never creates feedback oscillation. Compose buttons stay
 * focused purely on crisp tap / long-press detection, which is automatically cancelled by Android
 * (`ACTION_CANCEL`) the moment `OverlayDragContainer` intercepts a drag.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FloatingToolOverlayContent(
    spec: FloatingToolSpec,
    previewMode: Boolean = false,
    onTapButton: (FloatingToolButton) -> Unit = {},
    onLongPressButton: (FloatingToolButton) -> Unit = {},
) {
    val clean = spec.sanitized()
    val palette = resolveToolPalette(clean.appearance.style)
    val opacity = (clean.appearance.opacityPercent / 100f).coerceIn(0.3f, 1f)
    val isTranslucent = clean.appearance.style == "translucent"
    val surfaceAlpha = if (isTranslucent) (opacity * 0.86f).coerceIn(0.36f, 0.94f) else opacity
    val containerBg = palette.card.copy(alpha = surfaceAlpha)
    // Soft hairline highlight/border matching MIUIX elevated floating surfaces (never heavy black wireframe)
    val isDarkPalette = when (clean.appearance.style) {
        "dark" -> true
        "light" -> false
        else -> C.dark
    }
    val containerBorder = if (isDarkPalette) {
        Color.White.copy(alpha = 0.10f)
    } else {
        Color.Black.copy(alpha = 0.06f)
    }
    val containerShape = containerShapeFor(clean.appearance.cornerStyle)
    val buttonShape = buttonShapeFor(clean.appearance.cornerStyle)
    val metrics = metricsFor(clean.appearance.size, clean.appearance.showLabel)
    val accent = accentColorFor(palette, clean.appearance.accentTone)
    val haptic = LocalHapticFeedback.current

    val isHorizontal = clean.layout == FloatingToolLayout.HORIZONTAL
    val outerPaddingH = if (clean.appearance.showDragHandle) 8.dp else 8.dp
    val outerPaddingV = if (clean.appearance.showDragHandle) 6.dp else 6.dp

    Box(
        Modifier
            .shadow(
                elevation = if (previewMode) 8.dp else 12.dp,
                shape = containerShape,
                ambientColor = Color.Black.copy(alpha = if (isDarkPalette) 0.45f else 0.14f),
                spotColor = Color.Black.copy(alpha = if (isDarkPalette) 0.55f else 0.18f),
            )
            .clip(containerShape)
            .background(containerBg)
            .border(0.75.dp, containerBorder, containerShape)
            .padding(horizontal = outerPaddingH, vertical = outerPaddingV)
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
                            previewMode = previewMode,
                            onTap = { onTapButton(btn) },
                            onLongPress = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onLongPressButton(btn)
                            },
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
                                previewMode = previewMode,
                                onTap = { onTapButton(btn) },
                                onLongPress = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onLongPressButton(btn)
                                },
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
                                        previewMode = previewMode,
                                        onTap = { onTapButton(btn) },
                                        onLongPress = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onLongPressButton(btn)
                                        },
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
    previewMode: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    val (bg, iconFg, labelFg) = buttonColorsFor(palette, accent, button.tone)
    val fallbackIc = runCatching { Ic.valueOf(button.fallbackIc) }.getOrDefault(Ic.Bolt)
    val label = button.label.ifBlank { "按钮" }
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = tween(durationMillis = MotionTokens.FloatingToolPressMs),
        label = "floatingBtnScale",
    )

    val gestureModifier = if (!previewMode) {
        Modifier.pointerInput(button.id) {
            detectTapGestures(
                onPress = {
                    pressed = true
                    try {
                        tryAwaitRelease()
                    } finally {
                        pressed = false
                    }
                },
                onTap = { onTap() },
                onLongPress = { onLongPress() },
            )
        }
    } else {
        Modifier
    }

    Box(
        Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bg)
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
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                CommandGlyph(
                    iconId = button.iconId,
                    fallback = fallbackIc,
                    color = iconFg,
                    size = metrics.iconSize,
                )
                T(
                    text = label,
                    size = Type.Caption,
                    weight = FontWeight.Medium,
                    color = labelFg,
                    maxLines = 1,
                    modifier = Modifier.widthIn(max = metrics.maxLabelWidth),
                )
            }
        } else {
            CommandGlyph(
                iconId = button.iconId,
                fallback = fallbackIc,
                color = iconFg,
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
        padH = if (showLabel) 10.dp else 10.dp,
        padV = if (showLabel) 7.dp else 9.dp,
        gap = 5.dp,
        maxLabelWidth = 76.dp,
    )
}

private fun resolveToolPalette(style: String): Palette = when (style) {
    "light" -> AppStyle.current.palette(dark = false)
    "dark" -> AppStyle.current.palette(dark = true)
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

private fun buttonColorsFor(palette: Palette, accent: Color, tone: String): Triple<Color, Color, Color> = when (tone) {
    "primary" -> Triple(palette.primarySoft, accent, accent)
    "good" -> Triple(palette.goodSoft, palette.goodText, palette.goodText)
    "warn" -> Triple(palette.warnSoft, palette.warnText, palette.warnText)
    "bad" -> Triple(palette.badSoft, palette.bad, palette.bad)
    else -> Triple(palette.tonal, accent, palette.onSurface)
}
