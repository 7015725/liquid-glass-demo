package com.flowglass.demo.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HookSpecTest {

    private fun spec(
        intent: HookIntent = HookIntent.OBSERVE,
        allowed: Boolean = false,
    ) = HookSpec(
        label = "demo",
        className = "com.example.Target",
        methodName = "run",
        source = HookEventSource.FIRST_ARGUMENT_KEY_EVENT,
        family = SystemHookFamily.KEYS,
        kind = SystemHookProtocol.EVENT_KEY_DOWN,
        intent = intent,
        interceptAllowed = allowed,
    )

    @Test
    fun observeIsTheDefault() {
        assertEquals(HookIntent.OBSERVE, spec().intent)
    }

    @Test
    fun anInterceptSpecMustBeAllowlistedInTheRegistry() {
        assertThrows(IllegalArgumentException::class.java) { spec(HookIntent.INTERCEPT, allowed = false) }
        assertEquals(HookIntent.INTERCEPT, spec(HookIntent.INTERCEPT, allowed = true).intent)
    }

    @Test
    fun blankLabelsAndTargetsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            spec().copy(label = " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            spec().copy(methodName = "")
        }
    }
}
