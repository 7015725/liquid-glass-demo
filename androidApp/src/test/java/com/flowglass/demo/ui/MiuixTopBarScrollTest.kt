package com.flowglass.demo.ui

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Miuix top bar + floating Dock share one scroll-chrome state. These cases pin the hide/show
 * transitions, hit-test pass-through while the title row is translated away, and the short-page
 * guard. Each case lives in its own JUnit class because the app runtime is process-wide.
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
abstract class MiuixTopBarScrollHarness {
    internal val density: Float
        get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density

    internal fun withApp(block: (ScreenHarness) -> Unit) {
        val before = AppStyle.current
        AppStyle.current = UiStyle.MIUIX
        try {
            ScreenHarness(heightPx = 1000) { FlowGlassApp() }.use(block)
        } finally {
            AppStyle.current = before
        }
    }

    internal fun ScreenHarness.dockTab(label: String): SemanticsNode = nodes().single {
        it.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
            label in (it.text() + it.labels() + it.children.flatMap { child -> child.text() + child.labels() })
    }

    internal fun ScreenHarness.topBarBounds() = tagNode("top-app-bar").boundsInRoot

    internal fun ScreenHarness.topBarCollapsed(): Boolean =
        tagNode("top-app-bar").config.getOrNull(SemanticsProperties.StateDescription) == "已收起"

    internal fun ScreenHarness.clickTab(label: String) {
        val tab = dockTab(label)
        val action = generateSequence(tab) { it.parent }
            .firstNotNullOf { it.config.getOrNull(SemanticsActions.OnClick)?.action }
        assertTrue("标签页点击应被处理", action())
        pump(24)
    }

    internal fun ScreenHarness.nodeTextClickable(text: String): SemanticsNode {
        val node = nodes().first { it.text().any { value -> value == text } }
        return generateSequence(node) { it.parent }
            .first { it.config.getOrNull(SemanticsActions.OnClick)?.action != null }
    }

    /** Finger drag in screen pixels: positive [dy] moves content up/scrolled toward the end. */
    internal fun ScreenHarness.dragContentBy(dy: Float) {
        val root = nodes().maxOf { it.boundsInRoot.bottom }
        val startY = if (dy > 0f) root * 0.75f else root * 0.25f
        val start = Offset(540f, startY)
        val end = Offset(540f, startY - dy)
        val down = SystemClock.uptimeMillis()
        sendTouch(down, MotionEvent.ACTION_DOWN, start)
        repeat(10) { step ->
            pump(1)
            sendTouch(down, MotionEvent.ACTION_MOVE, start + (end - start) * ((step + 1) / 10f))
        }
        // Pause before lifting so the drag settles without a fling moving the target.
        pump(10)
        sendTouch(down, MotionEvent.ACTION_UP, end)
        pump(12)
    }
}

class MiuixTopBarScrollHideTest : MiuixTopBarScrollHarness() {
    @Test
    fun topBarHidesOnScrollDownAndReturnsOnScrollUpAndPageChange() = withApp { ui ->
        ui.touch(ui.dockTab("设置"))
        ui.pump(12)
        assertTrue("设置页应渲染", ui.hasTextContaining("运行环境"))

        ui.dragContentBy(360f)
        ui.pump(30)
        assertTrue("向下滚动后顶栏应平滑收起", ui.topBarCollapsed())

        ui.dragContentBy(-160f)
        ui.pump(30)
        assertTrue("向上回滑后顶栏应浮回", !ui.topBarCollapsed())

        ui.dragContentBy(360f)
        ui.pump(30)
        assertTrue("再次下滚应隐藏顶栏", ui.topBarCollapsed())
        ui.clickTab("概览")
        assertTrue("切页后应回到概览", ui.hasTextContaining("自动化引擎"))
        assertTrue("切页后新页面顶栏应立即恢复", !ui.topBarCollapsed())
    }
}

class MiuixTopBarClickThroughTest : MiuixTopBarScrollHarness() {
    @Test
    fun hiddenTopBarLetsTapsThroughToTheListUnderneath() = withApp { ui ->
        ui.touch(ui.dockTab("设置"))
        ui.pump(12)
        val topBar = ui.topBarBounds()
        val targetRow = ui.nodeTextClickable("边缘手势")
        ui.dragContentBy(targetRow.boundsInRoot.center.y - topBar.center.y)
        ui.pump(30)

        assertTrue("滚动后顶栏应已收起", ui.topBarCollapsed())
        val movedRow = ui.nodeTextClickable("边缘手势")
        val point = movedRow.boundsInRoot.center
        assertTrue(
            "目标行应位于已隐藏的顶栏区域，point=$point topBar=$topBar topBarNow=${ui.topBarBounds()}",
            point.y in topBar.top..topBar.bottom,
        )
        val downTime = SystemClock.uptimeMillis()
        ui.sendTouch(downTime, MotionEvent.ACTION_DOWN, point)
        ui.pump(1)
        ui.sendTouch(downTime, MotionEvent.ACTION_UP, point)
        ui.pump(16)
        assertTrue("隐藏的顶栏不得拦截列表点击，应进入边缘手势子页", ui.hasTextContaining("边缘触发区域"))
        assertTrue("进入子页后顶栏应立即显示", !ui.topBarCollapsed())
    }
}

class MiuixTopBarShortPageTest : MiuixTopBarScrollHarness() {
    @Test
    fun unscrollablePageDoesNotHideChrome() = withApp { ui ->
        ui.touch(ui.dockTab("自动指令"))
        ui.pump(12)
        assertTrue(
            "自动指令页应处于空态短页",
            ui.hasTextContaining("还没有自动指令") || ui.hasTextContaining("仅已开启"),
        )
        ui.dragContentBy(360f)
        ui.pump(30)
        assertTrue("短页下滑不应误隐藏顶栏", !ui.topBarCollapsed())
        // The Dock must still be on screen and hit-testable after an unscrollable drag.
        ui.touch(ui.dockTab("概览"))
        ui.pump(12)
        assertTrue("短页下滑后底部悬浮 Dock 应保持可见可点", ui.hasTextContaining("自动化引擎"))
    }
}
