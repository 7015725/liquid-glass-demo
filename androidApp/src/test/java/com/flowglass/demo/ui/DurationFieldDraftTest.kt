package com.flowglass.demo.ui

import android.app.Application
import androidx.compose.runtime.snapshots.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FG-EDIT-08: a DURATION field must keep the text the user is still typing. The intermediate
 * states 「1.」 and an empty box are not committed values, so they must neither be erased nor
 * written to the draft as an unparseable 「1. 秒」.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DurationFieldDraftTest {

    @Test
    fun typingADecimalKeepsTheIntermediateText() {
        withDurationDraft { state, h ->
            assertEquals("默认延时必须是 1 秒", "1 秒", draftParameter(state))

            h.type(FIELD, "1.")
            assertEquals("输入「1.」后输入框必须保留这个中间态", "1.", h.fieldText(FIELD))
            assertEquals("中间态不能被提交成「1. 秒」", "1 秒", draftParameter(state))

            h.type(FIELD, "1.5")
            assertEquals("继续输入 5 后必须得到 1.5 秒", "1.5 秒", draftParameter(state))
            assertEquals("单位不能被中间态重置", "1.5", h.fieldText(FIELD))
        }
    }

    @Test
    fun clearingTheFieldDoesNotCommitZeroSeconds() {
        withDurationDraft { state, h ->
            h.type(FIELD, "")
            assertEquals("清空输入框不能让草稿变成 0 秒", "1 秒", draftParameter(state))
            h.type(FIELD, "2")
            assertEquals("2", h.fieldText(FIELD))
            assertEquals("2 秒", draftParameter(state))
        }
    }

    @Test
    fun changingTheUnitUsesTheTypedNumber() {
        withDurationDraft { state, h ->
            h.type(FIELD, "1.")
            h.click("分钟")
            assertEquals("改单位应按已输入的数字提交", "1 分钟", draftParameter(state))
            h.type(FIELD, "1.5")
            assertEquals("1.5 分钟", draftParameter(state))
        }
    }

    @Test
    fun switchingToFractionalMillisecondsAndClearingKeepsTheLastValidDuration() {
        withDurationDraft(expectedSavedParameter = "1501 毫秒") { state, h ->
            h.type(FIELD, "1.5")
            assertEquals("1.5 秒", draftParameter(state))

            h.click("毫秒")
            assertEquals("切换单位不能抹除仍可编辑的原文", "1.5", h.fieldText(FIELD))
            val afterUnitChange = draftParameter(state)
            val showsHintAfterUnitChange = h.hasTextContaining("保留上次有效值")

            h.type(FIELD, "")
            assertEquals("清空后仍可继续编辑", "", h.fieldText(FIELD))
            val afterClear = draftParameter(state)
            assertEquals(
                "切换到不可序列化的 1.5 毫秒、再清空，均不能覆盖上次合法父参数",
                listOf("1.5 秒", "1.5 秒"),
                listOf(afterUnitChange, afterClear),
            )
            assertTrue("不满整毫秒时应提示保留上次有效值", showsHintAfterUnitChange)

            h.type(FIELD, "1501")
            assertEquals("修正后必须按草稿选中的毫秒发布", "1501 毫秒", draftParameter(state))
            h.click("完成")
            assertNull("修正后应能通过正式表单完成编辑", state.componentDraft)
        }
    }

    private fun withDurationDraft(
        expectedSavedParameter: String? = null,
        block: (AppState, ScreenHarness) -> Unit,
    ) {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.openEditor(cmd.id)
        ScreenHarness {
            CommandEditorHost(state)
            ComponentEditorHost(state)
        }.use { h ->
            h.click("添加任务")
            // The picker opens from a click action outside composition. Deliver the snapshot
            // apply like a real frame, then wait for the actual picker panel (not a loose label)
            // with a CI-sized budget; the first composition on a cold runner can take seconds.
            Snapshot.sendApplyNotifications()
            val opened = h.waitFor(timeoutMs = 30_000) {
                h.hasTag("component-picker") && h.hasLabel("延时等待")
            }
            assertTrue(
                "延时等待选项必须可选；picker=${h.hasTag("component-picker")} 文本=${h.texts()}",
                opened,
            )
            assertTrue("添加组件必须打开全屏页", h.hasTag("component-picker-page"))
            assertFalse("添加组件不能再是底部面板", h.hasTag("editor-panel"))
            val page = h.tagNode("component-picker-page").boundsInRoot
            assertTrue("全屏页必须占满宽度，实际=${page.width}", page.width >= 1000f)
            assertTrue("全屏页必须占满高度，实际=${page.height}", page.height >= 1800f)
            h.click("延时等待")
            assertNotNull("延时等待必须打开参数页", state.componentDraft)
            block(state, h)
        }
        assertEquals(
            "只有显式完成才可提交步骤与参数",
            listOfNotNull(expectedSavedParameter),
            requireNotNull(state.find(cmd.id)).actions.map { it.parameter },
        )
    }

    private fun draftParameter(state: AppState): String =
        requireNotNull(state.componentDraft).item.parameter

    private companion object {
        const val FIELD = "item-parameter"
    }
}
