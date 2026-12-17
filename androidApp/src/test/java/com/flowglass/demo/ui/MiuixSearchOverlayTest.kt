package com.flowglass.demo.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The command search overlay must open, accept text and close (exit search) in Miuix mode. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixSearchOverlayTest {
    @Test
    fun searchOpensTypesAndExits() {
        val before = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness { FlowGlassApp() }.use { ui ->
                fun tab(label: String) = ui.nodes().single {
                    it.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                        label in (it.text() + it.labels() + it.children.flatMap { child -> child.text() + child.labels() })
                }
                ui.touch(tab("自动指令"))
                ui.pump(8)
                ui.touch(ui.labelNode("搜索"))
                ui.pump(16)
                assertTrue("搜索层必须打开", ui.hasTag("command-search"))
                ui.type("command-search", "abc")
                assertEquals("abc", ui.fieldText("command-search"))
                ui.touch(ui.labelNode("关闭搜索"))
                ui.pump(16)
                assertFalse("关闭搜索必须退出搜索层", ui.hasTag("command-search"))
            }
        } finally {
            AppStyle.current = before
        }
    }
}
