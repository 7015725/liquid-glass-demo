package com.flowglass.demo.ui

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.flowglass.demo.system.exec.StepResult
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.engine.OnError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-440dpi")
class ActionListEnableToggleTest {
    @Test
    fun tappingLeftIconOnTriggerOpensFloatingChoiceMenuAndTogglesEnabled() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(
            cmd.id,
            CommandSection.TRIGGERS,
            CommandCatalog.options(CommandSection.TRIGGERS).single { it.typeId == "trigger.battery_level" },
        )
        val trigger = requireNotNull(state.find(cmd.id)).triggers.single()
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            assertTrue(ui.hasTag("item-icon-${trigger.id}"))
            assertTrue(ui.hasTag("output-item-${trigger.id}"))
            assertFalse(ui.hasTag("item-menu-disable"))

            tapNodeCenter(ui, "item-icon-${trigger.id}")

            assertNull("点击左侧图标不得打开触发器参数页", state.actionEditing)
            assertTrue("点击左侧图标应弹出多功能悬浮选择框", ui.hasTag("item-quick-menu"))
            assertFalse("触发器菜单不应展示运行此动作", ui.hasTag("item-menu-run-single"))
            assertTrue("启用状态下悬浮选择框应显示「已启用」状态", ui.texts().contains("已启用"))
            assertTrue("启用状态下悬浮选择框应提供停用功能", ui.hasTag("item-menu-disable"))
            assertFalse("启用状态下不重复展示启用功能", ui.hasTag("item-menu-enable"))

            ui.clickTagged("item-menu-disable")

            assertFalse("选择停用后触发器应为停用状态", requireNotNull(state.find(cmd.id)).triggers.single().enabled)
            assertFalse("点击功能项后悬浮选择框应收起", ui.hasTag("item-quick-menu"))
            assertTrue("停用后应展示「已停用」胶囊标签", ui.texts().contains("已停用"))
            assertTrue("触发器栏标题应提示已启用数量", ui.texts().contains("已启用 0/1"))

            tapNodeCenter(ui, "item-icon-${trigger.id}")
            assertTrue("停用状态下悬浮选择框应提供启用功能", ui.hasTag("item-menu-enable"))
            assertFalse("停用状态下不重复展示停用功能", ui.hasTag("item-menu-disable"))
            ui.clickTagged("item-menu-enable")

            assertTrue("选择启用后触发器应恢复启用", requireNotNull(state.find(cmd.id)).triggers.single().enabled)
            assertFalse("重新启用后不应再显示「已停用」", ui.texts().contains("已停用"))

            tapNodeCenter(ui, "item-icon-${trigger.id}")
            assertTrue(ui.hasTag("item-quick-menu"))
            val scrim = ui.tagNode("item-quick-menu-dismiss").boundsInRoot
            val outside = androidx.compose.ui.geometry.Offset(scrim.right - 24f, scrim.bottom - 24f)
            val down = SystemClock.uptimeMillis()
            ui.sendTouch(down, MotionEvent.ACTION_DOWN, outside)
            ui.pump(4)
            ui.sendTouch(down, MotionEvent.ACTION_UP, outside)
            ui.pump(16)
            assertFalse("点击空白遮罩应收起悬浮选择框", ui.hasTag("item-quick-menu"))
        }
    }

    @Test
    fun tappingLeftIconOnConditionOpensFloatingChoiceMenuAndTogglesEnabled() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(
            cmd.id,
            CommandSection.CONDITIONS,
            CommandCatalog.options(CommandSection.CONDITIONS).first(),
        )
        val condition = requireNotNull(state.find(cmd.id)).conditions.single()
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            tapNodeCenter(ui, "item-icon-${condition.id}")
            assertNull("点击条件左侧图标不得打开参数页", state.actionEditing)
            assertTrue(ui.hasTag("item-menu-disable"))

            ui.clickTagged("item-menu-disable")
            assertFalse(requireNotNull(state.find(cmd.id)).conditions.single().enabled)
            assertTrue(ui.texts().contains("已停用"))

            tapNodeCenter(ui, "item-icon-${condition.id}")
            ui.clickTagged("item-menu-enable")
            assertTrue(requireNotNull(state.find(cmd.id)).conditions.single().enabled)
        }
    }

    @Test
    fun plainActionUsesLeftIconMenuAndRestoresCircularOutputButton() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(
            cmd.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.delay" },
        )
        val action = requireNotNull(state.find(cmd.id)).actions.single()
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            assertFalse("动作行右侧不再放置行内开关", ui.hasTag("action-toggle-${action.id}"))
            assertTrue(ui.hasTag("item-icon-${action.id}"))
            assertTrue(ui.hasTag("output-item-${action.id}"))
            assertTrue(ui.hasTag("delete-item-${action.id}"))

            val density = ui.activity.resources.displayMetrics.density
            val outputBounds = ui.tagNode("output-item-${action.id}").boundsInRoot
            val deleteBounds = ui.tagNode("delete-item-${action.id}").boundsInRoot
            assertTrue(
                "变量输出按钮应恢复为圆形独立按钮（至少 44dp）",
                outputBounds.width >= 44f * density && outputBounds.height >= 44f * density,
            )
            assertTrue(
                "变量输出按钮应位于删除按钮左侧同排",
                outputBounds.right <= deleteBounds.left + 1f,
            )

            tapNodeCenter(ui, "item-icon-${action.id}")
            assertNull("点击动作左侧图标不得打开动作参数页", state.actionEditing)
            assertTrue(ui.hasTag("item-menu-disable"))

            ui.clickTagged("item-menu-disable")
            assertFalse(requireNotNull(state.find(cmd.id)).actions.single().enabled)
            assertTrue(ui.texts().contains("已停用"))
            assertTrue(ui.texts().contains("已启用 0/1"))

            tapNodeCenter(ui, "item-icon-${action.id}")
            ui.clickTagged("item-menu-enable")
            assertTrue(requireNotNull(state.find(cmd.id)).actions.single().enabled)
        }
    }

    @Test
    fun codeActionCanBeToggledFromLeftIconFloatingMenu() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(
            cmd.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.script" },
        )
        val scriptAction = requireNotNull(state.find(cmd.id)).actions.single()
        state.openEditor(cmd.id)

        ScreenHarness {
            Box(Modifier.fillMaxSize()) {
                CommandEditorHost(state)
                ActionEditorHost(state)
            }
        }.use { ui ->
            tapNodeCenter(ui, "item-icon-${scriptAction.id}")
            assertNull("点击代码动作左侧图标不得打开脚本编辑页", state.actionEditing)
            ui.clickTagged("item-menu-disable")
            assertFalse(requireNotNull(state.find(cmd.id)).actions.single().enabled)

            tapNodeCenter(ui, "item-icon-${scriptAction.id}")
            ui.clickTagged("item-menu-enable")
            assertTrue(requireNotNull(state.find(cmd.id)).actions.single().enabled)
        }
    }

    @Test
    fun blockCardLeftIconMenuTogglesEnabledWithoutOpeningBlockPage() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(
            cmd.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.if" },
        )
        val block = requireNotNull(state.find(cmd.id)).actions.single()
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            assertTrue(ui.hasTag("item-icon-${block.id}"))

            tapNodeCenter(ui, "item-icon-${block.id}")
            assertTrue("点击块左侧图标不得误进入流程块详情页", state.blockPath.isEmpty())
            assertTrue(ui.hasTag("item-menu-disable"))

            ui.clickTagged("item-menu-disable")
            assertFalse(requireNotNull(state.find(cmd.id)).actions.single().enabled)
            assertTrue(state.blockPath.isEmpty())
            assertTrue(ui.texts().contains("已停用"))

            tapNodeCenter(ui, "item-icon-${block.id}")
            ui.clickTagged("item-menu-enable")
            assertTrue(requireNotNull(state.find(cmd.id)).actions.single().enabled)
            assertTrue(state.blockPath.isEmpty())
        }
    }

    @Test
    fun glassStyleLeftIconMenuTogglesWithoutOpeningEditor() {
        val beforeStyle = AppStyle.current
        try {
            AppStyle.current = UiStyle.GLASS
            val state = AppState()
            val cmd = state.create(auto = true)
            state.addItem(
                cmd.id,
                CommandSection.ACTIONS,
                CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" },
            )
            val action = requireNotNull(state.find(cmd.id)).actions.single()
            state.openEditor(cmd.id)

            ScreenHarness { CommandEditorHost(state) }.use { ui ->
                tapNodeCenter(ui, "item-icon-${action.id}")
                assertNull("玻璃风格下点击左侧图标不得穿透到行点击", state.actionEditing)
                assertTrue(ui.hasTag("item-menu-disable"))

                ui.clickTagged("item-menu-disable")
                assertFalse(requireNotNull(state.find(cmd.id)).actions.single().enabled)
            }
        } finally {
            AppStyle.current = beforeStyle
        }
    }

    @Test
    fun quickMenuSupportsConditionInvertDuplicateAndNestedBlockCondition() {
        val state = AppState()
        val cmd = state.create(auto = true)
        val condOption = CommandCatalog.options(CommandSection.CONDITIONS).first()
        val ifOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.if" }
        state.addItem(cmd.id, CommandSection.CONDITIONS, condOption)
        state.addItem(cmd.id, CommandSection.ACTIONS, ifOption)
        val rootCond = requireNotNull(state.find(cmd.id)).conditions.single()
        val ifBlock = requireNotNull(state.find(cmd.id)).actions.single()
        state.addConditionItem(cmd.id, ifBlock.id, null, condOption)
        val nestedCond = requireNotNull(state.find(cmd.id)).actions.single().conditions.single()
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            tapNodeCenter(ui, "item-icon-${rootCond.id}")
            assertTrue(ui.hasTag("item-menu-invert"))
            assertTrue(ui.hasTag("item-menu-duplicate"))
            assertFalse("条件不展示失败策略", ui.hasTag("item-menu-onerror"))
            assertFalse("条件不展示移动到", ui.hasTag("item-menu-move"))

            ui.clickTagged("item-menu-invert")
            assertTrue(requireNotNull(state.find(cmd.id)).conditions.single().invert)

            tapNodeCenter(ui, "item-icon-${rootCond.id}")
            ui.clickTagged("item-menu-duplicate")
            val conditions = requireNotNull(state.find(cmd.id)).conditions
            assertEquals(2, conditions.size)
            assertNotEquals(conditions[0].id, conditions[1].id)
            assertTrue("复制的条件应保留取反状态", conditions[1].invert)

            // 进入流程块详情页，验证块内嵌套条件同样支持左侧悬浮菜单
            state.openBlock(ifBlock.id)
            ui.pump(8)
            assertTrue(ui.hasTag("item-icon-${nestedCond.id}"))
            tapNodeCenter(ui, "item-icon-${nestedCond.id}")
            ui.clickTagged("item-menu-invert")
            assertTrue(
                "块内嵌套条件应支持通过悬浮菜单取反",
                requireNotNull(state.find(cmd.id)).actions.single().conditions.single().invert,
            )
        }
    }

    @Test
    fun quickMenuSupportsCodeActionOnErrorMoveDuplicateAndCopyError() {
        val state = AppState()
        val cmd = state.create(auto = true)
        val scriptOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.script" }
        state.addItem(cmd.id, CommandSection.ACTIONS, scriptOption)
        val scriptAction = requireNotNull(state.find(cmd.id)).actions.single()
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            // 无失败记录时不显示复制报错信息
            tapNodeCenter(ui, "item-icon-${scriptAction.id}")
            assertTrue("任务动作菜单应展示运行此动作", ui.hasTag("item-menu-run-single"))
            assertTrue(ui.hasTag("item-menu-onerror"))
            assertTrue(ui.hasTag("item-menu-duplicate"))
            assertTrue(ui.hasTag("item-menu-move"))
            assertFalse(ui.hasTag("item-menu-copy-error"))

            // 失败策略在悬浮菜单内原地循环：STOP -> CONTINUE -> RETRY -> STOP
            ui.clickTagged("item-menu-onerror")
            assertEquals(OnError.CONTINUE, requireNotNull(state.find(cmd.id)).actions.single().onError)
            assertTrue("切换失败策略后悬浮菜单应保持打开方便连续切换", ui.hasTag("item-quick-menu"))
            ui.clickTagged("item-menu-onerror")
            assertEquals(OnError.RETRY, requireNotNull(state.find(cmd.id)).actions.single().onError)
            ui.clickTagged("item-menu-onerror")
            assertEquals(OnError.STOP, requireNotNull(state.find(cmd.id)).actions.single().onError)

            // 复制到下方应去重输出变量名且可撤销
            ui.clickTagged("item-menu-duplicate")
            val actions = requireNotNull(state.find(cmd.id)).actions
            assertEquals(2, actions.size)
            assertNotEquals(actions[0].id, actions[1].id)
            val firstNames = actions[0].outputs.map { it.name }.toSet()
            val secondNames = actions[1].outputs.map { it.name }.toSet()
            assertTrue("复制出的动作输出变量名不得与原项重名", firstNames.intersect(secondNames).isEmpty())
            assertNotNull("复制后应写入撤销条", state.undo)

            // 打开移动到面板
            tapNodeCenter(ui, "item-icon-${scriptAction.id}")
            ui.clickTagged("item-menu-move")
            assertTrue("应弹出移动到面板", ui.texts().any { it.contains("放到") })

            // 模拟上次运行失败后，动态出现复制报错信息
            state.lastRunSteps[cmd.id] = mapOf(
                scriptAction.id to StepResult(
                    scriptAction.id,
                    scriptAction.name,
                    StepStatus.FAILURE,
                    "ReferenceError: foo is not defined",
                    12L,
                ),
            )
            ui.pump(8)
            // 关闭移动到面板
            ui.click("关闭")
            tapNodeCenter(ui, "item-icon-${scriptAction.id}")
            assertTrue("上次运行失败时应动态出现复制报错信息", ui.hasTag("item-menu-copy-error"))
            ui.clickTagged("item-menu-copy-error")
            assertEquals("已复制报错信息", state.editorNotice)
        }
    }

    @Test
    fun quickMenuOnBlockCardLimitsOnErrorToContinueExposesOutputsAndDeepDuplicates() {
        val state = AppState()
        val cmd = state.create(auto = true)
        val loopOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.loop" }
        val toastOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" }
        state.addItem(cmd.id, CommandSection.ACTIONS, loopOption)
        val loopBlock = requireNotNull(state.find(cmd.id)).actions.single()
        state.addChildItem(cmd.id, loopBlock.id, null, toastOption)
        val childId = requireNotNull(state.find(cmd.id)).actions.single().children.single().id
        state.openEditor(cmd.id)

        ScreenHarness { CommandEditorHost(state) }.use { ui ->
            tapNodeCenter(ui, "item-icon-${loopBlock.id}")
            assertTrue(ui.hasTag("item-menu-onerror"))
            assertTrue("有输出的流程块卡片应在悬浮菜单提供输出变量入口", ui.hasTag("item-menu-outputs"))
            assertTrue(ui.hasTag("item-menu-duplicate"))
            assertTrue(ui.hasTag("item-menu-move"))

            // 流程块仅在 STOP <-> CONTINUE 之间切换（不支持 RETRY）
            ui.clickTagged("item-menu-onerror")
            assertEquals(OnError.CONTINUE, requireNotNull(state.find(cmd.id)).actions.single().onError)
            ui.clickTagged("item-menu-onerror")
            assertEquals(OnError.STOP, requireNotNull(state.find(cmd.id)).actions.single().onError)

            // 深拷贝流程块及内部子步骤
            ui.clickTagged("item-menu-duplicate")
            val blocks = requireNotNull(state.find(cmd.id)).actions
            assertEquals(2, blocks.size)
            assertNotEquals(blocks[0].id, blocks[1].id)
            assertEquals(1, blocks[1].children.size)
            assertNotEquals("复制流程块时子步骤也必须分配新 id", childId, blocks[1].children.single().id)

            // 通过悬浮菜单打开流程块输出变量页
            tapNodeCenter(ui, "item-icon-${loopBlock.id}")
            ui.clickTagged("item-menu-outputs")
            assertEquals(loopBlock.id, state.outputItemId)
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
