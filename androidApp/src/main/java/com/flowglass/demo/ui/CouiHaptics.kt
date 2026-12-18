package com.flowglass.demo.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * ColorOS ROM haptic ids. Non-Oplus builds simply return false for unknown ids, so every call
 * falls back to a stock [HapticFeedbackConstants] value.
 */
internal object CouiHapticConstants {
    const val SWITCH = 302
    const val SCROLL_EDGE = 307
    const val SLIDER_STEP = 308

    /** API 34 `SEGMENT_TICK`; referenced numerically so older compile targets stay safe. */
    const val SEGMENT_TICK = 26
}

private fun View.performRawHaptic(code: Int): Boolean {
    if (!isAttachedToWindow) return false
    return runCatching { performHapticFeedback(code) }.getOrDefault(false)
}

internal fun performCouiSwitchHaptic(view: View) {
    if (view.performRawHaptic(CouiHapticConstants.SWITCH)) return
    view.performRawHaptic(HapticFeedbackConstants.CLOCK_TICK)
}

internal fun performCouiScrollEdgeHaptic(view: View) {
    // 307 only exists on Oplus ROMs; silently skip elsewhere.
    view.performRawHaptic(CouiHapticConstants.SCROLL_EDGE)
}

internal fun performCouiSliderStepHaptic(view: View) {
    if (view.performRawHaptic(CouiHapticConstants.SLIDER_STEP)) return
    if (view.performRawHaptic(CouiHapticConstants.SWITCH)) return
    if (Build.VERSION.SDK_INT >= 34 && view.performRawHaptic(CouiHapticConstants.SEGMENT_TICK)) return
    view.performRawHaptic(HapticFeedbackConstants.CLOCK_TICK)
}
