package com.flowglass.demo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class EdgeHintGeometryTest {
    private fun band(
        bands: List<EdgeHintGeometry.Band>,
        segment: EdgeHintSegment,
    ) = bands.first { it.segment == segment }

    @Test
    fun fullLengthUsesThirdsAndPerAxisThickness() {
        val bands = EdgeHintGeometry.bands(1080f, 2400f, 0.06f, 1f)
        assertEquals(12, bands.size)

        val leftTop = band(bands, EdgeHintSegment.LEFT_TOP)
        assertEquals(0f, leftTop.left, 0.01f)
        assertEquals(64.8f, leftTop.right, 0.01f)
        assertEquals(0f, leftTop.top, 0.01f)
        assertEquals(800f, leftTop.bottom, 0.01f)

        val topLeft = band(bands, EdgeHintSegment.TOP_LEFT)
        assertEquals(0f, topLeft.left, 0.01f)
        assertEquals(360f, topLeft.right, 0.01f)
        assertEquals(0f, topLeft.top, 0.01f)
        assertEquals(144f, topLeft.bottom, 0.01f)
    }

    @Test
    fun shortenedLengthCentersOneSpanAndSplitsItIntoThirds() {
        val bands = EdgeHintGeometry.bands(1080f, 2400f, 0.06f, 0.5f)

        val leftTop = band(bands, EdgeHintSegment.LEFT_TOP)
        assertEquals(600f, leftTop.top, 0.01f)
        assertEquals(1000f, leftTop.bottom, 0.01f)

        val topCenter = band(bands, EdgeHintSegment.TOP_CENTER)
        assertEquals(450f, topCenter.left, 0.01f)
        assertEquals(630f, topCenter.right, 0.01f)
    }

    @Test
    fun thicknessIsMeasuredOnEachEdgeAxis() {
        val bands = EdgeHintGeometry.bands(1080f, 2400f, 0.10f, 1f)
        assertEquals(108f, band(bands, EdgeHintSegment.LEFT_CENTER).right, 0.01f)
        assertEquals(240f, band(bands, EdgeHintSegment.TOP_CENTER).bottom, 0.01f)
        assertEquals(972f, band(bands, EdgeHintSegment.RIGHT_CENTER).left, 0.01f)
        assertEquals(2160f, band(bands, EdgeHintSegment.BOTTOM_CENTER).top, 0.01f)
    }
}
