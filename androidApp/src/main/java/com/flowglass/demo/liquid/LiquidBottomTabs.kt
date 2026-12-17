// Adapted from Kyant0/AndroidLiquidGlass (Apache-2.0): components/LiquidBottomTabs.kt
package com.flowglass.demo.liquid

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.flowglass.demo.ui.displayCutoutHorizontalPadding
import com.flowglass.demo.ui.glassFill
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.GlassHighlight
import com.flowglass.demo.ui.GlassTokens
import com.flowglass.demo.ui.glassEffects
import com.flowglass.demo.ui.glassFallbackRim
import com.flowglass.demo.ui.glassInnerPanel
import com.flowglass.demo.ui.themedBlur
import com.flowglass.demo.ui.themedLensX
import com.flowglass.demo.ui.themedLensY
import com.flowglass.demo.ui.themedVibrancy
import com.flowglass.demo.ui.chromeShadow
import com.kyant.shapes.Capsule
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

@Composable
fun LiquidBottomTabs(
    selectedTabIndex: () -> Int,
    onTabSelected: (index: Int) -> Unit,
    backdrop: Backdrop,
    tabsCount: Int,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val accentColor = C.NavAccent
    val containerColor = C.NavSurface

    val tabsBackdrop = rememberLayerBackdrop()
    val currentSelectedTabIndex by rememberUpdatedState(selectedTabIndex)
    val currentOnTabSelected by rememberUpdatedState(onTabSelected)

    BoxWithConstraints(
        modifier.displayCutoutHorizontalPadding(),
        contentAlignment = Alignment.CenterStart
    ) {
        val density = LocalDensity.current
        val tabWidth = with(density) {
            (constraints.maxWidth.toFloat() - 8f.dp.toPx()) / tabsCount
        }

        val offsetAnimation = remember { Animatable(0f) }
        val panelOffset by remember(density, constraints.maxWidth) {
            derivedStateOf {
                val fraction = (offsetAnimation.value / constraints.maxWidth).fastCoerceIn(-1f, 1f)
                with(density) {
                    4f.dp.toPx() * fraction.sign * EaseOut.transform(abs(fraction))
                }
            }
        }

        val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
        val animationScope = rememberCoroutineScope()
        val dampedDragAnimation = remember(animationScope, tabsCount) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = currentSelectedTabIndex().toFloat(),
                valueRange = 0f..(tabsCount - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 78f / 56f,
                onDragStarted = {},
                onDragStopped = {},
                onDrag = { _, _ -> },
            )
        }
        // External navigation only moves the glass; never turn it into a user selection.
        LaunchedEffect(dampedDragAnimation) {
            snapshotFlow { currentSelectedTabIndex() }
                .collectLatest { index ->
                    if (dampedDragAnimation.targetValue != index.toFloat()) {
                        dampedDragAnimation.animateToValue(index.toFloat())
                    }
                }
        }

        val interactiveHighlight = remember(animationScope, dampedDragAnimation, tabWidth, isLtr, density, constraints.maxWidth) {
            InteractiveHighlight(
                animationScope = animationScope,
                position = { size, offset ->
                    Offset(
                        if (isLtr) (dampedDragAnimation.value + 0.5f) * tabWidth + panelOffset
                        else size.width - (dampedDragAnimation.value + 0.5f) * tabWidth + panelOffset,
                        size.height / 2f
                    )
                }
            )
        }

        // Listen on the interactive row so a tap on the indicator can still reach its tab.
        val dragInput = Modifier.pointerInput(dampedDragAnimation, tabWidth, isLtr) {
            var startIndex: Int? = null
            var distance = Offset.Zero
            var dragging = false
            fun target(from: Int): Float =
                (from + distance.x / tabWidth * if (isLtr) 1f else -1f)
                    .fastCoerceIn(0f, (tabsCount - 1).toFloat())
            fun finish(completed: Boolean) {
                val from = startIndex ?: return
                startIndex = null
                val selected = currentSelectedTabIndex()
                val next = if (completed && dragging && from == selected) target(from).fastRoundToInt() else selected
                dampedDragAnimation.animateToValue(next.toFloat())
                animationScope.launch { offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f)) }
                if (next != selected) currentOnTabSelected(next)
            }
            inspectDragGestures(
                onDragStart = { down ->
                    val inset = 4.dp.toPx()
                    val x = dampedDragAnimation.value * tabWidth
                    val left = panelOffset + if (isLtr) inset + x else size.width - inset - x - tabWidth
                    if (tabWidth > 0f && down.position.x in left..(left + tabWidth) &&
                        down.position.y in inset..(size.height - inset)) {
                        startIndex = currentSelectedTabIndex()
                        distance = Offset.Zero
                        dragging = false
                        dampedDragAnimation.press()
                    }
                },
                onDragEnd = { finish(completed = true) },
                onDragCancel = { finish(completed = false) },
            ) { change, amount ->
                val from = startIndex
                if (from != null && from == currentSelectedTabIndex()) {
                    distance += amount
                    if (abs(distance.x) >= viewConfiguration.touchSlop && abs(distance.x) > abs(distance.y)) {
                        dragging = true
                    }
                    if (dragging) {
                        // Claim only horizontal movement; leave taps to the selectable tab.
                        change.consume()
                        dampedDragAnimation.updateValue(target(from))
                        val offset = distance.x
                        animationScope.launch { offsetAnimation.snapTo(offset) }
                    }
                }
            }
        }

        Row(
            Modifier
                .selectableGroup()
                .then(dragInput)
                .graphicsLayer {
                    translationX = panelOffset
                }
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { Capsule() },
                    effects = {
                        glassEffects(GlassTokens.BarBlur, 24.dp, 24.dp)
                    },
                    highlight = { GlassHighlight.Panel },
                    innerShadow = { glassInnerPanel() },
                    layerBlock = {
                        val progress = dampedDragAnimation.pressProgress
                        val scale = lerp(1f, 1f + 16f.dp.toPx() / size.width, progress)
                        scaleX = scale
                        scaleY = scale
                    },
                    shadow = { chromeShadow(24.dp) },
                    onDrawSurface = { drawRect(glassFill(containerColor)) }
                )
                .glassFallbackRim(Capsule())
                .then(interactiveHighlight.modifier)
                .then(interactiveHighlight.gestureModifier)
                .heightIn(min = 64f.dp)
                .fillMaxWidth()
                .padding(4f.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )

        CompositionLocalProvider(
            LocalLiquidBottomTabScale provides {
                lerp(1f, 1.2f, dampedDragAnimation.pressProgress)
            },
            LocalLiquidBottomTabDecorative provides true,
        ) {
            Row(
                Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop)
                    .graphicsLayer {
                        translationX = panelOffset
                    }
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { Capsule() },
                        effects = {
                            val progress = dampedDragAnimation.pressProgress
                            themedVibrancy()
                            blur(themedBlur(8.dp.toPx()))
                            lens(
                                themedLensX(24.dp.toPx() * progress),
                                themedLensY(24.dp.toPx() * progress)
                            )
                        },
                        highlight = {
                            val progress = dampedDragAnimation.pressProgress
                            if (progress <= 0f) null else Highlight.Default.copy(alpha = progress)
                        },
                        onDrawSurface = { drawRect(glassFill(containerColor)) }
                    )
                    .then(interactiveHighlight.modifier)
                    .heightIn(min = 56f.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 4f.dp)
                    .graphicsLayer(colorFilter = ColorFilter.tint(accentColor)),
                verticalAlignment = Alignment.CenterVertically,
                content = content
            )
        }

        Box(
            Modifier
                .padding(horizontal = 4f.dp)
                .graphicsLayer {
                    translationX =
                        if (isLtr) dampedDragAnimation.value * tabWidth + panelOffset
                        else size.width - (dampedDragAnimation.value + 1f) * tabWidth + panelOffset
                }
                .drawBackdrop(
                    backdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop),
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        lens(
                            themedLensX(10.dp.toPx() * progress),
                            themedLensY(14.dp.toPx() * progress),
                            chromaticAberration = true
                        )
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        if (progress <= 0f) null else Highlight.Default.copy(alpha = progress)
                    },
                    shadow = {
                        val progress = dampedDragAnimation.pressProgress
                        if (progress <= 0f) null else Shadow(alpha = progress)
                    },
                    innerShadow = {
                        val progress = dampedDragAnimation.pressProgress
                        if (progress <= 0f) null else InnerShadow(
                            radius = 8f.dp * progress,
                            alpha = progress
                        )
                    },
                    layerBlock = {
                        scaleX = dampedDragAnimation.scaleX
                        scaleY = dampedDragAnimation.scaleY
                        val velocity = dampedDragAnimation.velocity / 10f
                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                    },
                    onDrawSurface = {
                        val progress = dampedDragAnimation.pressProgress
                        drawRect(
                            C.NavSelection,
                            alpha = 1f - progress
                        )
                        drawRect(C.NavPress.copy(alpha = 0.3f * progress))
                    }
                )
                .height(56f.dp)
                .fillMaxWidth(1f / tabsCount)
        )
    }
}
