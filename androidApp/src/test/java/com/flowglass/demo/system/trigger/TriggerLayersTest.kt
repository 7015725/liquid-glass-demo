package com.flowglass.demo.system.trigger

import android.content.Context
import com.flowglass.demo.xposed.systemui.SystemUiProtocol
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.ExecutionLayer
import com.flowglass.engine.trigger.TriggerTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * `trigger.qs_tile` has two providers: the accessibility click watcher (NORMAL) and the read-only
 * SystemUI hook (XPOSED). The hook lives in the SystemUI process, so `hookReady` (the system_server
 * heartbeat) says nothing about it. Without the special case in [TriggerLayers.selectedLayer], an
 * alive system hook with the SystemUI switch off selected XPOSED, dropped the accessibility demand
 * and claimed the rule was ready while neither provider could emit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TriggerLayersTest {
    private fun app(): Context = RuntimeEnvironment.getApplication()

    private fun qsTile(): ComponentMeta =
        requireNotNull(BuiltInComponents.registry().find(TriggerTypes.QS_TILE))

    private fun systemUi(loaded: Boolean, enabled: Boolean) {
        app().getSharedPreferences(SystemUiProtocol.PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(SystemUiProtocol.KEY_LOADED, loaded)
            .putBoolean(SystemUiProtocol.KEY_ENABLED, enabled)
            .commit()
    }

    @Test
    fun qsTileDeclaresBothProviders() {
        // Static capability declaration, not readiness: both layers can serve the trigger.
        assertTrue(TriggerLayers.hasImplementation(TriggerTypes.QS_TILE, ExecutionLayer.NORMAL))
        assertTrue(TriggerLayers.hasImplementation(TriggerTypes.QS_TILE, ExecutionLayer.XPOSED))
    }

    @Test
    fun disabledSystemUiSwitchKeepsTheAccessibilityDemand() {
        systemUi(loaded = true, enabled = false)
        val meta = qsTile()
        assertEquals(ExecutionLayer.NORMAL, TriggerLayers.selectedLayer(meta, app()))
        assertTrue(TriggerLayers.requiredPermissions(meta, app()).contains("a11y"))
    }

    @Test
    fun readySystemUiHookDropsTheAccessibilityDemand() {
        systemUi(loaded = true, enabled = true)
        val meta = qsTile()
        assertEquals(ExecutionLayer.XPOSED, TriggerLayers.selectedLayer(meta, app()))
        assertFalse(TriggerLayers.requiredPermissions(meta, app()).contains("a11y"))
    }
}
