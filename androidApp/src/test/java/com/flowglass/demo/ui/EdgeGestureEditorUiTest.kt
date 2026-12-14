package com.flowglass.demo.ui

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EdgeGestureEditorUiTest {

    @After
    fun tearDown() {
        EdgeGesturePreviewTestHooks.onPreview = null
    }

    @Test
    fun segmentChipsSwitchBetweenTopMiddleBottomAndLeftMiddleRightAndTriggerLiveScreenPreview() {
        val previews = mutableListOf<EdgeGesturePreviewSpec>()
        EdgeGesturePreviewTestHooks.onPreview = { previews += it }

        withEdgeGestureDraft { state, h ->
            // Default edge is 任意边缘 -> segment options show 整条边 / 上/左 / 中 / 下/右
            assertTrue("任意边缘默认应展示「上/左」", h.hasLabel("上/左"))
            assertTrue("任意边缘默认应展示「中」", h.hasLabel("中"))
            assertTrue("任意边缘默认应展示「下/右」", h.hasLabel("下/右"))
            assertFalse("不应再出现旧文案「起始段」", h.hasLabel("起始段"))
            assertFalse("不应再出现旧文案「末端段」", h.hasLabel("末端段"))

            // Tap 右侧 -> real-screen preview triggers for right whole edge (no arrows yet)
            // and segment chips switch to 上 / 中 / 下.
            h.click("右侧")
            assertTrue("选择右侧后边内位置应切为「上」", h.hasLabel("上"))
            assertTrue("选择右侧后边内位置应切为「中」", h.hasLabel("中"))
            assertTrue("选择右侧后边内位置应切为「下」", h.hasLabel("下"))
            assertEquals(EdgePreviewSide.RIGHT, previews.last().edge)
            assertEquals(EdgePreviewSegment.ANY, previews.last().segment)
            assertEquals(EdgePreviewDirection.ANY, previews.last().direction)

            // Tap 下 -> real-screen preview narrows to right bottom third; parameter uses 「下」.
            h.click("下")
            assertEquals(EdgePreviewSide.RIGHT, previews.last().edge)
            assertEquals(EdgePreviewSegment.END, previews.last().segment)
            assertEquals(EdgePreviewDirection.ANY, previews.last().direction)
            assertEquals("右侧|下|任意方向|8%|关闭", requireNotNull(state.componentDraft).item.parameter)

            // Tap 向左 -> real-screen preview now carries direction LEFT so swipe arrow draws!
            h.click("向左")
            assertEquals(EdgePreviewSide.RIGHT, previews.last().edge)
            assertEquals(EdgePreviewSegment.END, previews.last().segment)
            assertEquals(EdgePreviewDirection.LEFT, previews.last().direction)
            assertEquals("右侧|下|向左|8%|关闭", requireNotNull(state.componentDraft).item.parameter)

            // Switch edge to 顶部 -> segment chips switch to 左 / 中 / 右, keeping canonical `end` -> 「右」!
            h.click("顶部")
            assertTrue("选择顶部后边内位置应切为「左」", h.hasLabel("左"))
            assertTrue("选择顶部后边内位置应切为「中」", h.hasLabel("中"))
            assertTrue("选择顶部后边内位置应切为「右」", h.hasLabel("右"))
            assertEquals(EdgePreviewSide.TOP, previews.last().edge)
            assertEquals(EdgePreviewSegment.END, previews.last().segment)
            assertEquals("顶部|右|向左|8%|关闭", requireNotNull(state.componentDraft).item.parameter)

            h.click("完成")
            assertNull("完成编辑后草稿应提交关闭", state.componentDraft)
        }
    }

    @Test
    fun outwardSwipeShowsAdvisoryWarningWithoutBlockingSaveAndNoPermissionShowsGrantHint() {
        withEdgeGestureDraft { state, h ->
            assertTrue(
                "未授悬浮窗/无障碍权限时应提示去授权以开启实屏预览",
                h.hasTextContaining("开启「悬浮窗」或「无障碍服务」"),
            )

            h.click("左侧")
            h.click("中")
            h.click("向左")
            assertTrue("左侧向左超默认边缘宽度时应显示温和提醒", h.hasTextContaining("难以满足"))

            h.click("完成")
            assertNull("提醒不应阻止保存", state.componentDraft)
        }
    }

    private fun withEdgeGestureDraft(block: (AppState, ScreenHarness) -> Unit) {
        val state = AppState()
        val cmd = state.create(auto = true)
        val option = CommandCatalog.options(CommandSection.TRIGGERS)
            .single { it.typeId == "trigger.edge_gesture" }
        state.addItem(cmd.id, CommandSection.TRIGGERS, option)
        state.openEditor(cmd.id)
        val trigger = requireNotNull(state.find(cmd.id)).triggers.single()
        state.openComponentEditor(cmd.id, CommandSection.TRIGGERS, trigger)
        ScreenHarness {
            ComponentEditorHost(state)
        }.use { h ->
            block(state, h)
        }
    }
}
