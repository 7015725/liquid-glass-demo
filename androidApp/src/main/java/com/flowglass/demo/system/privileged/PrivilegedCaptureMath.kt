package com.flowglass.demo.system.privileged

/** Pure-JVM capture geometry and grayscale math shared by the privileged daemon and tests. */
internal object PrivilegedCaptureMath {
    data class Cropped(val left: Int, val top: Int, val width: Int, val height: Int)

    fun clampRegion(region: CaptureRegion?, width: Int, height: Int): Cropped {
        if (region == null || width <= 0 || height <= 0) return Cropped(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
        val l = region.left.coerceIn(0, (width - 1).coerceAtLeast(0))
        val t = region.top.coerceIn(0, (height - 1).coerceAtLeast(0))
        val r = region.right.coerceIn(l, (width - 1).coerceAtLeast(0))
        val b = region.bottom.coerceIn(t, (height - 1).coerceAtLeast(0))
        return Cropped(l, t, (r - l + 1).coerceAtLeast(1), (b - t + 1).coerceAtLeast(1))
    }

    fun scaledSize(width: Int, height: Int, scaleDiv: Int): Pair<Int, Int> {
        val div = when (scaleDiv) {
            2, 4 -> scaleDiv
            else -> 1
        }
        return (width / div).coerceAtLeast(1) to (height / div).coerceAtLeast(1)
    }

    /** Converts ARGB int pixels to BT.601 8-bit grayscale bytes. */
    fun argbToGray(pixels: IntArray): ByteArray {
        val out = ByteArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            out[i] = ((77 * r + 150 * g + 29 * b + 128) shr 8).toByte()
        }
        return out
    }
}
