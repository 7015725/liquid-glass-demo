package com.flowglass.demo.liquid

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.flowglass.demo.ui.C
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
import kotlinx.coroutines.flow.collectLatest

/**
 * Glass slider for percentage/range parameters. The thumb refracts the track and the page behind
 * it while pressed; without a backdrop (outside a glass host) it falls back to a solid thumb so
 * the control never draws an empty refraction.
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
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val progressOf = { v: Float -> ((v - valueRange.start) / span).fastCoerceIn(0f, 1f) }
    val trackBackdrop = rememberLayerBackdrop()

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, 0)
                setProgress { target ->
                    onValueChange(target.coerceIn(valueRange))
                    true
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackWidth = constraints.maxWidth
        val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
        val animationScope = rememberCoroutineScope()
        var didDrag by remember { mutableStateOf(false) }
        val drag = remember(animationScope) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = value,
                valueRange = valueRange,
                visibilityThreshold = span / 100f,
                initialScale = 1f,
                pressedScale = 1.5f,
                onDragStarted = {},
                onDragStopped = { if (didDrag) onValueChange(targetValue) },
                onDrag = { _, dragAmount ->
                    if (!didDrag) didDrag = dragAmount.x != 0f
                    val delta = span * (dragAmount.x / trackWidth)
                    onValueChange(
                        (if (isLtr) targetValue + delta else targetValue - delta).coerceIn(valueRange),
                    )
                },
            )
        }
        LaunchedEffect(drag) {
            snapshotFlow { value }.collectLatest { latest ->
                if (drag.targetValue != latest) drag.updateValue(latest)
            }
        }

        Box(Modifier.layerBackdrop(trackBackdrop)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(Capsule())
                    .background(C.ToggleTrack)
                    .pointerInput(animationScope) {
                        detectTapGestures { position ->
                            val delta = span * (position.x / trackWidth)
                            val target = (if (isLtr) valueRange.start + delta else valueRange.endInclusive - delta)
                                .coerceIn(valueRange)
                            drag.animateToValue(target)
                            onValueChange(target)
                        }
                    },
            )
            Box(
                Modifier
                    .height(6.dp)
                    .clip(Capsule())
                    .background(C.Primary)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val width = (constraints.maxWidth * drag.progress).fastRoundToInt()
                        layout(width, placeable.height) { placeable.place(0, 0) }
                    },
            )
        }

        val thumbModifier = Modifier
            .graphicsLayer {
                translationX = (-size.width / 2f + trackWidth * drag.progress)
                    .fastCoerceIn(-size.width / 4f, trackWidth - size.width * 3f / 4f) * if (isLtr) 1f else -1f
            }
            .then(drag.modifier)

        if (backdrop != null) {
            Box(
                thumbModifier
                    .drawBackdrop(
                        backdrop = rememberCombinedBackdrop(
                            backdrop,
                            rememberBackdrop(trackBackdrop) { draw ->
                                val p = drag.pressProgress
                                scale(lerp(2f / 3f, 1f, p), lerp(0f, 1f, p)) { draw() }
                            },
                        ),
                        shape = { Capsule() },
                        effects = {
                            val p = drag.pressProgress
                            blur(themedBlur(6.dp.toPx() * (1f - p)))
                            lens(
                                themedLensX(10.dp.toPx() * p),
                                themedLensY(14.dp.toPx() * p),
                                chromaticAberration = true,
                            )
                        },
                        highlight = {
                            val p = drag.pressProgress
                            if (p <= 0f) null else Highlight.Ambient.copy(alpha = p)
                        },
                        shadow = { Shadow(radius = 4.dp, color = C.ToggleShadow) },
                        innerShadow = {
                            val p = drag.pressProgress
                            if (p <= 0f) null else InnerShadow(radius = 4.dp * p, alpha = p)
                        },
                        layerBlock = {
                            scaleX = drag.scaleX
                            scaleY = drag.scaleY
                        },
                        onDrawSurface = { drawRect(C.ToggleThumb.copy(alpha = 1f - drag.pressProgress)) },
                    )
                    .size(40.dp, 24.dp),
            )
        } else {
            // No refraction host: a plain thumb with an edge still reads as a control.
            Box(
                thumbModifier
                    .size(40.dp, 24.dp)
                    .clip(Capsule())
                    .background(C.ToggleThumb)
                    .border(1.dp, C.Divider, Capsule()),
            )
        }
    }
}
