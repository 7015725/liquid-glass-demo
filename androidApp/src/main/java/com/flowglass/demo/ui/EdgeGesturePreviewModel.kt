package com.flowglass.demo.ui

import kotlin.math.min
import kotlin.math.roundToInt

internal enum class EdgePreviewSide { ANY, LEFT, RIGHT, TOP, BOTTOM }

internal enum class EdgePreviewSegment { ANY, START, MIDDLE, END }

internal enum class EdgePreviewDirection { ANY, UP, DOWN, LEFT, RIGHT }

/**
 * Normalized snapshot of a `trigger.edge_gesture` draft combined with the device's global edge
 * thickness & active length (`SystemHookSettings`). Pure Kotlin so geometry stays unit testable
 * without Android/Compose dependencies.
 */
internal data class EdgeGesturePreviewSpec(
    val edge: EdgePreviewSide = EdgePreviewSide.ANY,
    val segment: EdgePreviewSegment = EdgePreviewSegment.ANY,
    val direction: EdgePreviewDirection = EdgePreviewDirection.ANY,
    val minDistancePercent: Int = 8,
    val intercept: Boolean = false,
    val thicknessFraction: Float = 0.06f,
    val activeLengthFraction: Float = 1f,
) {
    val clampedThickness: Float get() = thicknessFraction.coerceIn(0.01f, 0.25f)
    val clampedActiveLength: Float get() = activeLengthFraction.coerceIn(0.1f, 1f)
    val effectiveMinDistancePercent: Int get() = minDistancePercent.coerceIn(MIN_CLASSIFIER_DISTANCE_PERCENT, 100)

    companion object {
        const val MIN_CLASSIFIER_DISTANCE_PERCENT = 3

        fun fromFields(
            fields: Map<String, String>,
            thicknessFraction: Float = 0.06f,
            activeLengthFraction: Float = 1f,
        ): EdgeGesturePreviewSpec = EdgeGesturePreviewSpec(
            edge = parseEdge(fields["edge"]),
            segment = parseSegment(fields["segment"]),
            direction = parseDirection(fields["direction"]),
            minDistancePercent = parsePercent(fields["minDistance"]),
            intercept = parseIntercept(fields["intercept"]),
            thicknessFraction = thicknessFraction.coerceIn(0.01f, 0.25f),
            activeLengthFraction = activeLengthFraction.coerceIn(0.1f, 1f),
        )

        private fun parseEdge(raw: String?): EdgePreviewSide = when (raw.orEmpty().trim().lowercase()) {
            "left", "左侧" -> EdgePreviewSide.LEFT
            "right", "右侧" -> EdgePreviewSide.RIGHT
            "top", "顶部" -> EdgePreviewSide.TOP
            "bottom", "底部" -> EdgePreviewSide.BOTTOM
            else -> EdgePreviewSide.ANY
        }

        private fun parseSegment(raw: String?): EdgePreviewSegment = when (raw.orEmpty().trim().lowercase()) {
            "start", "起始段", "上", "左", "上段", "左段", "上/左" -> EdgePreviewSegment.START
            "middle", "中", "中段" -> EdgePreviewSegment.MIDDLE
            "end", "末端段", "下", "右", "下段", "右段", "下/右" -> EdgePreviewSegment.END
            else -> EdgePreviewSegment.ANY
        }

        private fun parseDirection(raw: String?): EdgePreviewDirection = when (raw.orEmpty().trim().lowercase()) {
            "up", "向上" -> EdgePreviewDirection.UP
            "down", "向下" -> EdgePreviewDirection.DOWN
            "left", "向左" -> EdgePreviewDirection.LEFT
            "right", "向右" -> EdgePreviewDirection.RIGHT
            else -> EdgePreviewDirection.ANY
        }

        private fun parsePercent(raw: String?): Int = raw.orEmpty()
            .trim()
            .removeSuffix("%")
            .trim()
            .toIntOrNull()
            ?.coerceIn(0, 100)
            ?: 8

        private fun parseIntercept(raw: String?): Boolean = when (raw.orEmpty().trim().lowercase()) {
            "on", "true", "1", "开启" -> true
            else -> false
        }
    }
}

internal data class EdgeGestureVector(
    val side: EdgeHintSegment.Side,
    val direction: EdgePreviewDirection,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val outward: Boolean,
)

/**
 * Computes active bands, same-edge reference bands, and physically proportional swipe vectors
 * aligned with `GestureClassifier.classify` (short-edge distance units, centered active length,
 * per-axis edge thickness) and `EdgeHintGeometry.bands`.
 */
internal object EdgeGesturePreviewGeometry {
    private fun allowedSides(edge: EdgePreviewSide): Set<EdgeHintSegment.Side> = when (edge) {
        EdgePreviewSide.ANY -> EdgeHintSegment.Side.entries.toSet()
        EdgePreviewSide.LEFT -> setOf(EdgeHintSegment.Side.LEFT)
        EdgePreviewSide.RIGHT -> setOf(EdgeHintSegment.Side.RIGHT)
        EdgePreviewSide.TOP -> setOf(EdgeHintSegment.Side.TOP)
        EdgePreviewSide.BOTTOM -> setOf(EdgeHintSegment.Side.BOTTOM)
    }

    fun activeSegments(spec: EdgeGesturePreviewSpec): Set<EdgeHintSegment> {
        val sides = allowedSides(spec.edge)
        val allowedParts = when (spec.segment) {
            EdgePreviewSegment.ANY -> setOf(0, 1, 2)
            EdgePreviewSegment.START -> setOf(0)
            EdgePreviewSegment.MIDDLE -> setOf(1)
            EdgePreviewSegment.END -> setOf(2)
        }
        return EdgeHintSegment.entries
            .filter { it.side in sides && it.part in allowedParts }
            .toSet()
    }

    /**
     * Remaining unselected thirds on the same selected edge(s). Drawn faintly on the real screen
     * so the user immediately sees how the edge is split into thirds.
     */
    fun referenceSegments(spec: EdgeGesturePreviewSpec): Set<EdgeHintSegment> {
        if (spec.segment == EdgePreviewSegment.ANY) return emptySet()
        val sides = allowedSides(spec.edge)
        val active = activeSegments(spec)
        return EdgeHintSegment.entries
            .filter { it.side in sides && it !in active }
            .toSet()
    }

    fun isOutward(side: EdgeHintSegment.Side, direction: EdgePreviewDirection): Boolean = when (side) {
        EdgeHintSegment.Side.LEFT -> direction == EdgePreviewDirection.LEFT
        EdgeHintSegment.Side.RIGHT -> direction == EdgePreviewDirection.RIGHT
        EdgeHintSegment.Side.TOP -> direction == EdgePreviewDirection.UP
        EdgeHintSegment.Side.BOTTOM -> direction == EdgePreviewDirection.DOWN
    }

    /**
     * Swipe arrow vectors for the real-screen preview. Returns empty while `direction == ANY` so
     * selecting an edge/segment highlights the zone cleanly without visual clutter; once a concrete
     * direction is selected, draws physically proportional arrows scaled by the screen short edge.
     */
    fun vectors(
        spec: EdgeGesturePreviewSpec,
        width: Float,
        height: Float,
    ): List<EdgeGestureVector> {
        if (width <= 0f || height <= 0f) return emptyList()
        if (spec.direction == EdgePreviewDirection.ANY) return emptyList()

        val bands = EdgeHintGeometry.bands(width, height, spec.clampedThickness, spec.clampedActiveLength)
        val activeSet = activeSegments(spec)
        val grouped = bands
            .filter { it.segment in activeSet }
            .groupBy { it.segment.side }

        val shortEdge = min(width, height)
        val travel = shortEdge * (spec.effectiveMinDistancePercent / 100f)
        val pad = (shortEdge * 0.015f).coerceAtLeast(8f)

        val orderedSides = listOf(
            EdgeHintSegment.Side.LEFT,
            EdgeHintSegment.Side.RIGHT,
            EdgeHintSegment.Side.TOP,
            EdgeHintSegment.Side.BOTTOM,
        )

        return buildList {
            for (side in orderedSides) {
                val sideBands = grouped[side].orEmpty()
                if (sideBands.isEmpty()) continue
                val minL = sideBands.minOf { it.left }
                val maxR = sideBands.maxOf { it.right }
                val minT = sideBands.minOf { it.top }
                val maxB = sideBands.maxOf { it.bottom }
                val originX = (minL + maxR) / 2f
                val originY = (minT + maxB) / 2f
                val outward = isOutward(side, spec.direction)

                val (dx, dy) = when (spec.direction) {
                    EdgePreviewDirection.RIGHT -> travel to 0f
                    EdgePreviewDirection.LEFT -> -travel to 0f
                    EdgePreviewDirection.DOWN -> 0f to travel
                    EdgePreviewDirection.UP -> 0f to -travel
                    EdgePreviewDirection.ANY -> 0f to 0f
                }

                val startX = when {
                    outward && side == EdgeHintSegment.Side.LEFT -> maxR
                    outward && side == EdgeHintSegment.Side.RIGHT -> minL
                    else -> originX
                }.coerceIn(pad, width - pad)
                val startY = when {
                    outward && side == EdgeHintSegment.Side.TOP -> maxB
                    outward && side == EdgeHintSegment.Side.BOTTOM -> minT
                    else -> originY
                }.coerceIn(pad, height - pad)
                val endX = (startX + dx).coerceIn(pad, width - pad)
                val endY = (startY + dy).coerceIn(pad, height - pad)

                add(
                    EdgeGestureVector(
                        side = side,
                        direction = spec.direction,
                        startX = startX,
                        startY = startY,
                        endX = endX,
                        endY = endY,
                        outward = outward,
                    ),
                )
            }
        }
    }
}

internal object EdgeGesturePreviewCopy {
    fun warning(
        spec: EdgeGesturePreviewSpec,
        portraitAspectRatio: Float = 2.15f,
    ): String? {
        if (spec.minDistancePercent < EdgeGesturePreviewSpec.MIN_CLASSIFIER_DISTANCE_PERCENT) {
            return "底层手势识别最低距离为 3%，低于 3% 时按 3% 生效。"
        }
        val side = when (spec.edge) {
            EdgePreviewSide.LEFT -> EdgeHintSegment.Side.LEFT
            EdgePreviewSide.RIGHT -> EdgeHintSegment.Side.RIGHT
            EdgePreviewSide.TOP -> EdgeHintSegment.Side.TOP
            EdgePreviewSide.BOTTOM -> EdgeHintSegment.Side.BOTTOM
            EdgePreviewSide.ANY -> return null
        }
        if (spec.direction == EdgePreviewDirection.ANY || !EdgeGesturePreviewGeometry.isOutward(side, spec.direction)) {
            return null
        }
        val thicknessPct = (spec.clampedThickness * 100f).roundToInt()
        val maxReachablePct = when (side) {
            EdgeHintSegment.Side.LEFT, EdgeHintSegment.Side.RIGHT -> thicknessPct
            EdgeHintSegment.Side.TOP, EdgeHintSegment.Side.BOTTOM ->
                (spec.clampedThickness * portraitAspectRatio.coerceIn(1f, 3f) * 100f).roundToInt()
        }
        if (spec.minDistancePercent > maxReachablePct) {
            return "当前全局边缘宽 $thicknessPct%，从该边向外最多滑约 $maxReachablePct%，难以满足 ≥ ${spec.minDistancePercent}%。"
        }
        return null
    }
}
