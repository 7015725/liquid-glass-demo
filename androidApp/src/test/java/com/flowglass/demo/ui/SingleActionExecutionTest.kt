package com.flowglass.demo.ui

import android.os.Looper
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SingleActionExecutionTest {
    @Test
    fun runsOnlySelectedActionWithRuleLocalsAndGlobalsAndMergesStepBadge() = runBlocking {
        val state = AppState()
        state.bindExecutionContext(RuntimeEnvironment.getApplication())
        state.setGlobal("base", "10")
        val cmd = state.create(auto = false)
        state.setLocal(cmd.id, "offset", "5", "int")
        val scriptOpt = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.script" }
        state.addItem(cmd.id, CommandSection.ACTIONS, scriptOpt)
        state.addItem(cmd.id, CommandSection.ACTIONS, scriptOpt)
        val firstId = requireNotNull(state.find(cmd.id)).actions[0].id
        val secondId = requireNotNull(state.find(cmd.id)).actions[1].id
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, firstId, """{"script":"set('global.a','1')"}""")
        state.setItemParameter(
            cmd.id,
            CommandSection.ACTIONS,
            secondId,
            """{"script":"set('global.b', String(Number(get('global.base')) + Number(get('offset'))))"}""",
        )
        // Verify local is registered on the rule
        assertEquals(1, state.localsOf(cmd.id).size)
        // Seed an earlier badge on the first step to verify single-step run merges instead of wiping it.
        state.lastRunSteps[cmd.id] = mapOf(
            firstId to com.flowglass.demo.system.exec.StepResult(
                firstId,
                "执行脚本",
                com.flowglass.demo.system.exec.StepStatus.SUCCESS,
                "ok",
                7L,
            ),
        )

        val current = requireNotNull(state.find(cmd.id))
        state.executeSingleAction(current, secondId, this)
        withTimeout(10_000) {
            while (state.logs.isEmpty()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val log = state.logs.first()
        assertTrue("单步执行应成功：${log.detail}", log.ok)
        assertTrue("日志原因应标注单步测试：${log.reason}", log.reason.startsWith("单步测试"))
        assertNull("未选中的第 1 步不应被执行", state.engineGlobals["a"])
        assertEquals("15", state.engineGlobals["b"]?.toString()?.trim('"'))
        assertEquals(
            com.flowglass.demo.system.exec.StepStatus.SUCCESS,
            state.lastRunSteps[cmd.id]?.get(firstId)?.status,
        )
        assertEquals(
            com.flowglass.demo.system.exec.StepStatus.SUCCESS,
            state.lastRunSteps[cmd.id]?.get(secondId)?.status,
        )
    }

    @Test
    fun runsDisabledActionTemporarilyWithoutMutatingEnabledFlag() = runBlocking {
        val state = AppState()
        state.bindExecutionContext(RuntimeEnvironment.getApplication())
        val cmd = state.create(auto = false)
        val scriptOpt = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.script" }
        state.addItem(cmd.id, CommandSection.ACTIONS, scriptOpt)
        val actionId = requireNotNull(state.find(cmd.id)).actions.single().id
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, actionId, """{"script":"set('global.ran','yes')"}""")
        state.setItemEnabled(cmd.id, actionId, false)

        state.executeSingleAction(requireNotNull(state.find(cmd.id)), actionId, this)
        withTimeout(10_000) {
            while (state.logs.isEmpty()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(state.logs.first().ok)
        assertEquals("yes", state.engineGlobals["ran"]?.toString()?.trim('"'))
        assertFalse("单步测试不应改写原步骤停用状态", requireNotNull(state.find(cmd.id)).actions.single().enabled)
    }

    @Test
    fun runsNestedActionInsideBlockDirectly() = runBlocking {
        val state = AppState()
        state.bindExecutionContext(RuntimeEnvironment.getApplication())
        val cmd = state.create(auto = false)
        val ifOpt = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.if" }
        val scriptOpt = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.script" }
        state.addItem(cmd.id, CommandSection.ACTIONS, ifOpt)
        val ifId = requireNotNull(state.find(cmd.id)).actions.single().id
        state.addChildItem(cmd.id, ifId, null, scriptOpt)
        val childId = requireNotNull(state.find(cmd.id)).actions.single().children.single().id
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, childId, """{"script":"set('global.nested','ok')"}""")

        state.executeSingleAction(requireNotNull(state.find(cmd.id)), childId, this)
        withTimeout(10_000) {
            while (state.logs.isEmpty()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(state.logs.first().ok)
        assertEquals("ok", state.engineGlobals["nested"]?.toString()?.trim('"'))
        assertEquals(
            com.flowglass.demo.system.exec.StepStatus.SUCCESS,
            state.lastRunSteps[cmd.id]?.get(childId)?.status,
        )
    }
}
