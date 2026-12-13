package com.flowglass.demo.system.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootTouchTrackerTest {
    private val ranges = mapOf(
        "/dev/input/event6" to InputRange(minX = 0f, maxX = 20224f, minY = 0f, maxY = 44480f),
    )

    @Test
    fun snapshotsStartCoordinateOnlyAtSynReportAvoidingStaleYFromPreviousTouch() {
        val finished = mutableListOf<CompletedTouch>()
        val tracker = RootTouchTracker(ranges) { finished += it }

        // Touch 1: normal tap at bottom center (x=0.50, y=0.90)
        listOf(
            "[ 10.000] /dev/input/event6: EV_ABS       ABS_MT_TRACKING_ID   00000001",
            "[ 10.000] /dev/input/event6: EV_ABS       ABS_MT_POSITION_X    00002780", // ~0.50
            "[ 10.000] /dev/input/event6: EV_ABS       ABS_MT_POSITION_Y    00009c60", // ~0.90
            "[ 10.000] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
            "[ 10.050] /dev/input/event6: EV_ABS       ABS_MT_TRACKING_ID   ffffffff",
            "[ 10.050] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
        ).forEach { tracker.accept(it, uptimeMs = 1_000L) }

        finished.clear()

        // Touch 2: left-top edge swipe right: (0.02, 0.15) -> (0.30, 0.15)
        // X arrives BEFORE Y in the first frame; startY MUST be 0.15, NOT stale 0.90!
        listOf(
            "[ 11.000] /dev/input/event6: EV_ABS       ABS_MT_TRACKING_ID   00000002",
            "[ 11.000] /dev/input/event6: EV_ABS       ABS_MT_POSITION_X    00000194", // ~0.02
            "[ 11.000] /dev/input/event6: EV_ABS       ABS_MT_POSITION_Y    00001a10", // ~0.15
            "[ 11.000] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
            "[ 11.150] /dev/input/event6: EV_ABS       ABS_MT_POSITION_X    000017b3", // ~0.30
            "[ 11.150] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
            "[ 11.200] /dev/input/event6: EV_ABS       ABS_MT_TRACKING_ID   ffffffff",
            "[ 11.200] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
        ).forEachIndexed { idx, line -> tracker.accept(line, uptimeMs = 2_000L + idx * 30L) }

        assertEquals(1, finished.size)
        val swipe = finished.single()
        val geometry = GestureClassifier.classify(
            startX = swipe.startX,
            startY = swipe.startY,
            endX = swipe.endX,
            endY = swipe.endY,
            rotation = 0,
            durationMs = swipe.durationMs,
            aspectRatio = swipe.aspectRatio,
        )
        assertNotNull(geometry)
        assertEquals("left", geometry!!.edge)
        assertEquals("start", geometry.segment)
        assertEquals("right", geometry.direction)
    }

    @Test
    fun tracksSingleFingerEvenWhenDriverAllocatesNonZeroSlot() {
        val finished = mutableListOf<CompletedTouch>()
        val tracker = RootTouchTracker(ranges) { finished += it }

        listOf(
            "[ 20.000] /dev/input/event6: EV_ABS       ABS_MT_SLOT          00000001",
            "[ 20.000] /dev/input/event6: EV_ABS       ABS_MT_TRACKING_ID   00000010",
            "[ 20.000] /dev/input/event6: EV_ABS       ABS_MT_POSITION_X    00000194", // ~0.02
            "[ 20.000] /dev/input/event6: EV_ABS       ABS_MT_POSITION_Y    000056e0", // ~0.50
            "[ 20.000] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
            "[ 20.120] /dev/input/event6: EV_ABS       ABS_MT_POSITION_X    000017b3", // ~0.30
            "[ 20.120] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
            "[ 20.180] /dev/input/event6: EV_ABS       ABS_MT_TRACKING_ID   ffffffff",
            "[ 20.180] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
        ).forEachIndexed { idx, line -> tracker.accept(line, uptimeMs = 5_000L + idx * 20L) }

        assertEquals(1, finished.size)
        val geometry = GestureClassifier.classify(
            startX = finished.single().startX,
            startY = finished.single().startY,
            endX = finished.single().endX,
            endY = finished.single().endY,
            rotation = 0,
            durationMs = finished.single().durationMs,
            aspectRatio = finished.single().aspectRatio,
        )
        assertEquals("left", geometry?.edge)
        assertEquals("right", geometry?.direction)
    }

    @Test
    fun ignoresMultiTouchPinchOrPalmGestures() {
        val finished = mutableListOf<CompletedTouch>()
        val tracker = RootTouchTracker(ranges) { finished += it }

        listOf(
            "[ 30.000] /dev/input/event6: EV_ABS       ABS_MT_SLOT          00000000",
            "[ 30.000] /dev/input/event6: EV_ABS       ABS_MT_TRACKING_ID   00000020",
            "[ 30.000] /dev/input/event6: EV_ABS       ABS_MT_POSITION_X    00000194",
            "[ 30.000] /dev/input/event6: EV_ABS       ABS_MT_POSITION_Y    000056e0",
            "[ 30.000] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
            // Second finger touches down
            "[ 30.050] /dev/input/event6: EV_ABS       ABS_MT_SLOT          00000001",
            "[ 30.050] /dev/input/event6: EV_ABS       ABS_MT_TRACKING_ID   00000021",
            "[ 30.050] /dev/input/event6: EV_ABS       ABS_MT_POSITION_X    00002780",
            "[ 30.050] /dev/input/event6: EV_ABS       ABS_MT_POSITION_Y    000056e0",
            "[ 30.050] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
            // Primary finger moves and lifts
            "[ 30.100] /dev/input/event6: EV_ABS       ABS_MT_SLOT          00000000",
            "[ 30.100] /dev/input/event6: EV_ABS       ABS_MT_POSITION_X    000017b3",
            "[ 30.100] /dev/input/event6: EV_ABS       ABS_MT_TRACKING_ID   ffffffff",
            "[ 30.100] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
            "[ 30.150] /dev/input/event6: EV_ABS       ABS_MT_SLOT          00000001",
            "[ 30.150] /dev/input/event6: EV_ABS       ABS_MT_TRACKING_ID   ffffffff",
            "[ 30.150] /dev/input/event6: EV_SYN       SYN_REPORT           00000000",
        ).forEachIndexed { idx, line -> tracker.accept(line, uptimeMs = 9_000L + idx * 10L) }

        assertTrue("多指触摸不得误触发单指边缘手势", finished.isEmpty())
    }

    @Test
    fun aspectRatioPreventsVerticalScrollNearEdgeFromMisfiringAsHorizontalSwipe() {
        // 20:9 screen (aspectRatio = 2.2). Thumb scrolls down 200px (dy=0.072) with slight 95px
        // inward drift (dx=-0.075). Without aspectRatio, abs(dx) > abs(dy) misfired as "left"!
        val scroll = requireNotNull(
            GestureClassifier.classify(
                startX = 0.97f,
                startY = 0.45f,
                endX = 0.895f,
                endY = 0.522f,
                rotation = 0,
                durationMs = 260,
                aspectRatio = 2.2f,
            ),
        )
        assertEquals("down", scroll.direction)

        // Top edge downward swipe of 10% screen width (dy=0.045 on 2.2 aspect -> ~10% physical width)
        val topSwipe = requireNotNull(
            GestureClassifier.classify(
                startX = 0.5f,
                startY = 0.02f,
                endX = 0.5f,
                endY = 0.065f,
                rotation = 0,
                durationMs = 200,
                aspectRatio = 2.2f,
            ),
        )
        assertEquals("top", topSwipe.edge)
        assertEquals("down", topSwipe.direction)
        assertTrue("顶边自然下拉物理距离应达到默认阈值: ${topSwipe.distance}", topSwipe.distance >= 9)
    }

    @Test
    fun slowEdgeDragExceedingEdgeMaxDurationDoesNotEmitEdgeGesture() {
        assertTrue(RootInputSource.shouldEmitEdgeGesture(edge = "left", durationMs = 400))
        assertTrue(!RootInputSource.shouldEmitEdgeGesture(edge = "left", durationMs = 2_200))
        assertTrue(!RootInputSource.shouldEmitEdgeGesture(edge = "", durationMs = 200))
    }

    @Test
    fun parsesFirstAbsLineWithSectionPrefixFromRealGeteventOutput() {
        val lines = sequenceOf(
            "add device 3: /dev/input/event2",
            "  name:     \"touchscreen\"",
            "    ABS (0003): ABS_MT_POSITION_X     : value 0, min 0, max 1263, fuzz 0, flat 0, resolution 0",
            "                ABS_MT_POSITION_Y     : value 0, min 0, max 2779, fuzz 0, flat 0, resolution 0",
        )
        val parsed = parseInputRanges(lines)
        val range = requireNotNull(parsed["/dev/input/event2"])
        assertEquals(1263f, range.maxX, 0.01f)
        assertEquals(2779f, range.maxY, 0.01f)
    }
}
