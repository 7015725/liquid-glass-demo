package com.flowglass.demo.ui

import android.app.Application
import android.os.Bundle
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
import com.flowglass.engine.OutputBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

private const val ORIGINAL = "已有绑定"
private const val DRAFT = "重建草稿"

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OutputDraftRestoreTest {
    @Test fun outputDraftSurvivesRecreationUntilExplicitSaveOrCancel() {
        val state = AppState()
        val cmd = state.create(auto = false).id
        state.addItem(cmd, CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.delay" })
        val action = requireNotNull(state.find(cmd)).actions.single()
        val original = action.outputs.map { it.copy(name = ORIGINAL) }
        assertEquals("合成动作必须已有一个正式绑定", 1, original.size)
        state.updateItemOutputs(cmd, CommandSection.ACTIONS, action.id, original)
        state.openEditor(cmd)

        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        var controller: ActivityController<ComponentActivity>? = null
        try {
            val first = Robolectric.buildActivity(ComponentActivity::class.java)
            controller = first
            first.setup().visible()
            fun attach(activity: ComponentActivity) {
                activity.setContent { CommandEditorHost(state) }
                pump(activity)
            }
            fun editAndRecreate(): ComponentActivity {
                val current = requireNotNull(controller)
                val activity = current.get()
                openOutputs(activity, action.id)
                assertEquals(action.id, state.outputItemId)
                openEdit(activity)
                assertEquals(ORIGINAL, editableName(activity))
                val input = outputField(activity).config[SemanticsActions.SetText]
                assertTrue(requireNotNull(input.action).invoke(AnnotatedString(DRAFT)))
                pump(activity)
                assertEquals(DRAFT, editableName(activity))
                assertEquals(original, savedBindings(state, cmd, action.id))

                val saved = Bundle()
                current.saveInstanceState(saved)
                current.pause().stop().destroy()
                val next = Robolectric.buildActivity(ComponentActivity::class.java)
                controller = next
                next.create(saved).start().resume().visible()
                val rebuilt = next.get()
                assertTrue(activity.isDestroyed)
                assertNotSame(activity, rebuilt)
                assertSame(activity.application, rebuilt.application)
                attach(rebuilt)
                assertEquals("重建后仍编辑同一输出项", action.id, state.outputItemId)
                assertEquals("Activity 重建后输出名草稿必须保留", DRAFT, editableName(rebuilt))
                assertEquals("重建本身不得改动正式绑定", original, savedBindings(state, cmd, action.id))
                return rebuilt
            }

            attach(first.get())
            val cancelled = editAndRecreate()
            click(cancelled) { contentDescription(it, "取消") }
            assertEquals(original, savedBindings(state, cmd, action.id))
            assertNull(state.outputItemId)

            val saved = editAndRecreate() // reopening first checks that cancel cleared the last draft
            click(saved) { contentDescription(it, "保存输出变量") }
            assertEquals(original.map { it.copy(name = DRAFT) }, savedBindings(state, cmd, action.id))
            assertNull(state.outputItemId)
        } finally {
            controller?.takeUnless { it.get().isDestroyed }?.pause()?.stop()?.destroy()
            ShadowChoreographer.reset()
        }
    }

    private fun savedBindings(state: AppState, cmd: Long, item: Long) =
        requireNotNull(state.itemById(cmd, item)).outputs

    private fun openOutputs(activity: ComponentActivity, item: Long) = click(activity) {
        it.config.getOrNull(SemanticsProperties.TestTag) == "output-item-$item"
    }

    private fun openEdit(activity: ComponentActivity) = click(activity) {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("output-edit-") == true
    }

    private fun outputField(activity: ComponentActivity) = nodes(activity.window.decorView).single {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("output-name-") == true
    }

    private fun editableName(activity: ComponentActivity) =
        outputField(activity).config[SemanticsProperties.EditableText].text

    private fun contentDescription(node: SemanticsNode, label: String) =
        label in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() &&
            node.config.getOrNull(SemanticsActions.OnClick) != null

    private fun click(activity: ComponentActivity, matches: (SemanticsNode) -> Boolean) {
        val node = nodes(activity.window.decorView).single(matches)
        assertTrue(requireNotNull(node.config[SemanticsActions.OnClick].action).invoke())
        pump(activity)
    }

    private fun pump(activity: ComponentActivity) {
        repeat(12) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            val decor = activity.window.decorView
            decor.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 1080, 1920)
            roots(decor).forEach { it.measureAndLayoutForTest() }
        }
    }

    private fun roots(view: View): List<ViewRootForTest> = when (view) {
        is ViewRootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun nodes(view: View): List<SemanticsNode> {
        fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)
        return roots(view).flatMap { descendants(it.semanticsOwner.unmergedRootSemanticsNode) }
    }
}
