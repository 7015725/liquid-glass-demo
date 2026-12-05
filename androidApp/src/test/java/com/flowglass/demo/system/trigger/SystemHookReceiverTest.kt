package com.flowglass.demo.system.trigger

import android.content.Context
import android.content.Intent
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemHookReceiverTest {
    private fun app() = RuntimeEnvironment.getApplication().also {
        it.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()
        SystemEventCache.clear()
    }

    @Test
    fun genericForegroundEventStartsTheLegacyForegroundAction() {
        val app = app()
        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_EVENT)
                .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_FOREGROUND)
                .putExtra(SystemHookProtocol.EXTRA_PACKAGE, "com.example.app")
                .putExtra(SystemHookProtocol.EXTRA_USER, 10),
        )

        val started = Shadows.shadowOf(app).nextStartedService
        assertNotNull("foreground event did not start TriggerService", started)
        assertEquals(TriggerService.ACTION_SYSTEM_FOREGROUND, started.action)
        assertEquals("com.example.app", started.getStringExtra(SystemHookProtocol.EXTRA_PACKAGE))
        assertEquals(10, started.getIntExtra(SystemHookProtocol.EXTRA_USER, -1))
    }

    @Test
    fun processEventUpdatesTheCacheAndStartsTheSystemEventAction() {
        val app = app()
        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_EVENT)
                .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_PROCESS_STARTED)
                .putExtra(SystemHookProtocol.EXTRA_PACKAGE, "com.example.app")
                .putExtra(SystemHookProtocol.EXTRA_USER, 10),
        )

        assertTrue(SystemEventCache.isProcessRunning("com.example.app", 10) == true)
        val started = Shadows.shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(TriggerService.ACTION_SYSTEM_EVENT, started.action)
        assertEquals(SystemHookProtocol.EVENT_PROCESS_STARTED, started.getStringExtra(SystemHookProtocol.EXTRA_EVENT))
    }

    @Test
    fun keyguardEventStartsTheSystemEventActionWithoutAPackage() {
        val app = app()
        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_EVENT)
                .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_KEYGUARD_LOCKED),
        )

        val started = Shadows.shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(TriggerService.ACTION_SYSTEM_EVENT, started.action)
        assertEquals(SystemHookProtocol.EVENT_KEYGUARD_LOCKED, started.getStringExtra(SystemHookProtocol.EXTRA_EVENT))
        assertTrue(!started.hasExtra(SystemHookProtocol.EXTRA_PACKAGE))
    }

    @Test
    fun clipboardEventWithEmptyTextIsDropped() {
        val app = app()
        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_EVENT)
                .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_CLIPBOARD_CHANGED)
                .putExtra(SystemHookProtocol.EXTRA_CLIP_TEXT, "")
                .putExtra(SystemHookProtocol.EXTRA_TIME, 1L),
        )
        assertEquals(null, Shadows.shadowOf(app).nextStartedService)
    }

    @Test
    fun keyEventStartsTheSystemEventActionWithTheKeyExtras() {
        val app = app()
        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_EVENT)
                .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_KEY_GESTURE)
                .putExtra(SystemHookProtocol.EXTRA_KEY_CODE, 24)
                .putExtra(SystemHookProtocol.EXTRA_KEY_GESTURE, "long")
                .putExtra(SystemHookProtocol.EXTRA_KEY_PRESS, 1),
        )

        val started = Shadows.shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(TriggerService.ACTION_SYSTEM_EVENT, started.action)
        assertEquals(SystemHookProtocol.EVENT_KEY_GESTURE,
            started.getStringExtra(SystemHookProtocol.EXTRA_EVENT))
        assertEquals(24, started.getIntExtra(SystemHookProtocol.EXTRA_KEY_CODE, -1))
        assertEquals("long", started.getStringExtra(SystemHookProtocol.EXTRA_KEY_GESTURE))
    }

    @Test
    fun aKeyEventKeepsTheHookOccurrenceTimeInsteadOfTheReceiptTime() {
        val app = app()
        // 系统钩子在按键真正发生时打的时间戳；接收器不得用收件时刻覆盖它。
        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_EVENT)
                .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_KEY_DOWN)
                .putExtra(SystemHookProtocol.EXTRA_KEY_CODE, 24)
                .putExtra(SystemHookProtocol.EXTRA_TIME, 1_234_567L),
        )

        val started = Shadows.shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(
            "按键事件的发生时刻必须原样传给服务",
            1_234_567L,
            started.getLongExtra(SystemHookProtocol.EXTRA_TIME, 0L),
        )
    }

    @Test
    fun aQueuedKeyEventKeepsTheHookOccurrenceTime() {
        val app = app()
        PendingSystemEvents.clear(app)
        val at = System.currentTimeMillis() - 1_000
        SystemHookReceiver().startOrQueue(
            app,
            TriggerService.ACTION_SYSTEM_EVENT,
            at,
            start = { false },
        ) {
            putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_KEY_DOWN)
            putExtra(SystemHookProtocol.EXTRA_KEY_CODE, 24)
            putExtra(SystemHookProtocol.EXTRA_TIME, at)
        }

        val queued = PendingSystemEvents.drainEvents(app).events.single()
        assertEquals(at, queued.occurredAtEpochMs)
        assertEquals("queued occurrence time must drive replay", at,
            queued.intent.getLongExtra(SystemHookProtocol.EXTRA_TIME, 0L))
    }

    @Test
    fun malformedKeyEventsAreDropped() {
        val app = app()
        val receiver = SystemHookReceiver()
        receiver.onReceive(app, Intent(SystemHookProtocol.ACTION_EVENT)
            .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_KEY_DOWN)
            .putExtra(SystemHookProtocol.EXTRA_KEY_CODE, 0))
        receiver.onReceive(app, Intent(SystemHookProtocol.ACTION_EVENT)
            .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_KEY_COMBINE)
            .putExtra(SystemHookProtocol.EXTRA_KEY_CODE, 24)
            .putExtra(SystemHookProtocol.EXTRA_KEY_CODE2, 5000))
        receiver.onReceive(app, Intent(SystemHookProtocol.ACTION_EVENT)
            .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_KEY_GESTURE)
            .putExtra(SystemHookProtocol.EXTRA_KEY_CODE, 24)
            .putExtra(SystemHookProtocol.EXTRA_KEY_GESTURE, "swipe"))

        assertNull(Shadows.shadowOf(app).nextStartedService)
    }

    @Test
    fun eventWithNoSubscribedRuleFamilyDoesNotStartTheService() {
        val app = app()
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit()
            .putInt("subscribed_families", 0).commit()

        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_EVENT)
                .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_PROCESS_STARTED)
                .putExtra(SystemHookProtocol.EXTRA_PACKAGE, "com.example.app")
                .putExtra(SystemHookProtocol.EXTRA_USER, 10),
        )

        assertNull("没有启用规则消费的事件不应启动前台服务", Shadows.shadowOf(app).nextStartedService)
        assertTrue(
            "事件缓存仍需记录进程状态，供之后的「正在运行」条件使用",
            SystemEventCache.isProcessRunning("com.example.app", 10) == true,
        )
    }

    @Test
    fun eventForASubscribedFamilyStillStartsTheService() {
        val app = app()
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit()
            .putInt("subscribed_families", SystemHookFamily.PROCESS.mask).commit()

        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_EVENT)
                .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_PROCESS_STARTED)
                .putExtra(SystemHookProtocol.EXTRA_PACKAGE, "com.example.app")
                .putExtra(SystemHookProtocol.EXTRA_USER, 10),
        )

        assertNotNull(Shadows.shadowOf(app).nextStartedService)
    }

    @Test
    fun malformedEventIsDroppedBeforeStartingTheService() {
        val app = app()
        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_EVENT)
                .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_PROCESS_STARTED)
                .putExtra(SystemHookProtocol.EXTRA_PACKAGE, "not a package")
                .putExtra(SystemHookProtocol.EXTRA_USER, 10),
        )

        assertEquals(null, Shadows.shadowOf(app).nextStartedService)
        assertEquals(null, SystemEventCache.isProcessRunning("not a package", 10))
    }
}
