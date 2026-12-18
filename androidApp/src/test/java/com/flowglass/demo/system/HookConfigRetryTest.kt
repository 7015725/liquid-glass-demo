package com.flowglass.demo.system

import android.content.Context
import android.content.Intent
import android.os.Looper
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * TRG-005：A→B→A 的末态与两秒前的 A 内容相同，会被内容级限流挡掉；持久化值是 A、钩子却停在 B。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HookConfigRetryTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearHookPreferences() {
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()
        SystemHookSettings.resetBroadcastThrottle()
    }

    @After
    fun tearDown() {
        SystemHookSettings.resetBroadcastThrottle()
        SystemHookSettings.clock = System::currentTimeMillis
    }

    private fun configIntents(families: Int): List<Intent> =
        Shadows.shadowOf(app).broadcastIntents.filter {
            it.action == SystemHookProtocol.ACTION_CONFIG &&
                it.getIntExtra(SystemHookProtocol.EXTRA_FAMILIES, -1) == families
        }

    @Test
    fun anAtoBtoASequenceStillDeliversTheFinalA() {
        SystemHookSettings.resetBroadcastThrottle()
        var now = 1_000L
        SystemHookSettings.clock = { now }
        val a = SystemHookFamily.FOREGROUND.mask
        val b = SystemHookFamily.PROCESS.mask

        SystemHookSettings.broadcastConfig(app, a, emptyList())
        SystemHookSettings.broadcastConfig(app, b, emptyList())
        // 第三次回到 A：与第一次同 key，会被限流，但必须安排补发。
        SystemHookSettings.broadcastConfig(app, a, emptyList())
        val immediate = configIntents(a).size

        now += 3_000
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)

        assertTrue("末态 A 必须最终送达钩子", configIntents(a).size > immediate)
        assertEquals(a, SystemHookSettings.subscribedFamilies(app))
    }

    @Test
    fun clearingWhileThrottledStillDeliversTheEmptyConfig() {
        SystemHookSettings.resetBroadcastThrottle()
        var now = 1_000L
        SystemHookSettings.clock = { now }
        SystemHookSettings.clearSubscriptions(app)
        SystemHookSettings.broadcastConfig(app, SystemHookFamily.FOREGROUND.mask, emptyList())
        // 第三次是清空：与第一次的 0 同 key，被限流，必须补发。
        SystemHookSettings.clearSubscriptions(app)
        val immediate = configIntents(0).size

        now += 3_000
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)

        assertTrue("关闭订阅也必须最终送达", configIntents(0).size > immediate)
        assertEquals(0, SystemHookSettings.subscribedFamilies(app))
    }

    @Test
    fun gestureSettingsDefaultsClampAndSurviveClearSubscriptions() {
        assertEquals(0.06f, SystemHookSettings.gestureThickness(app), 0.0001f)
        assertEquals(1f, SystemHookSettings.gestureActiveLength(app), 0.0001f)

        SystemHookSettings.setGestureThickness(app, 0.50f)
        assertEquals(0.15f, SystemHookSettings.gestureThickness(app), 0.0001f)
        SystemHookSettings.setGestureActiveLength(app, 0.10f)
        assertEquals(0.25f, SystemHookSettings.gestureActiveLength(app), 0.0001f)

        SystemHookSettings.setGestureThickness(app, 0.10f)
        SystemHookSettings.setGestureActiveLength(app, 0.60f)
        SystemHookSettings.clearSubscriptions(app)
        assertEquals(0.10f, SystemHookSettings.gestureThickness(app), 0.0001f)
        assertEquals(0.60f, SystemHookSettings.gestureActiveLength(app), 0.0001f)
    }

    @Test
    fun auxiliaryClipboardSubscriptionAndGestureZoneClear() {
        SystemHookSettings.broadcastConfig(app, 0, emptyList())
        SystemHookSettings.setAuxiliaryFamily(app, SystemHookFamily.CLIPBOARD, true)
        assertEquals(SystemHookFamily.CLIPBOARD.mask, SystemHookSettings.subscribedFamilies(app))
        SystemHookSettings.broadcastConfig(app, SystemHookFamily.FOREGROUND.mask, emptyList())
        SystemHookSettings.clearSubscriptions(app)
        assertEquals(SystemHookFamily.CLIPBOARD.mask, SystemHookSettings.subscribedFamilies(app))

        SystemHookSettings.broadcastConfig(
            app, SystemHookFamily.GESTURE.mask, emptyList(), gestureZones = 1, gestureSegments = 2,
        )
        assertEquals(1, SystemHookSettings.gestureZones(app))
        assertEquals(2, SystemHookSettings.gestureSegments(app))
        SystemHookSettings.clearSubscriptions(app)
        assertEquals(0, SystemHookSettings.gestureZones(app))
        assertEquals(0, SystemHookSettings.gestureSegments(app))

        SystemHookSettings.setAuxiliaryFamily(app, SystemHookFamily.CLIPBOARD, true)
        SystemHookSettings.broadcastConfig(app, SystemHookFamily.PROCESS.mask, emptyList())
        SystemHookSettings.setAuxiliaryFamily(app, SystemHookFamily.CLIPBOARD, false)
        assertEquals(SystemHookFamily.PROCESS.mask, SystemHookSettings.subscribedFamilies(app))
    }

    @Test
    fun keyTimingDefaultsRebroadcastAndClamp() {
        fun lastConfig(): Intent =
            Shadows.shadowOf(app).broadcastIntents.last { it.action == SystemHookProtocol.ACTION_CONFIG }

        SystemHookSettings.broadcastConfig(app, SystemHookFamily.KEYS.mask, emptyList(), "24:49")
        val initial = lastConfig()
        assertEquals(SystemHookSettings.DEFAULT_KEY_LONG_PRESS_MS, initial.getIntExtra(SystemHookProtocol.EXTRA_KEY_LONG_PRESS_MS, -1))
        assertEquals(SystemHookSettings.DEFAULT_KEY_MULTI_PRESS_MS, initial.getIntExtra(SystemHookProtocol.EXTRA_KEY_MULTI_PRESS_MS, -1))

        SystemHookSettings.setKeyLongPressMs(app, 800)
        assertEquals(800, SystemHookSettings.keyLongPressMs(app))
        assertEquals(800, lastConfig().getIntExtra(SystemHookProtocol.EXTRA_KEY_LONG_PRESS_MS, -1))

        SystemHookSettings.setKeyMultiPressMs(app, 150)
        assertEquals(150, SystemHookSettings.keyMultiPressMs(app))
        assertEquals(150, lastConfig().getIntExtra(SystemHookProtocol.EXTRA_KEY_MULTI_PRESS_MS, -1))

        SystemHookSettings.setKeyMultiPressMs(app, 5)
        assertEquals(100, SystemHookSettings.keyMultiPressMs(app))
        SystemHookSettings.setKeyMultiPressMs(app, 99_999)
        assertEquals(1_000, SystemHookSettings.keyMultiPressMs(app))
        SystemHookSettings.setKeyLongPressMs(app, 1)
        assertEquals(200, SystemHookSettings.keyLongPressMs(app))
    }
}
