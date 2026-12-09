package com.flowglass.demo.xposed.systemui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the module-side "one callback edge, one event" rule. AOSP already drops duplicate listener
 * callbacks, so this gate exists for the module's own re-hook / re-subscribe window; the test says
 * exactly that, not "the framework calls twice".
 */
class SystemUiEdgeGateTest {
    @Test
    fun doubleCallbackDoesNotDoubleEmit() {
        val gate = SystemUiEdgeGate()
        assertTrue(gate.accept(true))
        assertFalse(gate.accept(true))
        assertTrue(gate.accept(false))
        assertFalse(gate.accept(false))
    }

    @Test
    fun resetEmitsTheSameEdgeAgain() {
        val gate = SystemUiEdgeGate()
        assertTrue(gate.accept(true))
        assertFalse(gate.accept(true))
        gate.reset()
        assertTrue(gate.accept(true))
    }

    @Test
    fun leadingCollapsedIsDroppedButALaterCollapsedIsNot() {
        val gate = SystemUiEdgeGate(dropLeadingCollapsed = true)
        assertFalse(gate.accept(false))
        assertTrue(gate.accept(true))
        assertTrue(gate.accept(false))
    }

    @Test
    fun android15CandidateDropsTheLeadingCollapsedReplay() {
        val gate = SystemUiShadeGatePolicy.forCandidate("onShadeOrQsExpanded")
        assertFalse(gate.accept(false)) // replay observed after the hook attached
        assertTrue(gate.accept(true))
    }

    @Test
    fun android15CandidateEmitsTheFirstRealExpansionWhenTheReplayWasMissed() {
        // Enabling the switch while SystemUI is already running: the controller subscribed before
        // the hook, so the first callback the module sees is a real pull, not a replay.
        val gate = SystemUiShadeGatePolicy.forCandidate("onShadeOrQsExpanded")
        assertTrue(gate.accept(true))
    }

    @Test
    fun android14CandidatesKeepTheFirstCallback() {
        val gate = SystemUiShadeGatePolicy.forCandidate("onShadeExpansionFullyChanged")
        assertTrue(gate.accept(false))
    }

    @Test
    fun reenablingTheSwitchDoesNotSwallowTheFirstRealEdge() {
        // While the switch is off the hook stays installed, so re-enabling does not subscribe
        // again and there is no StateFlow replay: the next callback is a real edge.
        val gate = SystemUiShadeGatePolicy.afterUnsubscribe()
        assertTrue(gate.accept(true))
        assertFalse(gate.accept(true))
        assertTrue(gate.accept(false))
    }

    @Test
    fun alternatingEdgesAreAllEmitted() {
        val gate = SystemUiEdgeGate()
        val edges = listOf(true, false, true, false)
        assertEquals(edges, edges.filter { gate.accept(it) })
    }
}
