package com.flowglass.demo.system.compat

import com.flowglass.demo.system.trigger.SystemHookSubscriptions
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.engine.ExecutionLayer

/**
 * Declarative platform constraints for built-in components. This is the single compatibility
 * source of truth: hardware features, per-layer Android API floors, Root command dependencies,
 * degradation hints and high-OEM-risk paths all live here.
 */
data class ComponentConstraint(
    val typeId: String,
    val hardware: Set<HardwareFeature> = emptySet(),
    /** Minimum API for a specific execution layer; missing layer = no extra floor. */
    val minSdkByLayer: Map<ExecutionLayer, Int> = emptyMap(),
    val rootCmdServices: Set<String> = emptySet(),
    val rootBinaries: Set<String> = emptySet(),
    val touchInputNodes: Boolean = false,
    val highOemRisk: Boolean = false,
    /** True when the Xposed component relies on interception, unavailable on Classic bridge. */
    val requiresIntercept: Boolean = false,
    val degradedByLayer: Map<ExecutionLayer, String> = emptyMap(),
    val alternativeHint: String = "",
)

object ComponentCompatCatalog {
    private fun rule(
        typeId: String,
        hardware: Set<HardwareFeature> = emptySet(),
        minSdkByLayer: Map<ExecutionLayer, Int> = emptyMap(),
        rootCmdServices: Set<String> = emptySet(),
        rootBinaries: Set<String> = emptySet(),
        touchInputNodes: Boolean = false,
        highOemRisk: Boolean = false,
        requiresIntercept: Boolean = false,
        degradedByLayer: Map<ExecutionLayer, String> = emptyMap(),
        alternativeHint: String = "",
    ) = ComponentConstraint(
        typeId = typeId,
        hardware = hardware,
        minSdkByLayer = minSdkByLayer,
        rootCmdServices = rootCmdServices,
        rootBinaries = rootBinaries,
        touchInputNodes = touchInputNodes,
        highOemRisk = highOemRisk,
        requiresIntercept = requiresIntercept,
        degradedByLayer = degradedByLayer,
        alternativeHint = alternativeHint,
    )

    private fun normal(minSdk: Int) = mapOf(ExecutionLayer.NORMAL to minSdk)

    private val settingsPanelDegrade =
        "普通层仅打开系统设置面板，需手动确认最终状态；Root 授权后可静默切换。"

    private val rules: List<ComponentConstraint> = listOf(
        // --- Hardware-backed components ------------------------------------------------
        rule(
            "action.nfc_switch",
            hardware = setOf(HardwareFeature.NFC),
            degradedByLayer = mapOf(ExecutionLayer.NORMAL to settingsPanelDegrade),
            alternativeHint = "改用「打开系统设置」或手动切换 NFC",
        ),
        rule("action.flashlight", hardware = setOf(HardwareFeature.FLASHLIGHT)),
        rule("condition.flashlight_state", hardware = setOf(HardwareFeature.FLASHLIGHT)),
        rule("action.vibrate", hardware = setOf(HardwareFeature.VIBRATOR)),
        rule("action.biometric_verify", hardware = setOf(HardwareFeature.BIOMETRIC), minSdkByLayer = normal(28)),
        rule("action.audio_record", hardware = setOf(HardwareFeature.MICROPHONE)),
        rule("action.speak", hardware = setOf(HardwareFeature.TTS)),
        rule("action.send_sms", hardware = setOf(HardwareFeature.TELEPHONY)),
        rule("action.mobile_data", hardware = setOf(HardwareFeature.TELEPHONY), degradedByLayer = mapOf(ExecutionLayer.NORMAL to settingsPanelDegrade)),
        rule("action.sim_network", hardware = setOf(HardwareFeature.TELEPHONY), rootCmdServices = setOf("phone"), highOemRisk = true),
        rule("action.bluetooth_switch", hardware = setOf(HardwareFeature.BLUETOOTH), degradedByLayer = mapOf(ExecutionLayer.NORMAL to settingsPanelDegrade)),
        rule("action.wifi_switch", degradedByLayer = mapOf(ExecutionLayer.NORMAL to settingsPanelDegrade)),
        rule("trigger.bluetooth", hardware = setOf(HardwareFeature.BLUETOOTH)),
        rule("trigger.bluetooth_status", hardware = setOf(HardwareFeature.BLUETOOTH)),
        rule("condition.bluetooth_connected", hardware = setOf(HardwareFeature.BLUETOOTH)),
        rule("condition.bluetooth_nearby", hardware = setOf(HardwareFeature.BLUETOOTH)),
        rule("trigger.call_state", hardware = setOf(HardwareFeature.TELEPHONY)),
        rule("trigger.sms_received", hardware = setOf(HardwareFeature.TELEPHONY)),
        rule("trigger.missed_call", hardware = setOf(HardwareFeature.TELEPHONY)),
        rule("trigger.mobile_data_status", hardware = setOf(HardwareFeature.TELEPHONY)),
        rule("condition.call_state", hardware = setOf(HardwareFeature.TELEPHONY)),
        rule("condition.mobile_data", hardware = setOf(HardwareFeature.TELEPHONY)),
        rule("trigger.location_status", hardware = setOf(HardwareFeature.LOCATION)),
        rule("trigger.location_enter", hardware = setOf(HardwareFeature.LOCATION)),
        rule("trigger.location_exit", hardware = setOf(HardwareFeature.LOCATION)),
        rule("action.get_location", hardware = setOf(HardwareFeature.LOCATION)),
        rule("action.location_switch", hardware = setOf(HardwareFeature.LOCATION), degradedByLayer = mapOf(ExecutionLayer.NORMAL to settingsPanelDegrade)),

        // --- Per-layer Android API floors ---------------------------------------------
        rule(
            "action.take_screenshot",
            minSdkByLayer = normal(30),
            alternativeHint = "授予 Root 后可在旧系统截屏",
        ),
        rule(
            "action.find_color",
            minSdkByLayer = normal(30),
            alternativeHint = "授予 Root 后可在旧系统找色",
        ),
        rule(
            "action.find_image",
            minSdkByLayer = normal(30),
            alternativeHint = "授予 Root 后可在旧系统找图",
        ),
        rule(
            "action.qr_code",
            alternativeHint = "识别屏幕二维码需无障碍服务（Android 11+）或 Root",
        ),
        rule(
            "condition.screen_image_exists",
            minSdkByLayer = normal(30),
            alternativeHint = "授予 Root 后可在旧系统找图",
        ),
        rule(
            "condition.screen_region_stable",
            minSdkByLayer = normal(30),
            alternativeHint = "授予 Root 后可在旧系统检测画面静止",
        ),
        rule(
            "action.ocr_screen",
            minSdkByLayer = normal(30),
            alternativeHint = "需安装离线 OCR 扩展包；授予 Root 后可在旧系统截屏",
        ),
        rule(
            "action.click_ocr_text",
            minSdkByLayer = normal(30),
            alternativeHint = "需安装离线 OCR 扩展包；授予 Root 后可在旧系统截屏",
        ),
        rule(
            "condition.screen_text_ocr",
            minSdkByLayer = normal(30),
            alternativeHint = "需安装离线 OCR 扩展包；授予 Root 后可在旧系统截屏",
        ),
        rule("action.speech_to_text", hardware = setOf(HardwareFeature.MICROPHONE)),
        rule(
            "action.screen_power",
            minSdkByLayer = normal(28),
            alternativeHint = "授予 Root 后可在 Android 9 以下控制锁屏",
        ),
        rule(
            "action.sensors_off",
            hardware = setOf(),
            minSdkByLayer = mapOf(ExecutionLayer.ROOT to 29),
            rootCmdServices = setOf("sensor_privacy"),
            highOemRisk = true,
            alternativeHint = "Android 12 起可在系统「传感器隐私」中手动关闭",
        ),
        rule("condition.sensors_off", highOemRisk = true),
        rule(
            "trigger.back_nav_start",
            minSdkByLayer = mapOf(ExecutionLayer.XPOSED to 33),
            alternativeHint = "Android 13 以下不支持返回导航预测钩子",
        ),
        rule(
            "trigger.back_nav_done",
            minSdkByLayer = mapOf(ExecutionLayer.XPOSED to 33),
            alternativeHint = "Android 13 以下不支持返回导航预测钩子",
        ),

        // --- Root services, binaries and read-only probes ----------------------------
        rule(
            "action.hotspot_switch",
            rootCmdServices = setOf("connectivity"),
            highOemRisk = true,
            degradedByLayer = mapOf(ExecutionLayer.NORMAL to "未解锁 Root 或 ROM 缺少 connectivity 服务，仅能打开热点设置面板手动确认。"),
            alternativeHint = "在系统设置中手动开启个人热点",
        ),
        rule(
            "action.wifi_connect",
            rootCmdServices = setOf("wifi"),
            alternativeHint = "改用「打开系统设置」连接 Wi-Fi",
        ),
        rule(
            "trigger.edge_gesture",
            rootBinaries = setOf("getevent"),
            touchInputNodes = true,
        ),
        rule(
            "trigger.screen_gesture",
            rootBinaries = setOf("getevent"),
            touchInputNodes = true,
        ),
        rule(
            "trigger.corner_swipe",
            rootBinaries = setOf("getevent"),
            touchInputNodes = true,
        ),

        // --- Hook bridge interception -------------------------------------------------
        rule("trigger.key_event", requiresIntercept = true),
        rule("trigger.key_advanced", requiresIntercept = true),
        rule("trigger.key_combine", requiresIntercept = true),

        // --- High OEM variability; verify with the read-only probe -------------------
        rule("trigger.boot_completed", highOemRisk = true),
        rule("trigger.http_request", highOemRisk = false),
        rule("action.http_request", highOemRisk = false),
    )

    private val byTypeId: Map<String, ComponentConstraint> = rules.associateBy { it.typeId }

    val constraints: Map<String, ComponentConstraint> get() = byTypeId

    fun constraint(typeId: String): ComponentConstraint? = byTypeId[typeId]

    fun all(): Collection<ComponentConstraint> = byTypeId.values

    /**
     * Hook family lookup shared with the runtime subscription code. Keeping this a direct call
     * (instead of a second map) makes catalog drift impossible.
     */
    internal fun hookFamilyOf(typeId: String): SystemHookFamily? =
        SystemHookSubscriptions.familyOf(typeId) ?: SystemHookSubscriptions.conditionFamilyOf(typeId)

    internal fun requiresHook(typeId: String): Boolean = hookFamilyOf(typeId) != null

    fun sdkLabel(api: Int): String = when (api) {
        26 -> "8.0"
        27 -> "8.1"
        28 -> "9"
        29 -> "10"
        30 -> "11"
        31, 32 -> "12"
        33 -> "13"
        34 -> "14"
        35 -> "15"
        36 -> "16"
        37 -> "17"
        else -> api.toString()
    }

    /**
     * Strictly read-only root probe. Every command only reads system state; it contains no write
     * helper, no settings/appops write and no shell redirection. The unit test locks this text.
     */
    fun readOnlyRootProbeScript(packageName: String): String = """
        echo FLOWGLASS_CMD_LIST
        cmd -l
        echo FLOWGLASS_BINARIES
        command -v getevent
        echo FLOWGLASS_INPUT_NODES
        ls /dev/input/event*
        echo FLOWGLASS_RESTRICTED_SETTINGS
        appops get $packageName ACCESS_RESTRICTED_SETTINGS
        echo FLOWGLASS_RESUMED_ACTIVITY
        dumpsys activity activities | grep -m 1 mResumedActivity
    """.trimIndent()
}
