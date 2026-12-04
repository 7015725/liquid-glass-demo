package com.flowglass.demo.ui

import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.*
import com.flowglass.demo.system.RootInfo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration

class CategoryRootActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { FlowGlassApp() }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class CommandCategoryRecreationUiTest {
    @Test fun realRootBundleRecreationRestoresBothStableFiltersAndRevealsSelectionNotMenu() {
        val oldPause = ShadowChoreographer.isPaused()
        val oldDelay = ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val ctx = RuntimeEnvironment.getApplication()
        val runtime = AppRuntime.of(ctx)
        val state = runtime.load().apply { setEngineRunning(false); root = RootInfo(false, false, "", "", "") }
        val autos = (1..8).map { newCategory(true, "自动$it") }
        val taps = (1..8).map { newCategory(false, "一键$it") }
        state.engineUi = state.engineUi.copy(categories = autos + taps)
        val file = File(ctx.filesDir, "commands.json")
        CommandStore(file).also { it.load(); it.save(state.snapshot()) }
        var controller = Robolectric.buildActivity(CategoryRootActivity::class.java).setup().visible()
        var activity = controller.get()
        fun roots(v: View): List<ViewRootForTest> = if (v is ViewRootForTest) listOf(v) else if (v is ViewGroup)
            (0 until v.childCount).flatMap { roots(v.getChildAt(it)) } else emptyList()
        fun nodes(): List<SemanticsNode> {
            fun descendants(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::descendants)
            return roots(activity.window.decorView).flatMap { descendants(it.semanticsOwner!!.unmergedRootSemanticsNode!!) }
        }
        fun pump(n: Int = 20) { repeat(n) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            val decor = activity.window.decorView
            decor.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 1080, 1920); roots(decor).forEach { it.measureAndLayoutForTest() }
        } }
        fun tag(s: String) = nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == s }
        fun event(down: Long, action: Int, p: Offset) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, p.x, p.y, 0)
            try { (roots(activity.window.decorView).single() as View).dispatchTouchEvent(e) } finally { e.recycle() }
        }
        fun touch(n: SemanticsNode) { val p = n.boundsInRoot.center; val t = SystemClock.uptimeMillis(); event(t, 0, p); pump(1); event(t, 1, p); pump() }
        fun tab(s: String) = nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && s in (it.text() + it.children.flatMap { c -> c.text() }) }
        fun drag(auto: Boolean) {
            val bounds = tag("category-bar-${if (auto) "auto" else "onetap"}").boundsInRoot
            val a = Offset(bounds.right - 12f, bounds.center.y); val b = Offset(bounds.left + 12f, bounds.center.y)
            repeat(5) { val d = SystemClock.uptimeMillis(); event(d, 0, a)
                repeat(8) { step -> pump(1); event(d, 2, a + (b - a) * ((step + 1) / 8f)) }
                event(d, 1, b); pump()
            }
        }
        try {
            pump(); touch(tab("自动指令")); drag(true); touch(tag("category-auto-${autos.last().id}"))
            touch(tag("category-only-enabled")); assertTrue(state.onlyEnabled)
            touch(tab("一键指令")); drag(false); touch(tag("category-onetap-${taps.last().id}"))
            touch(tag("command-create")); assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == "command-create-menu" })
            val saved = Bundle(); controller.saveInstanceState(saved)
            controller.pause().stop().destroy()
            runtime.resetForTest()
            val restored = runtime.load().apply { root = RootInfo(false, false, "", "", "") }
            controller = Robolectric.buildActivity(CategoryRootActivity::class.java).create(saved).start().resume().visible()
            activity = controller.get(); pump(40)
            assertEquals(autos.last().id, restored.autoCategoryId)
            assertEquals(taps.last().id, restored.oneTapCategoryId)
            assertTrue(restored.onlyEnabled)
            assertTrue("真实Root重建后末项进入视区", tag("category-onetap-${taps.last().id}").boundsInRoot.width > 0)
            assertFalse("菜单打开状态不恢复", nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == "command-create-menu" })
            touch(tab("自动指令")); assertTrue(tag("category-auto-${autos.last().id}").boundsInRoot.width > 0)
        } finally {
            controller.pause().stop().destroy()
            ShadowChoreographer.setFrameDelay(oldDelay); ShadowChoreographer.setPaused(oldPause)
        }
    }
}
