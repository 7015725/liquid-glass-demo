package com.flowglass.demo.system.trigger

import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds

/**
 * A corner start is reported as both a corner event and (unless suppressed) an edge event.
 * When a corner rule actually handles the gesture, the sibling edge event must not run a second
 * edge rule for the same physical swipe. The window only spans the two events emitted from one
 * `GestureClassifier.finish` call; it is deliberately small so separate gestures never collide.
 */
internal class CornerPriorityGate(private val windowMs: Long = 250L) {
    private var handledAt = 0L
    private var handledCorner = ""
    private var handledDirection = ""

    fun record(event: TriggerEvent, handled: Boolean) {
        if (event.kind != TriggerKinds.CORNER_SWIPE) return
        val corner = event.data["gesture.corner"].orEmpty()
        if (corner.isEmpty() || !handled) return
        handledAt = event.atEpochMs
        handledCorner = corner
        handledDirection = event.data["gesture.direction"].orEmpty()
    }

    fun claims(event: TriggerEvent): Boolean {
        if (event.kind != TriggerKinds.EDGE_GESTURE) return false
        if (handledAt <= 0L || event.atEpochMs <= 0L) return false
        val corner = event.data["gesture.corner"].orEmpty()
        if (corner.isEmpty() || corner != handledCorner) return false
        if (event.data["gesture.direction"].orEmpty() != handledDirection) return false
        return event.atEpochMs - handledAt in 0..windowMs
    }
}
