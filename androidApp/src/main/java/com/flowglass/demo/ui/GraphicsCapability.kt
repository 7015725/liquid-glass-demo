package com.flowglass.demo.ui

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kyant.backdrop.isRenderEffectSupported
import com.kyant.backdrop.isRuntimeShaderSupported

/** Runtime glass rendering tiers; engines stay inside backdrop and are never modified. */
enum class GlassRenderTier(val label: String) {
    FULL_AGSL("完整折射与颗粒（API 33+）"),
    BLUR_ONLY("实时模糊（API 31–32）"),
    OPAQUE_FALLBACK("高不透明安全降级"),
}

/**
 * Resolves the active glass rendering capability from API level, low-RAM/power-save state and
 * the user's transparency switch. All glass primitives read this object so low-end devices and
 * reduced-transparency users get an opaque, bordered fallback without branching in every screen.
 */
object GraphicsCapability {
    var userReducedTransparency by mutableStateOf(false)
    internal var runtimeOverrideForTest: GlassRenderTier? = null

    private var lowRamDevice by mutableStateOf(false)
    private var powerSaveMode by mutableStateOf(false)

    fun resolveTier(
        isLowRam: Boolean = lowRamDevice,
        isPowerSave: Boolean = powerSaveMode,
    ): GlassRenderTier {
        runtimeOverrideForTest?.let { return it }
        if (userReducedTransparency || isLowRam || isPowerSave) return GlassRenderTier.OPAQUE_FALLBACK
        return when {
            isRuntimeShaderSupported() -> GlassRenderTier.FULL_AGSL
            isRenderEffectSupported() -> GlassRenderTier.BLUR_ONLY
            else -> GlassRenderTier.OPAQUE_FALLBACK
        }
    }

    fun blurActive(): Boolean = resolveTier() != GlassRenderTier.OPAQUE_FALLBACK

    /** Refresh low-RAM, battery-saver and persisted transparency preferences at startup/resume. */
    fun refreshRuntime(context: Context) {
        val app = context.applicationContext
        val activityManager = runCatching { app.getSystemService(ActivityManager::class.java) }.getOrNull()
        lowRamDevice = runCatching { activityManager?.isLowRamDevice == true }.getOrDefault(false)
        val powerManager = runCatching { app.getSystemService(PowerManager::class.java) }.getOrNull()
        powerSaveMode = runCatching { powerManager?.isPowerSaveMode == true }.getOrDefault(false)
        userReducedTransparency = AppearanceSettings.readReducedTransparency(app)
    }

    fun setUserReducedTransparency(context: Context, enabled: Boolean) {
        userReducedTransparency = enabled
        AppearanceSettings.writeReducedTransparency(context.applicationContext, enabled)
    }

    /** Test-only reset for static runtime state. */
    internal fun resetForTest() {
        runtimeOverrideForTest = null
        userReducedTransparency = false
        lowRamDevice = false
        powerSaveMode = false
    }
}
