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
internal class SystemUiEdgeGate(private val emitInitial: Boolean = true) {
    private var last: Boolean? = null

    /**
     * True when [next] is an edge worth emitting. With [emitInitial] off the first call only
     * records the baseline; this is for candidates whose source replays its current value when
     * the hook subscribes (Android 15/16 `isAnyExpanded`).
     */
    fun accept(next: Boolean): Boolean {
        val previous = last
        last = next
        return if (previous == null) emitInitial else previous != next
    }

    /** Forget the last edge so the next callback is always emitted. */
    fun reset() {
        last = null
    }
}
