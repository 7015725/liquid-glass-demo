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

    @Test fun uiOnlyChangesAreDistinctSnapshots() {
        val before = PersistedAppState(emptyList(), emptyList(), emptyList(), true, 1)
        val after = PersistedAppState(emptyList(), emptyList(), emptyList(), true, 1,
            engineUi = RuleUiMetadata(startedAt = 17))
        assertNotEquals("仅 UI metadata 变化也必须触发 snapshotFlow", before, after)
        assertNotEquals(before.hashCode(), after.hashCode())
    }

    @Test fun saverAndProcessNavigationRestoreStablePageIdsAndEnabledFilter() {
        val auto = newCategory(true, "家中")
        val tap = newCategory(false, "家中")
        val before = NavSnapshot(tab = 2, autoCategoryId = auto.id, oneTapCategoryId = tap.id, onlyEnabled = true)
        val encoded = requireNotNull(with(NavSnapshotSaver) { object : androidx.compose.runtime.saveable.SaverScope {
            override fun canBeSaved(value: Any) = true
        }.save(before) })
        val nav = requireNotNull(NavSnapshotSaver.restore(encoded))
        assertEquals("导航保存器不能丢失稳定分类ID", before, nav)
        val state = AppState().apply { engineUi = engineUi.copy(categories = listOf(auto, tap)) }
        restoreNavigation(state, nav)
        assertEquals(auto.id, state.autoCategoryId)
        assertEquals(tap.id, state.oneTapCategoryId)
        assertTrue(state.onlyEnabled)
        val invalid = state.snapshot().let(::AppState)
        restoreNavigation(invalid, nav.copy(autoCategoryId = tap.id, oneTapCategoryId = "不存在"))
        assertNull("跨页身份不能恢复", invalid.autoCategoryId)
        assertNull("悬空身份退回全部", invalid.oneTapCategoryId)
    }

    @Test fun oldSixIsBackedUpAndUpgradedWithoutAutomaticCategories() {
        org.junit.Assume.assumeFalse(
            "AtomicFile 在 Windows 上无法覆盖已有文件，请在 Linux CI 上运行",
            System.getProperty("os.name").orEmpty().startsWith("Windows"),
        )
        val state = AppState().also { it.autoCmds += Cmd(72, true, Ic.Bolt, "旧亮屏", "保留",
            actions = emptyList(), category = 4, enabled = true, executionSide = "system") }
        val old = org.json.JSONObject(AppStateJson.encode(state.snapshot())).put("formatVersion", 6).apply {
            getJSONObject("ui").remove("categories")
            getJSONObject("ui").getJSONObject("presentation").keys().forEach { key ->
                getJSONObject("ui").getJSONObject("presentation").getJSONObject(key).remove("userCategoryId")
            }
        }.toString()
        val folder = java.nio.file.Files.createTempDirectory("category-migrate").toFile()
        val file = java.io.File(folder, "commands.json").also { it.writeText(old) }
        val loaded = CommandStore(file).load()
        assertNull(loaded.error)
        assertEquals("文档格式必须升级", CURRENT_FORMAT_VERSION, org.json.JSONObject(file.readText()).getInt("formatVersion"))
        assertEquals(old, java.io.File(folder, "commands.v6.bak.json").readText())
        val cmd = loaded.saved!!.autoCmds.single()
        assertEquals("旧亮屏", cmd.title)
        assertTrue(cmd.enabled)
        assertEquals("system", cmd.executionSide)
        assertEquals(4, cmd.category)
        val json = org.json.JSONObject(AppStateJson.encode(loaded.saved))
        assertEquals(0, json.getJSONObject("ui").getJSONArray("categories").length())
        val sidecars = json.getJSONObject("ui").getJSONObject("presentation")
        assertTrue(sidecars.getJSONObject(sidecars.keys().next()).isNull("userCategoryId"))
    }

    @Test fun namesUseCodePointsAndPageLocalCaseInsensitiveIdentity() {
        val cat = newCategory(true, " 家中 ")
        assertEquals("家中", cat.name)
        assertNull(categoryNameProblem("😀".repeat(64), true, listOf(cat)))
        assertEquals("分类名称最多64个字符", categoryNameProblem("😀".repeat(65), true, emptyList()))
        assertEquals("分类名称不能为空", categoryNameProblem("  \n ", true, emptyList()))
        assertNotNull(categoryNameProblem("home", true, listOf(newCategory(true, "Home"))))
        assertNull(categoryNameProblem("home", false, listOf(newCategory(true, "Home"))))
    }
}
