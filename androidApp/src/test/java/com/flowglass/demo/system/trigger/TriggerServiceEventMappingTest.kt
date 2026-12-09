package com.flowglass.demo.system.trigger

import android.content.Intent
import com.flowglass.demo.xposed.SystemHookProtocol
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Pins the wire -> engine boundary. The hook protocol speaks `keyguard_locked` /
 * `keyguard_unlocked`, but `trigger.keyguard` matches the canonical `locked` / `unlocked`
 * values. A missing normalization here makes the trigger silently dead while every engine
 * unit test still passes, so this test asserts on the boundary itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TriggerServiceEventMappingTest {
    private fun systemEvent(event: String, payload: String? = null, systemUi: Boolean = false) =
        Intent(RuntimeEnvironment.getApplication(), TriggerService::class.java)
            .setAction(TriggerService.ACTION_SYSTEM_EVENT)
            .putExtra(SystemHookProtocol.EXTRA_EVENT, event)
            .putExtra(SystemHookProtocol.EXTRA_TIME, 1_000L)
            .apply {
                payload?.let { putExtra(SystemHookProtocol.EXTRA_PAYLOAD, it) }
                if (systemUi) {
                    putExtra(
                        SystemHookProtocol.EXTRA_EVENT_SOURCE,
                        SystemHookProtocol.EVENT_SOURCE_SYSTEM_UI,
                    )
                }
            }

    @Test
    fun keyguardEventsArriveAsTheCanonicalStates() {
        val locked = systemEvent(SystemHookProtocol.EVENT_KEYGUARD_LOCKED).toTriggerEvent()
        assertNotNull(locked)
        assertEquals(TriggerKinds.KEYGUARD, locked!!.kind)
        assertEquals("locked", locked.data["event"])

        val unlocked = systemEvent(
            SystemHookProtocol.EVENT_KEYGUARD_UNLOCKED,
            systemUi = true,
        ).toTriggerEvent()
        assertNotNull(unlocked)
        assertEquals("unlocked", unlocked!!.data["event"])
        assertEquals(TriggerSource.SYSTEM_UI, unlocked.source)
    }

    @Test
    fun shadePayloadIsRestrictedToTheTwoEdges() {
        val expanded = systemEvent(SystemHookProtocol.EVENT_UI_SHADE, "expanded", systemUi = true)
            .toTriggerEvent()
        assertEquals("expanded", expanded!!.data["shade.state"])
        assertEquals(TriggerSource.SYSTEM_UI, expanded.source)

        val collapsed = systemEvent(SystemHookProtocol.EVENT_UI_SHADE, "collapsed", systemUi = true)
            .toTriggerEvent()
        assertEquals("collapsed", collapsed!!.data["shade.state"])

        // Partial expansion must never reach the engine as a third state.
        assertNull(systemEvent(SystemHookProtocol.EVENT_UI_SHADE, "peeking", systemUi = true)
            .toTriggerEvent())
    }

    @Test
    fun qsTileCarriesLabelUnderTheSystemUiScope() {
        val event = systemEvent(SystemHookProtocol.EVENT_UI_QS_TILE, "WLAN", systemUi = true)
            .toTriggerEvent()
        assertNotNull(event)
        assertEquals(TriggerKinds.QS_TILE, event!!.kind)
        assertEquals("systemui", event.data["click.scope"])
        assertEquals("WLAN", event.data["click.text"])
    }
}
