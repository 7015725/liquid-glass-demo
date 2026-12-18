package com.flowglass.demo.ui

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-Kotlin ColorOS 17 overscroll physics. Kept free of Android / Compose imports so the RK4
 * spring, progressive drag damping and 37.31% fling saturation are unit-testable on the JVM.
 *
 * `offset` is the visual displacement in pixels: positive = content pulled down (top overscroll),
 * negative = content pulled up (bottom overscroll).
 */
internal class CouiSpringOverScroller {
    var offset: Float = 0f
    var velocity: Float = 0f

    /**
     * Progressive rubber-band damping: `0.40 * (1 - |offset| / viewport)`, clamped at 95% so the
     * pull never reaches zero resistance. Returns the delta actually applied to [currentOffset].
     */
    fun applyDragDelta(currentOffset: Float, deltaPx: Float, viewportPx: Float): Float {
        if (deltaPx == 0f) return currentOffset
        val vp = viewportPx.coerceAtLeast(1f)
        val used = (abs(currentOffset) / vp).coerceAtMost(1f)
        val factor = CouiMotionTokens.OverscrollDragResistance * (1f - used)
        val maxPull = vp * 0.60f
        return (currentOffset + deltaPx * factor).coerceIn(-maxPull, maxPull)
    }

    /**
     * Converts an incoming fling velocity into the initial overscroll displacement. The magnitude
     * saturates at [CouiMotionTokens.OverscrollFlingSaturation] of the viewport (37.31%).
     */
    fun absorbFlingVelocity(velocityPxPerSec: Float, viewportPx: Float): Float {
        val vp = viewportPx.coerceAtLeast(1f)
        val limit = vp * CouiMotionTokens.OverscrollFlingSaturation
        val over = abs(velocityPxPerSec) * 0.06f
        val magnitude = if (over > 0f) over * limit / sqrt(over * over + limit * limit) else 0f
        return if (velocityPxPerSec < 0f) -magnitude else magnitude
    }

    /** Advances the damped spring by [dtSeconds] with RK4; returns true while still in motion. */
    fun step(dtSeconds: Float): Boolean {
        val dt = dtSeconds.coerceIn(0f, 1f / 30f)
        if (dt <= 0f) return isActive()
        val friction = CouiMotionTokens.OverscrollFriction
        val tension = CouiMotionTokens.OverscrollTension

        val x0 = offset
        val v0 = velocity
        val k1x = v0
        val k1v = -tension * x0 - friction * v0
        val x1 = x0 + 0.5f * dt * k1x
        val v1 = v0 + 0.5f * dt * k1v
        val k2x = v1
        val k2v = -tension * x1 - friction * v1
        val x2 = x0 + 0.5f * dt * k2x
        val v2 = v0 + 0.5f * dt * k2v
        val k3x = v2
        val k3v = -tension * x2 - friction * v2
        val x3 = x0 + dt * k3x
        val v3 = v0 + dt * k3v
        val k4x = v3
        val k4v = -tension * x3 - friction * v3

        offset = x0 + dt / 6f * (k1x + 2f * k2x + 2f * k3x + k4x)
        velocity = v0 + dt / 6f * (k1v + 2f * k2v + 2f * k3v + k4v)
        return isActive()
    }

    fun isActive(): Boolean = abs(offset) > 0.1f || abs(velocity) > 1f

    fun reset() {
        offset = 0f
        velocity = 0f
    }
}

/**
 * Compose [OverscrollEffect] backed by [CouiSpringOverScroller]. It plugs into the native
 * `OverscrollEffect` hooks (no nestedScroll + pointerInput + graphicsLayer hacks) and translates
 * content through a [LayoutModifierNode].
 */
internal class CouiOverscrollEffect(
    private val scroller: CouiSpringOverScroller = CouiSpringOverScroller(),
    private val motionEnabled: Boolean = true,
    private val onEdge: (() -> Unit)? = null,
) : OverscrollEffect {
    var offsetY by mutableFloatStateOf(0f)
        private set
    var offsetYPx by mutableIntStateOf(0)
        private set
    private var viewportPx: Float = 1f
    private var dragTravelPx: Float = 0f

    override val isInProgress: Boolean get() = offsetY != 0f

    private val nodeHolder: DelegatingNode = object : DelegatingNode() {
        init {
            delegate(CouiTranslateNode(this@CouiOverscrollEffect))
        }
    }

    override val node: DelegatingNode get() = nodeHolder

    internal fun onViewportHeight(px: Int) {
        viewportPx = px.coerceAtLeast(1).toFloat()
    }

    private fun setOffset(next: Float) {
        scroller.offset = next
        if (offsetY != next) offsetY = next
        val rounded = next.roundToInt()
        if (offsetYPx != rounded) offsetYPx = rounded
    }

    override fun applyToScroll(
        scrollDelta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        if (motionEnabled && scrollDelta.y != 0f) {
            var remainingDy = scrollDelta.y
            var consumedY = 0f
            val off = offsetY
            if (off > 0f && remainingDy < 0f) {
                val recover = min(off, -remainingDy)
                setOffset(off - recover)
                remainingDy += recover
                consumedY -= recover
            } else if (off < 0f && remainingDy > 0f) {
                val recover = min(-off, remainingDy)
                setOffset(off + recover)
                remainingDy -= recover
                consumedY += recover
            }
            var innerConsumedY = 0f
            if (remainingDy != 0f) {
                val inner = performScroll(Offset(scrollDelta.x, remainingDy))
                innerConsumedY = inner.y
                val leftover = remainingDy - innerConsumedY
                if (leftover != 0f) {
                    scroller.velocity = 0f
                    val before = offsetY
                    val next = scroller.applyDragDelta(before, leftover, viewportPx)
                    setOffset(next)
                    dragTravelPx += abs(next - before)
                    consumedY += innerConsumedY + (next - before)
                } else {
                    consumedY += innerConsumedY
                }
            }
            return Offset(scrollDelta.x, consumedY)
        }
        return performScroll(scrollDelta)
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity,
    ) {
        if (!motionEnabled) {
            performFling(velocity)
            return
        }
        val leftover = performFling(velocity)
        val reverseFling = offsetY != 0f &&
            leftover.y != 0f &&
            (leftover.y > 0f) != (offsetY > 0f) &&
            abs(leftover.y) > CouiMotionTokens.ReverseFlingThreshold
        if (reverseFling) {
            setOffset(0f)
            scroller.reset()
            dragTravelPx = 0f
            performFling(leftover)
            return
        }
        if (offsetY == 0f && abs(leftover.y) > 1f) {
            setOffset(scroller.absorbFlingVelocity(leftover.y, viewportPx))
            if (offsetY != 0f) onEdge?.invoke()
        } else if (offsetY != 0f) {
            scroller.velocity = (leftover.y * 0.2f).coerceIn(-6000f, 6000f)
            if (dragTravelPx >= CouiMotionTokens.EdgeHapticDragDp) onEdge?.invoke()
            dragTravelPx = 0f
        }
        if (offsetY != 0f) springBack()
    }

    private suspend fun springBack() {
        var last = withFrameNanos { it }
        while (scroller.isActive()) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 1f / 30f)
            last = now
            scroller.step(dt)
            if (!scroller.isActive()) {
                scroller.reset()
                setOffset(0f)
                break
            }
            setOffset(scroller.offset)
        }
        scroller.reset()
        dragTravelPx = 0f
        setOffset(0f)
    }
}

private class CouiTranslateNode(
    private val effect: CouiOverscrollEffect,
) : Modifier.Node(), LayoutModifierNode {
    override fun androidx.compose.ui.layout.MeasureScope.measure(
        measurable: androidx.compose.ui.layout.Measurable,
        constraints: Constraints,
    ): androidx.compose.ui.layout.MeasureResult {
        effect.onViewportHeight(constraints.maxHeight)
        val placeable = measurable.measure(constraints)
        val offsetY = effect.offsetYPx
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                translationY = offsetY.toFloat()
                clip = true
            }
        }
    }
}

internal data class CouiOverscrollFactory(
    private val motionEnabled: Boolean = true,
    private val onEdge: (() -> Unit)? = null,
) : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect =
        CouiOverscrollEffect(motionEnabled = motionEnabled, onEdge = onEdge)
}

@Composable
internal fun rememberCouiOverscrollFactory(): OverscrollFactory {
    val view = LocalView.current
    val motion = rememberMotionEnabled()
    return remember(view, motion) {
        CouiOverscrollFactory(
            motionEnabled = motion,
            onEdge = { performCouiScrollEdgeHaptic(view) },
        )
    }
}

@Composable
internal fun rememberCouiOverscrollEffect(): OverscrollEffect {
    val view = LocalView.current
    val motion = rememberMotionEnabled()
    return remember(view, motion) {
        CouiOverscrollEffect(
            motionEnabled = motion,
            onEdge = { performCouiScrollEdgeHaptic(view) },
        )
    }
}
