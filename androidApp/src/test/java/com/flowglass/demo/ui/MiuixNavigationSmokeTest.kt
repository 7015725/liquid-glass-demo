package com.flowglass.demo.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Miuix is the shipping default now, so all four destinations must render (and switch) in that
 * style. Kept as its own class because the harness isolates Compose scenarios per class.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixNavigationSmokeTest {
    @Test
    fun allFourTabsRenderInMiuixMode() {
        val before = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness { FlowGlassApp() }.use { ui ->
                assertTrue("概览页必须渲染", ui.hasTextContaining("自动化引擎"))
                fun tab(label: String) = ui.nodes().single {
                    it.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                        label in (it.text() + it.labels() + it.children.flatMap { child -> child.text() + child.labels() })
                }
                ui.touch(tab("自动指令"))
                ui.pump(8)
                assertTrue(
                    "自动指令页必须渲染",
                    ui.hasTextContaining("仅已开启") || ui.hasTextContaining("还没有自动指令"),
                )
                ui.touch(tab("一键指令"))
                ui.pump(8)
                assertTrue(
                    "一键指令页必须渲染",
                    ui.hasTextContaining("置顶") || ui.hasTextContaining("还没有一键指令"),
                )
                ui.touch(tab("设置"))
                ui.pump(8)
                assertTrue("设置页必须渲染", ui.hasTextContaining("运行环境"))
            }
        } finally {
            AppStyle.current = before
        }
    }
}
