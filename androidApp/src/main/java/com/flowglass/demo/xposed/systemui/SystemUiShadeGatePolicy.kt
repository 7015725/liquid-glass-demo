package com.flowglass.demo.xposed.systemui

/**
 * Chooses the shade edge gate for a candidate or for a re-subscription.
 *
 * Android 15/16's candidate is backed by a StateFlow that replays its current value when the
 * controller starts collecting. The hook may attach before that replay (boot with the switch on)
 * or after it (switch enabled while SystemUI is already running), so the gate drops only a leading
 * `collapsed`: if the replay is observed it is the leading false, and if it was already consumed
 * the first real expansion still gets through. Turning the switch back on does not subscribe
 * again (the hook stays installed), so the first callback afterwards is a real edge and must not
 * be swallowed.
 */
internal object SystemUiShadeGatePolicy {
    const val SHADE_OR_QS_METHOD = "onShadeOrQsExpanded"

    fun forCandidate(methodName: String): SystemUiEdgeGate =
        if (methodName == SHADE_OR_QS_METHOD) {
            SystemUiEdgeGate(dropLeadingCollapsed = true)
        } else {
            SystemUiEdgeGate()
        }

    fun afterUnsubscribe(): SystemUiEdgeGate = SystemUiEdgeGate()
}
