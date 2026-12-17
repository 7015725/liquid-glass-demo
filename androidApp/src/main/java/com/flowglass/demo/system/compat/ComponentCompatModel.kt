package com.flowglass.demo.system.compat

import com.flowglass.engine.ExecutionLayer
import kotlinx.serialization.Serializable

/**
 * Six-state compatibility verdict for one trigger / condition / action on this device.
 *
 * The evaluator is deliberately pure: callers pass a passive snapshot, an optional deep probe
 * result and any version-anchored failure evidence. No Android APIs are touched here.
 */
@Serializable
enum class CompatStatus(val label: String) {
    READY("已就绪"),
    NEEDS_PERMISSION("待授权"),
    NEEDS_PRIVILEGE("需解锁层"),
    DEGRADED("降级可用"),
    UNSUPPORTED("本机不兼容"),
    UNVERIFIED_ROM("待体检验证"),
}

@Serializable
enum class CompatReasonCode {
    OK,
    HARDWARE_MISSING,
    SDK_TOO_LOW,
    HOOK_FAMILY_UNAVAILABLE,
    HOOK_BRIDGE_CLASSIC_NO_INTERCEPT,
    ROOT_CMD_UNSUPPORTED,
    PERMISSION_MISSING,
    PRIVILEGE_REQUIRED,
    LAYER_DEGRADED,
    RUNTIME_VERIFIED_FAILED,
    ROM_UNVERIFIED,
}

enum class HardwareFeature(val label: String) {
    NFC("NFC"),
    FLASHLIGHT("闪光灯"),
    TELEPHONY("电话与短信"),
    BLUETOOTH("蓝牙"),
    MICROPHONE("麦克风"),
    LOCATION("定位"),
    VIBRATOR("振动器"),
    BIOMETRIC("生物识别"),
    TTS("TTS 引擎"),
}

data class HardwareProfile(
    val nfc: Boolean = true,
    val flashlight: Boolean = true,
    val telephony: Boolean = true,
    val bluetooth: Boolean = true,
    val microphone: Boolean = true,
    val location: Boolean = true,
    val vibrator: Boolean = true,
    val biometric: Boolean = true,
    val tts: Boolean = true,
) {
    fun supports(feature: HardwareFeature): Boolean = when (feature) {
        HardwareFeature.NFC -> nfc
        HardwareFeature.FLASHLIGHT -> flashlight
        HardwareFeature.TELEPHONY -> telephony
        HardwareFeature.BLUETOOTH -> bluetooth
        HardwareFeature.MICROPHONE -> microphone
        HardwareFeature.LOCATION -> location
        HardwareFeature.VIBRATOR -> vibrator
        HardwareFeature.BIOMETRIC -> biometric
        HardwareFeature.TTS -> tts
    }

    fun asFlags(): Map<String, Boolean> = mapOf(
        "nfc" to nfc,
        "flashlight" to flashlight,
        "telephony" to telephony,
        "bluetooth" to bluetooth,
        "microphone" to microphone,
        "location" to location,
        "vibrator" to vibrator,
        "biometric" to biometric,
        "tts" to tts,
    )
}

/** Ternary truth for a probe-only capability; `null` means the probe has not been run. */
data class OptionalFlag(val value: Boolean?)

@Serializable
data class SystemProbeCheck(
    val id: String,
    val category: String,
    val title: String,
    val status: CompatStatus,
    val summary: String,
    val detail: String = "",
)

/**
 * Read-only root probe output. [executed] is false when root was unavailable or the user has not
 * run the deep probe, so absence of data must never be confused with a missing command.
 */
data class RootProbeSnapshot(
    val executed: Boolean = false,
    val cmdServices: Set<String> = emptySet(),
    val binaries: Set<String> = emptySet(),
    val touchInputNodes: Boolean = false,
    val restrictedSettingsAllowed: Boolean? = null,
    val resumedActivity: String = "",
)

data class DeepProbeResult(
    val completed: Boolean = false,
    val root: RootProbeSnapshot = RootProbeSnapshot(),
    val shaderCompiled: OptionalFlag = OptionalFlag(null),
    val settingsPages: Map<String, Boolean> = emptyMap(),
    val checks: List<SystemProbeCheck> = emptyList(),
    val runtimeWarnings: List<String> = emptyList(),
)

/** One component's verified environment failure, anchored to an OS fingerprint + app version. */
@Serializable
data class CompatFailureEvidence(
    val typeId: String,
    val fingerprint: String,
    val versionCode: Long,
    val reason: CompatReasonCode,
    val detail: String,
    val atEpochMs: Long,
) {
    fun matches(fingerprint: String, versionCode: Long): Boolean =
        this.fingerprint == fingerprint && this.versionCode == versionCode
}

@Serializable
data class ComponentCompatAssessment(
    val typeId: String,
    val name: String,
    val category: String,
    val kind: String,
    val status: CompatStatus,
    val reasonCode: CompatReasonCode,
    val selectedLayer: ExecutionLayer? = null,
    val summary: String,
    val detail: String = "",
    val actionHint: String = "",
)

/**
 * Passive device snapshot assembled from Android-facing probes. The evaluator only consumes this
 * immutable data, which keeps all decision logic testable on the JVM without Robolectric.
 */
data class PassiveDeviceEnv(
    val sdkInt: Int,
    val hardware: HardwareProfile = HardwareProfile(),
    val permissionsGranted: Set<String> = emptySet(),
    val permissionLabels: Map<String, String> = emptyMap(),
    val normalReady: Boolean = true,
    val rootReady: Boolean = false,
    val rootSuFound: Boolean = false,
    val lsposedActive: Boolean = false,
    val systemHookLoaded: Boolean = false,
    val systemHookFamilies: Int = 0,
    val systemUiLoaded: Boolean = false,
    val systemUiFamilies: Int = 0,
    val bridgeType: String = BRIDGE_API102,
    val candidateCounts: Map<String, Int> = emptyMap(),
    val romFamily: String = "标准 Android",
    val deviceFingerprintHash: String = "",
    val renderTier: String = "",
    val deepProbe: DeepProbeResult? = null,
    val evidence: Map<String, CompatFailureEvidence> = emptyMap(),
)

const val BRIDGE_API102: String = "api102"
const val BRIDGE_CLASSIC: String = "classic"

/** Serializable, privacy-redacted report suitable for export and ZIP attachment. */
@Serializable
data class DeviceCompatReport(
    val schemaVersion: Int = 1,
    val generatedAtEpochMs: Long,
    val deviceFingerprintHash: String,
    val romFamily: String,
    val sdkInt: Int,
    val renderTier: String,
    val bridgeType: String,
    val developerOptionsHint: String = "",
    val hookCandidates: Map<String, Int>,
    val hardwareFlags: Map<String, Boolean>,
    val hardwareLabels: Map<String, Boolean> = emptyMap(),
    val systemCheckItems: List<SystemProbeCheck>,
    val components: List<ComponentCompatAssessment>,
    val counts: Map<String, Int>,
)
