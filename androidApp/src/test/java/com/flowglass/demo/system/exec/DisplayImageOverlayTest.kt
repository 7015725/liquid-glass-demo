package com.flowglass.demo.system.exec

import android.app.Application
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class DisplayImageOverlayTest {
    @Test
    fun imageOverlayUsesWrapContentWithoutDimBehind() {
        val spec = ActionOverlays.imageOverlaySpec()
        assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, spec.width)
        assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, spec.height)
        assertEquals(0f, spec.dimAmount, 0.0001f)
        assertFalse(
            "悬浮预览图片窗口不得使用 FLAG_DIM_BEHIND 黑幕遮罩",
            spec.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0,
        )
    }
}
