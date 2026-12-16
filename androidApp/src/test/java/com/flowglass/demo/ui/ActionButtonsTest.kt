package com.flowglass.demo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class ActionButtonsTest {
    @Test fun sharedButtonTokensMatchDesignSpec() {
        assertEquals(40.dp, ActionTouch)
        assertEquals(32.dp, ActionVisual)
        assertEquals(20.dp, ActionGlyph)
        assertEquals(44.dp, TopBarControlVisual)
        assertEquals(48.dp, TopBarControlTouch)
        assertEquals(24.dp, TopBarGlyph)
    }

    @Test fun glassRowIconButtonKeepsTouchTargetAndLabel() {
        val before = AppStyle.current
        var clicks = 0
        try {
            AppStyle.current = UiStyle.GLASS
            ScreenHarness {
                Box(Modifier.size(120.dp)) {
                    RowIconButton(Ic.TrashMin, "删除测试", Modifier.testTag("row-icon-for-test")) { clicks++ }
                }
            }.use { ui ->
                val node = ui.nodes().single {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "row-icon-for-test"
                }
                val expected = 40f * ui.activity.resources.displayMetrics.density
                assertTrue("触达宽度至少 40dp", node.boundsInRoot.width >= expected - 1f)
                assertTrue("触达高度至少 40dp", node.boundsInRoot.height >= expected - 1f)
                assertTrue(
                    "必须有语义标签",
                    "删除测试" in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty(),
                )
                ui.click("删除测试")
                assertEquals(1, clicks)
            }
        } finally {
            AppStyle.current = before
        }
    }

    @Test fun miuixRowIconButtonUsesNativeIconButtonWithLabel() {
        val before = AppStyle.current
        var clicks = 0
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    RowIconButton(Ic.Plus, "添加测试", Modifier.testTag("row-icon-miuix")) { clicks++ }
                }
            }.use { ui ->
                val node = ui.nodes().single {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "row-icon-miuix"
                }
                assertTrue(
                    "Miuix 分支也必须保留语义标签",
                    "添加测试" in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty(),
                )
                ui.click("添加测试")
                assertEquals(1, clicks)
            }
        } finally {
            AppStyle.current = before
        }
    }

    @Test fun sharedHookRowRoutesToggleAndDelete() {
        val before = AppStyle.current
        var toggled = 0
        var removed = 0
        val item = CommandItem(
            id = 1L,
            name = "测试动作",
            parameter = "",
            ic = Ic.Bolt,
            enabled = true,
            note = "",
        )
        try {
            AppStyle.current = UiStyle.GLASS
            ScreenHarness {
                SimpleHookActionRow(item, "显示消息", onEdit = {}, onToggle = { toggled++ }, onRemove = { removed++ })
            }.use { ui ->
                ui.click("启用测试动作")
                ui.click("删除测试动作")
            }
            assertEquals(1, toggled)
            assertEquals(1, removed)
        } finally {
            AppStyle.current = before
        }
    }
}
