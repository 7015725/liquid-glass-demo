package com.flowglass.demo.system.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GestureClassifierTest {
    @Test
    fun parsesRealGeteventDeviceRanges() {
        val output = listOf(
            "add device 1: /dev/input/event9",
            "  name:     \"uinput_nav\"",
            "  events:",
            "    KEY (0001): KEY_UP                KEY_LEFT",
            "add device 4: /dev/input/event6",
            "  name:     \"touchpanel\"",
            "  events:",
            "    KEY (0001): KEY_F4                KEY_SLEEP             BTN_TOOL_FINGER       BTN_TOUCH",
            "    ABS (0003): ABS_X                 : value 0, min 0, max 20224, fuzz 0, flat 0, resolution 0",
            "                ABS_Y                 : value 0, min 0, max 44480, fuzz 0, flat 0, resolution 0",
            "                ABS_MT_POSITION_X     : value 0, min 0, max 20224, fuzz 0, flat 0, resolution 0",
            "                ABS_MT_POSITION_Y     : value 0, min 0, max 44480, fuzz 0, flat 0, resolution 0",
        )
        val ranges = parseInputRanges(output.asSequence())
        assertEquals(1, ranges.size)
        assertEquals(20224f, ranges.getValue("/dev/input/event6").maxX)
        assertEquals(44480f, ranges.getValue("/dev/input/event6").maxY)
    }

    @Test
    fun classifiesEdgesDirectionsAndCornersInPortrait() {
        val leftEdge = requireNotNull(GestureClassifier.classify(0.02f, 0.5f, 0.22f, 0.5f, 0, 300))
        assertEquals("right", leftEdge.direction)
        assertEquals("left", leftEdge.edge)
        assertEquals("", leftEdge.corner)
        assertEquals("middle", leftEdge.segment)
        assertEquals(20, leftEdge.distance)

        val topEdge = requireNotNull(GestureClassifier.classify(0.5f, 0.02f, 0.5f, 0.22f, 0, 300))
        assertEquals("down", topEdge.direction)
        assertEquals("top", topEdge.edge)

        val corner = requireNotNull(GestureClassifier.classify(0.95f, 0.95f, 0.7f, 0.7f, 0, 400))
        assertEquals("bottom_right", corner.corner)
    }

    @Test
    fun splitsEachEdgeIntoThreeSegments() {
        // Left/right use y; top/bottom use x. Left/right: start = top, end = bottom.
        assertEquals("start", requireNotNull(GestureClassifier.classify(0.02f, 0.1f, 0.22f, 0.1f, 0, 300)).segment)
        assertEquals("middle", requireNotNull(GestureClassifier.classify(0.02f, 0.5f, 0.22f, 0.5f, 0, 300)).segment)
        assertEquals("end", requireNotNull(GestureClassifier.classify(0.02f, 0.9f, 0.22f, 0.9f, 0, 300)).segment)

        // Top/bottom: start = left, end = right.
        assertEquals("start", requireNotNull(GestureClassifier.classify(0.1f, 0.02f, 0.1f, 0.22f, 0, 300)).segment)
        assertEquals("middle", requireNotNull(GestureClassifier.classify(0.5f, 0.02f, 0.5f, 0.22f, 0, 300)).segment)
        assertEquals("end", requireNotNull(GestureClassifier.classify(0.9f, 0.02f, 0.9f, 0.22f, 0, 300)).segment)
    }

    @Test
    fun customThicknessAndActiveLengthShrinkTheEdgeRegion() {
        // A wider edge band accepts x=0.08 but not x=0.12.
        assertEquals(
            "left",
            requireNotNull(
                GestureClassifier.classify(0.08f, 0.5f, 0.28f, 0.5f, 0, 300, edgeThickness = 0.10f),
            ).edge,
        )
        assertEquals(
            "",
            requireNotNull(
                GestureClassifier.classify(0.12f, 0.5f, 0.32f, 0.5f, 0, 300, edgeThickness = 0.10f),
            ).edge,
        )
        // A centered 50% active span covers y=0.5 but not y=0.2.
        assertEquals(
            "",
            requireNotNull(
                GestureClassifier.classify(0.02f, 0.2f, 0.22f, 0.2f, 0, 300, activeLength = 0.5f),
            ).edge,
        )
        val middle = requireNotNull(
            GestureClassifier.classify(0.02f, 0.5f, 0.22f, 0.5f, 0, 300, activeLength = 0.5f),
        )
        assertEquals("left", middle.edge)
        assertEquals("middle", middle.segment)
    }

    @Test
    fun transformsPanelCoordinatesWithDisplayRotation() {
        // In landscape (rotation 1), display X comes from the panel's Y axis.
        val landscape = requireNotNull(GestureClassifier.classify(0.5f, 0.98f, 0.7f, 0.5f, 1, 300))
        assertEquals("left", landscape.direction)
        assertEquals("right", landscape.edge)

        // Rotation 2 flips both axes.
        val flipped = requireNotNull(GestureClassifier.classify(0.98f, 0.5f, 0.78f, 0.5f, 2, 300))
        assertEquals("right", flipped.direction)
        assertEquals("left", flipped.edge)
    }

    @Test
    fun ignoresTapsShortMovesAndLongPresses() {
        assertNull(GestureClassifier.classify(0.5f, 0.5f, 0.5f, 0.5f, 0, 100))
        assertNull(GestureClassifier.classify(0.5f, 0.5f, 0.52f, 0.5f, 0, 100))
        assertNull(GestureClassifier.classify(0.5f, 0.5f, 0.8f, 0.5f, 0, 6_000))
    }
}
