package com.flowglass.demo.xposed

import org.junit.Assert.assertEquals
import org.junit.Test

class KeySubscriptionSpecTest {
    @Test
    fun encodeSortsAndMergesByKeyCode() {
        assertEquals(
            "24:33,25:2",
            KeySubscriptionSpec.encode(
                mapOf(
                    25 to KeySubscriptionSpec.SINGLE,
                    24 to (KeySubscriptionSpec.PLAIN or KeySubscriptionSpec.COMBINE),
                ),
            ),
        )
    }

    @Test
    fun decodeDropsGarbageAndMergesDuplicates() {
        assertEquals(
            mapOf(24 to 3, 25 to 1),
            KeySubscriptionSpec.decode("24:1,oops,25:1,24:2,0:1,2048:1,26:0"),
        )
    }

    @Test
    fun decodeCapsTheNumberOfKeys() {
        val raw = (1..40).joinToString(",") { "$it:1" }
        assertEquals(KeySubscriptionSpec.MAX_KEYS, KeySubscriptionSpec.decode(raw).size)
    }

    @Test
    fun emptyAndNullDecodeToNothing() {
        assertEquals(emptyMap<Int, Int>(), KeySubscriptionSpec.decode(null))
        assertEquals(emptyMap<Int, Int>(), KeySubscriptionSpec.decode("  "))
    }

    @Test
    fun interceptBitSurvivesTheWireFormat() {
        val spec = mapOf(24 to (KeySubscriptionSpec.PLAIN or KeySubscriptionSpec.INTERCEPT))
        assertEquals("24:65", KeySubscriptionSpec.encode(spec))
        assertEquals(spec, KeySubscriptionSpec.decode("24:65"))
    }

    @Test
    fun roundTripIsStable() {
        val spec = mapOf(24 to 33, 25 to 30, 26 to 16)
        assertEquals(spec, KeySubscriptionSpec.decode(KeySubscriptionSpec.encode(spec)))
    }

    private class FakeKeyEvent(val code: Int, val action: Int)

    @Test
    fun keyEventExtractorReadsFieldsHandlesNullsAndChecksInterceptable() {
        val access = KeyEventAccess { instance, name ->
            instance as FakeKeyEvent
            when (name) {
                "getKeyCode" -> instance.code
                "getAction" -> instance.action
                else -> null
            }
        }
        assertEquals(KeySnapshot(24, 0), KeyEventExtractor.snapshot(FakeKeyEvent(24, 0), access))
        org.junit.Assert.assertNull(KeyEventExtractor.snapshot(null, access))
        org.junit.Assert.assertNull(KeyEventExtractor.snapshot(FakeKeyEvent(24, 0), KeyEventAccess { _, _ -> null }))

        val pwm = HookSpec(
            "pwm", "c", "m", HookEventSource.FIRST_ARGUMENT_KEY_EVENT,
            SystemHookFamily.KEYS, SystemHookProtocol.EVENT_KEY_DOWN,
            HookIntent.INTERCEPT, interceptAllowed = true,
        )
        val ims = pwm.copy(label = "ims", source = HookEventSource.SECOND_ARGUMENT_KEY_EVENT)
        org.junit.Assert.assertTrue(KeyEventExtractor.interceptable(pwm))
        org.junit.Assert.assertFalse(KeyEventExtractor.interceptable(ims))
    }

    @Test
    fun keyInterceptPolicySwallowsOnlyValidInterceptedDownUpAndNeverPower() {
        val intercepting = KeySubscriptionSpec.INTERCEPT or KeySubscriptionSpec.SINGLE
        org.junit.Assert.assertTrue(KeyInterceptPolicy.shouldSwallow(24, KeyInterceptPolicy.ACTION_DOWN, intercepting))
        org.junit.Assert.assertTrue(KeyInterceptPolicy.shouldSwallow(24, KeyInterceptPolicy.ACTION_UP, intercepting))
        org.junit.Assert.assertFalse(KeyInterceptPolicy.shouldSwallow(24, 2, intercepting))
        org.junit.Assert.assertFalse(KeyInterceptPolicy.shouldSwallow(24, 3, intercepting))
        org.junit.Assert.assertFalse(
            KeyInterceptPolicy.shouldSwallow(24, KeyInterceptPolicy.ACTION_DOWN, KeySubscriptionSpec.PLAIN or KeySubscriptionSpec.COMBINE),
        )
        org.junit.Assert.assertFalse(KeyInterceptPolicy.shouldSwallow(24, KeyInterceptPolicy.ACTION_DOWN, null))
        org.junit.Assert.assertFalse(KeyInterceptPolicy.shouldSwallow(KeyInterceptPolicy.KEYCODE_POWER, KeyInterceptPolicy.ACTION_DOWN, intercepting))
        org.junit.Assert.assertFalse(KeyInterceptPolicy.shouldSwallow(0, KeyInterceptPolicy.ACTION_DOWN, intercepting))
        org.junit.Assert.assertFalse(KeyInterceptPolicy.shouldSwallow(-1, KeyInterceptPolicy.ACTION_DOWN, intercepting))
        org.junit.Assert.assertFalse(KeyInterceptPolicy.shouldSwallow(KeySubscriptionSpec.MAX_CODE + 1, KeyInterceptPolicy.ACTION_DOWN, intercepting))
    }
}
