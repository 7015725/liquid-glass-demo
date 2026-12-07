package com.flowglass.demo.system.trigger

import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CornerPriorityGateTest {
    private fun event(
        kind: String,
        corner: String = "top_left",
        direction: String = "right",
        at: Long = 1_000L,
    ) = TriggerEvent(
        kind = kind,
        source = TriggerSource.ROOT_INPUT,
        atEpochMs = at,
        data = mapOf(
            "gesture.corner" to corner,
            "gesture.edge" to "left",
            "gesture.direction" to direction,
            "gesture.distance" to "20",
        ),
    )

    @Test
    fun executedCornerClaimsTheSiblingEdgeEvent() {
        val gate = CornerPriorityGate()
        gate.record(event(TriggerKinds.CORNER_SWIPE), handled = true)
        assertTrue(gate.claims(event(TriggerKinds.EDGE_GESTURE, at = 1_001L)))
    }

    @Test
    fun unhandledCornerLeavesEdgeRulesAlive() {
        val gate = CornerPriorityGate()
        gate.record(event(TriggerKinds.CORNER_SWIPE), handled = false)
        assertFalse(gate.claims(event(TriggerKinds.EDGE_GESTURE, at = 1_001L)))
    }

    @Test
    fun cornerAndDirectionMustMatch() {
        val gate = CornerPriorityGate()
        gate.record(event(TriggerKinds.CORNER_SWIPE), handled = true)
        assertFalse(gate.claims(event(TriggerKinds.EDGE_GESTURE, corner = "top_right", at = 1_001L)))
        assertFalse(gate.claims(event(TriggerKinds.EDGE_GESTURE, direction = "up", at = 1_001L)))
    }

    @Test
    fun staleCornerDoesNotClaimALaterGesture() {
        val gate = CornerPriorityGate()
        gate.record(event(TriggerKinds.CORNER_SWIPE), handled = true)
        assertFalse(gate.claims(event(TriggerKinds.EDGE_GESTURE, at = 1_400L)))
    }
}
