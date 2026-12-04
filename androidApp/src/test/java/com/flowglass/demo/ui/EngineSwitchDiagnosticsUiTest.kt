package com.flowglass.demo.ui

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.system.EngineDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EngineSwitchDiagnosticsUiTest {
    @Test
    fun pausingFromTheHomeScreenRecordsThePausedState() = checkToggle(initial = true)

    @Test
    fun startingFromTheHomeScreenRecordsTheRunningState() = checkToggle(initial = false)

    private fun checkToggle(initial: Boolean) {
        val app: Application = RuntimeEnvironment.getApplication()
        val state = AppState().apply { setEngineRunning(initial) }
        EngineDiagnostics.recordEngineSwitch(app, initial)
        ScreenHarness { Column { HomeScreen(state) { } } }.use { screen ->
            val label = if (initial) "暂停自动指令引擎" else "启动自动指令引擎"
            val node = screen.nodes().single {
                label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            assertTrue("首页开关必须已布局", node.boundsInRoot.width > 0 && node.boundsInRoot.height > 0)
            val point = node.boundsInRoot.center
            val root = roots(screen.activity.window.decorView).single() as View
            val now = SystemClock.uptimeMillis()
            for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(
                    now, now + if (action == MotionEvent.ACTION_UP) 40 else 0,
                    action, point.x, point.y, 0,
                )
                try { root.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            screen.pump()
            assertEquals("真实触摸必须切换引擎", !initial, state.running)
            assertEquals("引擎自检必须记录点击后的真实开关", state.running, EngineDiagnostics.engineSwitch(app))
        }
    }

    private fun roots(view: View): List<ViewRootForTest> = when (view) {
        is ViewRootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
        else -> emptyList()
    }
}
