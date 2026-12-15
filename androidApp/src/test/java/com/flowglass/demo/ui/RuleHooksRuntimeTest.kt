package com.flowglass.demo.ui

import com.flowglass.demo.system.exec.ExecutionEngine
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TaskOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RuleHooksRuntimeTest {
    @Test
    fun autoCommandFiresEnabledDisabledUpdatedStoppedAndDeletedHooks() {
        runBlocking {
            val ctx = RuntimeEnvironment.getApplication()
            val fired = CopyOnWriteArrayList<String>()
            val latches = mapOf(
                "on-enabled" to CountDownLatch(1),
                "on-disabled" to CountDownLatch(1),
                "on-updated" to CountDownLatch(1),
                "on-stopped" to CountDownLatch(1),
                "on-deleted" to CountDownLatch(1),
            )
            val state = AppState().apply {
                bindExecutionEngine(
                    ExecutionEngine(ctx) { _, item ->
                        fired += item.parameter
                        latches[item.parameter]?.countDown()
                        TaskOutcome(StepStatus.SUCCESS, item.parameter)
                    },
                )
            }
            fun hookItem(tag: String) = CommandItem(newId(), "提示", tag, Ic.Message, "action.toast")
            val autoCmd = Cmd(
                id = 500L,
                auto = true,
                ic = Ic.Bolt,
                title = "钩子自动规则",
                desc = "",
                triggers = listOf(CommandItem(501L, "亮屏", "", Ic.Phone, "trigger.screen_on")),
                actions = listOf(CommandItem(502L, "提示", "main", Ic.Message, "action.toast")),
                enabled = false,
                hooks = HooksConfig(
                    onEnabled = HookGroupConfig(listOf(hookItem("on-enabled"))),
                    onDisabled = HookGroupConfig(listOf(hookItem("on-disabled"))),
                    onUpdated = HookGroupConfig(listOf(hookItem("on-updated"))),
                    onStopped = HookGroupConfig(listOf(hookItem("on-stopped"))),
                    onDeleted = HookGroupConfig(listOf(hookItem("on-deleted"))),
                ),
            )
            state.autoCmds.add(autoCmd)

            state.setEnabled(autoCmd.id, true)
            assertTrue(latches["on-enabled"]!!.await(3, TimeUnit.SECONDS))

            state.setEnabled(autoCmd.id, false)
            assertTrue(latches["on-disabled"]!!.await(3, TimeUnit.SECONDS))

            state.openEditor(autoCmd.id)
            state.setDescription(autoCmd.id, "修改描述")
            state.closeEditor()
            assertTrue(latches["on-updated"]!!.await(3, TimeUnit.SECONDS))

            state.stopExecution(autoCmd.id)
            assertTrue(latches["on-stopped"]!!.await(3, TimeUnit.SECONDS))

            state.delete(autoCmd.id)
            assertTrue(latches["on-deleted"]!!.await(3, TimeUnit.SECONDS))

            assertTrue(listOf("on-enabled", "on-disabled", "on-updated", "on-stopped", "on-deleted").all { it in fired })
            Unit
        }
    }

    @Test
    fun manualCommandFiresOnlyOnStartAndOnStoppedAndNeverAutoHooks() {
        runBlocking {
            val ctx = RuntimeEnvironment.getApplication()
            val fired = CopyOnWriteArrayList<String>()
            val startLatch = CountDownLatch(1)
            val stopLatch = CountDownLatch(1)
            val state = AppState().apply {
                bindExecutionEngine(
                    ExecutionEngine(ctx) { _, item ->
                        fired += item.parameter
                        if (item.parameter == "manual-start") startLatch.countDown()
                        if (item.parameter == "manual-stop") stopLatch.countDown()
                        TaskOutcome(StepStatus.SUCCESS, item.parameter)
                    },
                )
            }
            fun hookItem(tag: String) = CommandItem(newId(), "提示", tag, Ic.Message, "action.toast")
            val manualCmd = Cmd(
                id = 600L,
                auto = false,
                ic = Ic.Tap,
                title = "钩子一键规则",
                desc = "",
                actions = listOf(CommandItem(601L, "提示", "main", Ic.Message, "action.toast")),
                hooks = HooksConfig(
                    onStart = HookGroupConfig(listOf(hookItem("manual-start"))),
                    onStopped = HookGroupConfig(listOf(hookItem("manual-stop"))),
                    onDeleted = HookGroupConfig(listOf(hookItem("should-not-fire"))),
                ),
            )
            state.oneTaps.add(manualCmd)

            val job = state.execute(manualCmd, CoroutineScope(Dispatchers.Default))
            assertTrue(startLatch.await(3, TimeUnit.SECONDS))
            job?.cancel()

            state.stopExecution(manualCmd.id)
            assertTrue(stopLatch.await(3, TimeUnit.SECONDS))

            state.delete(manualCmd.id)
            assertFalse("should-not-fire" in fired)
            Unit
        }
    }
}
