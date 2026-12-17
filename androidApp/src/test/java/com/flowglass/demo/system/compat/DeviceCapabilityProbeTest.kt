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
    fun manifestDeclaresTtsServiceQueryForAndroid11PackageVisibility() {
        var dir = java.io.File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !java.io.File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        val manifest = java.io.File(dir, "androidApp/src/main/AndroidManifest.xml").readText()
        assertTrue(
            "AndroidManifest 必须声明 TTS_SERVICE 查询，否则 Android 11+ 会把 TTS 误判为缺失",
            manifest.contains("android.intent.action.TTS_SERVICE"),
        )
        assertTrue(
            "硬件检测应保留默认 TTS 引擎兜底",
            java.io.File(
                dir,
                "androidApp/src/main/java/com/flowglass/demo/system/compat/DeviceCapabilityProbe.kt",
            ).readText().contains("TTS_DEFAULT_SYNTH"),
        )
    }

    @Test
    fun normalUserRequestedExitIsNotReportedAsAbnormalKill() {
        assertEquals(false, DeviceCapabilityProbe.isAbnormalExitReason(10))
        assertEquals(false, DeviceCapabilityProbe.isAbnormalExitReason(11))
        assertEquals(false, DeviceCapabilityProbe.isAbnormalExitReason(16))
        assertEquals(false, DeviceCapabilityProbe.isAbnormalExitReason(13))
        assertEquals(true, DeviceCapabilityProbe.isAbnormalExitReason(3))
        assertEquals(true, DeviceCapabilityProbe.isAbnormalExitReason(6))
        assertEquals("用户主动移除", DeviceCapabilityProbe.exitReasonLabel(10))
        assertEquals("低内存回收", DeviceCapabilityProbe.exitReasonLabel(3))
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
