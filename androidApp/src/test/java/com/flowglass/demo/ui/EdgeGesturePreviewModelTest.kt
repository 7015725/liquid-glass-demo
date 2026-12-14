package com.flowglass.demo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeGesturePreviewModelTest {

    @Test
    fun parsesNewDirectionalLabelsLegacyLabelsAndCanonicalTokens() {
        val rightBottom = EdgeGesturePreviewSpec.fromFields(
            fields = mapOf(
                "edge" to "右侧",
                "segment" to "下",
                "direction" to "向左",
                "minDistance" to "15%",
                "intercept" to "开启",
            ),
            thicknessFraction = 0.08f,
            activeLengthFraction = 0.8f,
        )
        val fromCanonical = EdgeGesturePreviewSpec.fromFields(
            fields = mapOf(
                "edge" to "right",
                "segment" to "end",
                "direction" to "left",
                "minDistance" to "15",
                "intercept" to "on",
            ),
            thicknessFraction = 0.08f,
            activeLengthFraction = 0.8f,
        )
        val fromLegacy = EdgeGesturePreviewSpec.fromFields(
            fields = mapOf(
                "edge" to "右侧",
                "segment" to "末端段",
                "direction" to "向左",
                "minDistance" to "15%",
                "intercept" to "开启",
            ),
            thicknessFraction = 0.08f,
            activeLengthFraction = 0.8f,
        )
        assertEquals(fromCanonical, rightBottom)
        assertEquals(fromCanonical, fromLegacy)
        assertEquals(EdgePreviewSide.RIGHT, rightBottom.edge)
        assertEquals(EdgePreviewSegment.END, rightBottom.segment)
        assertEquals(EdgePreviewDirection.LEFT, rightBottom.direction)
        assertEquals(15, rightBottom.minDistancePercent)
        assertTrue(rightBottom.intercept)

        val topLeft = EdgeGesturePreviewSpec.fromFields(
            fields = mapOf("edge" to "顶部", "segment" to "左", "direction" to "向下"),
        )
        assertEquals(EdgePreviewSide.TOP, topLeft.edge)
        assertEquals(EdgePreviewSegment.START, topLeft.segment)
        assertEquals(EdgePreviewDirection.DOWN, topLeft.direction)

        val anyStart = EdgeGesturePreviewSpec.fromFields(
            fields = mapOf("edge" to "任意边缘", "segment" to "上/左", "direction" to "任意方向"),
        )
        assertEquals(EdgePreviewSide.ANY, anyStart.edge)
        assertEquals(EdgePreviewSegment.START, anyStart.segment)
        assertEquals(EdgePreviewDirection.ANY, anyStart.direction)
    }

    @Test
    fun selectsExactActiveAndReferenceSegmentsForRealScreenHighlight() {
        val rightWhole = EdgeGesturePreviewSpec(edge = EdgePreviewSide.RIGHT, segment = EdgePreviewSegment.ANY)
        assertEquals(
            setOf(EdgeHintSegment.RIGHT_TOP, EdgeHintSegment.RIGHT_CENTER, EdgeHintSegment.RIGHT_BOTTOM),
            EdgeGesturePreviewGeometry.activeSegments(rightWhole),
        )
        assertEquals(emptySet<EdgeHintSegment>(), EdgeGesturePreviewGeometry.referenceSegments(rightWhole))

        val rightBottom = EdgeGesturePreviewSpec(edge = EdgePreviewSide.RIGHT, segment = EdgePreviewSegment.END)
        assertEquals(setOf(EdgeHintSegment.RIGHT_BOTTOM), EdgeGesturePreviewGeometry.activeSegments(rightBottom))
        assertEquals(
            setOf(EdgeHintSegment.RIGHT_TOP, EdgeHintSegment.RIGHT_CENTER),
            EdgeGesturePreviewGeometry.referenceSegments(rightBottom),
        )

        val topLeft = EdgeGesturePreviewSpec(edge = EdgePreviewSide.TOP, segment = EdgePreviewSegment.START)
        assertEquals(setOf(EdgeHintSegment.TOP_LEFT), EdgeGesturePreviewGeometry.activeSegments(topLeft))
        assertEquals(
            setOf(EdgeHintSegment.TOP_CENTER, EdgeHintSegment.TOP_RIGHT),
            EdgeGesturePreviewGeometry.referenceSegments(topLeft),
        )

        val anyMiddle = EdgeGesturePreviewSpec(edge = EdgePreviewSide.ANY, segment = EdgePreviewSegment.MIDDLE)
        assertEquals(
            setOf(
                EdgeHintSegment.LEFT_CENTER,
                EdgeHintSegment.RIGHT_CENTER,
                EdgeHintSegment.TOP_CENTER,
                EdgeHintSegment.BOTTOM_CENTER,
            ),
            EdgeGesturePreviewGeometry.activeSegments(anyMiddle),
        )
        assertEquals(8, EdgeGesturePreviewGeometry.referenceSegments(anyMiddle).size)
    }

    @Test
    fun drawsNoArrowsWhenDirectionIsAnyAndDrawsShortEdgeScaledArrowOnceDirectionChosen() {
        val width = 1080f
        val height = 2400f
        val noDirection = EdgeGesturePreviewSpec(
            edge = EdgePreviewSide.RIGHT,
            segment = EdgePreviewSegment.END,
            direction = EdgePreviewDirection.ANY,
            minDistancePercent = 12,
        )
        assertTrue(
            "Direction ANY must only highlight the edge/segment without swipe arrows",
            EdgeGesturePreviewGeometry.vectors(noDirection, width, height).isEmpty(),
        )

        val swipeLeft = noDirection.copy(direction = EdgePreviewDirection.LEFT, minDistancePercent = 20)
        val leftVec = EdgeGesturePreviewGeometry.vectors(swipeLeft, width, height).single()
        assertEquals(EdgePreviewDirection.LEFT, leftVec.direction)
        assertFalse(leftVec.outward)
        // Starts inside RIGHT_BOTTOM band (~1047.6, ~2000) and travels 20% of short edge (216px) left.
        assertEquals(216f, leftVec.startX - leftVec.endX, 1f)
        assertEquals(2000f, leftVec.startY, 1f)
        assertEquals(2000f, leftVec.endY, 1f)

        // Vertical travel MUST also use short edge (1080 * 20% = 216px), matching GestureClassifier.
        val swipeUp = noDirection.copy(direction = EdgePreviewDirection.UP, minDistancePercent = 20)
        val upVec = EdgeGesturePreviewGeometry.vectors(swipeUp, width, height).single()
        assertEquals(216f, upVec.startY - upVec.endY, 1f)
        assertFalse(upVec.outward)
    }

    @Test
    fun outwardSwipeAndSubThreePercentDistanceProduceAdvisoryWarnings() {
        val outwardBlocked = EdgeGesturePreviewSpec(
            edge = EdgePreviewSide.RIGHT,
            segment = EdgePreviewSegment.END,
            direction = EdgePreviewDirection.RIGHT,
            minDistancePercent = 8,
            thicknessFraction = 0.06f,
        )
        val warning = EdgeGesturePreviewCopy.warning(outwardBlocked)
        assertNotNull(warning)
        assertTrue(warning!!.contains("6%"))
        assertTrue(EdgeGesturePreviewGeometry.vectors(outwardBlocked, 1080f, 2400f).single().outward)

        val outwardReachable = outwardBlocked.copy(thicknessFraction = 0.12f, minDistancePercent = 8)
        assertNull(EdgeGesturePreviewCopy.warning(outwardReachable))

        val tinyDistance = EdgeGesturePreviewSpec(
            edge = EdgePreviewSide.LEFT,
            segment = EdgePreviewSegment.START,
            direction = EdgePreviewDirection.RIGHT,
            minDistancePercent = 1,
        )
        val tinyWarning = EdgeGesturePreviewCopy.warning(tinyDistance)
        assertNotNull(tinyWarning)
        assertTrue(tinyWarning!!.contains("3%"))
    }
}
