package com.flowglass.demo.xposed.systemui

/**
 * Module-side edge filter for boolean SystemUI callbacks.
 *
 * This is not a workaround for duplicate framework callbacks: AOSP already de-duplicates inside
 * `StatusBarStateControllerImpl` and `KeyguardStateControllerImpl`. The gate keeps the module's
 * own contract honest when a callback can be delivered twice (re-hook after a module reload, a
 * second candidate installed, or a config toggle clearing the subscription): one observed edge
 * produces exactly one event.
 */
internal class SystemUiEdgeGate {
    private var last: Boolean? = null

    /** True only when [next] differs from the last accepted edge. */
    fun accept(next: Boolean): Boolean {
        if (last == next) return false
        last = next
        return true
    }

    /** Forget the last edge so the next callback is always emitted. */
    fun reset() {
        last = null
    }
}
