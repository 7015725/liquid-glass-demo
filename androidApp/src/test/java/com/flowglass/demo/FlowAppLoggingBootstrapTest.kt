package com.flowglass.demo

import android.os.Looper
import com.flowglass.demo.system.exec.JavaCodeCrashMarker
import com.flowglass.demo.system.log.CrashLogHandler
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.FlowLog
import com.flowglass.demo.system.log.LogSettings
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlowAppLoggingBootstrapTest {
    @After
    fun tearDown() {
        try {
            AppRuntime.of(RuntimeEnvironment.getApplication()).diagnosticLogs.close()
        } catch (_: Throwable) {
        }
        FlowLog.resetForTest()
        CrashLogHandler.resetForTest()
        Thread.setDefaultUncaughtExceptionHandler(initialDefaultHandler)
    }

    @Test
    fun flowAppOnCreateInstallsFlowLogAndProcessCrashHandler() {
        val app = RuntimeEnvironment.getApplication() as FlowApp
        val runtime = AppRuntime.of(app)

        assertSame(
            "FlowApp.onCreate 应将 runtime.diagnosticLogs 安装到 FlowLog",
            runtime.diagnosticLogs,
            FlowLog.storeOrNull(),
        )
        assertTrue(
            "FlowApp.onCreate 应安装进程级 CrashLogHandler",
            Thread.getDefaultUncaughtExceptionHandler() is CrashLogHandler,
        )
    }

    @Test
    fun flowAppOnCreateWritesStartupDiagnosticLineWhenAppChannelEnabled() {
        val app = RuntimeEnvironment.getApplication() as FlowApp
        val runtime = AppRuntime.of(app)
        LogSettings(app).apply {
            level = TraceLevel.INFO
            debugFileLogEnabled = true
        }
        runtime.diagnosticLogs.clearChannel(DiagnosticChannel.APP)
        FlowLog.resetForTest()
        CrashLogHandler.resetForTest()
        Thread.setDefaultUncaughtExceptionHandler(initialDefaultHandler)

        app.onCreate()
        runtime.diagnosticLogs.flushAll(2_000L)

        val text = runtime.diagnosticLogs.readChannelTail(DiagnosticChannel.APP)
            .lines.joinToString("\n") { it.text }
        assertTrue("启动诊断日志应包含 FlowApp 标签：$text", text.contains("I/FlowApp:"))
        assertTrue("启动诊断日志应包含启动摘要：$text", text.contains("application started"))
    }

    @Test
    fun flowAppOnCreateRecordsJavaCodeCrashMarkerIntoCrashChannelAndPreservesToast() {
        val app = RuntimeEnvironment.getApplication() as FlowApp
        val runtime = AppRuntime.of(app)
        LogSettings(app).crashLogEnabled = true
        runtime.diagnosticLogs.clearChannel(DiagnosticChannel.CRASH)
        FlowLog.resetForTest()
        CrashLogHandler.resetForTest()
        Thread.setDefaultUncaughtExceptionHandler(initialDefaultHandler)

        JavaCodeCrashMarker.markRunning(app)
        app.onCreate()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runtime.diagnosticLogs.flushAll(2_000L)

        assertFalse("启动消费后不应重复残留崩溃标记", JavaCodeCrashMarker.consumeCrash(app))
        assertEquals("上次 Java 代码运行异常结束", ShadowToast.getTextOfLatestToast())
        val crashText = runtime.diagnosticLogs.readChannelTail(DiagnosticChannel.CRASH)
            .lines.joinToString("\n") { it.text }
        assertTrue("CRASH 通道应记录 JavaCodeCrashMarker 来源：$crashText", crashText.contains("JavaCodeCrashMarker"))
        assertTrue("CRASH 通道应记录上次 Java 代码异常退出摘要：$crashText", crashText.contains("上次 Java 代码运行异常结束"))
    }

    @Test
    fun appRuntimeMirrorsAcceptedTracesIntoAppChannelWhenEnabled() {
        val app = RuntimeEnvironment.getApplication() as FlowApp
        LogSettings(app).apply {
            enabled = true
            level = TraceLevel.INFO
            debugFileLogEnabled = true
        }
        val runtime = AppRuntime.of(app)
        runtime.diagnosticLogs.clearChannel(DiagnosticChannel.APP)

        runtime.logStore.record(
            TraceEvent(
                traceId = "trace-mirror-bootstrap",
                atEpochMs = System.currentTimeMillis(),
                kind = TraceKind.SYSTEM,
                status = TraceStatus.INFO,
                level = TraceLevel.INFO,
                message = "runtime-mirror-smoke",
            ),
        )
        runtime.diagnosticLogs.flushAll(2_000L)

        val text = runtime.diagnosticLogs.readChannelTail(DiagnosticChannel.APP)
            .lines.joinToString("\n") { it.text }
        assertTrue("开启 APP 通道后应镜像 TraceEvent：$text", text.contains("runtime-mirror-smoke"))
    }

    companion object {
        private var initialDefaultHandler: Thread.UncaughtExceptionHandler? = null

        @JvmStatic
        @BeforeClass
        fun captureDefaultHandler() {
            initialDefaultHandler = Thread.getDefaultUncaughtExceptionHandler()
            FlowLog.resetForTest()
            CrashLogHandler.resetForTest()
        }
    }
}
