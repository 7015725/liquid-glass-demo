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
    fun firstCallbackOnlySeedsTheBaselineWhenConfigured() {
        val gate = SystemUiEdgeGate(emitInitial = false)
        assertFalse(gate.accept(false)) // replay on subscribe, must not emit
        assertTrue(gate.accept(true))
        assertFalse(gate.accept(true))
        gate.reset()
        assertFalse(gate.accept(false)) // a fresh subscribe replays again
    }

    @Test
    fun alternatingEdgesAreAllEmitted() {
        val gate = SystemUiEdgeGate()
        val edges = listOf(true, false, true, false)
        assertEquals(edges, edges.filter { gate.accept(it) })
    }
}
