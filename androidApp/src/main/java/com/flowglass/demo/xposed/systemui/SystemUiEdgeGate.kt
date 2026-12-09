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
internal class SystemUiEdgeGate(private val dropLeadingCollapsed: Boolean = false) {
    private var last: Boolean? = null

    /**
     * True when [next] is an edge worth emitting. With [dropLeadingCollapsed] on, a leading
     * `false` is treated as the source's initial-state replay and dropped; a leading `true` is a
     * real expansion and is emitted. Dropping every first callback would lose the first pull when
     * the hook attaches after the source subscribed (the replay was already consumed).
     */
    fun accept(next: Boolean): Boolean {
        val previous = last
        last = next
        if (previous == null && dropLeadingCollapsed && !next) return false
        return previous != next
    }

    /** Forget the last edge so the next callback is always emitted. */
    fun reset() {
        last = null
    }
}
