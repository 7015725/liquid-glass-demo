package com.flowglass.demo.ui

import com.flowglass.engine.VariableScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** UIE-005 / UIE-006：新指令的局部变量与副本的局部变量都必须真正落到 canonical rule。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NewCommandVariableTest {
    @Test
    fun aLocalVariableCanBeCreatedForACommandCreatedInThisProcess() {
        val state = AppState()
        val cmd = state.create(auto = true)

        state.createVariable(VariableScope.LOCAL, cmd.id, "次数", "int", "", "3")

        assertNotNull("新指令必须立即拥有 canonical rule", state.ruleIdFor(cmd.id))
        assertEquals(listOf("次数"), state.localsOf(cmd.id).map { it.name })
    }

    @Test
    fun duplicatingACommandCopiesItsLocalVariables() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.createVariable(VariableScope.LOCAL, cmd.id, "次数", "int", "计数", "3")
        state.addItem(cmd.id, CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" })

        val copyId = requireNotNull(state.duplicate(cmd.id))

        val original = state.ruleIdFor(cmd.id)
        val copied = state.ruleIdFor(copyId)
        assertNotNull(copied)
        assertNotEquals(original, copied)
        assertEquals(state.localsOf(cmd.id), state.localsOf(copyId))
        val copyRule = state.engineRules.single { it.id == state.ruleIdFor(copyId) }
        val copyActions = state.find(copyId)!!.actions
        assertEquals(copyActions.map { it.id }, copyRule.actions.map { it.id })
    }

    @Test
    fun deletingACommandRemovesItsRuleAndUndoRestoresIt() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.createVariable(VariableScope.LOCAL, cmd.id, "次数", "int", "", "3")
        val ruleId = requireNotNull(state.ruleIdFor(cmd.id))

        state.delete(cmd.id)
        assertTrue(state.engineRules.none { it.id == ruleId })

        state.undoDelete()
        assertNotNull(state.ruleIdFor(cmd.id))
        assertEquals(listOf("次数"), state.localsOf(cmd.id).map { it.name })
    }

    @Test
    fun aNewCommandOwnsItsRuleAndCanEditALocalBeforeTheFirstSave() {
        val state = AppState()
        val cmd = state.create(auto = false)
        assertNotNull("新指令必须立即拥有 canonical rule", state.ruleIdFor(cmd.id))
        assertNotNull("新指令必须立即拥有 presentation", state.engineUi.presentation[state.ruleIdFor(cmd.id)])
        state.addEditorVariable(cmd.id, VariableScope.LOCAL)
        state.setLocal(cmd.id, "var1", "改过", "text")
        assertEquals(listOf("var1"), state.localsOf(cmd.id).map { it.name })
        assertEquals(kotlinx.serialization.json.JsonPrimitive("改过"), state.localsOf(cmd.id).single().initial)
    }

    @Test
    fun aRuntimeCreatedLocalSurvivesTheFirstSaveOfANewCommand() = kotlinx.coroutines.runBlocking {
        val state = AppState()
        state.bindExecutionContext(org.robolectric.RuntimeEnvironment.getApplication())
        val created = state.create(auto = false)
        val option = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.set_var" }
        state.addItem(created.id, CommandSection.ACTIONS, option)
        val item = requireNotNull(state.find(created.id)).actions.single()
        state.setItemParameter(created.id, CommandSection.ACTIONS, item.id, "次数|int|7|set|local|true")

        val job = requireNotNull(state.execute(requireNotNull(state.find(created.id)), this, "首次运行"))
        kotlinx.coroutines.withTimeout(30_000) {
            while (!job.isCompleted || state.logs.isEmpty()) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                kotlinx.coroutines.delay(10)
            }
        }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val log = state.logs.first()
        assertTrue("执行应成功：${log.detail}", log.ok)
        assertEquals(listOf("次数"), state.localsOf(created.id).map { it.name })
        assertEquals(kotlinx.serialization.json.JsonPrimitive(7), state.localsOf(created.id).single().initial)

        val reloaded = AppState(AppStateJson.decode(AppStateJson.encode(state.snapshot())))
        assertEquals(listOf("次数"), reloaded.localsOf(created.id).map { it.name })
        assertEquals(kotlinx.serialization.json.JsonPrimitive(7), reloaded.localsOf(created.id).single().initial)
    }

    @Test
    fun aSavedGlobalIsVisibleInsideTheScriptAtTheRealEntryPoint() = kotlinx.coroutines.runBlocking {
        val state = AppState()
        state.bindExecutionContext(org.robolectric.RuntimeEnvironment.getApplication())
        state.setGlobal("count", "7")
        val cmd = Cmd(
            id = 1, auto = false, ic = Ic.Bolt, title = "读全局变量", desc = "",
            actions = listOf(CommandItem(1, "执行脚本", """{"script":"get('count')"}""", Ic.Bolt, "action.script")),
        )
        state.oneTaps.add(cmd)
        state.execute(cmd, this, "测试")
        kotlinx.coroutines.withTimeout(10_000) {
            while (state.logs.isEmpty()) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                kotlinx.coroutines.delay(10)
            }
        }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val log = state.logs.first()
        assertTrue("执行应成功：${log.detail}", log.ok)
        assertTrue("脚本必须读到已保存的全局变量：${log.detail}", log.detail.contains("脚本返回：7"))
    }

    @Test
    fun persistedTriggerVariablesShadowGlobalWithLocalAndSkipBadTypes() {
        val state = AppState()
        state.engineGlobals = mapOf(
            "dup" to kotlinx.serialization.json.JsonPrimitive("global-value"),
            "g1" to kotlinx.serialization.json.JsonPrimitive("seven"),
            "bad" to kotlinx.serialization.json.JsonPrimitive("not-a-number"),
        )
        state.engineGlobalMeta = mapOf(
            "dup" to com.flowglass.engine.GlobalVariableMeta(type = "text"),
            "g1" to com.flowglass.engine.GlobalVariableMeta(type = "text"),
            "bad" to com.flowglass.engine.GlobalVariableMeta(type = "int"),
        )
        state.engineRules = listOf(
            com.flowglass.engine.Rule(
                id = "r1", name = "r1",
                locals = listOf(com.flowglass.engine.LocalVariable("dup", "text", kotlinx.serialization.json.JsonPrimitive("local-value"))),
            ),
        )
        val values = state.persistedVariablesFor("r1")
        assertEquals("local-value", values["dup"])
        assertEquals("seven", values["g1"])
        org.junit.Assert.assertFalse(values.containsKey("bad"))
    }
}
