package com.flowglass.demo.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.SysTick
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
class EditorPermissionTreeTest {
    @Test fun rootNotificationIsListedAndRefreshesAfterGrant() = verifyNotice("根动作") { listOf(it) }

    @Test fun nestedBodyNotificationIsListedAndRefreshesAfterGrant() = verifyNotice("嵌套循环体") {
        listOf(ifBlock(children = listOf(CommandItem(102, "循环", "", Ic.Clock, "block.loop", children = listOf(it)))))
    }

    @Test fun elseBranchNotificationIsListedAndRefreshesAfterGrant() = verifyNotice("否则分支") {
        listOf(ifBlock(branches = listOf(CommandBranch(children = listOf(it)))))
    }

    private fun ifBlock(children: List<CommandItem> = emptyList(), branches: List<CommandBranch> = emptyList()) =
        CommandItem(101, "如果", "", Ic.Clock, "block.if", children = children, branches = branches)

    private fun verifyNotice(location: String, actions: (CommandItem) -> List<CommandItem>) {
        val notification = CommandItem(103, "发送通知", "标题|正文", Ic.Bell, "action.post_notification")
        val cmd = Cmd(id = 1, auto = false, title = "权限摘要", desc = "", ic = Ic.Bell, actions = actions(notification))
        val state = AppState().apply { oneTaps.add(cmd); openEditor(cmd.id) }
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val app = shadowOf(activity.application)
            val notify = Perms.all.single { it.key == "notify" }
            app.denyPermissions(POST_NOTIFICATIONS)
            assertFalse("夹具必须实际缺少通知授权", notify.check(activity))
            activity.setContent { CommandEditorHost(state) }
            val initial = pump(activity)
            assertTrue("必须进入正式规则编辑页", initial.any {
                it.config.getOrNull(SemanticsProperties.TestTag) == "command-editor"
            })
            val notices = initial.filter { it.config.getOrNull(SemanticsProperties.TestTag) == "editor-missing-permission" }
            assertEquals("$location 中的通知应出现在规则权限摘要", 1, notices.size)
            assertTrue(walk(notices.single()).any { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.contains(notify.name) }
            })

            app.grantPermissions(POST_NOTIFICATIONS)
            assertTrue("夹具必须成功授予通知权限", notify.check(activity))
            SysTick.tick += 1
            assertFalse("授权后应该移除提示", pump(activity).any {
                it.config.getOrNull(SemanticsProperties.TestTag) == "editor-missing-permission"
            })
        } finally {
            activity.setContent { }
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun pump(activity: ComponentActivity): List<SemanticsNode> {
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

    private fun roots(view: View): List<ViewRootForTest> = when (view) {
        is ViewRootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
}
