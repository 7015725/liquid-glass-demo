package com.flowglass.demo.system.trigger

import android.content.Context
import android.content.Intent
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemHookHeartbeatTest {
    private var now = 1_000_000L

    @After
    fun restoreClock() {
        SystemHookSettings.clock = System::currentTimeMillis
    }

    private fun app() = RuntimeEnvironment.getApplication().also {
        it.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()
        shadowOf(it).clearStartedServices()
        SystemHookSettings.clock = { now }
    }

    @Test
    fun aStableHeartbeatUpdatesFreshnessWithoutReportingAReadinessChange() {
        val app = app()
        assertTrue(SystemHookSettings.markHeartbeat(app, 3))
        now += 20_000L
        assertFalse("稳定心跳只刷新时间，不应通知宿主重建来源", SystemHookSettings.markHeartbeat(app, 3))
        val prefs = app.getSharedPreferences("system_hook", Context.MODE_PRIVATE)
        assertEquals("不能为了少唤醒宿主而停止更新心跳时间", now, prefs.getLong("last_heartbeat", -1L))
    }

    @Test
    fun firstFreshHeartbeatAfterAnnouncingLoadedStillNotifiesTheHost() {
        val app = app()
        SystemHookSettings.markLoaded(app, 3)
        assertTrue("仅 LOADED 还没有新鲜心跳，第一次心跳属于就绪变化", SystemHookSettings.markHeartbeat(app, 3))
        now += 10 * 60_000L
        assertTrue("失联后重新有新鲜心跳，需要重新协调来源", SystemHookSettings.markHeartbeat(app, 3))
    }

    @Test
    fun aChangedHookCountOrFamilyStillNotifiesTheHost() {
        val app = app()
        assertTrue(SystemHookSettings.markHeartbeat(app, 3, SystemHookFamily.FOREGROUND.mask))
        now += 20_000L
        assertTrue(SystemHookSettings.markHeartbeat(app, 4, SystemHookFamily.FOREGROUND.mask))
        now += 20_000L
        assertTrue(SystemHookSettings.markHeartbeat(app, 4, SystemHookFamily.PROCESS.mask))
    }

    @Test
    fun aReadinessChangeDoesNotStartAForegroundServiceWithoutAnActiveHost() {
        val app = app()
        val receiver = SystemHookReceiver()
        for (count in listOf(3, 3, 4)) {
            receiver.onReceive(app, Intent(SystemHookProtocol.ACTION_HEARTBEAT)
                .putExtra(SystemHookProtocol.EXTRA_HOOKS, count))
            assertNull("没有活动宿主时首次、稳定或变化心跳均不可启动前台服务", shadowOf(app).nextStartedService)
            now += 20_000L
        }
        assertTrue("常规用户路径仍可启动服务", TriggerService.start(app))
        assertEquals(TriggerService.ACTION_START, shadowOf(app).nextStartedService.action)
    }
}
