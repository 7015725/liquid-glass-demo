package com.flowglass.demo.ui

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-440dpi")
class LongFlowOrchestrationTest {

    @After
    fun drainMainLooper() {
        // Drain GlobalSnapshotManager's dispatch posted by mutating snapshot state outside
        // ScreenHarness so Robolectric's between-test looper reset does not orphan AndroidUiDispatcher.
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun insertAfterIdPlacesBothDirectAndDraftComponentsDirectlyBelowTarget() {
        val state = AppState()
        val cmd = state.create(auto = true)
        val toastOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" }
        val delayOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.delay" }
        val ifOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.if" }

        state.addItem(cmd.id, CommandSection.ACTIONS, toastOption)
        state.addItem(cmd.id, CommandSection.ACTIONS, delayOption)
        val firstId = requireNotNull(state.find(cmd.id)).actions[0].id
        val lastId = requireNotNull(state.find(cmd.id)).actions[1].id

        // 无参组件（如如果块）通过 addComponentDirect 直接插到第一步之后
        val insertedBlockId = state.addComponentDirect(
            cmd.id, CommandSection.ACTIONS, ifOption, insertAfterId = firstId,
        )
        assertEquals(
            listOf(firstId, insertedBlockId, lastId),
            requireNotNull(state.find(cmd.id)).actions.map { it.id },
        )

        // 有参组件通过草稿保存后也精准插到第一步之后
        val draft = state.startComponentDraft(
            cmd.id, CommandSection.ACTIONS, toastOption, insertAfterId = firstId,
        )
        assertTrue(state.saveComponentDraft())
        assertEquals(
            listOf(firstId, draft.item.id, insertedBlockId, lastId),
            requireNotNull(state.find(cmd.id)).actions.map { it.id },
        )
    }

    @Test
    fun quickMenuWrapsInIfBlockUnwrapsToParentAndSupportsUndo() {
        val state = AppState()
        val cmd = state.create(auto = true)
        val toastOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" }
        val delayOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.delay" }
        state.addItem(cmd.id, CommandSection.ACTIONS, toastOption)
        state.addItem(cmd.id, CommandSection.ACTIONS, delayOption)
        val firstId = requireNotNull(state.find(cmd.id)).actions[0].id
        val secondId = requireNotNull(state.find(cmd.id)).actions[1].id
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            tapNodeCenter(ui, "item-icon-$firstId")
            assertTrue(ui.hasTag("item-menu-wrap-if"))
            ui.clickTagged("item-menu-wrap-if")

            val afterWrap = requireNotNull(state.find(cmd.id)).actions
            assertEquals(2, afterWrap.size)
            assertEquals("block.if", afterWrap[0].typeId)
            assertEquals(listOf(firstId), afterWrap[0].children.map { it.id })
            assertEquals(secondId, afterWrap[1].id)
            val blockId = afterWrap[0].id

            // 对包含子步骤的流程块执行解包
            tapNodeCenter(ui, "item-icon-$blockId")
            assertTrue("包含子步骤的流程块应提供解包到外层", ui.hasTag("item-menu-unwrap"))
            ui.clickTagged("item-menu-unwrap")

            val afterUnwrap = requireNotNull(state.find(cmd.id)).actions
            assertEquals(listOf(firstId, secondId), afterUnwrap.map { it.id })
            assertNotNull("解包后应写入撤销条", state.undo)

            // 撤销应恢复包裹前的流程块结构
            state.undoDelete()
            val afterUndo = requireNotNull(state.find(cmd.id)).actions
            assertEquals(blockId, afterUndo[0].id)
            assertEquals(listOf(firstId), afterUndo[0].children.map { it.id })
        }
    }

    @Test
    fun noteAndDisabledTriggerSurviveDocumentPersistenceRoundTrip() {
        val state = AppState()
        val cmd = state.create(auto = true)
        val triggerOption = CommandCatalog.options(CommandSection.TRIGGERS).single { it.typeId == "trigger.battery_level" }
        val actionOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" }
        state.addItem(cmd.id, CommandSection.TRIGGERS, triggerOption)
        state.addItem(cmd.id, CommandSection.ACTIONS, actionOption)
        val triggerId = requireNotNull(state.find(cmd.id)).triggers.single().id
        val actionId = requireNotNull(state.find(cmd.id)).actions.single().id
        state.setItemEnabled(cmd.id, triggerId, false)
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            tapNodeCenter(ui, "item-icon-$actionId")
            assertTrue(ui.hasTag("item-menu-note"))
            ui.clickTagged("item-menu-note")
            ui.type("item-note-field", "发送完成提示")
            ui.clickTagged("item-note-save")

            assertEquals("发送完成提示", requireNotNull(state.find(cmd.id)).actions.single().note)
            assertTrue("列表中应展示步骤备注", ui.texts().contains("发送完成提示"))
        }

        // 验证持久化往返（RuleDocumentMapper + RuleJson 编解码）保留备注与停用触发器状态
        val persisted = state.find(cmd.id)!!
        val json = com.flowglass.engine.RuleJson.encode(state.snapshot().toRuleDocument())
        val roundTripped = com.flowglass.engine.RuleJson.decode(json).toPersistedAppState()
        val restored = AppState().apply { replaceWith(roundTripped) }
        val reloaded = requireNotNull(restored.find(persisted.id))
        assertEquals("发送完成提示", reloaded.actions.single().note)
        assertFalse("停用的触发器在持久化往返后应保持停用", reloaded.triggers.single().enabled)
    }

    @Test
    fun flowOutlineJumpsAcrossNestedBlocksAndBackToRoot() {
        val state = AppState()
        val cmd = state.create(auto = true)
        val ifOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.if" }
        val loopOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.loop" }
        val toastOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" }

        state.addItem(cmd.id, CommandSection.ACTIONS, ifOption)
        val ifId = requireNotNull(state.find(cmd.id)).actions.single().id
        state.addChildItem(cmd.id, ifId, null, loopOption)
        val loopId = requireNotNull(state.find(cmd.id)).actions.single().children.single().id
        state.addChildItem(cmd.id, loopId, null, toastOption)
        val leafId = requireNotNull(state.find(cmd.id)).actions.single().children.single().children.single().id
        state.setItemNote(cmd.id, CommandSection.ACTIONS, leafId, "深层提示")
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            // 主编辑页顶栏不再独立显示大纲按钮，改为从右上角「更多」菜单进入流程大纲
            assertFalse("主编辑页不应再展示独立大纲按钮", ui.hasTag("editor-outline"))
            ui.click("更多")
            ui.click("流程大纲")
            assertTrue("点击流程大纲后应打开流程大纲面板", ui.hasTag("flow-outline-panel"))
            assertTrue("流程大纲应展示深层循环块节点", ui.hasTag("outline-node-$loopId"))
            assertTrue("流程大纲应展示步骤备注", ui.texts().contains("深层提示"))

            // 直接从根页跨层跳转到深层循环块
            ui.clickTagged("outline-node-$loopId")
            assertEquals(listOf(ifId, loopId), state.blockPath)

            // 在块页里再次打开大纲跳回根层
            ui.clickTagged("editor-outline")
            ui.clickTagged("outline-root")
            assertTrue("点击根层应回到指令根页", state.blockPath.isEmpty())
        }
    }

    @Test
    fun taskCardRunButtonSitsInsideActionsSectionAndPromptsWhenEmpty() {
        val state = AppState()
        val cmd = state.create(auto = false)
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            assertFalse("主编辑页顶栏不应有独立大纲按钮", ui.hasTag("editor-outline"))
            assertTrue("任务卡片内应显示运行按钮", ui.hasTag("editor-execute"))
            val actionsBox = ui.tagNode("section-ACTIONS").boundsInRoot
            val runBox = ui.tagNode("editor-execute").boundsInRoot
            assertTrue("运行按钮应位于任务卡片内（top）", runBox.top >= actionsBox.top)
            assertTrue("运行按钮应位于任务卡片内（bottom）", runBox.bottom <= actionsBox.bottom)

            ui.clickTagged("editor-execute")
            assertEquals("请先添加至少一个任务后再运行", state.editorNotice)
        }
    }

    @Test
    fun batchMultiSelectSupportsToggleWrapMoveAfterStepAndDelete() {
        val state = AppState()
        val cmd = state.create(auto = true)
        val toastOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" }
        val delayOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.delay" }
        val vibrateOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.vibrate" }

        state.addItem(cmd.id, CommandSection.ACTIONS, toastOption)
        state.addItem(cmd.id, CommandSection.ACTIONS, delayOption)
        state.addItem(cmd.id, CommandSection.ACTIONS, vibrateOption)
        val (s1, s2, s3) = requireNotNull(state.find(cmd.id)).actions.map { it.id }
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            // 进入多选并勾选 s1、s2，批量停用
            tapNodeCenter(ui, "item-icon-$s1")
            ui.clickTagged("item-menu-multiselect")
            assertTrue(ui.hasTag("batch-action-bar"))
            ui.clickTagged("batch-check-$s2")
            ui.clickTagged("batch-toggle-enabled")
            assertFalse(ui.hasTag("batch-action-bar"))
            val afterDisable = requireNotNull(state.find(cmd.id)).actions
            assertFalse(afterDisable[0].enabled)
            assertFalse(afterDisable[1].enabled)
            assertTrue(afterDisable[2].enabled)

            // 批量移动到 s3 之后（验证 MoveToPanel「插到某步后」）
            tapNodeCenter(ui, "item-icon-$s1")
            ui.clickTagged("item-menu-multiselect")
            ui.clickTagged("batch-check-$s2")
            ui.clickTagged("batch-move")
            ui.clickTagged("move-after-toggle-root-body")
            ui.clickTagged("move-after-step-$s3")
            assertEquals(listOf(s3, s1, s2), requireNotNull(state.find(cmd.id)).actions.map { it.id })

            // 批量包裹 s1、s2 进循环块
            tapNodeCenter(ui, "item-icon-$s1")
            ui.clickTagged("item-menu-multiselect")
            ui.clickTagged("batch-check-$s2")
            ui.clickTagged("batch-wrap-loop")
            val wrapped = requireNotNull(state.find(cmd.id)).actions
            assertEquals(2, wrapped.size)
            assertEquals(s3, wrapped[0].id)
            assertEquals("block.loop", wrapped[1].typeId)
            assertEquals(listOf(s1, s2), wrapped[1].children.map { it.id })

            // 撤销恢复，再测试批量删除 + 撤销
            state.undoDelete()
            ui.pump(8)
            assertEquals(listOf(s3, s1, s2), requireNotNull(state.find(cmd.id)).actions.map { it.id })

            tapNodeCenter(ui, "item-icon-$s1")
            ui.clickTagged("item-menu-multiselect")
            ui.clickTagged("batch-check-$s2")
            ui.clickTagged("batch-delete")
            assertEquals(listOf(s3), requireNotNull(state.find(cmd.id)).actions.map { it.id })
            state.undoDelete()
            assertEquals(listOf(s3, s1, s2), requireNotNull(state.find(cmd.id)).actions.map { it.id })
        }
    }

    private fun tapNodeCenter(ui: ScreenHarness, tag: String) {
        val center = ui.tagNode(tag).boundsInRoot.center
        val down = SystemClock.uptimeMillis()
        ui.sendTouch(down, MotionEvent.ACTION_DOWN, center)
        ui.pump(4)
        ui.sendTouch(down, MotionEvent.ACTION_UP, center)
        ui.pump(16)
    }
}
