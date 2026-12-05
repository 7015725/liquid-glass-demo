package com.flowglass.demo.ui

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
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
import androidx.compose.ui.text.AnnotatedString
import com.flowglass.demo.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotSame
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
import java.io.File
import java.time.Duration

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InvalidParameterDraftTest {
    @Test fun titleAndBodySurviveOutputPageAndOnlySaveAfterCorrection() = inNotificationEditor { editor, state, cmdId, item ->
        editor.setText("param-title", "A|B")
        editor.setText("param-content", "新正文")
        assertTrue("夹具必须实际触发参数错误", editor.hasParameterError())
        assertEquals("未完成时不能改正式规则", "旧标题|旧正文", state.itemById(cmdId, item.id)?.parameter)

        editor.click(tag = "param-content-configure-outputs")
        assertNotNull("必须走出参数页、真正打开输出页", editor.tagged("component-output-page"))
        editor.click(label = "返回", within = "component-output-page")
        assertNotNull("从输出页返回参数页", editor.tagged("action-editor"))
        assertEquals("返回后应保留非法标题", "A|B", editor.text("param-title"))
        assertEquals("返回后应保留同批合法新正文", "新正文", editor.text("param-content"))
        assertTrue("返回后仍需显示验证错误", editor.hasParameterError())
        editor.click(label = "完成", within = "action-editor")
        assertNotNull("非法时不能完成", state.componentDraft)
        assertEquals("旧标题|旧正文", state.itemById(cmdId, item.id)?.parameter)

        editor.setText("param-title", "新标题")
        editor.click(label = "完成", within = "action-editor")
        assertNull(state.componentDraft)
        assertEquals("只修正标题也要保存此前的正文", "新标题|新正文", state.itemById(cmdId, item.id)?.parameter)
    }

    @Test fun invalidOnlyChangeStillRequiresDiscardConfirmation() = inNotificationEditor { editor, state, cmdId, item ->
        editor.setText("param-title", "A|B")
        editor.click(label = "返回", within = "action-editor")
        assertTrue("只有非法输入的草稿也要确认放弃", editor.hasText("放弃修改？"))
        assertNotNull(state.componentDraft)
        assertEquals("旧标题|旧正文", state.itemById(cmdId, item.id)?.parameter)
    }

    // Both recreate tests end with a real commands.json read-back. AtomicFile cannot rename over
    // an existing file on Windows, so the disk value stays stale there; Linux CI covers it.
    private fun assumeDiskCommitWorks() = org.junit.Assume.assumeFalse(
        "AtomicFile 在 Windows 上无法覆盖已有文件，请在 Linux CI 上运行",
        System.getProperty("os.name").startsWith("Windows"),
    )

    @Test
    @Config(application = Application::class)
    fun invalidParameterPageSurvivesSameProcessActivityRecreation() {
        assumeDiskCommitWorks()
        recreateWithInvalidDraft(fromOutputs = false)
    }

    @Test
    @Config(application = Application::class)
    fun invalidParameterDraftSurvivesSameProcessRecreationFromOutputs() {
        assumeDiskCommitWorks()
        recreateWithInvalidDraft(fromOutputs = true)
    }

    private fun recreateWithInvalidDraft(fromOutputs: Boolean) = inMainActivity { runtime, activity, editor, cmdId, item ->
        val state = requireNotNull(runtime.state)
        val original = "旧标题|旧正文"
        setInvalidNotification(editor)
        if (fromOutputs) {
            editor.click(tag = "param-content-configure-outputs")
            assertNotNull("重建前必须实际进入输出页", editor.tagged("component-output-page"))
        }
        val before = activity.get()
        val saved = Bundle()
        activity.saveInstanceState(saved).pause().stop().destroy()
        val rebuilt = Robolectric.buildActivity(MainActivity::class.java).create(saved).start().resume().visible()
        try {
            assertNotSame("必须销毁并重建 Activity，不是重组", before, rebuilt.get())
            assertTrue(before.isDestroyed)
            assertSame("同进程必须使用实际运行时内的同一 AppState", state, runtime.state)
            assertRebuiltDraft(editor, rebuilt, runtime, cmdId, item, original)
        } finally {
            rebuilt.pause().stop().destroy()
        }
    }

    private fun assertRebuiltDraft(
        editor: Surface, activity: ActivityController<MainActivity>, runtime: AppRuntime,
        cmdId: Long, item: CommandItem, original: String,
    ) {
        val state = requireNotNull(runtime.state)
        if (editor.tagged("component-output-page") != null) editor.click(label = "返回", within = "component-output-page")
        assertNotNull("重建后应留在原组件编辑会话", editor.tagged("action-editor"))
        assertNull("同进程重建不应提示草稿丢失", state.editorNotice)
        assertEquals("重建后丢失非法原始标题", "A|B", editor.text("param-title"))
        assertEquals("重建后丢失同时填写的正文", "新正文", editor.text("param-content"))
        assertTrue("重建后仍需展示原输入的校验错误", editor.hasParameterError())
        val complete = editor.clickAction(label = "完成", within = "action-editor")
        assertTrue(complete.invoke())
        assertNotNull("非法草稿不能完成", state.componentDraft)
        assertEquals(original, state.itemById(cmdId, item.id)?.parameter)
        activity.stopForDiskCheck(runtime) {
            assertEquals("生命周期刷新不得写入未提交草稿", original, storedParameter())
        }

        editor.setText("param-title", "新标题")
        assertFalse("只修正标题应清除错误", editor.hasParameterError())
        val correctedComplete = editor.clickAction(label = "完成", within = "action-editor")
        assertTrue(correctedComplete.invoke())
        assertNull(state.componentDraft)
        val committed = requireNotNull(state.find(cmdId))
        assertEquals("新标题|新正文", committed.actions.single().parameter)
        correctedComplete.invoke()
        assertSame("重复触发已关闭会话的完成回调不得再发布规则", committed, state.find(cmdId))

        editor.click(label = "编辑${item.name}")
        assertEquals("重新打开不得继承已保存会话的非法字段", "新标题", editor.text("param-title"))
        assertEquals("新正文", editor.text("param-content"))
        assertFalse(editor.hasParameterError())
        editor.setText("param-title", "另一个|废弃标题")
        editor.setText("param-content", "废弃正文")
        editor.click(label = "返回", within = "action-editor")
        assertTrue("非法原始输入仍应触发放弃确认", editor.hasText("放弃修改？"))
        editor.click(label = "放弃修改")
        assertNull(state.componentDraft)
        assertSame("放弃不能改正式规则", committed, state.find(cmdId))
        editor.click(label = "编辑${item.name}")
        assertEquals("放弃后重开不得串入上一会话的输入", "新标题", editor.text("param-title"))
        assertEquals("新正文", editor.text("param-content"))
        assertFalse(editor.hasParameterError())
        activity.stopForDiskCheck(runtime) {
            assertEquals("新标题|新正文", storedParameter())
        }
    }

    @Test
    @Config(application = Application::class)
    fun processRestoreReportsLostDraftWithoutStoringItsRawFields() = inMainActivity { runtime, activity, editor, cmdId, _ ->
        val state = requireNotNull(runtime.state)
        setInvalidNotification(editor)
        val saved = Bundle()
        activity.saveInstanceState(saved)
        val parcel = Parcel.obtain()
        try {
            saved.writeToParcel(parcel, 0)
            val bytes = parcel.marshall().toString(Charsets.UTF_16LE)
            assertFalse("Bundle 不应携带非法标题", "A|B" in bytes)
            assertFalse("Bundle 不应携带未提交正文", "新正文" in bytes)
        } finally {
            parcel.recycle()
        }
        activity.pause().stop().destroy()
        runBlocking { runtime.drainForTest() }
        assertEquals("旧标题|旧正文", storedParameter())
        runtime.resetForTest()
        val fresh = runtime.load()
        assertNotSame("模拟进程死亡必须用新读取的 AppState", state, fresh)
        val restored = Robolectric.buildActivity(MainActivity::class.java).create(saved).start().resume().visible()
        try {
            assertTrue(editor.hasText("未保存的组件草稿已丢失，已恢复上次保存的版本"))
            assertEquals(cmdId, fresh.editing)
            assertNull(fresh.componentDraft)
            assertNull(editor.tagged("action-editor"))
        } finally {
            restored.pause().stop().destroy()
            runBlocking { runtime.drainForTest() }
        }
    }

    private fun setInvalidNotification(editor: Surface) {
        editor.setText("param-title", "A|B")
        editor.setText("param-content", "新正文")
        assertTrue("重建前必须已产生参数错误", editor.hasParameterError())
        assertEquals("A|B", editor.text("param-title"))
        assertEquals("新正文", editor.text("param-content"))
    }

    private fun storedParameter(): String {
        val file = File(RuntimeEnvironment.getApplication().filesDir, "commands.json")
        return requireNotNull(CommandStore(file).load().saved).oneTaps.single().actions.single().parameter
    }

    private fun ActivityController<MainActivity>.stopForDiskCheck(runtime: AppRuntime, check: () -> Unit) {
        pause().stop()
        runBlocking { runtime.drainForTest() }
        check()
        restart().resume().visible()
    }

    private fun inMainActivity(block: (AppRuntime, ActivityController<MainActivity>, Surface, Long, CommandItem) -> Unit) {
        val runtime = AppRuntime.of(RuntimeEnvironment.getApplication())
        val state = runtime.load()
        val cmd = state.create(auto = false)
        state.addItem(cmd.id, CommandSection.ACTIONS, CommandCatalog.options(CommandSection.ACTIONS)
            .single { it.typeId == "action.post_notification" })
        val item = requireNotNull(state.find(cmd.id)).actions.single()
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, item.id, "旧标题|旧正文")
        state.openEditor(cmd.id)
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val editor = Surface()
            editor.click(label = "编辑${item.name}")
            assertEquals(item.id, state.componentDraft?.item?.id)
            assertEquals("旧标题", editor.text("param-title"))
            block(runtime, activity, editor, cmd.id, item)
        } finally {
            if (!activity.get().isDestroyed) activity.pause().stop().destroy()
            runBlocking { runtime.drainForTest() }
            shadowOf(Looper.getMainLooper()).idle()
            ShadowChoreographer.reset()
        }
    }

    private fun inNotificationEditor(block: (Surface, AppState, Long, CommandItem) -> Unit) {
        val state = AppState()
        val cmd = state.create(auto = false)
        state.addItem(cmd.id, CommandSection.ACTIONS, CommandCatalog.options(CommandSection.ACTIONS)
            .single { it.typeId == "action.post_notification" })
        val item = requireNotNull(state.find(cmd.id)).actions.single()
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, item.id, "旧标题|旧正文")
        state.openEditor(cmd.id)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            activity.setContent {
                Box(Modifier.fillMaxSize()) {
                    CommandEditorHost(state)
                    ComponentEditorHost(state)
                }
            }
            val editor = Surface()
            editor.click(label = "编辑${item.name}")
            assertEquals("走实际编辑入口", item.id, state.componentDraft?.item?.id)
            assertEquals("旧标题", editor.text("param-title"))
            block(editor, state, cmd.id, item)
        } finally {
            activity.setContent { }
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Surface {
        private fun nodes(): List<SemanticsNode> {
            repeat(8) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                for (view in WindowInspector.getGlobalWindowViews()) {
                    view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, 1080, 1920)
                    roots(view).forEach { it.measureAndLayoutForTest() }
                }
            }
            return WindowInspector.getGlobalWindowViews().flatMap(::roots)
                .flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
        }

        fun tagged(tag: String) = nodes().singleOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

        fun click(label: String? = null, tag: String? = null, within: String? = null) {
            assertTrue(clickAction(label, tag, within).invoke())
        }

        fun clickAction(label: String? = null, tag: String? = null, within: String? = null): () -> Boolean {
            val scope = if (within != null) walk(requireNotNull(tagged(within))) else nodes()
            val node = scope.single { node ->
                if (tag != null) node.config.getOrNull(SemanticsProperties.TestTag) == tag
                else label in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            return requireNotNull(node.config[SemanticsActions.OnClick].action)
        }

        fun setText(tag: String, value: String) {
            val field = requireNotNull(tagged(tag))
            assertTrue(requireNotNull(field.config[SemanticsActions.SetText].action).invoke(AnnotatedString(value)))
        }

        fun text(tag: String) = requireNotNull(tagged(tag)).config[SemanticsProperties.EditableText].text

        private fun texts() = nodes().flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        fun hasParameterError() = texts().any { it.startsWith("参数无效：") }
        fun hasText(text: String) = text in texts()

        private fun roots(view: View): List<ViewRootForTest> = when (view) {
            is ViewRootForTest -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
            else -> emptyList()
        }

        private fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
    }
}
