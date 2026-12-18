package com.flowglass.demo.liquid

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.ui.CouiSlider
import com.flowglass.demo.ui.spatial
import com.flowglass.demo.ui.themedBlur
import com.flowglass.demo.ui.themedLensX
import com.flowglass.demo.ui.themedLensY
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Slider

/**
 * Glass slider for percentage/range parameters.
 *
 * The whole track is draggable (not just the thumb): pointer position maps directly to the value,
 * which is what a settings slider is expected to do. The thumb refracts the track and the page
 * behind it while pressed; without a backdrop it falls back to a solid thumb.
 */
@Composable
fun LiquidSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    tag: String? = null,
) {
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
            Slider(
                value = value,
                onValueChange = onValueChange,
                modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .then(if (tag != null) Modifier.testTag(tag) else Modifier),
                valueRange = valueRange,
            )
            return
        }
        UiStyle.COUI -> {
            CouiSlider(
                value = value,
                onValueChange = onValueChange,
                valueRange = valueRange,
                modifier = modifier,
                tag = tag,
            )
            return
        }
        UiStyle.GLASS -> Unit
    }
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val progressOf = { v: Float -> ((v - valueRange.start) / span).fastCoerceIn(0f, 1f) }
    val trackBackdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr

    // Local value tracks the finger during a drag; the external value wins when idle.
    var current by remember { mutableFloatStateOf(value) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(value, dragging) {
        if (!dragging) current = value
    }
    val press by animateFloatAsState(if (dragging) 1f else 0f, spatial(), label = "sliderPress")

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(current, valueRange, 0)
                setProgress { target ->
                    val next = target.coerceIn(valueRange)
                    current = next
                    onValueChange(next)
                    true
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackWidthPx = constraints.maxWidth.toFloat()
        fun valueAt(x: Float): Float {
            if (trackWidthPx <= 0f) return valueRange.start
            val fraction = (x / trackWidthPx).fastCoerceIn(0f, 1f)
            return (if (isLtr) valueRange.start + span * fraction else valueRange.endInclusive - span * fraction)
        }

        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                // Drag anywhere on the track; a plain tap also jumps to the tapped position.
                .pointerInput(trackWidthPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        dragging = true
                        val next = valueAt(down.position.x)
                        current = next
                        onValueChange(next)
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val updated = valueAt(change.position.x)
                            current = updated
                            onValueChange(updated)
                            change.consume()
                        }
                        dragging = false
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            // Track and fill are recorded so the thumb can refract them as one layer.
            Box(Modifier.fillMaxWidth().height(6.dp).layerBackdrop(trackBackdrop)) {
                Box(Modifier.fillMaxWidth().height(6.dp).clip(Capsule()).background(C.ToggleTrack))
                Box(
                    Modifier
                        .height(6.dp)
                        .clip(Capsule())
                        .background(C.Primary)
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            val width = (constraints.maxWidth * progressOf(current))
                                .fastRoundToInt()
                                .coerceIn(0, constraints.maxWidth)
                            layout(width, placeable.height) { placeable.place(0, 0) }
                        },
                )
            }

            val thumbWidthPx = with(density) { 40.dp.toPx() }
            val thumbTravel = (trackWidthPx - thumbWidthPx).coerceAtLeast(0f)
            val thumbOffset = (progressOf(current) * thumbTravel).roundToInt()
            val thumbModifier = Modifier
                .offset { IntOffset(if (isLtr) thumbOffset else (thumbTravel - thumbOffset).roundToInt(), 0) }
                .size(40.dp, 24.dp)

            if (backdrop != null) {
                Box(
                    thumbModifier
                        .graphicsLayer {
                            val s = lerp(1f, 1.08f, press)
                            scaleX = s; scaleY = s
                        }
                        .drawBackdrop(
                            backdrop = rememberCombinedBackdrop(
                                backdrop,
                                rememberBackdrop(trackBackdrop) { draw ->
                                    scale(lerp(2f / 3f, 1f, press), lerp(0f, 1f, press)) { draw() }
                                },
                            ),
                            shape = { Capsule() },
                            effects = {
                                blur(themedBlur(6.dp.toPx() * (1f - press)))
                                lens(
                                    themedLensX(10.dp.toPx() * press),
                                    themedLensY(14.dp.toPx() * press),
                                    chromaticAberration = true,
                                )
                            },
                            highlight = {
                                if (press <= 0f) null else Highlight.Ambient.copy(alpha = press)
                            },
                            shadow = { Shadow(radius = 4.dp, color = C.ToggleShadow) },
                            innerShadow = {
                                if (press <= 0f) null else InnerShadow(radius = 4.dp * press, alpha = press)
                            },
                            onDrawSurface = { drawRect(C.ToggleThumb.copy(alpha = 1f - press)) },
                        ),
                )
            } else {
                // No refraction host: a plain thumb with an edge still reads as a control.
                Box(
                    thumbModifier
                        .clip(Capsule())
                        .background(C.ToggleThumb)
                        .border(1.dp, C.Divider, Capsule()),
                )
            }
        }
    }
}
