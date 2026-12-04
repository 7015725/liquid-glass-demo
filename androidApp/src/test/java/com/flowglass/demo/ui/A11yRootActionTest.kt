package com.flowglass.demo.ui

import com.flowglass.demo.system.RootInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A11yRootActionTest {

    private fun info(granted: Boolean) = RootInfo(
        suFound = true,
        granted = granted,
        uidLine = "uid=0(root)",
        manager = "KernelSU",
        suPath = "/system/bin/su",
    )

    @Test
    fun `denied grant clears busy and does not run the action`() = runBlocking {
        val action = A11yRootAction()
        var acted = 0
        val note = action.run(
            check = { info(false) },
            action = { acted++; "unused" },
        )
        assertEquals(A11yRootAction.DENIED, note)
        assertFalse("busy must clear after a denied grant", action.busy)
        assertEquals(0, acted)
    }

    @Test
    fun `the same button can retry after a denial without leaving the page`() = runBlocking {
        val action = A11yRootAction()
        var checks = 0
        val denied = action.run({ checks++; info(false) }, { "unused" })
        val retried = action.run({ checks++; info(true) }, { "已启用" })
        assertEquals(A11yRootAction.DENIED, denied)
        assertEquals("已启用", retried)
        assertEquals(2, checks)
    }

    @Test
    fun `a failed action still clears busy`() = runBlocking {
        val action = A11yRootAction()
        val failure = runCatching {
            action.run({ info(true) }, { throw IllegalStateException("boom") })
        }
        assertTrue(failure.isFailure)
        assertFalse("busy must clear when the action throws", action.busy)
    }
}
