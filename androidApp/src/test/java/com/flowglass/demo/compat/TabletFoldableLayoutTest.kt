package com.flowglass.demo.compat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.FlowGlassApp
import com.flowglass.demo.ui.PageColumn
import com.flowglass.demo.ui.ScreenHarness
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.ui.tagNode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TabletFoldableLayoutTest {
    private var savedStyle = UiStyle.MIUIX

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
    }

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    private fun tabNodes(harness: ScreenHarness): List<SemanticsNode> =
        harness.tagNode("bottom-navigation").walk().filter {
            it.config.getOrNull(SemanticsProperties.Role) == Role.Tab
        }

    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h900dp-xhdpi")
    fun tabletAndFoldableKeepCenteredContentAndDock() {
        savedStyle = AppStyle.current
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val widthPx = 1680
        try {
            AppStyle.current = UiStyle.GLASS
            ScreenHarness(widthPx = widthPx, heightPx = 1800) {
                PageColumn(
                    scroll = rememberScrollState(),
                    statusTop = 0.dp,
                    navBottom = 0.dp,
                    title = "概览",
                    collapse = { 0f },
                    onBack = null,
                ) {
                    Box(Modifier.fillMaxWidth().height(1.dp).testTag("page-content")) {}
                }
            }.use { ui ->
                ui.pump(16)
                val content = ui.tagNode("page-content").boundsInRoot
                assertTrue(
                    "宽屏内容列应限制在 680dp 内，实际 ${content.width / density}dp",
                    content.width <= 680f * density + 1f,
                )
                val center = content.center.x
                assertTrue(
                    "宽屏内容列应水平居中（bounds=$content）",
                    kotlin.math.abs(center - widthPx / 2f) <= 2f * density,
                )
            }

            AppStyle.current = UiStyle.MIUIX
            ScreenHarness(widthPx = widthPx, heightPx = 1800) { FlowGlassApp() }.use { ui ->
                ui.await("宽屏应显示 Miuix 悬浮 Dock") { ui.hasTag("bottom-navigation") }
                val tabs = tabNodes(ui)
                assertEquals("宽屏仍保留 4 个 Dock 导航项", 4, tabs.size)
                val left = tabs.minOf { it.boundsInRoot.left }
                val right = tabs.maxOf { it.boundsInRoot.right }
                val center = (left + right) / 2f
                assertTrue(
                    "平板/折叠屏上的 Dock 应水平居中（center=$center）",
                    kotlin.math.abs(center - widthPx / 2f) <= 2f * density,
                )
            }
        } finally {
            AppStyle.current = savedStyle
        }
    }
}
