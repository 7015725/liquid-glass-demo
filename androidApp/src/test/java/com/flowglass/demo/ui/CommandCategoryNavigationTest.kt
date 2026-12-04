package com.flowglass.demo.ui

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommandCategoryNavigationTest {
    @Test fun saverAndProcessNavigationRestoreStablePageIdsAndEnabledFilter() {
        val auto = newCategory(true, "家中")
        val tap = newCategory(false, "家中")
        val before = NavSnapshot(tab = 2, autoCategoryId = auto.id, oneTapCategoryId = tap.id, onlyEnabled = true)
        val encoded = requireNotNull(with(NavSnapshotSaver) { object : SaverScope {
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
}
