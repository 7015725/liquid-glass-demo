package com.flowglass.demo.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BlockOutputCollisionTest {
    @Test fun blockTopBarRejectsSameRuleCollisionAndAllowsCrossRuleName() = verify(block = true)
    @Test fun ordinaryRowRejectsSameRuleCollisionAndAllowsCrossRuleName() = verify(block = false)

    private fun verify(block: Boolean) {
        val state = AppState()
        fun newRule(type: String): Long {
            val cmdId = state.create(auto = false).id
            add(state, cmdId, type)
            return cmdId
        }
        val cmdId = newRule(if (block) "block.if" else "action.delay")
        val otherId = newRule("action.toast")
        add(state, cmdId, if (block) "action.delay" else "block.if")
        val (edited, occupied) = requireNotNull(state.find(cmdId)).actions
        val current = edited.outputs.first()
        val collision = occupied.outputs.first().name
        val crossRule = requireNotNull(state.find(otherId)).actions.single().outputs.first().name
        assertTrue(current.name != collision && crossRule != collision && crossRule != current.name)
        state.openEditor(cmdId)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            activity.setContent { CommandEditorHost(state) }
            val surface = Surface(activity)
            if (block) surface.click("打开${edited.name}块")
            val trigger = if (block) "配置输出变量" else "配置输出变量${edited.name}"
            surface.click(trigger)
            // Saving the untouched name must not conflict with this very component.
            surface.click("保存输出变量")
            assertFalse("同一组件应豁免自己的输出", surface.showingOutput())
            surface.click(trigger)
            surface.clickTag("output-edit-${current.key}-0")
            surface.setText("output-name-${current.key}-0", collision)
            surface.click("保存输出变量")
            assertTrue("$trigger 应显示本指令重名错误", surface.nodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "名字已被占用：$collision" }
            })
            assertTrue("冲突后应停留在输出编辑页", surface.showingOutput())
            assertEquals("非法改名不得提交", current.name, state.itemById(cmdId, edited.id)?.outputs?.first()?.name)
            surface.setText("output-name-${current.key}-0", crossRule)
            surface.click("保存输出变量")
            assertFalse("可以使用另一条指令的输出名", surface.showingOutput())
            assertEquals(crossRule, state.itemById(cmdId, edited.id)?.outputs?.first()?.name)
        } finally {
            activity.setContent { }
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun add(state: AppState, cmd: Long, type: String) {
        state.addItem(cmd, CommandSection.ACTIONS, CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == type })
    }

    private class Surface(private val activity: ComponentActivity) {
        fun nodes(): List<SemanticsNode> {
            val view = activity.window.decorView
            repeat(8) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, 1080, 1920)
                roots(view).forEach { it.measureAndLayoutForTest() }
            }
            return roots(view).flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
        }

        fun click(label: String) {
            val node = nodes().single { label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            assertTrue(requireNotNull(node.config[SemanticsActions.OnClick].action).invoke())
        }

        fun clickTag(tag: String) {
            val node = nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
            assertTrue(requireNotNull(node.config[SemanticsActions.OnClick].action).invoke())
        }

        fun setText(tag: String, value: String) {
            val node = nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
            assertTrue(requireNotNull(node.config[SemanticsActions.SetText].action).invoke(AnnotatedString(value)))
        }

        fun showingOutput() = nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == "component-output-page" }

        private fun roots(view: View): List<ViewRootForTest> = when (view) {
            is ViewRootForTest -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
            else -> emptyList()
        }

        private fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
    }
}
