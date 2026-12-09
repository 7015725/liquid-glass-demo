package com.flowglass.demo.xposed.systemui

/**
 * Chooses the shade edge gate for a candidate or for a re-subscription.
 *
 * Android 15/16's candidate is backed by a StateFlow that replays its current value when the hook
 * subscribes, so its first callback is a baseline. Turning the switch back on does not subscribe
 * again (the hook stays installed), so the first callback afterwards is a real edge and must not
 * be swallowed.
 */
internal object SystemUiShadeGatePolicy {
    const val SHADE_OR_QS_METHOD = "onShadeOrQsExpanded"

    fun forCandidate(methodName: String): SystemUiEdgeGate =
        if (methodName == SHADE_OR_QS_METHOD) {
            SystemUiEdgeGate(emitInitial = false)
        } else {
            SystemUiEdgeGate()
        }

    fun afterUnsubscribe(): SystemUiEdgeGate = SystemUiEdgeGate()
}
