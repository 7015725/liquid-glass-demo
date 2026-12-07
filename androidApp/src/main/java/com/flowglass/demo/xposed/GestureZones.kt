package com.flowglass.demo.xposed

/**
 * Screen edge/corner zones consumed by the input filter.
 *
 * The legacy [zones] bitmask is still shared with older app builds through
 * [SystemHookProtocol.EXTRA_GESTURE_ZONES]. Edge interception added a separate
 * [segments] mask so a rule can target the start/middle/end third of an edge without
 * changing the meaning of the existing bits.
 */
internal object GestureZones {
    // Legacy whole-edge / corner mask. Values are part of the hook protocol; keep them stable.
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

    // Segment mask, three bits per edge. Each edge is split in reading order:
    // left/right use y (start = top), top/bottom use x (start = left).
    const val LEFT_START = 1 shl 0
    const val LEFT_MIDDLE = 1 shl 1
    const val LEFT_END = 1 shl 2
    const val RIGHT_START = 1 shl 3
    const val RIGHT_MIDDLE = 1 shl 4
    const val RIGHT_END = 1 shl 5
    const val TOP_START = 1 shl 6
    const val TOP_MIDDLE = 1 shl 7
    const val TOP_END = 1 shl 8
    const val BOTTOM_START = 1 shl 9
    const val BOTTOM_MIDDLE = 1 shl 10
    const val BOTTOM_END = 1 shl 11
    const val ALL_LEFT = LEFT_START or LEFT_MIDDLE or LEFT_END
    const val ALL_RIGHT = RIGHT_START or RIGHT_MIDDLE or RIGHT_END
    const val ALL_TOP = TOP_START or TOP_MIDDLE or TOP_END
    const val ALL_BOTTOM = BOTTOM_START or BOTTOM_MIDDLE or BOTTOM_END
    const val ALL_SEGMENTS = ALL_LEFT or ALL_RIGHT or ALL_TOP or ALL_BOTTOM

    private const val EDGE_FRACTION = 0.06f
    private const val CORNER_FRACTION = 0.12f

    /** Segment mask for a rule's `edge` / `segment` values. Missing or unknown means "any". */
    fun segmentMask(edge: String, segment: String): Int {
        fun forEdge(value: String): Int = when (segment) {
            "start" -> when (value) {
                "left" -> LEFT_START
                "right" -> RIGHT_START
                "top" -> TOP_START
                "bottom" -> BOTTOM_START
                else -> 0
            }
            "middle" -> when (value) {
                "left" -> LEFT_MIDDLE
                "right" -> RIGHT_MIDDLE
                "top" -> TOP_MIDDLE
                "bottom" -> BOTTOM_MIDDLE
                else -> 0
            }
            "end" -> when (value) {
                "left" -> LEFT_END
                "right" -> RIGHT_END
                "top" -> TOP_END
                "bottom" -> BOTTOM_END
                else -> 0
            }
            else -> when (value) {
                "left" -> ALL_LEFT
                "right" -> ALL_RIGHT
                "top" -> ALL_TOP
                "bottom" -> ALL_BOTTOM
                else -> 0
            }
        }
        return when (edge) {
            "left", "right", "top", "bottom" -> forEdge(edge)
            "any" -> forEdge("left") or forEdge("right") or forEdge("top") or forEdge("bottom")
            else -> 0
        }
    }

    /** Legacy whole-edge/corner hit test, kept for older config broadcasts and unit tests. */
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
        return cornerHit(zones, x, y)
    }

    /**
     * Segment-aware hit test. Corners are still driven by [zones]; edge bands are driven by
     * [segments]. When [segments] is zero (an older app build), fall back to the whole-edge
     * legacy behaviour so a version mismatch cannot silently disable interception.
     */
    fun hit(
        zones: Int,
        segments: Int,
        x: Float,
        y: Float,
        edgeFraction: Float = EDGE_FRACTION,
        lengthFraction: Float = 1f,
    ): Boolean {
        if (zones == 0 && segments == 0) return false
        if (cornerHit(zones, x, y)) return true
        if (segments == 0) return hit(zones, x, y)
        val edge = edgeFraction.coerceIn(0.01f, 0.25f)
        val length = lengthFraction.coerceIn(0.1f, 1f)
        val start = (1f - length) / 2f
        val end = (1f + length) / 2f
        val left = x <= edge
        val right = x >= 1f - edge
        val top = y <= edge
        val bottom = y >= 1f - edge
        if (left && y in start..end && segments and segmentBit("left", y, start, length) != 0) return true
        if (right && y in start..end && segments and segmentBit("right", y, start, length) != 0) return true
        if (top && x in start..end && segments and segmentBit("top", x, start, length) != 0) return true
        if (bottom && x in start..end && segments and segmentBit("bottom", x, start, length) != 0) return true
        return false
    }

    private fun cornerHit(zones: Int, x: Float, y: Float): Boolean {
        if (zones and ALL_CORNERS == 0) return false
        val left = x <= CORNER_FRACTION
        val right = x >= 1f - CORNER_FRACTION
        val top = y <= CORNER_FRACTION
        val bottom = y >= 1f - CORNER_FRACTION
        if (left && top && zones and TOP_LEFT != 0) return true
        if (right && top && zones and TOP_RIGHT != 0) return true
        if (left && bottom && zones and BOTTOM_LEFT != 0) return true
        if (right && bottom && zones and BOTTOM_RIGHT != 0) return true
        return false
    }

    private fun segmentBit(edge: String, axis: Float, start: Float, length: Float): Int {
        val t = ((axis - start) / length).coerceIn(0f, 1f)
        val part = when {
            t < 1f / 3f -> 0
            t < 2f / 3f -> 1
            else -> 2
        }
        return when (edge) {
            "left" -> 1 shl part
            "right" -> 1 shl (3 + part)
            "top" -> 1 shl (6 + part)
            "bottom" -> 1 shl (9 + part)
            else -> 0
        }
    }
}
