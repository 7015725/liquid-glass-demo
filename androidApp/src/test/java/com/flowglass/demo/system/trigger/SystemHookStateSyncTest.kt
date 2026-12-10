package com.flowglass.demo.system.trigger

import android.content.Context
import android.content.Intent
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemHookStateSyncTest {
    private val FIXED_NOW_MS = 1_700_000_000_000L

    @Before
    fun freezeLimiterClock() {
        // 1000 loop iterations can exceed the 2s throttle window on a loaded CI JVM, which made
        // these "cannot flood" tests flaky. The seam exists for exactly this.
        SystemHookSettings.clock = { FIXED_NOW_MS }
    }

    @After
    fun restoreLimiterClock() {
        SystemHookSettings.clock = System::currentTimeMillis
    }

    @Before
    fun resetBroadcastThrottle() {
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("system_hook", Context.MODE_PRIVATE)
            .edit().clear().commit()
        SystemHookSettings.resetBroadcastThrottle()
    }

    @Test
    fun appStartedBeforeHookEventuallySynchronizesEnabledState() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()

        // App process is already alive and has persisted the user's switch, but the hook has not
        // registered its receiver yet. This is the reboot race: FlowApp's broadcast was lost.
        SystemHookSettings.setEnabled(app, true)
        assertEquals(SystemHookSettings.Status.NOT_LOADED, SystemHookSettings.status(app))

        // The hook registers later and announces itself. The app must keep enabled=true and
        // immediately reply with that value plus the acknowledgement flag.
        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_LOADED)
                .putExtra(SystemHookProtocol.EXTRA_HOOKS, 3),
        )

        assertTrue(SystemHookSettings.isLoaded(app))
        assertTrue(SystemHookSettings.isEnabled(app))
        assertEquals(SystemHookSettings.Status.LOADED_WAITING, SystemHookSettings.status(app))

        val reply = Shadows.shadowOf(app).broadcastIntents.last { it.action == SystemHookProtocol.ACTION_STATE }
        assertTrue(reply.getBooleanExtra(SystemHookProtocol.EXTRA_ENABLED, false))
        assertTrue(reply.getBooleanExtra(SystemHookProtocol.EXTRA_APP_KNOWS_LOADED, false))

        SystemHookSettings.markHeartbeat(app, 3)
        assertEquals(SystemHookSettings.Status.READY, SystemHookSettings.status(app))
    }

    @Test
    fun configBroadcastCarriesOnlyKnownFamiliesAndValidatedIdentities() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()
        SystemHookSettings.broadcastConfig(
            app,
            SystemHookFamily.FOREGROUND.mask or SystemHookFamily.PROCESS.mask or (1 shl 20),
            listOf("com.example.app@10", "not a package", "com.other"),
        )

        val config = Shadows.shadowOf(app).broadcastIntents.last { it.action == SystemHookProtocol.ACTION_CONFIG }
        assertEquals(
            SystemHookFamily.FOREGROUND.mask or SystemHookFamily.PROCESS.mask,
            config.getIntExtra(SystemHookProtocol.EXTRA_FAMILIES, -1),
        )
        val watched = config.getStringExtra(SystemHookProtocol.EXTRA_WATCHED).orEmpty().split(',').toSet()
        assertEquals(setOf("com.example.app@10", "com.other"), watched)
    }

    @Test
    fun configCarriesWatchAllProcessFlag() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()

        SystemHookSettings.broadcastConfig(
            app,
            SystemHookFamily.PROCESS.mask,
            emptyList(),
            watchAllProcess = true,
        )

        val config = Shadows.shadowOf(app).broadcastIntents
            .last { it.action == SystemHookProtocol.ACTION_CONFIG }
        assertTrue(config.getBooleanExtra(SystemHookProtocol.EXTRA_WATCH_ALL_PROCESS, false))
    }

    @Test
    fun unrelatedConfigPreservesWatchAllProcess() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()

        SystemHookSettings.broadcastConfig(
            app,
            SystemHookFamily.PROCESS.mask,
            emptyList(),
            watchAllProcess = true,
        )
        SystemHookSettings.resetBroadcastThrottle()
        // Settings pages and auxiliary-family callers omit the new parameter; they must not
        // silently disable an existing any-process subscription.
        SystemHookSettings.broadcastConfig(
            app,
            SystemHookFamily.PROCESS.mask,
            emptyList(),
        )

        val config = Shadows.shadowOf(app).broadcastIntents
            .last { it.action == SystemHookProtocol.ACTION_CONFIG }
        assertTrue(config.getBooleanExtra(SystemHookProtocol.EXTRA_WATCH_ALL_PROCESS, false))
    }

    @Test
    fun loadedHookWithSwitchOffRepliesDisabled() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()

        SystemHookSettings.setEnabled(app, false)
        SystemHookReceiver().onReceive(
            app,
            Intent(SystemHookProtocol.ACTION_LOADED)
                .putExtra(SystemHookProtocol.EXTRA_HOOKS, 3),
        )

        assertTrue(SystemHookSettings.isLoaded(app))
        assertFalse(SystemHookSettings.isEnabled(app))
        assertEquals(SystemHookSettings.Status.LOADED_DISABLED, SystemHookSettings.status(app))

        val reply = Shadows.shadowOf(app).broadcastIntents.last { it.action == SystemHookProtocol.ACTION_STATE }
        assertFalse(reply.getBooleanExtra(SystemHookProtocol.EXTRA_ENABLED, true))
        assertTrue(reply.getBooleanExtra(SystemHookProtocol.EXTRA_APP_KNOWS_LOADED, false))
    }

    @Test
    fun repeatedLoadedAnnouncementsCannotFloodStateReplies() {
        val app = RuntimeEnvironment.getApplication()
        SystemHookSettings.setEnabled(app, true)
        val shadow = Shadows.shadowOf(app)
        val before = shadow.broadcastIntents.count { it.action == SystemHookProtocol.ACTION_STATE }

        repeat(1_000) {
            SystemHookReceiver().onReceive(
                app,
                Intent(SystemHookProtocol.ACTION_LOADED)
                    .putExtra(SystemHookProtocol.EXTRA_HOOKS, 3),
            )
        }

        val replies = shadow.broadcastIntents.count { it.action == SystemHookProtocol.ACTION_STATE } - before
        assertTrue("state replies must be bounded, was $replies", replies <= 1)
    }

    @Test
    fun repeatedIdenticalConfigCannotFloodTheHook() {
        val app = RuntimeEnvironment.getApplication()
        val shadow = Shadows.shadowOf(app)
        val before = shadow.broadcastIntents.count { it.action == SystemHookProtocol.ACTION_CONFIG }

        repeat(1_000) {
            SystemHookSettings.broadcastConfig(app, SystemHookFamily.FOREGROUND.mask, listOf("com.example.app"))
        }

        val configs = shadow.broadcastIntents.count { it.action == SystemHookProtocol.ACTION_CONFIG } - before
        assertTrue("config broadcasts must be bounded, was $configs", configs <= 1)
    }

    @Test
    fun duplicateHeartbeatDoesNotRestartTheServiceInATightLoop() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(SystemHookSettings.markHeartbeat(app, 3))
        assertFalse(SystemHookSettings.markHeartbeat(app, 3))
    }
}
