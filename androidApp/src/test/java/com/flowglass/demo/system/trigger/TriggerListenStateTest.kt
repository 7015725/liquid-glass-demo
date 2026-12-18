package com.flowglass.demo.system.trigger

import android.app.Application
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TriggerListenStateTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val cmd = Cmd(
        id = 88_101,
        auto = true,
        ic = Ic.Bolt,
        title = "亮屏测试",
        desc = "",
        enabled = true,
        triggers = listOf(CommandItem(88_102, "亮屏", "", Ic.Bolt, "trigger.screen_on")),
        actions = listOf(CommandItem(88_103, "延时", "100 毫秒", Ic.Bolt, "action.delay")),
    )

    @Before
    fun reset() = TriggerStatus.reset()

    @After
    fun cleanup() = TriggerStatus.reset()

    @Test
    fun onlyTheEngineSwitchOffIsReportedAsPaused() {
        TriggerStatus.serviceActive = true
        TriggerStatus.listeningRuleIds = setOf(cmd.id)
        assertEquals(RuleListenState.PAUSED, cmd.listenState(false, app))
    }

    @Test
    fun anEnabledEngineWithoutItsServiceReportsTheMissingService() {
        assertEquals("监听服务未启动", cmd.listenState(true, app).label)
    }

    @Test
    fun anInFlightServiceStartDoesNotReportTheServiceAsMissing() {
        TriggerStatus.markServiceStarting()
        assertEquals(RuleListenState.STARTING, cmd.listenState(true, app))
    }

    @Test
    fun anActiveServiceWithoutTheRuleDoesNotReportTheEngineAsPaused() {
        TriggerStatus.serviceActive = true
        assertEquals("尚未监听", cmd.listenState(true, app).label)
    }

    @Test
    fun anAppOwnedRegisteredRuleStillReportsListening() {
        TriggerStatus.serviceActive = true
        TriggerStatus.listeningRuleIds = setOf(cmd.id)
        assertEquals(RuleListenState.LISTENING, cmd.listenState(true, app))
    }

    @Test
    fun locationWatcherResumesWhenProvidersTurnOn() {
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        val location = app.getSystemService(android.location.LocationManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(location)
        shadow.setProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER, false)
        shadow.setProviderEnabled(android.location.LocationManager.GPS_PROVIDER, false)
        val watcher = LocationWatcher(app) { _, _, _ -> }
        watcher.start()
        org.junit.Assert.assertFalse("没有 provider 时不应假装在监听", watcher.listening)

        shadow.setProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER, true)
        app.sendBroadcast(android.content.Intent(android.location.LocationManager.PROVIDERS_CHANGED_ACTION))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        org.junit.Assert.assertTrue("打开定位后必须恢复监听", watcher.listening)
        watcher.stop()
    }

    @Test
    fun mobileDataStateFallsBackToSettingsAndReadsGlobalKey() {
        assertEquals(
            true,
            resolveMobileDataState(
                readTelephony = { throw SecurityException("READ_PHONE_STATE denied") },
                readSettings = { true },
            ),
        )
        assertEquals(false, resolveMobileDataState(readTelephony = { false }, readSettings = { true }))
        org.junit.Assert.assertNull(resolveMobileDataState(readTelephony = { null }, readSettings = { null }))

        android.provider.Settings.Global.putInt(app.contentResolver, "mobile_data", 1)
        assertEquals(true, mobileDataFromSettings(app))
        android.provider.Settings.Global.putInt(app.contentResolver, "mobile_data", 0)
        assertEquals(false, mobileDataFromSettings(app))
        android.provider.Settings.Global.putString(app.contentResolver, "mobile_data", null)
        org.junit.Assert.assertNull(mobileDataFromSettings(app))
    }

    @Test
    fun qsTileLayerSelectionFollowsSystemUiSwitch() {
        val meta = requireNotNull(com.flowglass.engine.BuiltInComponents.registry().find(com.flowglass.engine.trigger.TriggerTypes.QS_TILE))
        org.junit.Assert.assertTrue(TriggerLayers.hasImplementation(com.flowglass.engine.trigger.TriggerTypes.QS_TILE, com.flowglass.engine.ExecutionLayer.NORMAL))
        org.junit.Assert.assertTrue(TriggerLayers.hasImplementation(com.flowglass.engine.trigger.TriggerTypes.QS_TILE, com.flowglass.engine.ExecutionLayer.XPOSED))

        fun systemUi(loaded: Boolean, enabled: Boolean) {
            app.getSharedPreferences(com.flowglass.demo.xposed.systemui.SystemUiProtocol.PREFS, android.content.Context.MODE_PRIVATE)
                .edit()
                .putBoolean(com.flowglass.demo.xposed.systemui.SystemUiProtocol.KEY_LOADED, loaded)
                .putBoolean(com.flowglass.demo.xposed.systemui.SystemUiProtocol.KEY_ENABLED, enabled)
                .commit()
        }
        systemUi(loaded = true, enabled = false)
        assertEquals(com.flowglass.engine.ExecutionLayer.NORMAL, TriggerLayers.selectedLayer(meta, app))
        org.junit.Assert.assertTrue(TriggerLayers.requiredPermissions(meta, app).contains("a11y"))

        systemUi(loaded = true, enabled = true)
        assertEquals(com.flowglass.engine.ExecutionLayer.XPOSED, TriggerLayers.selectedLayer(meta, app))
        org.junit.Assert.assertFalse(TriggerLayers.requiredPermissions(meta, app).contains("a11y"))
    }

    private fun resetBoot(count: Int) {
        TriggerService.resetProcessBootClaimForTest()
        org.junit.Assert.assertTrue(android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, count))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
    }

    @Test
    fun bootDedupeClaimsOncePerBootCount() {
        resetBoot(7)
        org.junit.Assert.assertTrue(TriggerService.claimBootEvent(app))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(60_000))
        org.junit.Assert.assertFalse(TriggerService.claimBootEvent(app))

        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(10_000))
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 8)
        org.junit.Assert.assertTrue(TriggerService.claimBootEvent(app))
    }

    @Test
    fun bootDedupeSurvivesProcessRecreation() {
        resetBoot(17)
        org.junit.Assert.assertTrue(TriggerService.claimBootEvent(app))
        TriggerService.resetProcessBootClaimForTest()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(90_000))
        org.junit.Assert.assertFalse(TriggerService.claimBootEvent(app))
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 18)
        org.junit.Assert.assertTrue(TriggerService.claimBootEvent(app))
    }

    @Test
    fun bootDedupeHandlesUnavailableBootCount() {
        resetBoot(-1)
        org.junit.Assert.assertTrue(TriggerService.claimBootEvent(app))
        org.junit.Assert.assertFalse(TriggerService.claimBootEvent(app))
    }
}
