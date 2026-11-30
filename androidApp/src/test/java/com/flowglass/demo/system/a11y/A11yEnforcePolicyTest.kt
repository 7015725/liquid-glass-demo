package com.flowglass.demo.system.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A11yEnforcePolicyTest {

    private fun decide(
        isTarget: Boolean = true,
        keepAlive: Boolean = true,
        enabled: Boolean = false,
        installed: Boolean = true,
        stopped: Boolean = false,
        lastAttemptAt: Long = 0L,
        now: Long = 120_000L,
    ) = A11yEnforcePolicy.decide(
        isTarget = isTarget,
        keepAliveEnabled = keepAlive,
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
    fun `user intent wins over the watchdog`() {
        assertFalse(decide(isTarget = false).enable)
        assertFalse(decide(keepAlive = false).enable)
        // Turning off the only service also zeroes the system master switch; the checked list is
        // still the source of truth, so there is deliberately no master-switch input here.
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
