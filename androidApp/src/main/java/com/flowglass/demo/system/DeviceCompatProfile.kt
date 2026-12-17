package com.flowglass.demo.system

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.flowglass.demo.ui.GlassRenderTier
import com.flowglass.demo.ui.GraphicsCapability

/** Broad public ROM families; based only on public build fields and user-visible settings. */
enum class RomFamily(val label: String, val supportsBackgroundPopupPage: Boolean = false) {
    HYPEROS("小米 / HyperOS", supportsBackgroundPopupPage = true),
    COLOROS("OPPO / 一加 / realme", supportsBackgroundPopupPage = true),
    ORIGINOS("vivo / iQOO", supportsBackgroundPopupPage = true),
    HARMONY("华为 / HarmonyOS"),
    MAGIC("荣耀 / MagicOS"),
    ONEUI("三星 / One UI"),
    ZUI("联想 / ZUI"),
    FLYME("魅族 / Flyme"),
    AOSP("AOSP / Pixel"),
}

data class DeviceCompatSnapshot(
    val sdkInt: Int,
    val androidRelease: String,
    val manufacturer: String,
    val model: String,
    val rom: RomFamily,
    val glassTier: GlassRenderTier,
    val lowRamDevice: Boolean,
    val powerSaveMode: Boolean,
    val exactAlarmSupported: Boolean,
    val restrictedSettingsSupported: Boolean,
    val quickTileAddSupported: Boolean,
    val localNetworkPermissionSupported: Boolean,
)

/** Read-only ROM and OS capability snapshot for the runtime environment compatibility view. */
internal object DeviceCompatProfile {
    fun familyOf(manufacturer: String, brand: String = manufacturer): RomFamily {
        val identity = "$manufacturer $brand".lowercase()
        return when {
            listOf("xiaomi", "redmi", "poco").any { it in identity } -> RomFamily.HYPEROS
            listOf("oppo", "oneplus", "realme").any { it in identity } -> RomFamily.COLOROS
            listOf("vivo", "iqoo").any { it in identity } -> RomFamily.ORIGINOS
            listOf("honor", "hihonor").any { it in identity } -> RomFamily.MAGIC
            "huawei" in identity -> RomFamily.HARMONY
            "samsung" in identity -> RomFamily.ONEUI
            listOf("lenovo", "zuk", "motorola").any { it in identity } -> RomFamily.ZUI
            "meizu" in identity -> RomFamily.FLYME
            else -> RomFamily.AOSP
        }
    }

    fun family(context: Context): RomFamily =
        familyOf(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty())

    fun vendorName(): String = familyOf(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty())
        .takeIf { it != RomFamily.AOSP }?.label.orEmpty()

    fun snapshot(context: Context): DeviceCompatSnapshot {
        val app = context.applicationContext
        val activityManager = runCatching { app.getSystemService(ActivityManager::class.java) }.getOrNull()
        val powerManager = runCatching { app.getSystemService(PowerManager::class.java) }.getOrNull()
        return DeviceCompatSnapshot(
            sdkInt = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE.orEmpty().ifBlank { Build.VERSION.SDK_INT.toString() },
            manufacturer = Build.MANUFACTURER.orEmpty().trim(),
            model = Build.MODEL.orEmpty().trim(),
            rom = family(app),
            glassTier = GraphicsCapability.resolveTier(),
            lowRamDevice = runCatching { activityManager?.isLowRamDevice == true }.getOrDefault(false),
            powerSaveMode = runCatching { powerManager?.isPowerSaveMode == true }.getOrDefault(false),
            exactAlarmSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
            restrictedSettingsSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            quickTileAddSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            localNetworkPermissionSupported = Build.VERSION.SDK_INT >= 37,
        )
    }
}
