package com.flowglass.demo.xposed

/**
 * Screen edge/corner zones consumed by the input filter. The bitmask is shared with the app
 * via [SystemHookProtocol.EXTRA_GESTURE_ZONES]; keep the values stable.
 */
internal object GestureZones {
    const val LEFT = 1 shl 0
    const val RIGHT = 1 shl 1
    const val TOP = 1 shl 2
    const val BOTTOM = 1 shl 3
    const val TOP_LEFT = 1 shl 4
    const val TOP_RIGHT = 1 shl 5
    const val BOTTOM_LEFT = 1 shl 6
    const val BOTTOM_RIGHT = 1 shl 7
    const val ALL_EDGES = LEFT or RIGHT or TOP or BOTTOM
    const val ALL_CORNERS = TOP_LEFT or TOP_RIGHT or BOTTOM_LEFT or BOTTOM_RIGHT

    private const val EDGE_FRACTION = 0.06f
    private const val CORNER_FRACTION = 0.12f

    /** True when the normalized down point is inside one of the configured zones. */
    fun hit(zones: Int, x: Float, y: Float): Boolean {
        if (zones == 0) return false
        val left = x <= EDGE_FRACTION
        val right = x >= 1f - EDGE_FRACTION
        val top = y <= EDGE_FRACTION
        val bottom = y >= 1f - EDGE_FRACTION
        if (left && zones and LEFT != 0) return true
        if (right && zones and RIGHT != 0) return true
        if (top && zones and TOP != 0) return true
        if (bottom && zones and BOTTOM != 0) return true
        val cornerLeft = x <= CORNER_FRACTION
        val cornerRight = x >= 1f - CORNER_FRACTION
        val cornerTop = y <= CORNER_FRACTION
        val cornerBottom = y >= 1f - CORNER_FRACTION
        if (cornerLeft && cornerTop && zones and TOP_LEFT != 0) return true
        if (cornerRight && cornerTop && zones and TOP_RIGHT != 0) return true
        if (cornerLeft && cornerBottom && zones and BOTTOM_LEFT != 0) return true
        if (cornerRight && cornerBottom && zones and BOTTOM_RIGHT != 0) return true
        return false
    }
}
