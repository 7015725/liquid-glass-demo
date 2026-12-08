package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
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

                // The card-coloured selected pill must sit inside a tonal rim; without the inset
                // it merges into the white card at the track's rounded edge and the control
                // looks cut in half. Keep the regression on real semantics bounds, not colors.
                fun node(tag: String) = ui.nodes().single {
                    it.config.getOrNull(SemanticsProperties.TestTag) == tag
                }
                val track = node("segmented-track").boundsInRoot
                val tabs = node("segmented-tabs").boundsInRoot
                val density = ui.activity.resources.displayMetrics.density
                val expected = 3f * density
                assertTrue(
                    "轨道必须在左/上/右/下留出 3dp 内边距（实际 t=$track b=$tabs）",
                    tabs.left - track.left >= expected - 1f &&
                        tabs.top - track.top >= expected - 1f &&
                        track.right - tabs.right >= expected - 1f &&
                        track.bottom - tabs.bottom >= expected - 1f,
                )
            }
        } finally {
            AppStyle.current = before
        }
    }
}
