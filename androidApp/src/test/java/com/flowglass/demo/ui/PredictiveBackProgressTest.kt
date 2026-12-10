package com.flowglass.demo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PredictiveBackProgressTest {
    @Test
    fun progressIsClampedToZeroOne() {
        assertEquals(0f, predictiveBackOffset(-0.4f), 0f)
        assertEquals(0f, predictiveBackOffset(0f), 0f)
        assertEquals(0.35f, predictiveBackOffset(0.35f), 0f)
        assertEquals(1f, predictiveBackOffset(1.4f), 0f)
    }
}
