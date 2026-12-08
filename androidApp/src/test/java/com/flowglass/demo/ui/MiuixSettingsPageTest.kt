package com.flowglass.demo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * A settings sub page must render the Miuix primitives (SmallTitle/Card/preference rows) and the
 * style rows must still be clickable. Kept as its own class because the harness isolates Compose
 * scenarios per class.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixSettingsPageTest {
    @Test
    fun uiStyleSubpageRendersAndKeepsTheSelectedRow() {
        val before = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    SettingsHost(AppState(), SettingsPage.UiStyle)
                }
            }.use { ui ->
                assertTrue("设置子页必须渲染分组标题", ui.hasTextContaining("界面风格"))
                assertTrue("必须列出液态玻璃", ui.hasTextContaining("液态玻璃"))
                assertTrue("必须列出 Miuix", ui.hasTextContaining("Miuix"))
                assertTrue("必须保留切换说明", ui.hasTextContaining("切换会立即应用到整个 App"))

                ui.click("Miuix")
                assertEquals("点击 Miuix 行后风格应保持 Miuix", UiStyle.MIUIX, AppStyle.current)
            }
        } finally {
            AppStyle.current = before
        }
    }
}
