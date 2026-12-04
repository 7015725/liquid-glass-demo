package com.flowglass.demo.ui

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertEquals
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
class TopBarSearchActionTest {
    @Test fun touchAndAccessibilitySearchOpenTheSameListAndClearTheQuery() {
        val state = AppState()
        var tab by mutableIntStateOf(0)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            activity.setContent { TopBarSearchAction(state, tab) { tab = it } }
            val outcomes = mutableMapOf<Pair<Int, String>, Pair<Int, String?>>()
            for (start in 0..2) {
                tab = start
                state.query = null
                val (view, search) = surface(activity)
                val point = search.boundsInRoot.center
                assertTrue(search.boundsInRoot.width > 0 && search.boundsInRoot.height > 0)
                val now = SystemClock.uptimeMillis()
                for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now + if (action == MotionEvent.ACTION_UP) 40 else 0,
                        action, point.x, point.y, 0)
                    try { (view as View).dispatchTouchEvent(event) } finally { event.recycle() }
                }
                outcomes[start to "触摸"] = tab to state.query

                tab = start
                state.query = null
                val (_, semanticSearch) = surface(activity)
                assertTrue(requireNotNull(semanticSearch.config[SemanticsActions.OnClick].action).invoke())
                outcomes[start to "无障碍"] = tab to state.query
            }
            val expected = (0..2).flatMap { start ->
                listOf("触摸", "无障碍").map { mode -> (start to mode) to ((if (start == 0) 1 else start) to "") }
            }.toMap()
            assertEquals("概览去自动指令，自动和一键保持原页，两条路径都打开空查询", expected, outcomes)
        } finally {
            activity.setContent { }
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun surface(activity: ComponentActivity): Pair<ViewRootForTest, SemanticsNode> {
        val decor = activity.window.decorView
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            decor.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 1080, 1920)
            roots(decor).forEach { it.measureAndLayoutForTest() }
        }
        val view = roots(decor).single()
        val node = walk(view.semanticsOwner.unmergedRootSemanticsNode).single {
            "搜索" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() &&
                it.config.getOrNull(SemanticsActions.OnClick) != null
        }
        return view to node
    }

    private fun roots(view: View): List<ViewRootForTest> = when (view) {
        is ViewRootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
}
