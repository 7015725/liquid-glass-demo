package com.flowglass.demo.system.compat

import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ExecutionLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM evaluation matrix covering five representative new-device profiles. */
class DeviceCompatEvaluatorTest {
    private val registry = BuiltInComponents.registry()

    private fun assess(
        typeId: String,
        env: PassiveDeviceEnv,
        deepProbe: DeepProbeResult? = env.deepProbe,
        evidence: Map<String, CompatFailureEvidence> = env.evidence,
    ): ComponentCompatAssessment {
        val meta = registry.find(typeId)
        assertNotNull("$typeId 应存在于内置组件表", meta)
        return DeviceCompatEvaluator.evaluateComponent(meta!!, env, deepProbe, evidence)
    }

    @Test
    fun freshAndroid10WifiTabletMarksMissingHardwareAndApiUnsupportedAndNetworkDegraded() {
        val tablet = PassiveDeviceEnv(
            sdkInt = 29,
            hardware = HardwareProfile(
                nfc = false,
                flashlight = false,
                telephony = false,
                vibrator = false,
                // A Wi-Fi tablet still has Bluetooth, microphone, location, TTS and maybe no biometric.
                bluetooth = true,
                microphone = true,
                location = true,
                biometric = false,
                tts = true,
            ),
            permissionsGranted = emptySet(),
            normalReady = true,
            rootReady = false,
            rootSuFound = false,
            lsposedActive = false,
            systemHookLoaded = false,
            systemUiLoaded = false,
            bridgeType = BRIDGE_CLASSIC,
            romFamily = "AOSP / Pixel",
        )

        val hardwareCases = listOf(
            "action.nfc_switch" to "NFC",
            "action.flashlight" to "闪光灯",
            "action.vibrate" to "振动器",
            "trigger.call_state" to "电话与短信",
            "action.send_sms" to "电话与短信",
            "condition.flashlight_state" to "闪光灯",
        )
        hardwareCases.forEach { (typeId, label) ->
            val result = assess(typeId, tablet)
            assertEquals("$typeId 应因缺少 $label 判 UNSUPPORTED", CompatStatus.UNSUPPORTED, result.status)
            assertEquals("$typeId 原因码", CompatReasonCode.HARDWARE_MISSING, result.reasonCode)
            assertTrue("$typeId 摘要应说明缺失硬件：${result.summary}", result.summary.contains(label))
        }

        // Back navigation prediction hook exists only on API 33+; no layer can satisfy API 29.
        val back = assess("trigger.back_nav_start", tablet)
        assertEquals(CompatStatus.UNSUPPORTED, back.status)
        assertEquals(CompatReasonCode.SDK_TOO_LOW, back.reasonCode)
        assertTrue("应提示 Android 版本下限：${back.summary}", back.summary.contains("Android 13"))

        // Normal-layer Wi-Fi / Bluetooth toggles are still available but jump to settings panels.
        listOf("action.wifi_switch", "action.bluetooth_switch").forEach { typeId ->
            val result = assess(typeId, tablet)
            assertEquals("$typeId 应降级可用", CompatStatus.DEGRADED, result.status)
            assertEquals(CompatReasonCode.LAYER_DEGRADED, result.reasonCode)
            assertEquals(ExecutionLayer.NORMAL, result.selectedLayer)
        }
    }

    @Test
    fun lsposedRomWithoutShadeOrTaskReportsOnlyThoseHookFamiliesUnsupported() {
        val serverFamilies = SystemHookFamily.systemServerMask and SystemHookFamily.TASK.mask.inv()
        val systemUiFamilies = SystemHookFamily.QS_TILE.mask or SystemHookFamily.KEYGUARD.mask
        val env = PassiveDeviceEnv(
            sdkInt = 36,
            permissionsGranted = emptySet(),
            lsposedActive = true,
            systemHookLoaded = true,
            systemHookFamilies = serverFamilies,
            systemUiLoaded = true,
            systemUiFamilies = systemUiFamilies,
            bridgeType = BRIDGE_API102,
            romFamily = "OPPO / 一加 / realme",
        )

        listOf("trigger.shade", "condition.notification_panel", "trigger.task_removed").forEach { typeId ->
            val result = assess(typeId, env)
            assertEquals("$typeId 应判 ROM 缺钩子", CompatStatus.UNSUPPORTED, result.status)
            assertEquals(CompatReasonCode.HOOK_FAMILY_UNAVAILABLE, result.reasonCode)
            assertTrue("应说明缺钩子：${result.detail}", result.detail.contains("hooks=0"))
            assertEquals("ROM 缺钩子", result.summary)
        }

        // Families that matched keep working and must stay READY.
        listOf("trigger.app_process", "trigger.keyguard", "trigger.activity", "trigger.media").forEach { typeId ->
            val result = assess(typeId, env)
            assertEquals("$typeId 的 Hook 族已命中，应保持 READY：${result.detail}", CompatStatus.READY, result.status)
            assertEquals(ExecutionLayer.XPOSED, result.selectedLayer)
        }
    }

    @Test
    fun classicXposedBridgeDegradesInterceptingKeyTriggers() {
        val env = PassiveDeviceEnv(
            sdkInt = 36,
            lsposedActive = true,
            systemHookLoaded = true,
            systemHookFamilies = SystemHookFamily.KEYS.mask,
            bridgeType = BRIDGE_CLASSIC,
            systemUiLoaded = false,
        )
        listOf("trigger.key_event", "trigger.key_advanced", "trigger.key_combine").forEach { typeId ->
            val result = assess(typeId, env)
            assertEquals("$typeId 在 Classic 桥上只能观察", CompatStatus.DEGRADED, result.status)
            assertEquals(CompatReasonCode.HOOK_BRIDGE_CLASSIC_NO_INTERCEPT, result.reasonCode)
            assertEquals("降级可用", result.summary)
            assertTrue(result.detail.contains("Classic"))
        }
    }

    @Test
    fun rootProbeMissingServicesRejectsSensorsOffAndFallsBackHotspotToNormal() {
        val probe = DeepProbeResult(
            completed = true,
            root = RootProbeSnapshot(
                executed = true,
                cmdServices = setOf("activity", "package"),
                binaries = setOf("cmd"),
                touchInputNodes = true,
                restrictedSettingsAllowed = false,
            ),
        )
        val env = PassiveDeviceEnv(
            sdkInt = 36,
            rootReady = true,
            rootSuFound = true,
            deepProbe = probe,
            permissionsGranted = emptySet(),
        )

        val sensors = assess("action.sensors_off", env)
        assertEquals(CompatStatus.UNSUPPORTED, sensors.status)
        assertEquals(CompatReasonCode.ROOT_CMD_UNSUPPORTED, sensors.reasonCode)
        assertTrue(sensors.summary.contains("sensor_privacy"))

        val hotspot = assess("action.hotspot_switch", env)
        assertEquals(CompatStatus.DEGRADED, hotspot.status)
        assertEquals(CompatReasonCode.LAYER_DEGRADED, hotspot.reasonCode)
        assertEquals(ExecutionLayer.NORMAL, hotspot.selectedLayer)
        assertTrue(hotspot.detail.contains("设置面板"))
    }

    @Test
    fun verifiedFailureEvidenceIsStickyUntilFingerprintOrVersionChanges() {
        val record = CompatFailureEvidence(
            typeId = "action.flashlight",
            fingerprint = "fingerprint-A",
            versionCode = 42L,
            reason = CompatReasonCode.ROOT_CMD_UNSUPPORTED,
            detail = "Unknown command: cmd flashlight",
            atEpochMs = 100L,
        )
        assertTrue(ComponentCompatEvidenceStore.isCurrent(record, "fingerprint-A", 42L))
        assertFalse("ROM OTA 后旧失败记录必须失效", ComponentCompatEvidenceStore.isCurrent(record, "fingerprint-B", 42L))
        assertFalse("App 升级后旧失败记录必须失效", ComponentCompatEvidenceStore.isCurrent(record, "fingerprint-A", 43L))
        assertTrue(
            ComponentCompatEvidenceStore.validRecords(listOf(record), "fingerprint-B", 42L).isEmpty(),
        )
        assertEquals(
            record,
            ComponentCompatEvidenceStore.validRecords(listOf(record), "fingerprint-A", 42L)["action.flashlight"],
        )

        val env = PassiveDeviceEnv(
            sdkInt = 36,
            evidence = mapOf("action.flashlight" to record),
        )
        val failed = assess("action.flashlight", env)
        assertEquals(CompatStatus.UNSUPPORTED, failed.status)
        assertEquals(CompatReasonCode.RUNTIME_VERIFIED_FAILED, failed.reasonCode)
        assertTrue(failed.detail.contains("Unknown command"))
    }

    @Test
    fun enabledButDisconnectedNotificationListenerDegradesNotificationTriggers() {
        val env = PassiveDeviceEnv(
            sdkInt = 34,
            permissionsGranted = setOf("notification_listener"),
            deepProbe = DeepProbeResult(
                completed = true,
                checks = listOf(
                    SystemProbeCheck(
                        id = "notification.listener",
                        category = "通知使用权",
                        title = "通知监听连接",
                        status = CompatStatus.DEGRADED,
                        summary = "已启用但监听未连接",
                    ),
                ),
            ),
        )
        val trigger = assess("trigger.notification", env)
        assertEquals(CompatStatus.DEGRADED, trigger.status)
        assertEquals(CompatReasonCode.LAYER_DEGRADED, trigger.reasonCode)
        assertTrue(trigger.detail.contains("监听服务当前未连接"))
        val unrelated = assess("trigger.time", env)
        assertEquals(CompatStatus.READY, unrelated.status)
    }

    @Test
    fun reportIsRedactedAndCarriesStatusCountsAndChecks() {
        val env = PassiveDeviceEnv(
            sdkInt = 36,
            deviceFingerprintHash = "abc123def456",
            romFamily = "小米 / HyperOS",
            renderTier = "完整折射",
            candidateCounts = mapOf("systemui.shade.manager" to 0),
            deepProbe = DeepProbeResult(
                completed = true,
                checks = listOf(
                    SystemProbeCheck(
                        id = "graphics.agsl",
                        category = "图形渲染",
                        title = "AGSL",
                        status = CompatStatus.READY,
                        summary = "可编译",
                    ),
                ),
            ),
        )
        val components = DeviceCompatEvaluator.evaluateAll(env = env)
        val report = DeviceCompatEvaluator.buildReport(env, components)
        val json = DeviceCompatEvaluator.renderJson(report)
        val markdown = DeviceCompatEvaluator.renderMarkdown(report)
        assertTrue(json.contains("abc123def456"))
        assertTrue(json.contains("小米 / HyperOS"))
        assertTrue(json.contains("hookCandidates"))
        assertTrue(json.contains("systemui.shade.manager"))
        assertTrue(markdown.contains("# 设备兼容体检报告"))
        assertTrue(markdown.contains("不兼容组件"))
        assertTrue(markdown.contains("只读体检"))
        assertTrue(DeviceCompatEvaluator.summarize(components).contains("就绪"))
    }
}
