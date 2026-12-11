package com.flowglass.demo.ui

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.flowglass.demo.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/**
 * FG-EDIT-02: the component editor and a block page must keep their output subpage across a real
 * Activity recreation, keep the in-progress rename, and only commit it after the user saves.
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OutputSubpageRecreationTest {
    @Test
    @Config(application = Application::class)
    fun componentEditorOutputSubpageSurvivesRecreationAndCommitsRename() = inMainActivity { runtime, controller, state, cmdId, item ->
        val editor = Surface()
        editor.click(label = "编辑${item.name}")
        assertEquals("应先打开组件参数草稿", item.id, state.componentDraft?.item?.id)
        editor.click(tag = "param-content-configure-outputs", within = "action-editor")
        assertNotNull("夹具应进入组件输出子页", editor.tagged("component-output-page"))

        val binding = requireNotNull(state.componentDraft?.item?.outputs?.firstOrNull())
        val editTag = "output-edit-${binding.key}-0"
        val field = "output-name-${binding.key}-0"
        val renamed = "重建后组件结果"
        editor.click(tag = editTag, within = "component-output-page")
        editor.setText(field, renamed)
        assertEquals("重建前改名应进入编辑页状态", renamed, editor.text(field))

        val rebuilt = recreate(controller)
        try {
            assertSame("同进程重建必须复用同一个 AppState", state, runtime.state)
            assertEquals("重建后组件草稿不能丢失", item.id, state.componentDraft?.item?.id)
            assertNotNull("重建后应仍停留在组件输出子页", editor.tagged("component-output-page"))
            assertEquals("重建后不能丢掉未保存的输出改名", renamed, editor.text(field))

            editor.click(label = "保存输出变量", within = "component-output-page")
            assertNull("保存输出后应回到参数页", editor.tagged("component-output-page"))
            assertEquals("保存输出应写入草稿", renamed, state.componentDraft?.item?.outputs?.first()?.name)

            editor.click(label = "完成", within = "action-editor")
            assertNull("完成应提交组件草稿", state.componentDraft)
            assertEquals(
                "完成保存后规则里必须是新输出名，而不是旧 outputs",
                renamed,
                state.itemById(cmdId, item.id)?.outputs?.first()?.name,
            )
        } finally {
            rebuilt.pause().stop().destroy()
        }
    }

    @Test
    @Config(application = Application::class)
    fun blockPageOutputSubpageSurvivesRecreationAndCommitsRename() = inMainActivityWithBlock { runtime, controller, state, cmdId, block ->
        val editor = Surface()
        editor.click(label = "打开${block.name}块")
        assertEquals("夹具应进入块页", listOf(block.id), state.blockPath)
        editor.click(label = "配置输出变量")
        assertNotNull("夹具应进入块输出子页", editor.tagged("component-output-page"))

        val binding = requireNotNull(block.outputs.firstOrNull())
        val editTag = "output-edit-${binding.key}-0"
        val field = "output-name-${binding.key}-0"
        val renamed = "重建后块结果"
        editor.click(tag = editTag, within = "component-output-page")
        editor.setText(field, renamed)
        assertEquals("重建前改名应进入编辑页状态", renamed, editor.text(field))

        val rebuilt = recreate(controller)
        try {
            assertSame("同进程重建必须复用同一个 AppState", state, runtime.state)
            assertEquals("重建后块路径不能丢失", listOf(block.id), state.blockPath)
            assertNotNull("重建后应仍停留在块输出子页", editor.tagged("component-output-page"))
            assertEquals("重建后不能丢掉未保存的块输出改名", renamed, editor.text(field))

            editor.click(label = "保存输出变量", within = "component-output-page")
            assertNull("保存输出后应回到块页", editor.tagged("component-output-page"))
            assertEquals(
                "保存块输出后规则里必须是新输出名，而不是旧 outputs",
                renamed,
                state.itemById(cmdId, block.id)?.outputs?.first()?.name,
            )
        } finally {
            rebuilt.pause().stop().destroy()
        }
    }

    /** Saves the instance state, destroys the real Activity and creates a fresh one from it. */
    private fun recreate(controller: ActivityController<MainActivity>): ActivityController<MainActivity> {
        val before = controller.get()
        val saved = Bundle()
        controller.saveInstanceState(saved).pause().stop().destroy()
        assertTrue("第一段 Activity 必须真的被销毁", before.isDestroyed)
        val rebuilt = Robolectric.buildActivity(MainActivity::class.java)
            .create(saved).start().resume().visible()
        assertNotSame("必须是新 Activity，而不是仅重组", before, rebuilt.get())
        return rebuilt
    }

    private fun inMainActivity(
        block: (AppRuntime, ActivityController<MainActivity>, AppState, Long, CommandItem) -> Unit,
    ) {
        val runtime = AppRuntime.of(RuntimeEnvironment.getApplication())
        val state = runtime.load()
        val cmd = state.create(auto = false)
        state.addItem(
            cmd.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.post_notification" },
        )
        val item = requireNotNull(state.find(cmd.id)).actions.single()
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, item.id, "旧标题|旧正文")
        state.openEditor(cmd.id)
        runApp(runtime, state) { controller -> block(runtime, controller, state, cmd.id, item) }
    }

    private fun inMainActivityWithBlock(
        block: (AppRuntime, ActivityController<MainActivity>, AppState, Long, CommandItem) -> Unit,
    ) {
        val runtime = AppRuntime.of(RuntimeEnvironment.getApplication())
        val state = runtime.load()
        val cmd = state.create(auto = false)
        state.addItem(
            cmd.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.loop" },
        )
        val blockItem = requireNotNull(state.find(cmd.id)).actions.single()
        state.openEditor(cmd.id)
        runApp(runtime, state) { controller -> block(runtime, controller, state, cmd.id, blockItem) }
    }

    private fun runApp(
        runtime: AppRuntime,
        state: AppState,
        block: (ActivityController<MainActivity>) -> Unit,
    ) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            assertSame("真实 MainActivity 必须运行在同一个 AppState 上", state, runtime.state)
            block(controller)
        } finally {
            if (!controller.get().isDestroyed) controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
            ShadowChoreographer.reset()
        }
    }

    private class Surface {
        fun nodes(): List<SemanticsNode> {
            repeat(8) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                for (view in WindowInspector.getGlobalWindowViews()) {
                    view.measure(
                        View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                    )
                    view.layout(0, 0, 1080, 1920)
                    roots(view).forEach { it.measureAndLayoutForTest() }
                }
            }
            return WindowInspector.getGlobalWindowViews().flatMap(::roots)
                .flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
        }

        fun tagged(tag: String): SemanticsNode? =
            nodes().singleOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

        fun click(label: String? = null, tag: String? = null, within: String? = null) {
            assertTrue(clickAction(label, tag, within).invoke())
        }

        fun clickAction(label: String? = null, tag: String? = null, within: String? = null): () -> Boolean {
            val scope = if (within != null) walk(requireNotNull(tagged(within))) else nodes()
            val node = scope.single {
                if (tag != null) it.config.getOrNull(SemanticsProperties.TestTag) == tag
                else label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            return requireNotNull(node.config[SemanticsActions.OnClick].action)
        }

        fun setText(tag: String, value: String) {
            val field = requireNotNull(tagged(tag))
            assertTrue(requireNotNull(field.config[SemanticsActions.SetText].action).invoke(AnnotatedString(value)))
        }

        fun text(tag: String): String =
            requireNotNull(tagged(tag)).config[SemanticsProperties.EditableText].text

        private fun roots(view: View): List<ViewRootForTest> = when (view) {
            is ViewRootForTest -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
            else -> emptyList()
        }

        private fun walk(node: SemanticsNode): List<SemanticsNode> =
            listOf(node) + node.children.flatMap(::walk)
    }
}
