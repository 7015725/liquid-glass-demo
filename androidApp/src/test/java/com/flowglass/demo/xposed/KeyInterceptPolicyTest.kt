package com.flowglass.demo.xposed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyInterceptPolicyTest {
    private val intercepting = KeySubscriptionSpec.INTERCEPT or KeySubscriptionSpec.SINGLE

    @Test
    fun downAndUpOfAnInterceptedKeyAreSwallowed() {
        assertTrue(KeyInterceptPolicy.shouldSwallow(24, KeyInterceptPolicy.ACTION_DOWN, intercepting))
        assertTrue(KeyInterceptPolicy.shouldSwallow(24, KeyInterceptPolicy.ACTION_UP, intercepting))
    }

    @Test
    fun repeatedDownIsSwallowedToo() {
        // Repeats arrive as ACTION_DOWN with repeatCount > 0, so the action check covers them.
        assertTrue(KeyInterceptPolicy.shouldSwallow(24, KeyInterceptPolicy.ACTION_DOWN, intercepting))
    }

    @Test
    fun otherActionsArePassedThrough() {
        assertFalse(KeyInterceptPolicy.shouldSwallow(24, 2, intercepting)) // ACTION_MULTIPLE
        assertFalse(KeyInterceptPolicy.shouldSwallow(24, 3, intercepting))
    }

    @Test
    fun keysWithoutTheInterceptBitArePassedThrough() {
        assertFalse(
            KeyInterceptPolicy.shouldSwallow(
                24,
                KeyInterceptPolicy.ACTION_DOWN,
                KeySubscriptionSpec.PLAIN or KeySubscriptionSpec.COMBINE,
            ),
        )
        assertFalse(KeyInterceptPolicy.shouldSwallow(24, KeyInterceptPolicy.ACTION_DOWN, null))
    }

    @Test
    fun powerIsNeverSwallowedEvenWhenTheRuleAsksForIt() {
        assertFalse(
            KeyInterceptPolicy.shouldSwallow(
                KeyInterceptPolicy.KEYCODE_POWER,
                KeyInterceptPolicy.ACTION_DOWN,
                intercepting,
            ),
        )
    }

    @Test
    fun outOfRangeCodesArePassedThrough() {
        assertFalse(KeyInterceptPolicy.shouldSwallow(0, KeyInterceptPolicy.ACTION_DOWN, intercepting))
        assertFalse(KeyInterceptPolicy.shouldSwallow(-1, KeyInterceptPolicy.ACTION_DOWN, intercepting))
        assertFalse(
            KeyInterceptPolicy.shouldSwallow(
                KeySubscriptionSpec.MAX_CODE + 1,
                KeyInterceptPolicy.ACTION_DOWN,
                intercepting,
            ),
        )
    }
}
