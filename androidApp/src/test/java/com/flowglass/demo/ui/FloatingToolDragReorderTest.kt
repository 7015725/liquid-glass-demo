package com.flowglass.demo.ui

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.system.floatingtool.FloatingToolManager
import com.flowglass.engine.FloatingToolCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FloatingToolDragReorderTest {

    private fun openFloatingToolEditor(state: AppState, cmd: Cmd): CommandItem {
        val option = CommandCatalog.options(CommandSection.ACTIONS)
            .single { it.typeId == FloatingToolCodec.SHOW_TYPE_ID }
        state.addItem(cmd.id, CommandSection.ACTIONS, option)
        state.openEditor(cmd.id)
        val action = requireNotNull(state.find(cmd.id)).actions.single()
        state.openComponentEditor(cmd.id, CommandSection.ACTIONS, action)
        return action
    }

    private fun ScreenHarness.dragRowAbove(fromTag: String, targetY: Float) =
        dragRowTo(fromTag, targetY)

    private fun ScreenHarness.dragRowTo(fromTag: String, endY: Float) {
        val start = nodes().first { tag(it) == fromTag }.boundsInRoot.center
        val end = Offset(start.x, endY)
        val down = SystemClock.uptimeMillis()
        sendTouch(down, MotionEvent.ACTION_DOWN, start)
        pump(24)
        Thread.sleep(700)
        pump(8)
        Thread.sleep(30)
        pump(4)
        repeat(12) { step ->
            sendTouch(down, MotionEvent.ACTION_MOVE, start + (end - start) * ((step + 1) / 12f))
            pump(2)
        }
        sendTouch(down, MotionEvent.ACTION_UP, end)
        pump()
    }

    @Test
    fun floatingButtonListSupportsLongPressDragReorder() {
        val state = AppState()
        val cmd = state.create(auto = true)
        openFloatingToolEditor(state, cmd)

        ScreenHarness { ComponentEditorHost(state) }.use { ui ->
            assertTrue("应打开悬浮工具编辑器", ui.hasTag("floating-tool-editor"))
            ui.click("添加悬浮按钮")
            ui.click("添加悬浮按钮")
            assertTrue("应有 3 个按钮", ui.hasTextContaining("悬浮按钮（3）"))
            assertFalse("有长按拖动后不应再显示上移按钮", ui.hasLabel("上移"))
            assertFalse("有长按拖动后不应再显示下移按钮", ui.hasLabel("下移"))

            val targetY = ui.nodes().first { tag(it) == "floating-tool-btn-row-0" }.boundsInRoot.top + 8f
            ui.dragRowAbove("floating-tool-btn-row-1", targetY)

            assertTrue("拖动不能误打开按钮配置页", ui.hasTag("floating-tool-editor"))
            assertFalse("拖动后仍在主编辑页", ui.hasTag("floating-tool-button-editor"))
            ui.click("完成")
        }

        val saved = requireNotNull(state.find(cmd.id)).actions.single().parameter
        val (_, rawConfig) = FloatingToolManager.parseShowParams(saved)
        val decoded = FloatingToolCodec.decode(rawConfig)
        assertEquals(
            "长按拖动第二行越过首行后，按钮顺序应变为 2、1、3",
            listOf("按钮 2", "按钮 1", "按钮 3"),
            decoded.buttons.map { it.label },
        )
    }

    @Test
    fun smallMoveBelowHalfRowKeepsButtonOrder() {
        val state = AppState()
        val cmd = state.create(auto = true)
        openFloatingToolEditor(state, cmd)

        ScreenHarness { ComponentEditorHost(state) }.use { ui ->
            assertTrue("应打开悬浮工具编辑器", ui.hasTag("floating-tool-editor"))
            ui.click("添加悬浮按钮")
            val startY = ui.nodes().first { tag(it) == "floating-tool-btn-row-1" }.boundsInRoot.center.y
            ui.dragRowTo("floating-tool-btn-row-1", startY - 24f)
            assertTrue("轻拖后仍在主编辑页", ui.hasTag("floating-tool-editor"))
            ui.click("完成")
        }

        val saved = requireNotNull(state.find(cmd.id)).actions.single().parameter
        val (_, rawConfig) = FloatingToolManager.parseShowParams(saved)
        val decoded = FloatingToolCodec.decode(rawConfig)
        assertEquals(
            "位移未超过半行时不得交换按钮顺序",
            listOf("按钮 1", "按钮 2"),
            decoded.buttons.map { it.label },
        )
    }

    @Test
    fun buttonTaskListsSupportLongPressDragReorderForTapAndLongPress() {
        val state = AppState()
        val cmd = state.create(auto = true)
        openFloatingToolEditor(state, cmd)

        ScreenHarness { ComponentEditorHost(state) }.use { ui ->
            assertTrue("应打开悬浮工具编辑器", ui.hasTag("floating-tool-editor"))
            ui.touch(ui.nodes().first { tag(it) == "floating-tool-btn-row-0" })
            assertTrue("真实点按行应进入按钮配置页", ui.hasTag("floating-tool-button-editor"))

            // Tap actions: 关闭悬浮工具 then Toast 提示
            ui.click("添加单击动作")
            ui.type("floating-tool-action-search", "关闭悬浮工具", dialog = true)
            ui.click("关闭悬浮工具", dialog = true)
            assertTrue("关闭悬浮工具应打开子动作参数页", ui.hasTag("floating-tool-subaction-editor"))
            ui.click("完成")
            ui.click("添加单击动作")
            ui.type("floating-tool-action-search", "Toast", dialog = true)
            ui.click("Toast 提示", dialog = true)
            assertTrue("Toast 提示应打开子动作参数页", ui.hasTag("floating-tool-subaction-editor"))
            ui.click("完成")
            assertFalse("任务列表有长按拖动后不应再显示上移按钮", ui.hasLabel("上移"))
            assertFalse("任务列表有长按拖动后不应再显示下移按钮", ui.hasLabel("下移"))

            val tapTargetY = ui.nodes().first { tag(it) == "floating-tool-subaction-row-0" }.boundsInRoot.top + 8f
            ui.dragRowAbove("floating-tool-subaction-row-1", tapTargetY)
            assertTrue("拖动后仍留在按钮配置页", ui.hasTag("floating-tool-button-editor"))
            assertFalse("拖动不能误打开子动作参数页", ui.hasTag("floating-tool-subaction-editor"))

            // Long-press actions: same two actions, then drag the Toast row above close.
            ui.clickTagged("floating-tool-tab-longpress")
            ui.click("添加长按动作")
            ui.type("floating-tool-action-search", "关闭悬浮工具", dialog = true)
            ui.click("关闭悬浮工具", dialog = true)
            assertTrue("长按动作应打开子动作参数页", ui.hasTag("floating-tool-subaction-editor"))
            ui.click("完成")
            ui.click("添加长按动作")
            ui.type("floating-tool-action-search", "Toast", dialog = true)
            ui.click("Toast 提示", dialog = true)
            assertTrue("长按 Toast 应打开子动作参数页", ui.hasTag("floating-tool-subaction-editor"))
            ui.click("完成")

            val longTargetY = ui.nodes().first { tag(it) == "floating-tool-subaction-row-0" }.boundsInRoot.top + 8f
            ui.dragRowAbove("floating-tool-subaction-row-1", longTargetY)
            assertTrue("长按列表拖动后仍留在按钮配置页", ui.hasTag("floating-tool-button-editor"))
            assertFalse("长按列表拖动不能误打开子动作参数页", ui.hasTag("floating-tool-subaction-editor"))

            ui.click("完成")
            assertTrue("应返回悬浮工具主编辑页", ui.hasTag("floating-tool-editor"))
            ui.click("完成")
        }

        val saved = requireNotNull(state.find(cmd.id)).actions.single().parameter
        val (_, rawConfig) = FloatingToolManager.parseShowParams(saved)
        val button = FloatingToolCodec.decode(rawConfig).buttons.single()
        assertEquals(
            "单击任务第二行拖到首行后应变为 Toast、关闭悬浮工具",
            listOf("action.toast", FloatingToolCodec.CLOSE_TYPE_ID),
            button.tapActions.map { it.type },
        )
        assertEquals(
            "长按任务第二行拖到首行后应变为 Toast、关闭悬浮工具",
            listOf("action.toast", FloatingToolCodec.CLOSE_TYPE_ID),
            button.longPressActions.map { it.type },
        )
    }
}

/** The test file keeps its node helper local so the shared harness stays unchanged. */
private fun tag(node: androidx.compose.ui.semantics.SemanticsNode): String? =
    node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)
