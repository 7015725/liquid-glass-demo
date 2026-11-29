package com.flowglass.demo.system.a11y

import com.flowglass.demo.system.exec.ProcessResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A11yServiceEnablerTest {

    private val self = "com.flowglass.demo/com.flowglass.demo.system.FlowAccessibilityService"

    private class FakeRunner(private val result: ProcessResult) : A11yKsuModuleRunner {
        val scripts = mutableListOf<String>()
        override suspend fun run(script: String): ProcessResult {
            scripts += script
            return result
        }
    }

    @Test
    fun `script unlocks restricted settings before writing the enabled list`() {
        val script = A11yServiceEnabler.enableScript(self)
        assertTrue(script.contains("S=/system/bin/settings"))
        assertTrue(script.contains("A=/system/bin/appops"))
        assertTrue(script.contains(self))
        assertTrue(script.contains("ACCESS_RESTRICTED_SETTINGS allow"))
        // A write that lands while the appop is denied is dropped again by the framework.
        assertTrue(
            script.indexOf("ACCESS_RESTRICTED_SETTINGS allow") <
                script.indexOf("put secure enabled_accessibility_services"),
        )
        // Missing op on older ROMs degrades to `unavailable`, it must not abort the script.
        assertTrue(script.contains("*nknown*"))
        // "Default mode: allow" is not an unlock; only an explicit allow line counts.
        assertTrue(script.contains("*ACCESS_RESTRICTED_SETTINGS*allow*"))
        // Appends instead of overwriting, keeps existing entries.
        assertTrue(script.contains("\${cur:+\$cur:}\$C"))
        // Idempotent and never reports success without re-reading.
        assertTrue(script.contains("echo \"already|\$r\""))
        assertTrue(script.contains("after=\$(\"\$S\" get secure enabled_accessibility_services"))
        assertTrue(script.contains("verify_failed"))
        // The write error must be carried out, otherwise the UI can only say "put_failed".
        assertTrue(script.contains("put_failed|\$r|\${out:-no_output}"))
    }

    @Test
    fun `script works for any declared component and derives its package`() {
        val script = A11yServiceEnabler.enableScript("com.example.app/com.example.app.Svc")
        assertTrue(script.contains("C='com.example.app/com.example.app.Svc'"))
        assertTrue(script.contains("P='com.example.app'"))
    }

    @Test
    fun `verdict line keeps the restricted state separate from the detail`() {
        assertEquals(
            A11yServiceEnabler.Result.Enabled(A11yServiceEnabler.Restricted.UNLOCKED),
            A11yServiceEnabler.parse("enabled|unlocked"),
        )
        assertEquals(
            A11yServiceEnabler.Result.Already(A11yServiceEnabler.Restricted.ALREADY),
            A11yServiceEnabler.parse("already|already"),
        )
        val verify = A11yServiceEnabler.parse("verify_failed|failed|a/.A:a/.B")
        assertTrue(verify is A11yServiceEnabler.Result.Failed)
        verify as A11yServiceEnabler.Result.Failed
        assertEquals("verify_failed", verify.verdict)
        // Component lists contain colons; they must survive inside the detail.
        assertEquals("a/.A:a/.B", verify.detail)
        assertEquals(A11yServiceEnabler.Restricted.FAILED, verify.restricted)
        assertEquals(
            A11yServiceEnabler.Result.Failed("empty_output", "", A11yServiceEnabler.Restricted.UNAVAILABLE),
            A11yServiceEnabler.parse(""),
        )
    }

    @Test
    fun `enable maps the script verdict`() = runBlocking {
        assertEquals(
            A11yServiceEnabler.Result.Enabled(A11yServiceEnabler.Restricted.UNLOCKED),
            A11yServiceEnabler.enable(FakeRunner(ProcessResult(0, "enabled|unlocked\n", false)), self),
        )
        assertEquals(
            A11yServiceEnabler.Result.Already(A11yServiceEnabler.Restricted.ALREADY),
            A11yServiceEnabler.enable(FakeRunner(ProcessResult(0, "already|already\n", false)), self),
        )
    }

    @Test
    fun `enable surfaces the failure detail`() = runBlocking {
        val verify = A11yServiceEnabler.enable(
            FakeRunner(ProcessResult(0, "verify_failed|unavailable|com.a/.A:com.b/.B\n", false)),
            self,
        )
        assertTrue(verify is A11yServiceEnabler.Result.Failed)
        verify as A11yServiceEnabler.Result.Failed
        assertEquals("verify_failed", verify.verdict)
        assertEquals("com.a/.A:com.b/.B", verify.detail)

        val put = A11yServiceEnabler.enable(
            FakeRunner(ProcessResult(4, "put_failed|failed|denied\n", false)),
            self,
        )
        assertTrue(put is A11yServiceEnabler.Result.Failed)
        put as A11yServiceEnabler.Result.Failed
        assertEquals("put_failed", put.verdict)
        assertEquals("denied", put.detail)
        assertEquals(A11yServiceEnabler.Restricted.FAILED, put.restricted)

        // Non-zero exit with no verdict line still names the exit code.
        val silent = A11yServiceEnabler.enable(FakeRunner(ProcessResult(3, "", false)), self)
        assertEquals("exit=3", (silent as A11yServiceEnabler.Result.Failed).verdict)
    }

    @Test
    fun `manual switch is only suggested when the appop unlock failed`() {
        val blocked = A11yServiceEnabler.describe(
            A11yServiceEnabler.Result.Failed(
                "verify_failed", "x", A11yServiceEnabler.Restricted.FAILED,
            ),
        )
        assertTrue(blocked.contains("允许受限制的设置"))

        val unlocked = A11yServiceEnabler.describe(
            A11yServiceEnabler.Result.Failed(
                "verify_failed", "x", A11yServiceEnabler.Restricted.UNLOCKED,
            ),
        )
        assertFalse(unlocked.contains("允许受限制的设置"))
        assertTrue(unlocked.contains("厂商安全组件"))

        val enabled = A11yServiceEnabler.describe(
            A11yServiceEnabler.Result.Enabled(A11yServiceEnabler.Restricted.UNLOCKED),
        )
        assertTrue(enabled.contains("已启用"))
        assertTrue(enabled.contains("受限设置"))
    }
}
