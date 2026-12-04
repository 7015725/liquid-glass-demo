package com.flowglass.demo.ui

import com.flowglass.engine.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommandCategoryDataTest {
    private val cat = CommandCategory("95c4d411-1835-45bf-a9e4-572f91bd9ea1", "家中", true)
    private fun fixture(): AppState {
        val state = AppState()
        val command = state.create(true)
        state.rename(command.id, "真实指令")
        state.setEnabled(command.id, true)
        state.setExecutionSide(command.id, "system")
        state.engineUi = state.engineUi.copy(categories = listOf(cat), presentation =
            state.engineUi.presentation.mapValues { (_, p) -> p.copy(userCategoryId = cat.id) })
        return AppState(state.snapshot().toRuleDocument().copy(ui = state.engineUi).toPersistedAppState())
    }
    @Test fun mapperRebuildAndDuplicateUndoKeepStableCategoryAndExecutionFields() {
        val state = fixture()
        val id = state.autoCmds.single().id
        state.rename(id, "改名后")
        val document = state.snapshot().toRuleDocument()
        assertEquals("mapper 重建不能吞掉归类", cat.id, document.ui.presentation.values.single().userCategoryId)
        assertEquals(listOf(cat), document.ui.categories)
        assertTrue(document.rules.single().enabled)
        assertEquals("system", document.rules.single().executionSide)
        val copy = state.duplicate(id)!!
        assertEquals(cat.id, state.snapshot().toRuleDocument().ui.presentation.values.first { it.legacyId == copy }.userCategoryId)
        state.delete(id)
        state.undoDelete()
        val rebuilt = AppStateJson.decode(AppStateJson.encode(state.snapshot())).toRuleDocument()
        assertTrue(rebuilt.ui.presentation.values.all { it.userCategoryId == cat.id })
        assertEquals(2, rebuilt.rules.size)
    }
    @Test fun stableIdentitySurvivesDirectoryReorderAndCopyUndoOnBothPages() {
        for (auto in listOf(true, false)) {
            val category = newCategory(auto, "保持归类")
            val other = newCategory(auto, "另一个")
            val seed = AppState()
            val command = seed.create(auto)
            seed.rename(command.id, "跨页样本")
            val withDirectory = CategoryEdit.Add(category).applyTo(seed.snapshot())
            val assigned = CategoryEdit.Assign(command.id, category.id).applyTo(withDirectory)
            val state = AppState(assigned).apply { engineUi = engineUi.copy(categories = listOf(other, category)) }
            assertEquals(category.id, state.snapshot().toRuleDocument().toPersistedAppState().let { if (auto) it.autoCmds else it.oneTaps }.single().userCategoryId)
            val copy = state.duplicate(command.id)!!
            assertEquals(category.id, state.find(copy)!!.userCategoryId)
            state.delete(command.id); state.undoDelete()
            val roundTrip = AppState(AppStateJson.decode(AppStateJson.encode(state.snapshot())))
            assertEquals(listOf(other, category), roundTrip.categories(auto))
            assertTrue(roundTrip.listFor(auto).all { it.userCategoryId == category.id })
            val dangling = state.snapshot().toRuleDocument().copy(ui = state.engineUi.copy(categories = emptyList())).toPersistedAppState()
            assertTrue((dangling.autoCmds + dangling.oneTaps).all { it.userCategoryId == null })
        }
    }
    @Test fun backupPreservesCategoriesButSingleTransferClearsThem() {
        val state = fixture()
        val backup = parseImport(exportBackupJson(state, ThemeMode.DARK), state)
        assertEquals(listOf(cat), backup.document.ui.categories)
        assertEquals(cat.id, backup.document.ui.presentation.values.single().userCategoryId)
        val transfer = parseImport(exportCommandJson(state, state.autoCmds.single()), state)
        assertTrue("单指令不得泄漏目录", transfer.document.ui.categories.isEmpty())
        assertTrue(transfer.document.ui.presentation.values.all { it.userCategoryId == null })
        val target = fixture()
        target.applyCommandImport(transfer)
        assertNull(target.snapshot().toRuleDocument().ui.presentation.values.last().userCategoryId)
    }
}
