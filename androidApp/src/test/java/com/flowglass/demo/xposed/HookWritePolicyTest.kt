package com.flowglass.demo.xposed

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HookWritePolicyTest {

    private val observeSpec = HookSpec(
        "obs", "c", "m", HookEventSource.FIRST_ARGUMENT_KEY_EVENT,
        SystemHookFamily.KEYS, SystemHookProtocol.EVENT_KEY_DOWN,
    )
    private val interceptSpec = observeSpec.copy(
        label = "int", intent = HookIntent.INTERCEPT, interceptAllowed = true,
    )

    @After
    fun reset() { HookWritePolicy.observeOnly = false }

    @Test
    fun observeSpecsNeverIntercept() {
        assertFalse(HookWritePolicy.allowsIntercept(observeSpec))
    }

    @Test
    fun anAllowlistedInterceptSpecPassesByDefault() {
        assertTrue(HookWritePolicy.allowsIntercept(interceptSpec))
    }

    @Test
    fun observeOnlyTurnsEveryInterceptOff() {
        HookWritePolicy.observeOnly = true
        assertFalse(HookWritePolicy.allowsIntercept(interceptSpec))
    }

    @Test
    fun thePreferenceTurnsObserveOnlyOn() {
        HookWritePolicy.apply(mapOf(HookWritePolicy.KEY_OBSERVE_ONLY to "true"))
        assertTrue(HookWritePolicy.observeOnly)
        assertFalse(HookWritePolicy.allowsIntercept(interceptSpec))
    }

    @Test
    fun aMissingOrNonBooleanPreferenceKeepsInterceptionAllowed() {
        HookWritePolicy.apply(emptyMap())
        assertFalse(HookWritePolicy.observeOnly)

        HookWritePolicy.apply(mapOf(HookWritePolicy.KEY_OBSERVE_ONLY to "yes please"))
        assertFalse(HookWritePolicy.observeOnly)
        assertTrue(HookWritePolicy.allowsIntercept(interceptSpec))
    }
}
