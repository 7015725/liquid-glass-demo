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
    }
}
