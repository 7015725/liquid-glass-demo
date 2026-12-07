package com.flowglass.demo.system

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GestureSettingsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("system_hook", Context.MODE_PRIVATE)
            .edit().clear().commit()
        SystemHookSettings.resetBroadcastThrottle()
    }

    @Test
    fun defaultsMatchTheHistoricalEdgeGeometry() {
        assertEquals(0.06f, SystemHookSettings.gestureThickness(context), 0.0001f)
        assertEquals(1f, SystemHookSettings.gestureActiveLength(context), 0.0001f)
    }

    @Test
    fun valuesAreClampedToTheUiRange() {
        SystemHookSettings.setGestureThickness(context, 0.50f)
        assertEquals(0.15f, SystemHookSettings.gestureThickness(context), 0.0001f)

        SystemHookSettings.setGestureActiveLength(context, 0.10f)
        assertEquals(0.25f, SystemHookSettings.gestureActiveLength(context), 0.0001f)

        SystemHookSettings.setGestureThickness(context, 0.10f)
        SystemHookSettings.setGestureActiveLength(context, 0.50f)
        assertEquals(0.10f, SystemHookSettings.gestureThickness(context), 0.0001f)
        assertEquals(0.50f, SystemHookSettings.gestureActiveLength(context), 0.0001f)
    }

    @Test
    fun stoppingTheEngineKeepsGlobalGestureSettings() {
        SystemHookSettings.setGestureThickness(context, 0.10f)
        SystemHookSettings.setGestureActiveLength(context, 0.60f)

        SystemHookSettings.clearSubscriptions(context)

        assertEquals(0.10f, SystemHookSettings.gestureThickness(context), 0.0001f)
        assertEquals(0.60f, SystemHookSettings.gestureActiveLength(context), 0.0001f)
    }
}
