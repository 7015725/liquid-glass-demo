package com.flowglass.demo.ui

import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The editor side panels must render as flat Miuix surfaces instead of sampling the backdrop. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class EditorPanelMiuixTest {
    @Test
    fun miuixPanelRendersItsContent() {
        val before = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    EditorGlassPanel(rememberLayerBackdrop(), "面板", bottom = true, onClose = {}) {
                        T("面板内容")
                    }
                }
            }.use { ui ->
                assertTrue("Miuix 面板必须显示", ui.hasTag("editor-panel"))
                assertTrue("Miuix 面板必须渲染内容", ui.hasTextContaining("面板内容"))
            }
        } finally {
            AppStyle.current = before
        }
    }
}
