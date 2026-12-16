package com.flowglass.demo.system.trigger

import org.junit.Assert.assertEquals
import org.junit.Test

class TriggerListeningCountTest {
    @Test
    fun sameCommandListeningOnBothSidesIsCountedOnce() {
        assertEquals(1, countListeningRules(listOf(7L), setOf(7L)))
        assertEquals(2, countListeningRules(listOf(7L, 8L), setOf(7L)))
        assertEquals(1, countListeningRules(emptyList(), setOf(7L)))
    }
}
