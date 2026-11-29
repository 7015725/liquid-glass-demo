package com.flowglass.demo.xposed

/**
 * Decides whether a key event may be swallowed before PhoneWindowManager sees it.
 *
 * Kept pure so the policy — including the deliberate power-key exclusion — is unit tested; the
 * hook itself only maps KeyEvent fields onto this call.
 *
 * Swallowing skips the whole `interceptKeyBeforeQueueing` body, which is the only way to stop the
 * policy from changing the volume: clearing the returned flags would still let the method run.
 */
internal object KeyInterceptPolicy {
    /** android.view.KeyEvent.KEYCODE_POWER */
    const val KEYCODE_POWER = 26

    /**
     * True when the event must not reach the rest of the system.
     *
     * Both DOWN and UP are swallowed so apps never see a half press; repeats (which arrive as DOWN
     * with a repeat count) are covered by the same check.
     */
    fun shouldSwallow(keyCode: Int, action: Int, masks: Int?): Boolean {
        if (keyCode !in 1..KeySubscriptionSpec.MAX_CODE) return false
        if (keyCode == KEYCODE_POWER) return false
        if (masks == null || masks and KeySubscriptionSpec.INTERCEPT == 0) return false
        return action == ACTION_DOWN || action == ACTION_UP
    }

    /** android.view.KeyEvent.ACTION_DOWN / ACTION_UP, copied to keep this file Android-free. */
    const val ACTION_DOWN = 0
    const val ACTION_UP = 1
}
