package com.flowglass.demo.system.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt

internal data class RelativeColorPoint(val dx: Int, val dy: Int, val rgb: Int)

internal data class ColorMatchCoord(val x: Int, val y: Int)

internal data class TemplateMatchResult(
    val found: Boolean,
    val x: Int,
    val y: Int,
    val score: Double,
)

/**
 * High-speed C++17 screen vision engine (`libflowglass_vision.so`) with identical pure-Kotlin
 * fallbacks for host JVM unit tests and non-native fallback paths.
 */
internal object NativeVision {
    val isNativeLoaded: Boolean = runCatching {
        System.loadLibrary("flowglass_vision")
        true
    }.getOrDefault(false)

    fun findMultiColor(
        rgba: ByteArray,
        width: Int,
        height: Int,
        left: Int = 0,
        top: Int = 0,
        right: Int = width - 1,
        bottom: Int = height - 1,
        targetRgb: Int,
        tolerance: Int,
        relativePoints: List<RelativeColorPoint> = emptyList(),
        step: Int = 1,
    ): ColorMatchCoord? {
        if (width <= 0 || height <= 0 || rgba.size < width * height * 4) return null
        val relArray = if (relativePoints.isEmpty()) {
            null
        } else {
            IntArray(relativePoints.size * 3).also { arr ->
                relativePoints.forEachIndexed { idx, p ->
                    arr[idx * 3] = p.dx
                    arr[idx * 3 + 1] = p.dy
                    arr[idx * 3 + 2] = p.rgb
                }
            }
        }
        if (isNativeLoaded) {
            val packed = nativeFindMultiColor(
                rgba, width, height, left, top, right, bottom, targetRgb, tolerance, relArray, step,
            )
            if (packed < 0L) return null
            val x = (packed ushr 32).toInt()
            val y = (packed and 0xFFFFFFFFL).toInt()
            return ColorMatchCoord(x, y)
        }
        return findMultiColorKotlin(
            rgba, width, height, left, top, right, bottom, targetRgb, tolerance, relativePoints, step,
        )
    }

    fun findTemplate(
        screenRgba: ByteArray,
        screenWidth: Int,
        screenHeight: Int,
        templateRgba: ByteArray,
        templateWidth: Int,
        templateHeight: Int,
        left: Int = 0,
        top: Int = 0,
        right: Int = screenWidth - 1,
        bottom: Int = screenHeight - 1,
        threshold: Double = 0.85,
    ): TemplateMatchResult {
        if (screenWidth <= 0 || screenHeight <= 0 || templateWidth <= 0 || templateHeight <= 0 ||
            templateWidth > screenWidth || templateHeight > screenHeight
        ) {
            return TemplateMatchResult(false, -1, -1, 0.0)
        }
        val clampedThreshold = threshold.coerceIn(0.1, 1.0)
        if (isNativeLoaded) {
            val raw = nativeFindTemplate(
                screenRgba, screenWidth, screenHeight,
                templateRgba, templateWidth, templateHeight,
                left, top, right, bottom, clampedThreshold,
            )
            if (raw.size >= 4) {
                return TemplateMatchResult(
                    found = raw[0] == 1L,
                    x = raw[1].toInt(),
                    y = raw[2].toInt(),
                    score = raw[3].toDouble() / 1000.0,
                )
            }
        }
        return findTemplateKotlin(
            screenRgba, screenWidth, screenHeight,
            templateRgba, templateWidth, templateHeight,
            left, top, right, bottom, clampedThreshold,
        )
    }

    /** Returns the fraction of changed pixels in `[0.0, 1.0]`. */
    fun regionDiffRatio(
        rgbaA: ByteArray,
        rgbaB: ByteArray,
        width: Int,
        height: Int,
        channelThreshold: Int = 12,
    ): Double {
        if (width <= 0 || height <= 0) return 1.0
        val expected = width * height * 4
        if (rgbaA.size < expected || rgbaB.size < expected) return 1.0
        if (isNativeLoaded) {
            return nativeRegionDiffPermille(rgbaA, rgbaB, width, height, channelThreshold)
                .coerceIn(0, 1000) / 1000.0
        }
        return regionDiffPermilleKotlin(rgbaA, rgbaB, width, height, channelThreshold) / 1000.0
    }

    // ── Pure Kotlin fallbacks (identical semantics for host JVM tests) ────

    internal fun findMultiColorKotlin(
        rgba: ByteArray,
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        targetRgb: Int,
        tolerance: Int,
        relativePoints: List<RelativeColorPoint>,
        step: Int,
    ): ColorMatchCoord? {
        val l = left.coerceIn(0, width - 1)
        val t = top.coerceIn(0, height - 1)
        val r = right.coerceIn(l, width - 1)
        val b = bottom.coerceIn(t, height - 1)
        val tol = tolerance.coerceIn(0, 255)
        val stride = step.coerceAtLeast(1)

        fun matchesAt(px: Int, py: Int, rgb: Int): Boolean {
            val idx = (py * width + px) * 4
            val cr = rgba[idx].toInt() and 0xFF
            val cg = rgba[idx + 1].toInt() and 0xFF
            val cb = rgba[idx + 2].toInt() and 0xFF
            return abs(cr - ((rgb shr 16) and 0xFF)) <= tol &&
                abs(cg - ((rgb shr 8) and 0xFF)) <= tol &&
                abs(cb - (rgb and 0xFF)) <= tol
        }

        for (y in t..b step stride) {
            for (x in l..r step stride) {
                if (!matchesAt(x, y, targetRgb)) continue
                var allOk = true
                for (rel in relativePoints) {
                    val rx = x + rel.dx
                    val ry = y + rel.dy
                    if (rx !in 0 until width || ry !in 0 until height || !matchesAt(rx, ry, rel.rgb)) {
                        allOk = false
                        break
                    }
                }
                if (allOk) return ColorMatchCoord(x, y)
            }
        }
        return null
    }

    internal fun findTemplateKotlin(
        screenRgba: ByteArray,
        sW: Int,
        sH: Int,
        tmplRgba: ByteArray,
        tW: Int,
        tH: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        threshold: Double,
    ): TemplateMatchResult {
        val l = left.coerceIn(0, sW - tW)
        val t = top.coerceIn(0, sH - tH)
        val r = (right - tW + 1).coerceIn(l, sW - tW)
        val b = (bottom - tH + 1).coerceIn(t, sH - tH)

        val scrGray = IntArray(sW * sH) { i ->
            val p = i * 4
            (77 * (screenRgba[p].toInt() and 0xFF) +
                150 * (screenRgba[p + 1].toInt() and 0xFF) +
                29 * (screenRgba[p + 2].toInt() and 0xFF)) shr 8
        }
        val tmplGray = IntArray(tW * tH) { i ->
            val p = i * 4
            (77 * (tmplRgba[p].toInt() and 0xFF) +
                150 * (tmplRgba[p + 1].toInt() and 0xFF) +
                29 * (tmplRgba[p + 2].toInt() and 0xFF)) shr 8
        }

        fun zncc(ox: Int, oy: Int, step: Int): Double {
            var sumS = 0.0
            var sumT = 0.0
            var sumSS = 0.0
            var sumTT = 0.0
            var sumST = 0.0
            var count = 0
            var ty = 0
            while (ty < tH) {
                val sRow = (oy + ty) * sW + ox
                val tRow = ty * tW
                var tx = 0
                while (tx < tW) {
                    val s = scrGray[sRow + tx].toDouble()
                    val tv = tmplGray[tRow + tx].toDouble()
                    sumS += s
                    sumT += tv
                    sumSS += s * s
                    sumTT += tv * tv
                    sumST += s * tv
                    count++
                    tx += step
                }
                ty += step
            }
            if (count <= 0) return 0.0
            val meanS = sumS / count
            val meanT = sumT / count
            val varS = sumSS - count * meanS * meanS
            val varT = sumTT - count * meanT * meanT
            if (varS <= 1e-6 && varT <= 1e-6) {
                return max(0.0, 1.0 - abs(meanS - meanT) / 255.0)
            }
            if (varS <= 1e-6 || varT <= 1e-6) return 0.0
            val cov = sumST - count * meanS * meanT
            return (cov / sqrt(varS * varT)).coerceIn(0.0, 1.0)
        }

        val coarseStride = if (tW >= 24 && tH >= 24) 4 else if (tW >= 12 && tH >= 12) 2 else 1
        val tmplSampleStep = if (tW >= 32 && tH >= 32) 2 else 1

        data class Cand(val x: Int, val y: Int, val score: Double)
        val candidates = ArrayList<Cand>(9)
        var y = t
        while (y <= b) {
            var x = l
            while (x <= r) {
                val sc = zncc(x, y, tmplSampleStep)
                if (candidates.size < 8 || sc > candidates.last().score) {
                    candidates.add(Cand(x, y, sc))
                    candidates.sortByDescending { it.score }
                    if (candidates.size > 8) candidates.removeAt(candidates.lastIndex)
                }
                x += coarseStride
            }
            y += coarseStride
        }

        var bestScore = -1.0
        var bestX = -1
        var bestY = -1
        for (c in candidates) {
            val fx0 = max(l, c.x - coarseStride)
            val fy0 = max(t, c.y - coarseStride)
            val fx1 = min(r, c.x + coarseStride)
            val fy1 = min(b, c.y + coarseStride)
            for (fy in fy0..fy1) {
                for (fx in fx0..fx1) {
                    val sc = zncc(fx, fy, 1)
                    if (sc > bestScore) {
                        bestScore = sc
                        bestX = fx
                        bestY = fy
                    }
                }
            }
        }
        val roundedScore = if (bestScore > 0.0) (bestScore * 1000.0).roundToLong() / 1000.0 else 0.0
        return if (bestScore >= threshold && bestX >= 0 && bestY >= 0) {
            TemplateMatchResult(true, bestX, bestY, roundedScore)
        } else {
            TemplateMatchResult(false, -1, -1, roundedScore)
        }
    }

    internal fun regionDiffPermilleKotlin(
        rgbaA: ByteArray,
        rgbaB: ByteArray,
        width: Int,
        height: Int,
        channelThreshold: Int,
    ): Int {
        val tol = channelThreshold.coerceIn(1, 255)
        val total = width.toLong() * height.toLong()
        val step = if (total > 250_000L) 4 else if (total > 60_000L) 2 else 1
        var sampled = 0L
        var changed = 0L
        var y = 0
        while (y < height) {
            val row = y * width * 4
            var x = 0
            while (x < width) {
                val idx = row + x * 4
                val dr = abs((rgbaA[idx].toInt() and 0xFF) - (rgbaB[idx].toInt() and 0xFF))
                val dg = abs((rgbaA[idx + 1].toInt() and 0xFF) - (rgbaB[idx + 1].toInt() and 0xFF))
                val db = abs((rgbaA[idx + 2].toInt() and 0xFF) - (rgbaB[idx + 2].toInt() and 0xFF))
                if (dr > tol || dg > tol || db > tol) changed++
                sampled++
                x += step
            }
            y += step
        }
        if (sampled <= 0L) return 0
        return ((changed * 1000L) / sampled).toInt()
    }

    @JvmStatic
    private external fun nativeFindMultiColor(
        rgba: ByteArray,
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        targetRgb: Int,
        tolerance: Int,
        relOffsets: IntArray?,
        step: Int,
    ): Long

    @JvmStatic
    private external fun nativeFindTemplate(
        screenRgba: ByteArray,
        sW: Int,
        sH: Int,
        tmplRgba: ByteArray,
        tW: Int,
        tH: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        threshold: Double,
    ): LongArray

    @JvmStatic
    private external fun nativeRegionDiffPermille(
        rgbaA: ByteArray,
        rgbaB: ByteArray,
        width: Int,
        height: Int,
        channelThreshold: Int,
    ): Int
}
