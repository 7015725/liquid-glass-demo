package com.flowglass.demo.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class SettingsBackNavigationTest {
    @Test
    fun backFromSettingsSubpageReturnsToSettings() {
        ScreenHarness { FlowGlassApp() }.use { ui ->
            val settingsTab = ui.nodes().single {
                it.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                    "设置" in (it.text() + it.children.flatMap { child -> child.text() })
            }
            ui.touch(settingsTab)
            ui.pump(8)
            assertTrue("设置主页必须渲染", ui.hasTextContaining("运行环境"))

            ui.click("主题")
            assertTrue("外观子页必须渲染", ui.waitFor { ui.hasTextContaining("跟随系统") })

            ui.activity.onBackPressedDispatcher.onBackPressed()
            ui.pump(8)
            assertTrue("返回后必须回到设置主页", ui.hasTextContaining("运行环境"))
        }
    }
}
