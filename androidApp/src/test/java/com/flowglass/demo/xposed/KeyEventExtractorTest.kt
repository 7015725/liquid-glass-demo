package com.flowglass.demo.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyEventExtractorTest {
    private class FakeEvent(val code: Int, val action: Int)

    private val access = KeyEventAccess { instance, name ->
        instance as FakeEvent
        when (name) {
            "getKeyCode" -> instance.code
            "getAction" -> instance.action
            else -> null
        }
    }

    @Test
    fun readsCodeAndAction() {
        assertEquals(KeySnapshot(24, 0), KeyEventExtractor.snapshot(FakeEvent(24, 0), access))
    }

    @Test
    fun missingObjectOrFieldsYieldNull() {
        assertNull(KeyEventExtractor.snapshot(null, access))
        assertNull(KeyEventExtractor.snapshot(FakeEvent(24, 0), KeyEventAccess { _, _ -> null }))
    }

    @Test
    fun onlyThePowerWindowSpecIsInterceptable() {
        val pwm = HookSpec(
            "pwm", "c", "m", HookEventSource.FIRST_ARGUMENT_KEY_EVENT,
            SystemHookFamily.KEYS, SystemHookProtocol.EVENT_KEY_DOWN,
            HookIntent.INTERCEPT, interceptAllowed = true,
        )
        val ims = pwm.copy(label = "ims", source = HookEventSource.SECOND_ARGUMENT_KEY_EVENT)
        assertTrue(KeyEventExtractor.interceptable(pwm))
        assertFalse(KeyEventExtractor.interceptable(ims))
    }
}
