package com.flowglass.demo.xposed

/**
 * The only gate for edge/corner interception, shared by the own-filter path and the
 * sendInputEvent chaining path.
 *
 * A stale zone mask must never keep the edge blocked after the engine stops: the hook must be
 * enabled, the GESTURE family must still be subscribed, and at least one enabled intercept rule
 * must contribute a corner or edge-segment bit. `observeOnly` remains the global kill switch.
 */
internal fun gestureInterceptAllowed(
    enabled: Boolean,
    families: Int,
    zones: Int,
    segments: Int,
    observeOnly: Boolean,
): Boolean = enabled &&
    (families and SystemHookFamily.GESTURE.mask) != 0 &&
    (zones != 0 || segments != 0) &&
    !observeOnly
