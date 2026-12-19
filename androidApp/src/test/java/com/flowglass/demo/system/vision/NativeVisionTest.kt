package com.flowglass.demo.system.vision

import com.flowglass.engine.ConditionEnvironment
import com.flowglass.engine.Conditions
import com.flowglass.engine.ExecutionLayer
import com.flowglass.engine.RuleComponent
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for Phase 3 vision algorithms, evdev probe parser, and engine conditions. */
class NativeVisionTest {

    @Test
    fun findMultiColorMatchesAnchorAndRelativeOffsets() {
        val w = 16
        val h = 16
        val rgba = ByteArray(w * h * 4)
        fun setPixel(x: Int, y: Int, r: Int, g: Int, b: Int) {
            val idx = (y * w + x) * 4
            rgba[idx] = r.toByte()
            rgba[idx + 1] = g.toByte()
            rgba[idx + 2] = b.toByte()
            rgba[idx + 3] = 0xFF.toByte()
        }
        // Decoy anchor without matching relative pixel
        setPixel(2, 2, 0xFF, 0x00, 0x00)
        // True anchor + relative pixel at (+3, +2)
        setPixel(7, 8, 0xFD, 0x02, 0x01)
        setPixel(10, 10, 0x10, 0x80, 0xF0)

        val match = NativeVision.findMultiColor(
            rgba = rgba,
            width = w,
            height = h,
            targetRgb = 0xFF0000,
            tolerance = 8,
            relativePoints = listOf(RelativeColorPoint(3, 2, 0x1080F0)),
        )
        assertNotNull(match)
        assertEquals(7, match!!.x)
        assertEquals(8, match.y)

        val miss = NativeVision.findMultiColor(
            rgba = rgba,
            width = w,
            height = h,
            targetRgb = 0xFF0000,
            tolerance = 8,
            relativePoints = listOf(RelativeColorPoint(3, 2, 0x00FF00)),
        )
        assertNull(miss)
    }

    @Test
    fun findTemplateLocatesEmbeddedPatternAccuratelyAndRejectsUnrelatedImage() {
        val sW = 48
        val sH = 48
        val tW = 12
        val tH = 12
        val screen = ByteArray(sW * sH * 4) { 20 }
        val tmpl = ByteArray(tW * tH * 4)
        for (ty in 0 until tH) {
            for (tx in 0 until tW) {
                val luma = ((tx * 19 + ty * 31) % 220 + 20) and 0xFF
                val tIdx = (ty * tW + tx) * 4
                tmpl[tIdx] = luma.toByte()
                tmpl[tIdx + 1] = luma.toByte()
                tmpl[tIdx + 2] = luma.toByte()
                tmpl[tIdx + 3] = 0xFF.toByte()

                val sx = 17 + tx
                val sy = 21 + ty
                val sIdx = (sy * sW + sx) * 4
                screen[sIdx] = luma.toByte()
                screen[sIdx + 1] = luma.toByte()
                screen[sIdx + 2] = luma.toByte()
                screen[sIdx + 3] = 0xFF.toByte()
            }
        }

        val hit = NativeVision.findTemplate(screen, sW, sH, tmpl, tW, tH, threshold = 0.95)
        assertTrue("expected match, got $hit", hit.found)
        assertEquals(17, hit.x)
        assertEquals(21, hit.y)
        assertTrue(hit.score >= 0.99)

        val blank = ByteArray(sW * sH * 4) { 40 }
        val miss = NativeVision.findTemplate(blank, sW, sH, tmpl, tW, tH, threshold = 0.85)
        assertFalse(miss.found)
    }

    @Test
    fun regionDiffRatioDistinguishesStaticAndChangedFrames() {
        val w = 10
        val h = 10
        val a = ByteArray(w * h * 4) { 100 }
        val b = a.copyOf()
        assertEquals(0.0, NativeVision.regionDiffRatio(a, b, w, h), 0.0001)

        // Modify 20 of 100 pixels -> 0.20 diff ratio
        for (p in 0 until 20) {
            b[p * 4] = 200.toByte()
        }
        assertEquals(0.20, NativeVision.regionDiffRatio(a, b, w, h), 0.01)
    }

    @Test
    fun rgbaToGrayAndCropScaleProduceExpectedLumaAndDimensions() {
        val w = 8
        val h = 8
        val rgba = ByteArray(w * h * 4) { i ->
            when (i % 4) {
                0 -> 0xFF.toByte() // R
                1 -> 0x00.toByte() // G
                2 -> 0x00.toByte() // B
                else -> 0xFF.toByte()
            }
        }
        val gray = NativeVision.rgbaToGray(rgba, w, h)
        assertEquals(w * h, gray.size)
        // Pure red luma ~= 76/77 under BT.601 rounding.
        val luma = gray[0].toInt() and 0xFF
        assertTrue("pure red luma expected in 75..77, got $luma", luma in 75..77)

        val scaled = NativeVision.cropScaleRgba(
            rgba = rgba,
            srcWidth = w,
            srcHeight = h,
            left = 2,
            top = 2,
            cropWidth = 4,
            cropHeight = 4,
            dstWidth = 2,
            dstHeight = 2,
        )
        assertEquals(2 * 2 * 4, scaled.size)
        assertEquals(0xFF.toByte(), scaled[0])
        assertEquals(0x00.toByte(), scaled[1])
        assertEquals(0xFF.toByte(), scaled[3])
    }

    @Test
    fun findTemplateUsesPyramidCoarseSearchOnLargeFrame() {
        val sW = 160
        val sH = 160
        val tW = 32
        val tH = 32
        val screen = ByteArray(sW * sH * 4) { 24 }
        val tmpl = ByteArray(tW * tH * 4)
        for (ty in 0 until tH) {
            for (tx in 0 until tW) {
                val luma = (((tx * 7) xor (ty * 13)) % 200 + 30) and 0xFF
                val tIdx = (ty * tW + tx) * 4
                tmpl[tIdx] = luma.toByte()
                tmpl[tIdx + 1] = luma.toByte()
                tmpl[tIdx + 2] = luma.toByte()
                tmpl[tIdx + 3] = 0xFF.toByte()

                val sx = 91 + tx
                val sy = 57 + ty
                val sIdx = (sy * sW + sx) * 4
                screen[sIdx] = luma.toByte()
                screen[sIdx + 1] = luma.toByte()
                screen[sIdx + 2] = luma.toByte()
                screen[sIdx + 3] = 0xFF.toByte()
            }
        }
        val hit = NativeVision.findTemplate(screen, sW, sH, tmpl, tW, tH, threshold = 0.95)
        assertTrue("expected pyramid match, got $hit", hit.found)
        assertEquals(91, hit.x)
        assertEquals(57, hit.y)
        assertTrue(hit.score >= 0.99)
    }

    @Test
    fun grayDiffRatioMatchesChangedPixelFraction() {
        val a = ByteArray(16) { 100 }
        val b = a.copyOf()
        assertEquals(0.0, com.flowglass.demo.system.vision.ScreenVisionActions.grayDiffRatio(a, b, 4, 4), 0.0001)
        for (i in 0 until 4) b[i] = 160.toByte()
        assertEquals(0.25, com.flowglass.demo.system.vision.ScreenVisionActions.grayDiffRatio(a, b, 4, 4, channelThreshold = 12), 0.0001)
    }

    @Test
    fun nativeInputBridgeParsesEvdevTouchProbeLines() {
        val parsed = NativeInputBridge.parseTouchProbeLines(
            """
            /dev/input/event2|0|1079|0|2399
            bad-line
            /dev/input/event5|10|10|0|100
            """.trimIndent(),
        )
        assertEquals(1, parsed.size)
        val range = parsed["/dev/input/event2"]
        assertNotNull(range)
        assertEquals(1079f, range!!.maxX, 0.01f)
        assertEquals(2399f, range.maxY, 0.01f)
    }

    @Test
    fun engineEvaluatesVisionConditionsViaEnvironment() {
        val env = object : ConditionEnvironment {
            override fun zoneOffsetMinutes(atEpochMs: Long) = 480
            override fun batteryPercent() = 80
            override fun isCharging() = false
            override fun isScreenOn() = true
            override fun screenImageExists(templatePath: String, threshold: Double, regionRaw: String, layer: ExecutionLayer?) =
                templatePath.endsWith("ok.png") && threshold <= 0.9
            override fun screenRegionStable(intervalMs: Long, maxDiffPercent: Int, regionRaw: String, layer: ExecutionLayer?) =
                intervalMs == 500L && maxDiffPercent == 3
        }

        val imgOk = Conditions.evaluate(
            RuleComponent(
                type = "condition.screen_image_exists",
                params = mapOf(
                    "templatePath" to JsonPrimitive("/tmp/ok.png"),
                    "threshold" to JsonPrimitive(85),
                ),
            ),
            nowEpochMs = 0L,
            environment = env,
        )
        assertTrue(imgOk)

        val stableOk = Conditions.evaluate(
            RuleComponent(
                type = "condition.screen_region_stable",
                params = mapOf(
                    "intervalMs" to JsonPrimitive(500),
                    "maxDiffPercent" to JsonPrimitive(3),
                ),
            ),
            nowEpochMs = 0L,
            environment = env,
        )
        assertTrue(stableOk)
    }
}
