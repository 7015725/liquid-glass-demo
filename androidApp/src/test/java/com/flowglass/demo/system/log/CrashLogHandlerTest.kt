package com.flowglass.demo.system.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

class CrashLogHandlerTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun writesSynchronouslyToCrashFileAndDelegatesToPreviousHandler() {
        val crashDir = temp.newFolder("crash")
        val delegated = AtomicInteger(0)
        val previous = Thread.UncaughtExceptionHandler { _, _ ->
            delegated.incrementAndGet()
        }
        val handler = CrashLogHandler(
            crashDir = crashDir,
            enabledProvider = { true },
            previous = previous,
            appVersion = "0.8.0-test",
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
        )

        handler.uncaughtException(Thread.currentThread(), IllegalStateException("fatal boom"))

        assertEquals(1, delegated.get())
        val file = File(crashDir, "2023-11-14.log")
        assertTrue(file.isFile)
        val content = file.readText()
        assertTrue(content.contains("CRASH"))
        assertTrue(content.contains("fatal boom"))
        assertTrue(content.contains("0.8.0-test"))
    }

    @Test
    fun recordsExternalCrashEventWithoutKillingThread() {
        val crashDir = temp.newFolder("crash2")
        val handler = CrashLogHandler(
            crashDir = crashDir,
            enabledProvider = { true },
            previous = null,
            appVersion = "0.8.0-test",
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
        )
        handler.recordCrashEvent(
            source = "JavaCodeCrashMarker",
            summary = "上次 Java 脚本运行期间进程异常退出",
            extraTrace = "at com.flowglass.demo.Test.run(Test.kt:12)\nAuthorization: Bearer top-secret-token",
        )
        val file = File(crashDir, "2023-11-14.log")
        assertTrue(file.isFile)
        val content = file.readText()
        assertTrue(content.contains("JavaCodeCrashMarker"))
        assertTrue(content.contains("Test.kt:12"))
        assertTrue("扩展堆栈中的凭据必须脱敏", !content.contains("top-secret-token"))
    }
}
