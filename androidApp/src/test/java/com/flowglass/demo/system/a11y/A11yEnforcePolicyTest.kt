package com.flowglass.demo.system.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A11yEnforcePolicyTest {

    private fun decide(
        isTarget: Boolean = true,
        enabled: Boolean = false,
        installed: Boolean = true,
        stopped: Boolean = false,
        lastAttemptAt: Long = 0L,
        now: Long = 120_000L,
    ) = A11yEnforcePolicy.decide(
        isTarget = isTarget,
        componentEnabled = enabled,
        installed = installed,
        appStopped = stopped,
        lastAttemptAt = lastAttemptAt,
        now = now,
    )

    @Test
    fun `a checked component that disappeared is written back`() {
        val decision = decide()
        assertTrue(decision.enable)
        assertEquals("", decision.reason)
    }

    @Test
    fun `the checked list is the only switch`() {
        assertFalse(decide(isTarget = false).enable)
        // There is deliberately no keep-alive or master-switch input: an empty target list is
        // represented by not calling this at all.
    }

    @Test
    fun `nothing is written when the component is already on or cannot be restored`() {
        assertEquals(A11yEnforcePolicy.REASON_ENABLED, decide(enabled = true).reason)
        assertEquals(A11yEnforcePolicy.REASON_NOT_INSTALLED, decide(installed = false).reason)
        assertEquals(A11yEnforcePolicy.REASON_APP_STOPPED, decide(stopped = true).reason)
    }

    @Test
    fun `a component is retried at most once per throttle window`() {
        val now = 120_000L
        val throttled = decide(lastAttemptAt = now - A11yEnforcePolicy.THROTTLE_MS + 1, now = now)
        assertFalse(throttled.enable)
        assertEquals(A11yEnforcePolicy.REASON_THROTTLED, throttled.reason)
        assertTrue(decide(lastAttemptAt = now - A11yEnforcePolicy.THROTTLE_MS, now = now).enable)
    }
}
