package com.flowglass.demo.xposed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureInterceptGateTest {

    private val gesture = SystemHookFamily.GESTURE.mask

    @Test
    fun interceptionRequiresEnabledFamilyAndZones() {
        assertTrue(gestureInterceptAllowed(true, gesture, 1, 0, observeOnly = false))
        assertTrue(gestureInterceptAllowed(true, gesture, 0, 1, observeOnly = false))
    }

    @Test
    fun stoppedEngineDropsAStaleZoneMask() {
        // The bug: engine stopped, families cleared, but the last zone mask stayed 1.
        assertFalse(gestureInterceptAllowed(true, 0, 1, 1, observeOnly = false))
        assertFalse(gestureInterceptAllowed(false, gesture, 1, 1, observeOnly = false))
        assertFalse(gestureInterceptAllowed(false, 0, 0, 0, observeOnly = false))
    }

    @Test
    fun observeOnlyAndZeroZonesAlwaysWin() {
        assertFalse(gestureInterceptAllowed(true, gesture, 1, 1, observeOnly = true))
        assertFalse(gestureInterceptAllowed(true, gesture, 0, 0, observeOnly = false))
    }
}
