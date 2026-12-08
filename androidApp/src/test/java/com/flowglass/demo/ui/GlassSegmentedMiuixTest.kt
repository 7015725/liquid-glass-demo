package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The segmented control must use Miuix tabs instead of sampling the backdrop. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class GlassSegmentedMiuixTest {
    @Test
    fun miuixStyleRendersNativeTabs() {
        val before = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    var selected by remember { mutableStateOf(0) }
                    GlassSegmented(
                        options = listOf("严格", "宽松"),
                        selected = selected,
                        backdrop = rememberLayerBackdrop(),
                        onSelect = { selected = it },
                    )
                }
            }.use { ui ->
                assertTrue(ui.hasTextContaining("严格"))
                assertTrue(ui.hasTextContaining("宽松"))
            }
        } finally {
            AppStyle.current = before
        }
    }
}
