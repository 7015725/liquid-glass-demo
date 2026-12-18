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

    @Test
    fun compatCatalogTargetsRealComponentsAlignsHookFamiliesAndKeepsProbeReadOnly() {
        val registry = com.flowglass.engine.BuiltInComponents.registry()
        val missing = ComponentCompatCatalog.all().map { it.typeId }.filter { registry.find(it) == null }
        assertTrue("兼容规则存在不在内置组件注册表中的 typeId：$missing", missing.isEmpty())

        var checked = 0
        registry.all().forEach { meta ->
            val expected = com.flowglass.demo.system.trigger.SystemHookSubscriptions.familyOf(meta.typeId)
                ?: com.flowglass.demo.system.trigger.SystemHookSubscriptions.conditionFamilyOf(meta.typeId)
            assertEquals("${meta.typeId} 的 Hook 族映射与 SystemHookSubscriptions 不一致", expected, ComponentCompatCatalog.hookFamilyOf(meta.typeId))
            if (expected != null) checked++
        }
        assertTrue("应校验到真实的 Hook 族组件，而不是空集", checked > 0)

        val script = DeviceCapabilityProbe.readOnlyRootProbeScript("com.flowglass.demo")
        listOf("put ", "set ", "pm disable", "am force-stop", "rm ", ">", "chmod", "kill ",
            "settings put", "appops set", "svc ", "reboot", "install ").forEach { keyword ->
            assertFalse("Root 只读探针包含写操作关键字「$keyword」：\n$script", script.contains(keyword, ignoreCase = true))
        }
        assertTrue(script.contains("cmd -l"))
        assertTrue(script.contains("/dev/input/event*"))
        assertTrue(script.contains("appops get com.flowglass.demo ACCESS_RESTRICTED_SETTINGS"))

        val source = mapOf("systemui.shade.manager" to 0, "systemui.qs.click" to 3, "bootstrap.systemMain" to 2)
        val encoded = com.flowglass.demo.xposed.SystemHookProtocol.encodeCandidateCounts(source)
        assertEquals(source, com.flowglass.demo.xposed.SystemHookProtocol.decodeCandidateCounts(encoded))
        assertTrue(encoded.startsWith("bootstrap.systemMain=2;"))
    }
}
