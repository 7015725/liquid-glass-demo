package com.flowglass.demo.ui

import com.flowglass.demo.system.exec.ExecutionEngine
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TaskOutcome
import com.flowglass.demo.system.trigger.toQuitTriggerRule
import com.flowglass.engine.ActionExecutionMode
import com.flowglass.engine.QuitPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class RuleQuitRuntimeTest {
    @Test
    fun quitTriggerRuleProjectsForBothAutoAndManualCommands() {
        val autoCmd = Cmd(
            id = 10L,
            auto = true,
            ic = Ic.Bolt,
            title = "自动规则",
            desc = "",
            triggers = listOf(CommandItem(11L, "亮屏", "", Ic.Phone, "trigger.screen_on")),
            actions = listOf(CommandItem(12L, "提示", "ok", Ic.Message, "action.toast")),
            enabled = true,
            quit = QuitConfig(
                enabled = true,
                policy = QuitPolicy.ONLY_WHEN_RUNNING,
                triggers = listOf(CommandItem(13L, "熄屏", "", Ic.Phone, "trigger.screen_off")),
            ),
        )
        val projectedAuto = autoCmd.toQuitTriggerRule()
        assertNotNull(projectedAuto)
        assertTrue(projectedAuto!!.isQuitRule)
        assertTrue(projectedAuto.enabled)

        val disabledQuit = autoCmd.copy(quit = autoCmd.quit.copy(enabled = false))
        assertNull(disabledQuit.toQuitTriggerRule())

        val manualCmd = Cmd(
            id = 20L,
            auto = false,
            ic = Ic.Bolt,
            title = "一键规则",
            desc = "",
            actions = listOf(CommandItem(21L, "提示", "ok", Ic.Message, "action.toast")),
            quit = QuitConfig(
                enabled = true,
                policy = QuitPolicy.ALWAYS,
                triggers = listOf(CommandItem(22L, "熄屏", "", Ic.Phone, "trigger.screen_off")),
            ),
        )
        val projectedManual = manualCmd.toQuitTriggerRule()
        assertNotNull(projectedManual)
        assertTrue(projectedManual!!.isQuitRule)
        assertTrue(projectedManual.enabled)
    }

    @Test
    fun quitPoliciesEnforceOnlyWhenRunningAlwaysAndOnce() {
        runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val executed = CopyOnWriteArrayList<String>()
        val startedLatch = CountDownLatch(1)
        val quitActionLatch = CountDownLatch(1)
        val state = AppState()
        state.bindExecutionEngine(
            ExecutionEngine(ctx) { _, item ->
                executed += item.parameter
                if (item.parameter == "long-main") {
                    startedLatch.countDown()
                    delay(5_000)
                }
                if (item.parameter == "after-quit") {
                    quitActionLatch.countDown()
                }
                TaskOutcome(StepStatus.SUCCESS, item.parameter)
            },
        )

        val baseCmd = Cmd(
            id = 100L,
            auto = false,
            ic = Ic.Bolt,
            title = "长任务",
            desc = "",
            actions = listOf(CommandItem(101L, "提示", "long-main", Ic.Message, "action.toast")),
            quit = QuitConfig(
                enabled = true,
                policy = QuitPolicy.ONLY_WHEN_RUNNING,
                triggers = listOf(CommandItem(102L, "熄屏", "", Ic.Phone, "trigger.screen_off")),
                actions = listOf(CommandItem(103L, "提示", "after-quit", Ic.Message, "action.toast")),
                actionMode = ActionExecutionMode.SERIAL,
            ),
        )
        state.oneTaps.add(baseCmd)

        // ONLY_WHEN_RUNNING: not running -> rejected.
        assertFalse(state.triggerQuit(baseCmd, CoroutineScope(Dispatchers.Default), "测试退出"))

        // Start main task, wait until active, then quit -> accepted & runs post-quit action.
        val job = state.execute(baseCmd, CoroutineScope(Dispatchers.Default))
        assertNotNull(job)
        assertTrue(startedLatch.await(3, TimeUnit.SECONDS))
        assertTrue(state.triggerQuit(baseCmd, CoroutineScope(Dispatchers.Default), "测试退出"))
        assertTrue(quitActionLatch.await(3, TimeUnit.SECONDS))
        assertTrue("after-quit" in executed)
        job?.cancel()

        // ALWAYS: works even when main is not running.
        val alwaysCmd = baseCmd.copy(id = 101L, quit = baseCmd.quit.copy(policy = QuitPolicy.ALWAYS, actions = emptyList()))
        assertTrue(state.triggerQuit(alwaysCmd, CoroutineScope(Dispatchers.Default), "总是退出"))

        // ONCE: rejected before any run, accepted once after a run starts, then rejected on second fire.
        val quickDone = CountDownLatch(1)
        val onceState = AppState().apply {
            bindExecutionEngine(
                ExecutionEngine(ctx) { _, item ->
                    quickDone.countDown()
                    TaskOutcome(StepStatus.SUCCESS, item.parameter)
                },
            )
        }
        val onceCmd = baseCmd.copy(
            id = 102L,
            actions = listOf(CommandItem(104L, "提示", "quick", Ic.Message, "action.toast")),
            quit = baseCmd.quit.copy(policy = QuitPolicy.ONCE, actions = emptyList()),
        )
        assertFalse(onceState.triggerQuit(onceCmd, CoroutineScope(Dispatchers.Default), "首次前"))
        val onceJob = onceState.execute(onceCmd, CoroutineScope(Dispatchers.Default))
        assertTrue(quickDone.await(3, TimeUnit.SECONDS))
        assertTrue(onceState.triggerQuit(onceCmd, CoroutineScope(Dispatchers.Default), "首次后1"))
        assertFalse(onceState.triggerQuit(onceCmd, CoroutineScope(Dispatchers.Default), "首次后2"))
        onceJob?.cancel()
        Unit
        }
    }

    @Test
    fun quitAndHookItemsCanBeEditedThroughSharedComponentDraft() {
        val state = AppState()
        val trigger = CommandItem(901L, "应用切换", "", Ic.Phone, "trigger.app_foreground")
        val cond = CommandItem(902L, "电量范围", "<|20", Ic.Battery, "condition.battery_range")
        val action = CommandItem(903L, "提示", "old", Ic.Message, "action.toast")
        val cmd = Cmd(
            id = 900L,
            auto = true,
            ic = Ic.Bolt,
            title = "参数编辑测试",
            desc = "",
            triggers = listOf(CommandItem(904L, "亮屏", "", Ic.Phone, "trigger.screen_on")),
            actions = listOf(CommandItem(905L, "提示", "main", Ic.Message, "action.toast")),
            quit = QuitConfig(
                enabled = true,
                triggers = listOf(trigger),
                conditions = listOf(cond),
                actions = listOf(action),
            ),
        )
        state.autoCmds.add(cmd)

        // Edit quit trigger parameter via customCommit
        assertTrue(
            state.openComponentEditor(cmd.id, CommandSection.TRIGGERS, trigger) { saved ->
                val cur = state.find(cmd.id)!!.quit
                state.setQuitConfig(cmd.id, cur.copy(triggers = cur.triggers.map { if (it.id == saved.id) saved else it }))
            },
        )
        state.updateComponentDraft(state.componentDraft!!.item.copy(parameter = "com.tencent.mm"))
        assertTrue(state.saveComponentDraft())
        assertEquals("com.tencent.mm", state.find(cmd.id)!!.quit.triggers.single().parameter)

        // Edit quit condition parameter + invert via customCommit
        assertTrue(
            state.openComponentEditor(cmd.id, CommandSection.CONDITIONS, cond) { saved ->
                val cur = state.find(cmd.id)!!.quit
                state.setQuitConfig(cmd.id, cur.copy(conditions = cur.conditions.map { if (it.id == saved.id) saved else it }))
            },
        )
        state.updateComponentDraft(state.componentDraft!!.item.copy(parameter = ">=|80", invert = true))
        assertTrue(state.saveComponentDraft())
        val savedCond = state.find(cmd.id)!!.quit.conditions.single()
        assertEquals(">=|80", savedCond.parameter)
        assertTrue(savedCond.invert)

        // Edit quit action parameter via customCommit
        assertTrue(
            state.openComponentEditor(cmd.id, CommandSection.ACTIONS, action) { saved ->
                val cur = state.find(cmd.id)!!.quit
                state.setQuitConfig(cmd.id, cur.copy(actions = cur.actions.map { if (it.id == saved.id) saved else it }))
            },
        )
        state.updateComponentDraft(state.componentDraft!!.item.copy(parameter = "new-quit-msg"))
        assertTrue(state.saveComponentDraft())
        assertEquals("new-quit-msg", state.find(cmd.id)!!.quit.actions.single().parameter)
        // Main rule actions must remain untouched.
        assertEquals("main", state.find(cmd.id)!!.actions.single().parameter)
    }
}
