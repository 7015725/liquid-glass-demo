package com.flowglass.demo.system.exec

import android.app.Application
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceSink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ExecutionEngineTraceIdTest {
    @Test
    fun runResultReturnsTheActualTraceIdUsedByTraceEvents() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val recorded = mutableListOf<TraceEvent>()
        val engine = ExecutionEngine(context) { _, _ ->
            TaskOutcome(StepStatus.SUCCESS, "ok")
        }
        engine.traceSink = TraceSink { recorded += it }
        val cmd = Cmd(
            id = 42L,
            title = "Trace 关联测试",
            desc = "",
            auto = false,
            enabled = true,
            ic = Ic.Bolt,
            actions = listOf(
                CommandItem(
                    id = 100L,
                    name = "等待",
                    parameter = "1 毫秒",
                    ic = Ic.Timer,
                    typeId = "action.delay",
                ),
            ),
        )

        val result = engine.run(cmd, "手动执行", traceId = "trace-explicit-42")

        assertEquals("trace-explicit-42", result.traceId)
        assertTrue(recorded.isNotEmpty())
        assertTrue(recorded.all { it.traceId == result.traceId })
    }
}
