package com.flowglass.demo.ui

import com.flowglass.demo.system.exec.ExecutionEngine
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableType
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * FG-STO-11: the command editor's quick-add buttons must allocate an unused name and must not
 * rewrite an existing variable that happens to share the generated name.
 * FG-EDIT-11: the variable detail dialog must merge only the fields the user changed, so a
 * note-only save cannot roll back a value that a running command wrote while it was open.
 *
 * These tests drive the same AppState/Model entry points as the editor page: the quick-add pills
 * call [AppState.addEditorVariable], the rows call setGlobal/setLocal/removeGlobal/removeLocal,
 * and the detail dialog calls [AppState.saveVariableEdits] with the row it captured on open.
 * The page itself is not composed here because opening its Dialog stalls Robolectric's frame
 * pump (same limitation the repository's ConditionEditingTest documents for Popups).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorDataRestTest {
    // ---------------------------------------------------------------- FG-STO-11

    @Test
    fun quickAddGlobalAfterDeletingAnEntryKeepsTheExistingValue() {
        val state = AppState()
        val command = state.create(auto = false)
        state.addItem(command.id, CommandSection.ACTIONS, toastOption())
        state.openEditor(command.id)

        state.addEditorVariable(command.id, VariableScope.GLOBAL)
        state.addEditorVariable(command.id, VariableScope.GLOBAL)
        assertEquals(setOf("g1", "g2"), state.engineGlobals.keys)
        state.setGlobal("g2", "27")
        state.removeGlobal("g1")

        state.addEditorVariable(command.id, VariableScope.GLOBAL)

        assertEquals("仍存在的 g2 不能被新变量清空", JsonPrimitive("27"), state.engineGlobals["g2"])
        assertEquals("必须新增第三个变量", 2, state.engineGlobals.size)
        val added = state.engineGlobals.keys.single { it != "g2" }
        assertEquals("新变量必须是空值", JsonPrimitive(""), state.engineGlobals[added])

        val saved = AppState(AppStateJson.decode(AppStateJson.encode(state.snapshot())))
        assertEquals(JsonPrimitive("27"), saved.engineGlobals["g2"])
        assertEquals(2, saved.engineGlobals.size)
    }

    @Test
    fun quickAddLocalAfterDeletingAnEntryKeepsTheExistingValue() {
        val state = AppState()
        val command = state.create(auto = false)
        state.addItem(command.id, CommandSection.ACTIONS, toastOption())
        state.openEditor(command.id)

        state.addEditorVariable(command.id, VariableScope.LOCAL)
        state.addEditorVariable(command.id, VariableScope.LOCAL)
        assertEquals(listOf("var1", "var2"), state.localsOf(command.id).map { it.name })
        state.setLocal(command.id, "var2", "27", "text")
        state.removeLocal(command.id, "var1")

        state.addEditorVariable(command.id, VariableScope.LOCAL)

        val locals = state.localsOf(command.id)
        assertEquals("仍存在的 var2 不能被新变量清空", "27", locals.single { it.name == "var2" }.initial.toString().trim('"'))
        assertEquals("必须新增第三个变量", 2, locals.size)
        val added = locals.single { it.name != "var2" }
        assertEquals("新变量必须是空值", "", added.initial.toString().trim('"'))

        val saved = AppState(AppStateJson.decode(AppStateJson.encode(state.snapshot())))
        assertEquals("27", saved.localsOf(command.id).single { it.name == "var2" }.initial.toString().trim('"'))
    }

    // ---------------------------------------------------------------- FG-EDIT-11

    @Test
    fun savingOnlyTheNoteKeepsTheValueWrittenByTheEngine() {
        withOpenCount { state, option, write ->
            write(8)
            val error = state.saveVariableEdits(option, option.name, option.type, "备注已更新", option.value)
            assertNull("仅改备注必须保存成功", error)
        }.also { state ->
            assertEquals("只改备注不能回滚执行器已提交的新值", JsonPrimitive(8), state.engineGlobals["次数"])
            assertEquals("备注已更新", state.engineGlobalMeta.getValue("次数").note)
            val saved = AppState(AppStateJson.decode(AppStateJson.encode(state.snapshot())))
            assertEquals(JsonPrimitive(8), saved.engineGlobals["次数"])
            assertEquals("备注已更新", saved.engineGlobalMeta.getValue("次数").note)
        }
    }

    @Test
    fun valueOnlySavePreservesAnIndependentlyChangedNote() {
        withOpenCount { state, option, _ ->
            state.setVariableNote(null, "次数", "后台新备注", VariableScope.GLOBAL)
            val error = state.saveVariableEdits(option, option.name, option.type, option.note, "9")
            assertNull(error)
        }.also { state ->
            assertEquals(JsonPrimitive(9), state.engineGlobals["次数"])
            assertEquals("后台新备注", state.engineGlobalMeta.getValue("次数").note)
        }
    }

    @Test
    fun renameMovesTheCurrentValueRatherThanTheOpeningValue() {
        withOpenCount { state, option, write ->
            write(8)
            val error = state.saveVariableEdits(option, "累计次数", option.type, option.note, option.value)
            assertNull(error)
        }.also { state ->
            assertEquals(mapOf("累计次数" to JsonPrimitive(8)), state.engineGlobals)
            assertEquals("原备注", state.engineGlobalMeta.getValue("累计次数").note)
        }
    }

    @Test
    fun conflictingValueDoesNotPartiallyRenameOrUpdateTheNote() {
        withOpenCount { state, option, write ->
            write(8)
            val error = state.saveVariableEdits(option, "新次数", option.type, "未提交的备注", "9")
            assertNotNull("同一字段两边都改必须提示冲突", error)
            assertTrue("提示必须说明冲突：$error", error!!.contains("冲突"))
        }.also { state ->
            assertEquals("冲突时不能写入任何字段", mapOf("次数" to JsonPrimitive(8)), state.engineGlobals)
            assertEquals("原备注", state.engineGlobalMeta.getValue("次数").note)
        }
    }

    @Test
    fun savingADialogForADeletedVariableDoesNotRecreateIt() {
        withOpenCount { state, option, _ ->
            state.removeGlobal("次数")
            val error = state.saveVariableEdits(option, option.name, option.type, "不要重建", option.value)
            assertNotNull("变量已删除时必须拒绝保存", error)
        }.also { state ->
            assertTrue(state.engineGlobals.isEmpty())
            assertTrue(state.engineGlobalMeta.isEmpty())
        }
    }

    // ---------------------------------------------------------------- fixture

    private fun opened(state: AppState): VariableOption =
        VariableCatalog.forManager(state).single { it.name == "次数" && it.scope == VariableScope.GLOBAL }

    private fun withOpenCount(block: (AppState, VariableOption, (Int) -> Unit) -> Unit): AppState {
        val state = AppState()
        val engine = ExecutionEngine(RuntimeEnvironment.getApplication())
        state.bindExecutionEngine(engine)
        state.createVariable(VariableScope.GLOBAL, null, "次数", "int", "原备注", "7")
        // The dialog captures this row when the user taps it, before any engine write.
        val option = opened(state)
        block(state, option) { next ->
            requireNotNull(engine.variableWriter)("rule", emptyMap(), mapOf("次数" to next), state.documentEpoch)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("执行器写入必须先于保存完成", JsonPrimitive(next), state.engineGlobals["次数"])
        }
        return state
    }

    private fun toastOption() =
        CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" }
}
