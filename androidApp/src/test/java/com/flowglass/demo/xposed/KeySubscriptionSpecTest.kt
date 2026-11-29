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
}
