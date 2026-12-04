package com.flowglass.demo.ui

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.RootAccess
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.exec.ProcessResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp-440dpi")
class BottomNavigationTest {
    private val labels = listOf("概览", "自动指令", "一键指令", "设置")

    @Test fun overviewLogShortcutKeepsLogDestinationAfterTabSync() = withApp { activity, state ->
        val logLink = nodes(activity).single { it.hasText("完整日志 ›") }
        assertTrue(requireNotNull(logLink.config.getOrNull(SemanticsActions.OnClick)?.action).invoke())
        pump(activity)
        assertEquals("程序化切到设置不能被当作重按设置", SettingsPage.Logs, state.settingsPage)
        assertTrue("应显示实际日志页", nodes(activity).any { it.hasText("日志记录") })
    }

    @Test fun touchingSelectedSettingsTabReturnsFromSubpage() = withApp { activity, state ->
        tap(activity, tab(activity, "设置"))
        assertFalse("首次切换应离开概览", nodes(activity).any { it.hasText("完整日志 ›") })
        state.settingsPage = SettingsPage.Logs
        pump(activity)
        assertTrue("夹具应先显示日志子页", nodes(activity).any { it.hasText("暂无日志") })
        tap(activity, tab(activity, "设置"))
        assertEquals("真实重按设置应返回设置首页", SettingsPage.Main, state.settingsPage)
        assertFalse("重按后应关闭日志页", nodes(activity).any { it.hasText("暂无日志") })
    }

    @Test fun bottomBarExposesExactlyOneSelectedTabAfterEachSwitch() = withApp { activity, _ ->
        for (label in labels) {
            if (label != labels.first()) tap(activity, tab(activity, label))
            val tabs = tabs(activity)
            assertEquals("只应暴露四个有标签的可点击页签", labels, tabs.map { text(it).single() })
            assertTrue("四个页签都必须暴露 Selected", tabs.all { it.config.getOrNull(SemanticsProperties.Selected) != null })
            assertEquals("只能有当前页签被标成选中", listOf(label), tabs.filter {
                it.config.getOrNull(SemanticsProperties.Selected) == true
            }.map { text(it).single() })
        }
    }

    @Test fun canceledDragDoesNotSwitchTabs() = withApp { activity, _ ->
        dragFromOverview(activity, MotionEvent.ACTION_CANCEL)
        assertTrue("取消已位移的底栏拖动不能离开概览", nodes(activity).any { it.hasText("完整日志 ›") })
    }

    @Test fun completedDragSwitchesTabs() = withApp { activity, _ ->
        dragFromOverview(activity, MotionEvent.ACTION_UP)
        assertFalse("朝下一项的有效拖动应离开概览", nodes(activity).any { it.hasText("完整日志 ›") })
    }

    @Test fun androidAccessibilityCanReselectSettingsFromLogPage() = withApp { activity, state ->
        val provider = requireNotNull((roots(activity.window.decorView).single() as View).accessibilityNodeProvider)
        val actionLabel = "返回设置首页"
        // Compose is only a locator for stable virtual IDs; read and execute actions via Android.
        val logLinkId = nodes(activity).single { it.hasText("完整日志 ›") }.id
        assertTrue("概览日志入口应能由 Android 点击", provider.performAction(logLinkId, AccessibilityNodeInfo.ACTION_CLICK, null))
        pump(activity)
        assertEquals("日志入口应程序化直达设置子页", SettingsPage.Logs, state.settingsPage)
        assertTrue("夹具应先显示日志子页", nodes(activity).any { it.hasText("暂无日志") })

        val tabs = tabs(activity).associate { node ->
            text(node).single() to (node.id to requireNotNull(provider.createAccessibilityNodeInfo(node.id)))
        }
        assertEquals("应能读取四个 Android 页签节点", labels, tabs.keys.toList())
        assertEquals("Android 只应标记设置页签已选中", listOf("设置"), tabs.filterValues { it.second.isSelected }.keys.toList())
        val (settingsId, settings) = tabs.getValue("设置")
        assertFalse("选中的设置仍是页签，不应伪造普通点击", settings.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        assertTrue("未选页签仍保留 Android 普通点击", tabs.values.filter { it.first != settingsId }.all { (_, info) ->
            info.isClickable && info.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } &&
                info.actionList.none { it.label?.toString() == actionLabel }
        })
        val reselect = settings.actionList.filter { it.label?.toString() == actionLabel }
        assertEquals("已选设置页签必须向 Android 暴露返回设置首页操作；实际动作：${settings.actionList}", 1, reselect.size)
        assertTrue("Android 应能执行返回设置首页操作", provider.performAction(settingsId, reselect.single().id, null))
        pump(activity)

        assertEquals(SettingsPage.Main, state.settingsPage)
        assertTrue("应已显示实际设置首页", nodes(activity).any { it.hasText("执行层级") })
        assertFalse("应不再显示日志空态", nodes(activity).any { it.hasText("暂无日志") })
        val mainTab = requireNotNull(provider.createAccessibilityNodeInfo(settingsId))
        assertTrue("返回设置首页不应切走设置页签", mainTab.isSelected)
        assertFalse("已经在首页时不应提供重新进入动作", mainTab.actionList.any { it.label?.toString() == actionLabel })
    }

    private fun withApp(block: (ComponentActivity, AppState) -> Unit) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val state = AppRuntime.of(activity).load().apply {
            setEngineRunning(false)
            root = RootInfo(false, false, "", "", "")
        }
        // SettingsMain performs a passive Root probe; do not run even a probe on the host.
        val rootAccess = ReflectionHelpers.getStaticField<RootAccess>(Root::class.java, "access")
        ReflectionHelpers.setStaticField(Root::class.java, "access", RootAccess({ null }) { _, _ ->
            ProcessResult(1, "", false)
        })
        try {
            activity.setContent { FlowGlassApp() }
            pump(activity)
            assertTrue("夹具必须进入真实概览", nodes(activity).any { it.hasText("完整日志 ›") })
            block(activity, state)
        } finally {
            activity.setContent { }
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
            ReflectionHelpers.setStaticField(Root::class.java, "access", rootAccess)
        }
    }

    private fun text(node: SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun SemanticsNode.hasText(value: String) = value in text(this)

    private fun tabs(activity: ComponentActivity): List<SemanticsNode> = nodes(activity).filter { node ->
        // Category chips are also accessible tabs; this contract belongs only to the bottom bar.
        generateSequence(node) { it.parent }.any {
            it.config.getOrNull(SemanticsProperties.TestTag) == "bottom-navigation"
        } && node.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
            node.config.getOrNull(SemanticsActions.OnClick)?.action != null
    }

    private fun tab(activity: ComponentActivity, label: String) = tabs(activity).single { it.hasText(label) }

    private fun tap(activity: ComponentActivity, node: SemanticsNode) {
        val center = node.boundsInRoot.center
        val downTime = SystemClock.uptimeMillis()
        send(activity, downTime, MotionEvent.ACTION_DOWN, center)
        send(activity, downTime, MotionEvent.ACTION_UP, center)
        pump(activity)
    }

    private fun dragFromOverview(activity: ComponentActivity, endAction: Int) {
        val start = tab(activity, "概览").boundsInRoot.center
        val finish = tab(activity, "自动指令").boundsInRoot.center
        val downTime = SystemClock.uptimeMillis()
        send(activity, downTime, MotionEvent.ACTION_DOWN, start)
        repeat(5) { step ->
            pump(activity, frames = 1)
            send(activity, downTime, MotionEvent.ACTION_MOVE, start + (finish - start) * ((step + 1) / 5f))
        }
        pump(activity, frames = 1)
        send(activity, downTime, endAction, finish)
        pump(activity)
    }

    private fun send(activity: ComponentActivity, downTime: Long, action: Int, point: Offset) {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
        try {
            (roots(activity.window.decorView).single() as View).dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun pump(activity: ComponentActivity, frames: Int = 20) {
        repeat(frames) {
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

    private fun roots(view: View): List<ViewRootForTest> = when (view) {
        is ViewRootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun nodes(activity: ComponentActivity): List<SemanticsNode> {
        fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)
        return roots(activity.window.decorView).flatMap { descendants(it.semanticsOwner.rootSemanticsNode) }
    }
}
