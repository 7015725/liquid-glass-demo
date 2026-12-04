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
@Config(sdk = [35], qualifiers = "w411dp-h891dp-440dpi")
class BlockOutputBackNavigationTest {
    @Test fun systemBackFromRootBlockOutputsMatchesTopBar() = checkOutputBack(nested = false)

    @Test fun systemBackFromNestedBlockOutputsMatchesTopBar() = checkOutputBack(nested = true)

    private fun checkOutputBack(nested: Boolean) {
        val state = AppState()
        val command = state.create(auto = false)
        val loop = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.loop" }
        state.addItem(command.id, CommandSection.ACTIONS, loop)
        val parent = requireNotNull(state.find(command.id)).actions.single()
        val path = if (nested) {
            state.addChildItem(command.id, parent.id, null, loop)
            val child = requireNotNull(state.find(command.id)).actions.single().children.single()
            listOf(parent.id, child.id)
        } else listOf(parent.id)
        state.openEditor(command.id)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            activity.setContent { Box(Modifier.fillMaxSize()) { CommandEditorHost(state) } }
            pump(activity)
            path.forEach { id ->
                click(activity, "块卡片 $id") { it.config.getOrNull(SemanticsProperties.TestTag) == "block-card-$id" }
            }
            assertEquals("夹具应通过实际块卡片进入目标块", path, state.blockPath)

            openOutputs(activity)
            clickLabel(activity, "返回")
            assertBlockVisible(activity)
            assertEquals("顶栏返回只关闭输出变量页", path, state.blockPath)

            openOutputs(activity)
            activity.onBackPressedDispatcher.onBackPressed()
            pump(activity)
            assertEquals("系统返回应只关闭输出变量页，不应退出当前块", path, state.blockPath)
            assertBlockVisible(activity)
            assertEquals("返回后指令编辑器仍开启", command.id, state.editing)

            activity.onBackPressedDispatcher.onBackPressed()
            pump(activity)
            assertEquals("关闭输出页后的下一次返回才退出当前块", path.dropLast(1), state.blockPath)
            assertEquals("退出块后不应关闭指令编辑器", command.id, state.editing)
        } finally {
            activity.setContent { }
            state.closeEditor()
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun openOutputs(activity: ComponentActivity) {
        clickLabel(activity, "配置输出变量")
        assertTrue("夹具应打开实际输出变量页", hasTag(activity, "component-output-page"))
        assertFalse("输出页应替换块详情", hasTag(activity, "block-page"))
    }

    private fun assertBlockVisible(activity: ComponentActivity) {
        assertFalse("输出变量页应已关闭", hasTag(activity, "component-output-page"))
        assertTrue("应重新显示块详情", hasTag(activity, "block-page"))
    }

    private fun hasTag(activity: ComponentActivity, tag: String): Boolean =
        nodes(activity).any { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun clickLabel(activity: ComponentActivity, label: String) = click(activity, label) {
        label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    private fun click(activity: ComponentActivity, label: String, matches: (SemanticsNode) -> Boolean) {
        val actions = nodes(activity).filter(matches).mapNotNull { it.config.getOrNull(SemanticsActions.OnClick)?.action }
        assertEquals("应有且仅有一个可点击的 $label", 1, actions.size)
        assertTrue("$label 应消费点击", actions.single().invoke())
        pump(activity)
    }

    private fun pump(activity: ComponentActivity) {
        repeat(12) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            val decor = activity.window.decorView
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
            )
            decor.layout(0, 0, 1080, 2400)
            roots(decor).forEach { it.measureAndLayoutForTest() }
        }
    }

    private fun roots(view: View): List<ViewRootForTest> =
        (if (view is ViewRootForTest) listOf(view) else emptyList()) +
            (if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) } else emptyList())

    private fun nodes(activity: ComponentActivity): List<SemanticsNode> {
        fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)
        return roots(activity.window.decorView).flatMap { descendants(it.semanticsOwner.unmergedRootSemanticsNode) }
    }
}
