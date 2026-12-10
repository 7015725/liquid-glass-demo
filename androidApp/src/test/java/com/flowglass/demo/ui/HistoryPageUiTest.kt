package com.flowglass.demo.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Execution history and a single run log must be full pages, not the old 78%-height sheet.
 * The tags also let the navigation tests distinguish a page from an editor side panel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryPageUiTest {
    private fun log(id: Long = 42L) = RunLog(
        id, "名指令", "状态栏拉出 / 收起 · 06:33", "06:33", true, Ic.Bolt,
        detail = "通知已发送",
    )

    @Test
    fun historyIsAFullScreenPage() {
        val state = AppState()
        state.logs.add(log())
        ScreenHarness { HistoryPanel(state) {} }.use { ui ->
            assertTrue("执行记录必须是独立页面", ui.hasTag("history-page"))
            assertFalse("执行记录不能再是底部面板", ui.hasTag("editor-panel"))
            assertTrue("执行记录标题必须可见", ui.hasTextContaining("执行记录"))
            val page = ui.tagNode("history-page").boundsInRoot
            assertTrue("执行记录页必须占满宽度，实际=${page.width}", page.width >= 1000f)
            assertTrue("执行记录页必须占满高度，实际=${page.height}", page.height >= 1800f)
        }
    }

    @Test
    fun singleRunLogIsAFullScreenPage() {
        ScreenHarness { RunLogPanel(log()) {} }.use { ui ->
            assertTrue(
                "执行日志必须是全屏页面",
                ui.waitFor { ui.hasTag("run-log-page") },
            )
            assertFalse("执行日志不能再是侧边面板", ui.hasTag("editor-panel"))
            val page = ui.tagNode("run-log-page").boundsInRoot
            assertTrue("执行日志页必须占满宽度，实际=${page.width}", page.width >= 1000f)
            assertTrue("执行日志页必须占满高度，实际=${page.height}", page.height >= 1800f)
        }
    }
}
