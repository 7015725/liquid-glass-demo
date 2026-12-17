package com.flowglass.demo.compat

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.FlowGlassApp
import com.flowglass.demo.ui.ScreenHarness
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.ui.labels
import com.flowglass.demo.ui.tagNode
import com.flowglass.demo.ui.text
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class NarrowDeviceNavigationTest {
    private var savedStyle = UiStyle.MIUIX

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
    }

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    private fun SemanticsNode.allText(): List<String> = walk().flatMap { it.text() + it.labels() }

    private fun tabNodes(harness: ScreenHarness): List<SemanticsNode> =
        harness.tagNode("bottom-navigation").walk().filter {
            it.config.getOrNull(SemanticsProperties.Role) == Role.Tab
        }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h568dp-xhdpi")
    fun narrowPhoneKeepsAllFourDockTabsAndOpensSettingsInBothStyles() {
        savedStyle = AppStyle.current
        try {
            for (style in listOf(UiStyle.MIUIX, UiStyle.GLASS)) {
                AppStyle.current = style
                ScreenHarness(widthPx = 640, heightPx = 1136) { FlowGlassApp() }.use { ui ->
                    ui.await("${style}: 窄屏首页应显示底部导航") { ui.hasTag("bottom-navigation") }
                    ui.pump(12)
                    val tabs = tabNodes(ui)
                    assertEquals("${style}: 窄屏应完整显示 4 个 Dock 导航项", 4, tabs.size)
                    for (label in listOf("概览", "自动指令", "一键指令", "设置")) {
                        val tab = tabs.firstOrNull { label in it.allText() }
                        assertNotNull("${style}: 缺少「$label」导航项", tab)
                        val b = tab!!.boundsInRoot
                        assertTrue("${style}: 「$label」应有可见宽度", b.width > 0f)
                        assertTrue("${style}: 「$label」不能越出窄屏左边界", b.left >= -0.5f)
                        assertTrue("${style}: 「$label」不能越出窄屏右边界", b.right <= 640f + 0.5f)
                    }
                    tabs.sortedBy { it.boundsInRoot.center.x }.zipWithNext().forEach { (a, b) ->
                        assertTrue("${style}: 导航项中心不能重叠", b.boundsInRoot.center.x > a.boundsInRoot.center.x)
                    }
                    val settingsTab = tabs.first { "设置" in it.allText() }
                    val click = generateSequence(settingsTab) { it.parent }
                        .firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick)?.action }
                    assertTrue("${style}: 设置标签应可点击", click != null && click.invoke())
                    ui.pump(24)
                    val openedSettings = ui.waitFor(5_000) {
                        ui.nodes().any { node -> node.allText().any { it.contains("运行环境") || it.contains("界面风格") } }
                    }
                    assertTrue("${style}: 窄屏点击设置应进入设置页", openedSettings)
                    assertTrue("${style}: 设置页底部导航仍可见", ui.hasTag("bottom-navigation"))
                }
            }
        } finally {
            AppStyle.current = savedStyle
        }
    }
}
