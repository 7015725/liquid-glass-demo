package com.flowglass.demo.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Parameterless triggers are complete as soon as they are added. Their row must not open the
 * shared parameter page, which would only render an empty top bar; output variables keep their
 * own row-level entry.
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ParameterlessTriggerEditorTest {
    private val expectedParameterless = setOf(
        "trigger.screen_on",
        "trigger.screen_off",
        "trigger.user_present",
        "trigger.first_unlock",
        "trigger.power_connected",
        "trigger.power_disconnected",
        "trigger.boot_completed",
        "trigger.battery_full",
        "trigger.shutdown",
        "trigger.locale_changed",
        "trigger.wallpaper_changed",
        "trigger.accessibility_changed",
        "trigger.quick_setting",
        "trigger.calendar_changed",
        "trigger.clipboard_changed",
        "trigger.missed_call",
        "trigger.back_nav_start",
    )

    @Test
    fun catalogParameterlessTriggersRejectTheParameterPage() {
        val state = AppState()
        val command = state.create(auto = true)
        val options = CommandCatalog.options(CommandSection.TRIGGERS).filter { option ->
            option.typeId?.let { CommandCatalog.meta(it)?.params?.isEmpty() } == true
        }
        assertEquals(
            "无参数触发器清单变化时必须同步本测试和入口判断",
            expectedParameterless,
            options.mapNotNull { it.typeId }.toSet(),
        )

        for (option in options) {
            state.addItem(command.id, CommandSection.TRIGGERS, option)
            val item = requireNotNull(state.find(command.id)).triggers.last()
            assertFalse(
                "${option.typeId} 没有参数，不应打开参数页",
                state.openComponentEditor(command.id, CommandSection.TRIGGERS, item),
            )
            assertNull("${option.typeId} 不能创建草稿", state.componentDraft)
        }
    }

    @Test
    fun screenOnRowIsNotTappableButKeepsOutputsAndDelete() =
        assertParameterlessRow("trigger.screen_on")

    @Test
    fun powerDisconnectedRowIsNotTappableButKeepsOutputsAndDelete() =
        assertParameterlessRow("trigger.power_disconnected")

    @Test
    fun addingParameterlessTriggerFromPickerInsertsItWithoutAPage() {
        val state = AppState()
        val command = state.create(auto = true)
        state.openEditor(command.id)

        withActivity(state) { activity ->
            activity.setContent {
                Box(Modifier.fillMaxSize()) {
                    CommandEditorHost(state)
                    ActionEditorHost(state)
                }
            }
            pump(activity)

            click(activity, "添加触发器")
            click(activity, "亮屏")

            assertNull("添加无参数触发器不能打开参数页", actionEditor(activity))
            assertNull("添加无参数触发器不能留下草稿", state.componentDraft)
            val trigger = requireNotNull(state.find(command.id)).triggers.single()
            assertEquals("trigger.screen_on", trigger.typeId)
        }
    }

    private fun assertParameterlessRow(typeId: String) {
        val state = AppState()
        val command = state.create(auto = true)
        state.addItem(
            command.id,
            CommandSection.TRIGGERS,
            CommandCatalog.options(CommandSection.TRIGGERS).single { it.typeId == typeId },
        )
        val trigger = requireNotNull(state.find(command.id)).triggers.single()
        state.openEditor(command.id)

        withActivity(state) { activity ->
            activity.setContent {
                Box(Modifier.fillMaxSize()) {
                    CommandEditorHost(state)
                    ActionEditorHost(state)
                }
            }
            pump(activity)

            val all = nodes(activity.window.decorView)
            assertFalse(
                "${trigger.name} 行不能再暴露编辑操作",
                all.any { node ->
                    node.config.getOrNull(SemanticsProperties.ContentDescription)
                        ?.any { it == "编辑${trigger.name}" } == true
                },
            )
            val row = all.singleOrNull {
                it.config.getOrNull(SemanticsProperties.TestTag) == "item-${trigger.id}"
            }
            assertTrue("触发器行必须存在", row != null)
            assertNull("无参数触发器行不能有点击动作", row?.config?.getOrNull(SemanticsActions.OnClick))
            assertFalse("行内名称不能有可点击祖先", hasClickableAncestor(all, trigger.name))
            assertTrue("无参数触发器应显示无需设置参数", pageTexts(activity).contains("无需设置参数"))

            assertFalse(
                "控制器也不能为无参数触发器打开参数页",
                state.openComponentEditor(command.id, CommandSection.TRIGGERS, trigger),
            )
            pump(activity)
            assertNull("不得出现参数页", actionEditor(activity))

            click(activity, "配置输出变量${trigger.name}")
            assertTrue("行内输出入口应打开输出页", state.outputItemId == trigger.id)
            assertTrue(
                "应显示输出变量整页",
                nodes(activity.window.decorView).any {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "component-output-page"
                },
            )
            click(activity, "保存输出变量")
            assertNull("保存后应关闭输出页", state.outputItemId)

            click(activity, "删除触发器${trigger.name}")
            assertTrue("删除按钮必须仍可用", requireNotNull(state.find(command.id)).triggers.isEmpty())
        }
    }

    private fun hasClickableAncestor(nodes: List<SemanticsNode>, text: String): Boolean {
        val node = nodes.firstOrNull { candidate ->
            candidate.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }
        } ?: return false
        var parent = node.parent
        while (parent != null) {
            if (parent.config.getOrNull(SemanticsActions.OnClick) != null) return true
            parent = parent.parent
        }
        return false
    }

    private fun withActivity(state: AppState, block: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            block(controller.get())
        } finally {
            controller.get().setContent { }
            state.editing = null
            state.actionEditing = null
            state.actionEditingCmd = null
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun click(activity: ComponentActivity, label: String) {
        val node = nodes(activity.window.decorView).firstOrNull {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { text -> text == label } == true
        } ?: error("找不到「$label」；当前文本=${pageTexts(activity)}")
        assertTrue(requireNotNull(node.config[SemanticsActions.OnClick].action).invoke())
        pump(activity, cycles = 24)
    }

    private fun actionEditor(activity: ComponentActivity): SemanticsNode? =
        nodes(activity.window.decorView).singleOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == "action-editor"
        }

    private fun pageTexts(activity: ComponentActivity): List<String> =
        nodes(activity.window.decorView).flatMap { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        }

    private fun pump(activity: ComponentActivity, cycles: Int = 8) {
        repeat(cycles) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            val decor = activity.window.decorView
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            decor.layout(0, 0, 1080, 1920)
            roots(decor).forEach { it.measureAndLayoutForTest() }
        }
    }

    private fun roots(view: View): List<ViewRootForTest> =
        (if (view is ViewRootForTest) listOf(view) else emptyList()) +
            (if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) } else emptyList())

    private fun nodes(view: View): List<SemanticsNode> {
        fun descendants(node: SemanticsNode): List<SemanticsNode> =
            listOf(node) + node.children.flatMap(::descendants)
        return roots(view).flatMap { descendants(it.semanticsOwner.unmergedRootSemanticsNode) }
    }
}
