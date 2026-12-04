// Adapted from Kyant0/AndroidLiquidGlass (Apache-2.0): utils/DragGestureInspector.kt
package com.flowglass.demo.liquid

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFirstOrNull
import kotlin.math.abs

/**
 * Reports a gesture as one of three outcomes: a drag that may commit ([onDragEnd]), a plain tap
 * ([onDragEnd] without any [onDrag]), or a cancellation ([onDragCancel], never a business commit).
 *
 * A gesture is cancelled when the parent consumes the stream (a scrolling parent, or the
 * synthetic ACTION_CANCEL that Compose marks initially consumed), when a second finger joins,
 * when the pointer disappears, or when the movement leaves the touch slop without becoming a
 * horizontal drag. Only an unmoved tap or a confirmed horizontal drag reaches [onDragEnd], so a
 * vertical scroll that starts on the control cannot toggle it.
 */
suspend fun PointerInputScope.inspectDragGestures(
    onDragStart: (down: PointerInputChange) -> Unit = {},
    onDragEnd: (change: PointerInputChange) -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit
) {
    awaitEachGesture {
        // Observe the down on the Initial pass so this handler is in the hit path before the
        // Main pass of the same event, then take the same change from the Main pass.
        val initialDown = awaitFirstDown(false, PointerEventPass.Initial)
        val down = awaitFirstDown(false)
        val pointerId = initialDown.id
        onDragStart(down)

        val touchSlop = viewConfiguration.touchSlop
        var horizontalDrag = false
        var ended = false
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.fastFirstOrNull { it.id == pointerId } ?: break
                // A second finger is not part of this gesture; let the platform decide.
                if (event.changes.fastAny { it.id != pointerId && it.pressed }) break
                // Consumed means the parent took the stream (scroll) or the platform synthesised
                // an ACTION_CANCEL, which Compose delivers already consumed. Neither may commit.
                if (change.isConsumed) break

                val total = change.position - down.position
                val dx = abs(total.x)
                val dy = abs(total.y)

                if (!change.pressed) {
                    // A genuine up. It can carry the whole displacement when no move event was
                    // delivered, so confirm a horizontal flick here as well. A cancel never
                    // reaches this branch: it is consumed above.
                    if (!horizontalDrag && dx >= touchSlop && dx > dy) {
                        horizontalDrag = true
                        onDrag(change, total)
                    }
                    ended = true
                    if (horizontalDrag || (dx < touchSlop && dy < touchSlop)) {
                        onDragEnd(change)
                    } else {
                        onDragCancel()
                    }
                    break
                }

                if (!horizontalDrag) {
                    if (dy >= touchSlop && dy >= dx) {
                        // The vertical parent wins; leave the rest of the gesture to it.
                        break
                    }
                    if (dx >= touchSlop) {
                        horizontalDrag = true
                        // Report the whole travel from the down, not just this event's delta.
                        onDrag(change, total)
                    }
                } else {
                    onDrag(change, change.positionChange())
                }
            }
        } finally {
            if (!ended) onDragCancel()
        }
    }
}
