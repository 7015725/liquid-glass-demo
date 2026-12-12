package com.flowglass.demo.ui

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorDragRowTest {
    @Test
    fun draggingTheHandleReordersWithoutOpeningTheEditor() {
        val state = AppState()
        val command = state.create(auto = true)
        state.addItem(
            command.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.delay" },
        )
        state.addItem(
            command.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" },
        )
        val before = requireNotNull(state.find(command.id)).actions
        val first = before[0]
        val second = before[1]
        state.openEditor(command.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            val start = ui.tagNode("action-item-${second.id}").boundsInRoot.center
            val target = ui.tagNode("action-item-${first.id}").boundsInRoot.top + 8f
            val end = Offset(start.x, target)
            val down = SystemClock.uptimeMillis()
            ui.sendTouch(down, MotionEvent.ACTION_DOWN, start)
            ui.pump(24)
            Thread.sleep(700)
            ui.pump(8)
            // Compose's PointerInput.withTimeout uses a two-stage delay (timeout - 8ms, then 8ms);
            // wait for the second micro-delay to fire before sending drag move events.
            Thread.sleep(30)
            ui.pump(4)
            repeat(12) { step ->
                ui.sendTouch(down, MotionEvent.ACTION_MOVE, start + (end - start) * ((step + 1) / 12f))
                ui.pump(2)
            }
            ui.sendTouch(down, MotionEvent.ACTION_UP, end)
            ui.pump()

            assertEquals(
                "拖过首行阈值后，第二条动作必须移动到第一条前面",
                listOf(second.id, first.id),
                requireNotNull(state.find(command.id)).actions.map { it.id },
            )
            assertNull("长按行拖动不能触发行点击进入参数页", state.actionEditing)
        }
    }

    @Test
    fun smallMoveBelowHalfRowKeepsOrder() {
        val state = AppState()
        val command = state.create(auto = true)
        state.addItem(
            command.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.delay" },
        )
        state.addItem(
            command.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" },
        )
        val before = requireNotNull(state.find(command.id)).actions
        val first = before[0]
        val second = before[1]
        state.openEditor(command.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            val start = ui.tagNode("action-item-${second.id}").boundsInRoot.center
            val end = Offset(start.x, start.y - 24f)
            val down = SystemClock.uptimeMillis()
            ui.sendTouch(down, MotionEvent.ACTION_DOWN, start)
            ui.pump(24)
            Thread.sleep(700)
            ui.pump(8)
            Thread.sleep(30)
            ui.pump(4)
            repeat(6) { step ->
                ui.sendTouch(down, MotionEvent.ACTION_MOVE, start + (end - start) * ((step + 1) / 6f))
                ui.pump(2)
            }
            ui.sendTouch(down, MotionEvent.ACTION_UP, end)
            ui.pump()

            assertEquals(
                "未拖过半行时不得交换顺序",
                before.map { it.id },
                requireNotNull(state.find(command.id)).actions.map { it.id },
            )
            assertNull("未达到阈值也不能误开参数页", state.actionEditing)
        }
    }
}
