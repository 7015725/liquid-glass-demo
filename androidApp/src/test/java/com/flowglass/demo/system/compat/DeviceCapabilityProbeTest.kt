package com.flowglass.demo.system.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCapabilityProbeTest {
    @Test
    fun parsesReadOnlyRootProbeSections() {
        val output = """
            FLOWGLASS_CMD_LIST
            activity
            connectivity
            sensor_privacy
            FLOWGLASS_BINARIES
            /system/bin/getevent
            FLOWGLASS_INPUT_NODES
            /dev/input/event2
            /dev/input/event3
            FLOWGLASS_RESTRICTED_SETTINGS
            ACCESS_RESTRICTED_SETTINGS: ignore
            FLOWGLASS_RESUMED_ACTIVITY
            mResumedActivity: ActivityRecord{com.android.launcher}
        """.trimIndent()
        val snapshot = DeviceCapabilityProbe.parseRootProbeOutput(output)
        assertTrue("connectivity" in snapshot.cmdServices)
        assertTrue("sensor_privacy" in snapshot.cmdServices)
        assertEquals(setOf("getevent"), snapshot.binaries)
        assertTrue(snapshot.touchInputNodes)
        assertEquals(false, snapshot.restrictedSettingsAllowed)
        assertTrue(snapshot.resumedActivity.contains("com.android.launcher"))
        assertFalse(snapshot.executed) // parser never claims the command ran
    }

    @Test
    fun emptyOrDeniedOutputKeepsUnknownsSafe() {
        val snapshot = DeviceCapabilityProbe.parseRootProbeOutput("")
        assertTrue(snapshot.cmdServices.isEmpty())
        assertTrue(snapshot.binaries.isEmpty())
        assertFalse(snapshot.touchInputNodes)
        assertEquals(null, snapshot.restrictedSettingsAllowed)
    }
}
