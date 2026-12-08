package com.flowglass.demo.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The command card menu opens on long press. Miuix mode used to fall back to the self-drawn glass
 * card whenever a long press was wired, so the list mixed both surfaces.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class PressCardMiuixTest {
    @Test
    fun miuixCardKeepsTheLongPressAnchorCallback() {
        val before = AppStyle.current
        var pressedAt: Offset? = null
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    PressCard(onLongPress = { pressedAt = it }) { T("样本卡片") }
                }
            }.use { ui ->
                val node = ui.nodes().last { "样本卡片" in it.text() }
                ui.accessibilityLongPress(node)
                ui.pump(2)
                assertNotNull("Miuix 模式下长按菜单必须仍能拿到锚点", pressedAt)
            }
        } finally {
            AppStyle.current = before
        }
    }
}
