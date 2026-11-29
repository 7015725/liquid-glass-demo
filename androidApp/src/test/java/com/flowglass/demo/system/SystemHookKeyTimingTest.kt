package com.flowglass.demo.system

import android.content.Context
import android.content.Intent
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** The key timing knobs must reach the hook through the same protected config broadcast. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemHookKeyTimingTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearHookPreferences() {
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()
        SystemHookSettings.resetBroadcastThrottle()
    }

    private fun lastConfig(): Intent =
        Shadows.shadowOf(app).broadcastIntents.last {
            it.action == SystemHookProtocol.ACTION_CONFIG
        }

    @Test
    fun defaultsAreShippedWithTheConfig() {
        SystemHookSettings.broadcastConfig(app, SystemHookFamily.KEYS.mask, emptyList(), "24:49")

        val intent = lastConfig()
        assertEquals(
            SystemHookSettings.DEFAULT_KEY_LONG_PRESS_MS,
            intent.getIntExtra(SystemHookProtocol.EXTRA_KEY_LONG_PRESS_MS, -1),
        )
        assertEquals(
            SystemHookSettings.DEFAULT_KEY_MULTI_PRESS_MS,
            intent.getIntExtra(SystemHookProtocol.EXTRA_KEY_MULTI_PRESS_MS, -1),
        )
    }

    @Test
    fun changingATimingRebroadcastsWithoutRestart() {
        SystemHookSettings.setKeyLongPressMs(app, 800)
        assertEquals(800, SystemHookSettings.keyLongPressMs(app))
        assertEquals(800, lastConfig().getIntExtra(SystemHookProtocol.EXTRA_KEY_LONG_PRESS_MS, -1))

        SystemHookSettings.setKeyMultiPressMs(app, 150)
        assertEquals(150, SystemHookSettings.keyMultiPressMs(app))
        assertEquals(150, lastConfig().getIntExtra(SystemHookProtocol.EXTRA_KEY_MULTI_PRESS_MS, -1))
    }

    @Test
    fun valuesAreClampedToTheSupportedRange() {
        SystemHookSettings.setKeyMultiPressMs(app, 5)
        assertEquals(100, SystemHookSettings.keyMultiPressMs(app))

        SystemHookSettings.setKeyMultiPressMs(app, 99_999)
        assertEquals(1_000, SystemHookSettings.keyMultiPressMs(app))

        SystemHookSettings.setKeyLongPressMs(app, 1)
        assertEquals(200, SystemHookSettings.keyLongPressMs(app))
    }
}
