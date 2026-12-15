package com.flowglass.demo.ui

import com.flowglass.engine.FloatingToolCodec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * In Miuix style the "外观与排列" card must use native Miuix selector rows instead of equal-width
 * tabs, which clipped the 4-option "跟随主题" label into "随…" and merged the selected pill into the
 * white card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class FloatingToolEditorMiuixTest {
    @Test
    fun appearanceSectionUsesNativeMiuixSelectorRows() {
        val before = AppStyle.current
        val state = AppState()
        val cmd = state.create(auto = true)
        val option = CommandCatalog.options(CommandSection.ACTIONS)
            .single { it.typeId == FloatingToolCodec.SHOW_TYPE_ID }
        state.addItem(cmd.id, CommandSection.ACTIONS, option)
        state.openEditor(cmd.id)
        val action = requireNotNull(state.find(cmd.id)).actions.single()
        state.openComponentEditor(cmd.id, CommandSection.ACTIONS, action)
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    ComponentEditorHost(state)
                }
            }.use { ui ->
                assertTrue("应打开悬浮工具编辑器", ui.hasTag("floating-tool-editor"))
                assertTrue("排列方式必须渲染为 Miuix 选择行", ui.hasLabel("排列方式"))
                assertTrue("风格必须渲染为 Miuix 选择行", ui.hasLabel("风格"))
                assertTrue("按钮尺寸必须渲染为 Miuix 选择行", ui.hasLabel("按钮尺寸"))
                assertTrue("圆角样式必须渲染为 Miuix 选择行", ui.hasLabel("圆角样式"))
                assertTrue(
                    "选择行摘要应显示当前选项说明",
                    ui.hasTextContaining("跟随系统深浅色自动切换"),
                )
                assertFalse("四选项标签不应再被等宽裁成省略号", ui.hasTextContaining("随…"))
            }
        } finally {
            AppStyle.current = before
        }
    }
}
