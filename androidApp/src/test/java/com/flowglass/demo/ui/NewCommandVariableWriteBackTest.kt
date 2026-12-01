package com.flowglass.demo.ui

import android.os.Looper
import com.flowglass.engine.VariableScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * FG-STO-09: a command created in this process must own its canonical rule before the first
 * save, so local variables can be added/edited and a run's set_var write-back has a rule to land
 * on. The audit scenario never opens the variable manager first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NewCommandVariableWriteBackTest {
    private fun addSetVariable(state: AppState, cmdId: Long) {
        val option = CommandCatalog.options(CommandSection.ACTIONS)
            .single { it.typeId == "action.set_var" }
        state.addItem(cmdId, CommandSection.ACTIONS, option)
        val item = requireNotNull(state.find(cmdId)).actions.single()
        state.setItemParameter(cmdId, CommandSection.ACTIONS, item.id, "次数|int|7|set|local|true")
    }

    @Test
    fun aNewCommandOwnsItsRuleAndCanEditALocalBeforeTheFirstSave() {
        val state = AppState()
        val cmd = state.create(auto = false)

        assertNotNull("新指令必须立即拥有 canonical rule", state.ruleIdFor(cmd.id))
        assertNotNull(
            "新指令必须立即拥有 presentation",
            state.engineUi.presentation[state.ruleIdFor(cmd.id)],
        )
        state.addEditorVariable(cmd.id, VariableScope.LOCAL)
        state.setLocal(cmd.id, "var1", "改过", "text")

        assertEquals(listOf("var1"), state.localsOf(cmd.id).map { it.name })
        assertEquals(JsonPrimitive("改过"), state.localsOf(cmd.id).single().initial)
    }

    @Test
    fun aRuntimeCreatedLocalSurvivesTheFirstSaveOfANewCommand() = runBlocking {
        val state = AppState()
        state.bindExecutionContext(RuntimeEnvironment.getApplication())
        val created = state.create(auto = false)
        addSetVariable(state, created.id)

        val job = requireNotNull(state.execute(requireNotNull(state.find(created.id)), this, "首次运行"))
        withTimeout(30_000) {
            while (!job.isCompleted || state.logs.isEmpty()) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        shadowOf(Looper.getMainLooper()).idle()

        val log = state.logs.first()
        assertTrue("执行应成功：${log.detail}", log.ok)
        assertEquals(
            "set_var 的运行写回必须落到新指令自己的规则",
            listOf("次数"),
            state.localsOf(created.id).map { it.name },
        )
        assertEquals(JsonPrimitive(7), state.localsOf(created.id).single().initial)

        val reloaded = AppState(AppStateJson.decode(AppStateJson.encode(state.snapshot())))
        assertEquals(
            "首次普通保存后局部变量不能丢失",
            listOf("次数"),
            reloaded.localsOf(created.id).map { it.name },
        )
        assertEquals(JsonPrimitive(7), reloaded.localsOf(created.id).single().initial)
    }
}
