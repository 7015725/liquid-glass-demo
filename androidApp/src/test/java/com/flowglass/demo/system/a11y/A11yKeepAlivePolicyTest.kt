package com.flowglass.demo.system.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A11yKeepAlivePolicyTest {

    private fun decide(
        isTarget: Boolean = true,
        enabled: Boolean = true,
        master: Boolean = true,
        componentEnabled: Boolean = true,
        stopped: Boolean = false,
        bound: Boolean = false,
        attempts: Int = 0,
    ) = A11yKeepAlivePolicy.decide(
        isTarget = isTarget,
        keepAliveEnabled = enabled,
        a11yMasterEnabled = master,
        componentEnabled = componentEnabled,
        appStopped = stopped,
        alreadyBound = bound,
        attempts = attempts,
    )

    @Test
    fun `only a target is rebound`() {
        assertFalse(decide(isTarget = false).rebind)
        assertEquals(A11yKeepAlivePolicy.REASON_NOT_TARGET, decide(isTarget = false).reason)
        assertTrue(decide().rebind)
    }

    @Test
    fun `user intent always wins`() {
        assertEquals(A11yKeepAlivePolicy.REASON_DISABLED, decide(enabled = false).reason)
        assertEquals(A11yKeepAlivePolicy.REASON_MASTER_OFF, decide(master = false).reason)
        assertEquals(A11yKeepAlivePolicy.REASON_COMPONENT_REMOVED, decide(componentEnabled = false).reason)
        assertEquals(A11yKeepAlivePolicy.REASON_APP_STOPPED, decide(stopped = true).reason)
    }

    @Test
    fun `never double bind`() {
        assertEquals(A11yKeepAlivePolicy.REASON_ALREADY_BOUND, decide(bound = true).reason)
    }

    @Test
    fun `attempt cap stops the loop`() {
        assertTrue(decide(attempts = 2).rebind)
        assertEquals(A11yKeepAlivePolicy.REASON_LIMIT, decide(attempts = 3).reason)
    }

    private fun enforceDecide(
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
    fun `enforce policy writes back checked component and respects guards and throttle`() {
        val decision = enforceDecide()
        assertTrue(decision.enable)
        assertEquals("", decision.reason)
        assertFalse(enforceDecide(isTarget = false).enable)
        assertEquals(A11yEnforcePolicy.REASON_ENABLED, enforceDecide(enabled = true).reason)
        assertEquals(A11yEnforcePolicy.REASON_NOT_INSTALLED, enforceDecide(installed = false).reason)
        assertEquals(A11yEnforcePolicy.REASON_APP_STOPPED, enforceDecide(stopped = true).reason)

        val now = 120_000L
        val throttled = enforceDecide(lastAttemptAt = now - A11yEnforcePolicy.THROTTLE_MS + 1, now = now)
        assertFalse(throttled.enable)
        assertEquals(A11yEnforcePolicy.REASON_THROTTLED, throttled.reason)
        assertTrue(enforceDecide(lastAttemptAt = now - A11yEnforcePolicy.THROTTLE_MS, now = now).enable)
    }

    private fun entry(component: String, pkg: String, self: Boolean = false, enabled: Boolean = true) =
        A11yServiceEntry(
            component = component,
            packageName = pkg,
            className = component.substringAfter('/'),
            serviceLabel = "服务",
            appLabel = pkg,
            enabled = enabled,
            isSelf = self,
        )

    @Test
    fun `row model keeps self first and reflects reported and enabled states`() {
        val rows = A11yRowModel.build(
            entries = listOf(
                entry("com.b/com.b.B", "com.b"),
                entry("com.flowglass.demo/com.flowglass.demo.system.FlowAccessibilityService", "com.flowglass.demo", self = true),
            ),
            targets = setOf("com.b/com.b.B"),
            statuses = emptyMap(),
        )
        assertTrue(rows.first().title.startsWith("流光自动化"))
        assertFalse(rows.first().selected)
        assertTrue(rows.last().selected)

        val repaired = A11yRowModel.build(
            entries = listOf(entry("com.a/com.a.A", "com.a")),
            targets = setOf("com.a/com.a.A"),
            statuses = mapOf(
                "com.a/com.a.A" to A11yKeepAliveSettings.ComponentStatus(
                    A11yKeepAliveSettings.State.REPAIRED, "", 1L,
                ),
            ),
        ).single()
        assertEquals("已恢复", repaired.stateText)
        assertTrue(repaired.ok)

        val enabledNoStatus = A11yRowModel.build(
            entries = listOf(entry("com.a/com.a.A", "com.a")),
            targets = setOf("com.a/com.a.A"),
            statuses = emptyMap(),
        ).single()
        assertEquals("已启用", enabledNoStatus.stateText)
        assertTrue(enabledNoStatus.ok)

        val disabled = A11yRowModel.build(
            entries = listOf(entry("com.a/com.a.A", "com.a", enabled = false)),
            targets = setOf("com.a/com.a.A"),
            statuses = emptyMap(),
        ).single()
        assertEquals("com.a", disabled.subtitle)
        assertEquals("等待开启", disabled.stateText)
        assertFalse(disabled.enabled)

        val unselected = A11yRowModel.build(
            entries = listOf(entry("com.a/com.a.A", "com.a", enabled = true)),
            targets = emptySet(),
            statuses = emptyMap(),
        ).single()
        assertTrue(unselected.enabled)
        assertFalse(unselected.selected)
    }
}
