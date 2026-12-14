package com.flowglass.demo.system.quicktile

import android.app.Application
import android.app.StatusBarManager
import android.content.Context
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class QuickTileIconRendererTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun rasterizesSvgPathsIntoMonochromeBitmapAndReturnsNullOnEmpty() {
        assertNull(QuickTileIconRenderer.rasterize(emptyList(), 72))

        val bmp = QuickTileIconRenderer.rasterize(
            listOf("s:M13 3l0 7l6 0l-8 11l0 -7l-6 0l8 -11"),
            sizePx = 72,
        )
        assertNotNull(bmp)
        assertEquals(72, bmp!!.width)
        assertEquals(72, bmp.height)
    }

    @Test
    fun registryCoversAllNineSlotsAndUpdatesComponentEnabledState() {
        for (slot in 1..9) {
            val cn = QuickTileRegistry.componentNameOf(context, slot)
            assertNotNull("Slot $slot component must exist", cn)
        }
        assertNull(QuickTileRegistry.componentNameOf(context, 0))
        assertNull(QuickTileRegistry.componentNameOf(context, 10))

        val cn5 = requireNotNull(QuickTileRegistry.componentNameOf(context, 5))
        QuickTileRegistry.setSlotEnabled(context, 5, true)
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            context.packageManager.getComponentEnabledSetting(cn5),
        )
        QuickTileRegistry.setSlotEnabled(context, 5, false)
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            context.packageManager.getComponentEnabledSetting(cn5),
        )
    }

    @Test
    fun installerMapsAndroid13StatusBarResultsClearly() {
        assertTrue(QuickTileInstaller.supportsOneTapAdd())
        val added = QuickTileInstaller.mapResultCode(
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
            "夜间模式",
        )
        assertTrue(added.accepted)
        assertTrue(added.message.contains("已将「夜间模式」添加"))

        val already = QuickTileInstaller.mapResultCode(
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED,
            "夜间模式",
        )
        assertTrue(already.accepted)
        assertTrue(already.message.contains("已在控制中心"))

        val cancelled = QuickTileInstaller.mapResultCode(
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED,
            "夜间模式",
        )
        assertFalse(cancelled.accepted)
    }
}
