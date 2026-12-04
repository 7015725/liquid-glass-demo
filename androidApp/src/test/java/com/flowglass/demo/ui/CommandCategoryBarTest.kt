package com.flowglass.demo.ui

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.*
import com.flowglass.engine.CommandCategory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class CommandCategoryBarTest {
    private fun state(auto: Boolean, count: Int): AppState = AppState().apply {
        setEngineRunning(false)
        val categories = (1..count).map { newCategory(auto, "类$it") }
        engineUi = engineUi.copy(categories = categories)
        for ((index, cat) in categories.withIndex()) listFor(auto).add(Cmd(10L + index, auto, Ic.Bolt, "指令${index + 1}", "",
            actions = emptyList(), userCategoryId = cat.id, enabled = index % 2 == 0))
        listFor(auto).add(Cmd(80, auto, Ic.Bolt, "无分类指令", "", actions = emptyList()))
    }
    @Test fun bothPagesDragWithoutSelectingThenTouchFilters() {
        for (auto in listOf(true, false)) {
            val state = state(auto, 8)
            ScreenHarness { Column(Modifier.fillMaxWidth()) { if (auto) AutoCommandsScreen(state) else OneTapCommandsScreen(state) } }.use { ui ->
                val page = if (auto) "auto" else "onetap"
                assertTrue("两页都要有独立单行栏", ui.hasTag("category-bar-$page"))
                val viewport = ui.tagNode("category-bar-$page").boundsInRoot
                val start = Offset(viewport.right - 12f, viewport.center.y)
                val end = Offset(viewport.left + 12f, viewport.center.y)
                repeat(4) {
                    val down = SystemClock.uptimeMillis()
                    ui.sendTouch(down, MotionEvent.ACTION_DOWN, start)
                    repeat(8) { step -> ui.pump(1); ui.sendTouch(down, MotionEvent.ACTION_MOVE, start + (end - start) * ((step + 1) / 8f)) }
                    ui.sendTouch(down, MotionEvent.ACTION_UP, end); ui.pump()
                }
                assertNull(if (auto) state.autoCategoryId else state.oneTapCategoryId)
                assertTrue(ui.hasTextContaining("无分类指令"))
                val last = state.categories(auto).last()
                val target = ui.tagNode("category-$page-${last.id}")
                assertTrue("真实滑动必须让末项进入视区", target.boundsInRoot.width > 0)
                ui.touch(target)
                assertEquals(last.id, if (auto) state.autoCategoryId else state.oneTapCategoryId)
                assertTrue(ui.hasTextContaining("指令8"))
                assertFalse(ui.hasTextContaining("无分类指令"))
            }
        }
    }
    @Test fun enabledAndSearchIntersectCategoriesWithoutChangingGlobalEnabledStatistic() {
        val state = state(true, 8)
        ScreenHarness { Column { AutoCommandsScreen(state) } }.use { ui ->
            val categories = state.categories(true)
            ui.touch(ui.tagNode("category-auto-${categories[1].id}"))
            assertTrue(ui.nodes().any { "指令2" in it.text() })
            ui.touch(ui.tagNode("category-only-enabled"))
            assertFalse(ui.nodes().any { "指令2" in it.text() })
            assertTrue(ui.nodes().any { "已启用 5 / 9 条" in it.text() })
            ui.touch(ui.tagNode("category-only-enabled"))
            assertTrue(ui.nodes().any { "指令2" in it.text() })
            state.query = "指令1"; ui.pump()
            assertFalse(ui.nodes().any { "指令2" in it.text() })
            state.query = null; ui.touch(ui.tagNode("category-auto-all"))
            assertTrue(ui.nodes().any { "无分类指令" in it.text() })
        }
    }
    @Test fun countsAndRestoredSelectionStayVisibleUntilUserDragsAway() {
        for (count in listOf(0, 2, 4, 8)) {
            val state = state(false, count)
            ScreenHarness { Column { OneTapCommandsScreen(state) } }.use { ui ->
                assertEquals(count + 1, ui.nodes().count { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("category-onetap-") == true })
                val chips = ui.nodes().filter { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("category-onetap-") == true }
                val visible = chips.count { it.boundsInRoot.width > 0 }
                assertEquals("常规短名五项完整可见", minOf(count + 1, 5), visible)
            }
        }
    }
}
