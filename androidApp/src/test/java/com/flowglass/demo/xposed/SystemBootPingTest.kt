package com.flowglass.demo.xposed

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemBootPingTest {

    @Test
    fun theIntentTargetsTheTriggerService() {
        val intent = SystemBootPing.intent()
        val component = intent.component
        assertNotNull(component)
        assertEquals("com.flowglass.demo", component?.packageName)
        assertEquals("com.flowglass.demo.system.trigger.TriggerService", component?.className)
        assertEquals("com.flowglass.demo.trigger.BOOT", intent.action)
    }

    @Test
    fun startingThePingStartsThatService() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(SystemBootPing.start(app))

        val started: Intent? = shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(SystemBootPing.TRIGGER_SERVICE, started?.component?.className)
        assertEquals(SystemBootPing.ACTION_BOOT, started?.action)
    }
}
