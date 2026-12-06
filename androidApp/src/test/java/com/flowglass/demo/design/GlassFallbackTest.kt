package com.flowglass.demo.design

import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.glassFill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android 11 and below cannot run RenderEffects. The surface fill must then become nearly
 * opaque, otherwise glass chrome turns into a transparent rectangle over scrolling content.
 */
@RunWith(RobolectricTestRunner::class)
class GlassFallbackTest {
    @Test
    @Config(sdk = [30])
    fun api30UsesOpaqueFallbackFill() {
        val filled = glassFill(C.Glass)
        assertTrue("API 30 的玻璃填充必须接近不透明，实际 ${filled.alpha}", filled.alpha >= 0.92f)
        // Hue is preserved; only alpha is raised.
        assertEquals(C.Glass.red, filled.red, 0.001f)
        assertEquals(C.Glass.green, filled.green, 0.001f)
        assertEquals(C.Glass.blue, filled.blue, 0.001f)
    }

    @Test
    @Config(sdk = [34])
    fun api34KeepsTheDesignedAlpha() {
        val filled = glassFill(C.Glass)
        assertEquals("支持 RenderEffect 时不得改动设计透明度", C.Glass.alpha, filled.alpha, 0.001f)
    }
}
