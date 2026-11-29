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
    fun theIntentTargetsTheBootReceiver() {
        val intent = SystemBootPing.intent()
        val component = intent.component
        assertNotNull(component)
        assertEquals("com.flowglass.demo", component?.packageName)
        assertEquals("com.flowglass.demo.system.trigger.SystemBootReceiver", component?.className)
        assertEquals("com.flowglass.demo.SYSTEM_BOOT", intent.action)
    }

    @Test
    fun thePingIsAnExplicitBroadcastToThatReceiver() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(SystemBootPing.start(app))

        val sent: Intent? = shadowOf(app).nextStartedService
        assertEquals(null, sent)

        val broadcasts = shadowOf(app).broadcastIntents
        val ping = broadcasts.lastOrNull { it.action == SystemBootPing.ACTION_BOOT }
        assertNotNull(ping)
        assertEquals(SystemBootPing.RECEIVER, ping?.component?.className)
    }
}
