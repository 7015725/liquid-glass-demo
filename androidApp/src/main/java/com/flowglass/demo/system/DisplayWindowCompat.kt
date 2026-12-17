package com.flowglass.demo.system

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Point
import android.os.Build
import android.view.View
import android.view.WindowInsetsController
import android.view.WindowManager

/**
 * Shared physical-screen and overlay window compatibility helpers.
 *
 * Input injection (Accessibility/Root), coordinate pickers, floating tools and system-side
 * triggers all work in physical full-screen pixels; never mix in resources.displayMetrics which
 * excludes system bars and can differ on cutout/foldable/split-screen devices.
 */
internal object DisplayWindowCompat {
    /** Physical full-screen bounds in px, matching Accessibility/Root input coordinates. */
    fun fullScreenBoundsPx(context: Context): Pair<Int, Int> {
        val wm = runCatching { context.getSystemService(WindowManager::class.java) }.getOrNull()
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            } else {
                val size = Point()
                @Suppress("DEPRECATION")
                val ok = runCatching { wm.defaultDisplay?.getRealSize(size) }.isSuccess
                if (ok && size.x > 0 && size.y > 0) return size.x to size.y
            }
        }
        val dm = context.resources?.displayMetrics ?: return 0 to 0
        return dm.widthPixels to dm.heightPixels
    }

    /**
     * API-safe cutout mode for full-screen overlays:
     * - API 30+: LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS + setFitInsetsTypes(0)
     * - API 28–29: LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES (ALWAYS does not exist before API 30)
     * - API 26–27: no-op
     */
    @SuppressLint("NewApi", "InlinedApi")
    fun applyFullScreenCutoutMode(
        params: WindowManager.LayoutParams,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ) {
        when {
            sdkInt >= Build.VERSION_CODES.R -> {
                params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                params.setFitInsetsTypes(0)
            }
            sdkInt >= Build.VERSION_CODES.P -> {
                params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    fun applyOverlaySystemBarsAppearance(
        container: View,
        dark: Boolean,
        lightStatusBar: Boolean = !dark,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            var appearance = 0
            if (lightStatusBar) appearance = appearance or WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            if (!dark) appearance = appearance or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            container.windowInsetsController?.setSystemBarsAppearance(appearance, mask)
        } else {
            @Suppress("DEPRECATION")
            var vis = container.systemUiVisibility and
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            @Suppress("DEPRECATION")
            if (lightStatusBar) vis = vis or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (!dark) {
                @Suppress("DEPRECATION")
                vis = vis or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
            @Suppress("DEPRECATION")
            container.systemUiVisibility = vis
        }
    }
}
