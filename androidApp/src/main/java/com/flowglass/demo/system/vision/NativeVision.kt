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
 * High-speed C++17 + libyuv NEON screen vision engine (`libflowglass_vision.so`) with identical
 * pure-Kotlin fallbacks for host JVM unit tests and non-native fallback paths.
 */
internal object NativeVision {
    val isNativeLoaded: Boolean = runCatching {
        System.loadLibrary("flowglass_vision")
        true
    }.getOrDefault(false)

    /** Converts packed RGBA_8888 bytes (`width * height * 4`) to 8-bit grayscale (`width * height`). */
    fun rgbaToGray(
        rgba: ByteArray,
        width: Int,
        height: Int,
    ): ByteArray {
        if (width <= 0 || height <= 0 || rgba.size < width * height * 4) return ByteArray(0)
        if (isNativeLoaded) {
            nativeRgbaToGray(rgba, width, height)?.let { return it }
        }
        return rgbaToGrayKotlin(rgba, width, height)
    }

    /** Crops `[left, top, left + cropWidth, top + cropHeight)` and scales to `dstWidth × dstHeight` RGBA. */
    fun cropScaleRgba(
        rgba: ByteArray,
        srcWidth: Int,
        srcHeight: Int,
        left: Int,
        top: Int,
        cropWidth: Int,
        cropHeight: Int,
        dstWidth: Int,
        dstHeight: Int,
    ): ByteArray {
        if (srcWidth <= 0 || srcHeight <= 0 || cropWidth <= 0 || cropHeight <= 0 ||
            dstWidth <= 0 || dstHeight <= 0 ||
            left < 0 || top < 0 || left + cropWidth > srcWidth || top + cropHeight > srcHeight ||
            rgba.size < srcWidth * srcHeight * 4
        ) {
            return ByteArray(0)
        }
        if (isNativeLoaded) {
            nativeCropScaleRgba(
                rgba, srcWidth, srcHeight, left, top, cropWidth, cropHeight, dstWidth, dstHeight,
            )?.let { return it }
        }
        return cropScaleRgbaKotlin(
            rgba, srcWidth, srcHeight, left, top, cropWidth, cropHeight, dstWidth, dstHeight,
        )
    }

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

    internal fun rgbaToGrayKotlin(
        rgba: ByteArray,
        width: Int,
        height: Int,
    ): ByteArray {
        val total = width * height
        val out = ByteArray(total)
        for (i in 0 until total) {
            val p = i * 4
            val r = rgba[p].toInt() and 0xFF
            val g = rgba[p + 1].toInt() and 0xFF
            val b = rgba[p + 2].toInt() and 0xFF
            out[i] = ((77 * r + 150 * g + 29 * b + 128) shr 8).coerceIn(0, 255).toByte()
        }
        return out
    }

    internal fun cropScaleRgbaKotlin(
        rgba: ByteArray,
        srcWidth: Int,
        srcHeight: Int,
        left: Int,
        top: Int,
        cropWidth: Int,
        cropHeight: Int,
        dstWidth: Int,
        dstHeight: Int,
    ): ByteArray {
        val out = ByteArray(dstWidth * dstHeight * 4)
        if (cropWidth == dstWidth && cropHeight == dstHeight) {
            for (y in 0 until dstHeight) {
                val srcOff = ((top + y) * srcWidth + left) * 4
                val dstOff = y * dstWidth * 4
                System.arraycopy(rgba, srcOff, out, dstOff, dstWidth * 4)
            }
            return out
        }
        val scaleX = cropWidth.toDouble() / dstWidth.toDouble()
        val scaleY = cropHeight.toDouble() / dstHeight.toDouble()
        for (dy in 0 until dstHeight) {
            val sy = (top + ((dy + 0.5) * scaleY).toInt()).coerceIn(top, top + cropHeight - 1)
            val srcRow = sy * srcWidth * 4
            val dstRow = dy * dstWidth * 4
            for (dx in 0 until dstWidth) {
                val sx = (left + ((dx + 0.5) * scaleX).toInt()).coerceIn(left, left + cropWidth - 1)
                val sIdx = srcRow + sx * 4
                val dIdx = dstRow + dx * 4
                out[dIdx] = rgba[sIdx]
                out[dIdx + 1] = rgba[sIdx + 1]
                out[dIdx + 2] = rgba[sIdx + 2]
                out[dIdx + 3] = rgba[sIdx + 3]
            }
        }
        return out
    }

    private fun boxDownsampleGray(gray: IntArray, w: Int, h: Int, scale: Int): Pair<IntArray, Pair<Int, Int>> {
        val dw = max(1, w / scale)
        val dh = max(1, h / scale)
        val out = IntArray(dw * dh)
        for (dy in 0 until dh) {
            val sy0 = dy * scale
            val sy1 = min(h, sy0 + scale)
            for (dx in 0 until dw) {
                val sx0 = dx * scale
                val sx1 = min(w, sx0 + scale)
                var sum = 0
                var cnt = 0
                for (sy in sy0 until sy1) {
                    val row = sy * w
                    for (sx in sx0 until sx1) {
                        sum += gray[row + sx]
                        cnt++
                    }
                }
                out[dy * dw + dx] = if (cnt > 0) sum / cnt else 0
            }
        }
        return out to (dw to dh)
    }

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

        val roiW = (r - l) + tW
        val roiH = (b - t) + tH
        val roiGray = IntArray(roiW * roiH)
        for (ry in 0 until roiH) {
            val srcRow = (t + ry) * sW + l
            val dstRow = ry * roiW
            for (rx in 0 until roiW) {
                val p = (srcRow + rx) * 4
                roiGray[dstRow + rx] = (
                    77 * (screenRgba[p].toInt() and 0xFF) +
                        150 * (screenRgba[p + 1].toInt() and 0xFF) +
                        29 * (screenRgba[p + 2].toInt() and 0xFF) + 128
                    ) shr 8
            }
        }
        val tmplGray = IntArray(tW * tH) { i ->
            val p = i * 4
            (
                77 * (tmplRgba[p].toInt() and 0xFF) +
                    150 * (tmplRgba[p + 1].toInt() and 0xFF) +
                    29 * (tmplRgba[p + 2].toInt() and 0xFF) + 128
                ) shr 8
        }

        fun zncc(src: IntArray, sw: Int, ox: Int, oy: Int, tmpl: IntArray, tw: Int, th: Int, step: Int): Double {
            var sumS = 0.0
            var sumT = 0.0
            var sumSS = 0.0
            var sumTT = 0.0
            var sumST = 0.0
            var count = 0
            var ty = 0
            while (ty < th) {
                val sRow = (oy + ty) * sw + ox
                val tRow = ty * tw
                var tx = 0
                while (tx < tw) {
                    val s = src[sRow + tx].toDouble()
                    val tv = tmpl[tRow + tx].toDouble()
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

        data class Cand(val x: Int, val y: Int, val score: Double)
        val candidates = ArrayList<Cand>(9)
        fun pushCand(x: Int, y: Int, sc: Double) {
            if (candidates.size < 8 || sc > candidates.last().score) {
                candidates.add(Cand(x, y, sc))
                candidates.sortByDescending { it.score }
                if (candidates.size > 8) candidates.removeAt(candidates.lastIndex)
            }
        }

        val maxOx = roiW - tW
        val maxOy = roiH - tH
        val pyrScale = when {
            tW >= 48 && tH >= 48 && roiW >= 96 && roiH >= 96 -> 4
            tW >= 24 && tH >= 24 && roiW >= 48 && roiH >= 48 -> 2
            else -> 1
        }
        var refineRadius = pyrScale
        if (pyrScale > 1) {
            val (pRoi, pRoiDim) = boxDownsampleGray(roiGray, roiW, roiH, pyrScale)
            val (pTmpl, pTmplDim) = boxDownsampleGray(tmplGray, tW, tH, pyrScale)
            val (pRoiW, pRoiH) = pRoiDim
            val (pTW, pTH) = pTmplDim
            if (pTW <= pRoiW && pTH <= pRoiH) {
                for (py in 0..(pRoiH - pTH)) {
                    for (px in 0..(pRoiW - pTW)) {
                        val sc = zncc(pRoi, pRoiW, px, py, pTmpl, pTW, pTH, 1)
                        pushCand(px * pyrScale, py * pyrScale, sc)
                    }
                }
                refineRadius = pyrScale + 1
            }
        }
        if (candidates.isEmpty()) {
            val coarseStride = if (tW >= 12 && tH >= 12) 2 else 1
            refineRadius = coarseStride
            var oy = 0
            while (oy <= maxOy) {
                var ox = 0
                while (ox <= maxOx) {
                    val sc = zncc(roiGray, roiW, ox, oy, tmplGray, tW, tH, 1)
                    pushCand(ox, oy, sc)
                    ox += coarseStride
                }
                oy += coarseStride
            }
        }

        var bestScore = -1.0
        var bestOx = -1
        var bestOy = -1
        for (c in candidates) {
            val fx0 = max(0, c.x - refineRadius)
            val fy0 = max(0, c.y - refineRadius)
            val fx1 = min(maxOx, c.x + refineRadius)
            val fy1 = min(maxOy, c.y + refineRadius)
            for (fy in fy0..fy1) {
                for (fx in fx0..fx1) {
                    val sc = zncc(roiGray, roiW, fx, fy, tmplGray, tW, tH, 1)
                    if (sc > bestScore) {
                        bestScore = sc
                        bestOx = fx
                        bestOy = fy
                    }
                }
            }
        }
        val roundedScore = if (bestScore > 0.0) (bestScore * 1000.0).roundToLong() / 1000.0 else 0.0
        return if (bestScore >= threshold && bestOx >= 0 && bestOy >= 0) {
            TemplateMatchResult(true, l + bestOx, t + bestOy, roundedScore)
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
    private external fun nativeRgbaToGray(
        rgba: ByteArray,
        width: Int,
        height: Int,
    ): ByteArray?

    @JvmStatic
    private external fun nativeCropScaleRgba(
        rgba: ByteArray,
        srcW: Int,
        srcH: Int,
        left: Int,
        top: Int,
        cropW: Int,
        cropH: Int,
        dstW: Int,
        dstH: Int,
    ): ByteArray?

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
