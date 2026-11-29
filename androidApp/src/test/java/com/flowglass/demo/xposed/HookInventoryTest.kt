package com.flowglass.demo.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HookInventoryTest {

    @Test
    fun describeCountsBothIntents() {
        val text = HookInventory.describe()
        assertTrue(text.contains("KEYS(obs=1,int=1)"))
    }

    @Test
    fun theOnlyInterceptingSpecIsTheKeyOne() {
        assertEquals(1, HookInventory.intercepting().size)
    }
}
