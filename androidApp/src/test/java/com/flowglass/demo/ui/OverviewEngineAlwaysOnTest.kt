package com.flowglass.demo.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The overview no longer exposes a manual start/pause control. The engine is a permanent
 * background service, so the hero only explains its state and key counters.
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class OverviewEngineAlwaysOnTest {
    @Test
    fun overviewDoesNotExposeAnEngineSwitch() {
        val state = AppState()
        ScreenHarness { Column { HomeScreen(state) { } } }.use { screen ->
            val switchLabels = listOf(
                "暂停自动指令引擎",
                "启动自动指令引擎",
                "暂停自动化引擎",
                "启动自动化引擎",
            )
            val exposed = screen.nodes().any { node ->
                val description = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                switchLabels.any { it in description }
            }
            assertFalse("概览页不得再渲染引擎开关", exposed)
            assertFalse("概览页不再展示右侧长期开启卡片", screen.hasTextContaining("长期开启"))
            assertTrue("概览页应展示运行中状态", screen.hasTextContaining("运行中"))
        }
    }
}
