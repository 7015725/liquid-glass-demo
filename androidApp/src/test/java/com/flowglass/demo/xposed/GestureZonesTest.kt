package com.flowglass.demo.xposed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureZonesTest {
    @Test
    fun edgeMaskOnlyConsumesItsOwnEdge() {
        assertTrue(GestureZones.hit(GestureZones.LEFT, 0.02f, 0.5f))
        assertFalse(GestureZones.hit(GestureZones.LEFT, 0.5f, 0.5f))
        assertTrue(GestureZones.hit(GestureZones.RIGHT, 0.98f, 0.5f))
        assertTrue(GestureZones.hit(GestureZones.TOP, 0.5f, 0.02f))
    }

    @Test
    fun cornerMaskRequiresBothAxes() {
        assertTrue(GestureZones.hit(GestureZones.TOP_LEFT, 0.1f, 0.1f))
        assertFalse(GestureZones.hit(GestureZones.TOP_LEFT, 0.5f, 0.1f))
        assertTrue(GestureZones.hit(GestureZones.BOTTOM_RIGHT, 0.95f, 0.95f))
    }

    @Test
    fun zeroMaskNeverConsumes() {
        assertFalse(GestureZones.hit(0, 0f, 0f))
        assertFalse(GestureZones.hit(0, 0, 0f, 0f))
    }

    @Test
    fun segmentMaskOnlyConsumesItsThird() {
        val leftMiddle = GestureZones.segmentMask("left", "middle")
        assertFalse(GestureZones.hit(0, leftMiddle, 0.02f, 0.1f))
        assertTrue(GestureZones.hit(0, leftMiddle, 0.02f, 0.5f))
        assertFalse(GestureZones.hit(0, leftMiddle, 0.02f, 0.9f))
        assertFalse(GestureZones.hit(0, leftMiddle, 0.5f, 0.5f))
    }

    @Test
    fun verticalEdgesUseTheYAxisAndHorizontalEdgesUseTheXAxis() {
        assertTrue(GestureZones.hit(0, GestureZones.segmentMask("left", "start"), 0.02f, 0.1f))
        assertTrue(GestureZones.hit(0, GestureZones.segmentMask("left", "end"), 0.02f, 0.9f))
        assertTrue(GestureZones.hit(0, GestureZones.segmentMask("top", "start"), 0.1f, 0.02f))
        assertTrue(GestureZones.hit(0, GestureZones.segmentMask("top", "end"), 0.9f, 0.02f))
        assertTrue(GestureZones.hit(0, GestureZones.segmentMask("any", "middle"), 0.02f, 0.5f))
    }

    @Test
    fun customThicknessAndLengthAreHonoured() {
        val leftMiddle = GestureZones.segmentMask("left", "middle")
        assertFalse(
            GestureZones.hit(0, leftMiddle, 0.02f, 0.2f, edgeFraction = 0.06f, lengthFraction = 0.5f),
        )
        assertTrue(
            GestureZones.hit(0, leftMiddle, 0.02f, 0.5f, edgeFraction = 0.06f, lengthFraction = 0.5f),
        )
        assertTrue(
            GestureZones.hit(0, leftMiddle, 0.08f, 0.5f, edgeFraction = 0.10f, lengthFraction = 1f),
        )
        assertFalse(
            GestureZones.hit(0, leftMiddle, 0.12f, 0.5f, edgeFraction = 0.10f, lengthFraction = 1f),
        )
    }

    @Test
    fun cornerMaskStillWinsAlongsideSegmentMask() {
        assertTrue(
            GestureZones.hit(
                GestureZones.TOP_LEFT,
                GestureZones.segmentMask("left", "start"),
                0.02f,
                0.02f,
            ),
        )
    }

    @Test
    fun gestureInterceptGateRequiresEnabledFamilyZonesAndNotObserveOnly() {
        val gesture = SystemHookFamily.GESTURE.mask
        assertTrue(gestureInterceptAllowed(true, gesture, 1, 0, observeOnly = false))
        assertTrue(gestureInterceptAllowed(true, gesture, 0, 1, observeOnly = false))
        assertFalse(gestureInterceptAllowed(true, 0, 1, 1, observeOnly = false))
        assertFalse(gestureInterceptAllowed(false, gesture, 1, 1, observeOnly = false))
        assertFalse(gestureInterceptAllowed(false, 0, 0, 0, observeOnly = false))
        assertFalse(gestureInterceptAllowed(true, gesture, 1, 1, observeOnly = true))
        assertFalse(gestureInterceptAllowed(true, gesture, 0, 0, observeOnly = false))
    }
}
