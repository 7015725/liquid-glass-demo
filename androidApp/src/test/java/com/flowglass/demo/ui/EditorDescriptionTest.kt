package com.flowglass.demo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Automatic summaries are cancelled: only descriptions the user typed are kept. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorDescriptionTest {
    private fun loopOption() =
        CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.loop" }

    private fun toastOption() =
        CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" }

    @Test
    fun blankNewCommandIsDiscardedOnClose() {
        val state = AppState()
        val oneTap = state.create(auto = false)
        state.openEditor(oneTap.id)
        state.closeEditor()
        assertNull("空的一键指令不应留在列表", state.find(oneTap.id))
        assertEquals(0, state.oneTaps.size)

        val auto = state.create(auto = true)
        state.openEditor(auto.id)
        state.closeEditor()
        assertNull("空的自动指令不应留在列表", state.find(auto.id))
        assertEquals(0, state.autoCmds.size)
    }

    @Test
    fun explicitlyDeletingAnOpenBlankDraftClosesItWithoutASecondRemoval() {
        for (auto in listOf(false, true)) {
            val state = AppState()
            val other = state.create(auto)
            state.addItem(other.id, CommandSection.ACTIONS, toastOption())
            val draft = state.create(auto)
            state.openEditor(draft.id)
            state.delete(draft.id)
            assertNull(state.editing)
            assertNull(state.find(draft.id))
            assertEquals(listOf(other.id), (if (auto) state.autoCmds else state.oneTaps).map { it.id })
            state.delete(draft.id)
            assertNotNull(state.find(other.id))
        }
    }

    @Test
    fun deletingAnExistingOpenCommandCanBeUndoneAtItsOriginalPosition() {
        val state = AppState()
        val target = state.create(auto = false)
        state.addItem(target.id, CommandSection.ACTIONS, toastOption())
        state.createVariable(com.flowglass.engine.VariableScope.LOCAL, target.id, "次数", "int", "计数", "3")
        state.create(auto = false)
        state.openEditor(target.id)
        val commands = state.oneTaps.toList()
        val locals = state.localsOf(target.id)
        state.delete(target.id)
        assertNull(state.find(target.id))
        assertNull(state.ruleIdFor(target.id))
        state.undoDelete()
        assertEquals(commands, state.oneTaps.toList())
        assertEquals(locals, state.localsOf(target.id))
    }

    @Test
    fun newCommandWithAnActionIsKept() {
        val state = AppState()
        val cmd = state.create(auto = false)
        state.openEditor(cmd.id)
        state.addItem(cmd.id, CommandSection.ACTIONS, toastOption())
        state.closeEditor()

        assertNotNull("有动作的新指令应保留", state.find(cmd.id))
        assertEquals(1, state.oneTaps.size)
    }

    @Test
    fun loadingDropsBlankDefaultDrafts() {
        val state = AppState()
        val blank = state.create(auto = false)
        val decoded = AppStateJson.decode(AppStateJson.encode(state.snapshot()))
        val loaded = AppState(decoded)

        assertNull("旧版本留下的空白默认草稿应在加载时移除", loaded.find(blank.id))
        assertEquals(0, loaded.oneTaps.size)
    }

    @Test
    fun addingActionsDoesNotCreateSummary() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(cmd.id, CommandSection.ACTIONS, loopOption())
        state.setItemParameter(cmd.id, CommandSection.ACTIONS,
            requireNotNull(state.find(cmd.id)).actions.single().id, "按次数|5")

        assertEquals("自动摘要不应生成", "", requireNotNull(state.find(cmd.id)).desc)
    }

    @Test
    fun newCommandsHaveNoSummary() {
        val state = AppState()
        val auto = state.create(auto = true)
        val oneTap = state.create(auto = false)

        assertEquals("", requireNotNull(state.find(auto.id)).desc)
        assertEquals("", requireNotNull(state.find(oneTap.id)).desc)
    }

    @Test
    fun loadingClearsGeneratedTextAndKeepsEditedText() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(cmd.id, CommandSection.ACTIONS, loopOption())
        val raw = "循环：按次数|3"
        // Simulate a file written before summaries were cancelled: generated text, never edited.
        state.autoCmds[0] = state.autoCmds[0].copy(desc = raw, descriptionEdited = false)
        val decoded = AppStateJson.decode(AppStateJson.encode(state.snapshot()))
        val loaded = AppState(decoded)
        assertEquals("旧自动摘要应在加载时清空", "", requireNotNull(loaded.find(cmd.id)).desc)

        state.autoCmds[0] = state.autoCmds[0].copy(desc = "我自己的说明", descriptionEdited = true)
        val edited = AppState(AppStateJson.decode(AppStateJson.encode(state.snapshot())))
        assertEquals("手改描述不能被覆盖", "我自己的说明", requireNotNull(edited.find(cmd.id)).desc)
    }
}
