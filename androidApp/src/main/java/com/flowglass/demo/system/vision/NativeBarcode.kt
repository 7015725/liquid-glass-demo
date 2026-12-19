package com.flowglass.demo.system.vision

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.Result
import com.google.zxing.common.HybridBinarizer
import kotlin.math.roundToInt

internal data class DecodedBarcode(
    val text: String,
    val format: String,
    val centerX: Int,
    val centerY: Int,
)

/**
 * Native zxing-cpp barcode decoder (`libflowglass_barcode.so`) with automatic fallback to
 * pure-Java ZXing Core for host JVM / Robolectric unit tests.
 */
internal object NativeBarcode {
    private const val FIELD_SEP = '\u001F'

    val isNativeLoaded: Boolean = runCatching {
        System.loadLibrary("flowglass_barcode")
        true
    }.getOrDefault(false)

    fun decodeRgba(
        rgba: ByteArray,
        width: Int,
        height: Int,
        tryHarder: Boolean = true,
        tryRotate: Boolean = true,
        tryInvert: Boolean = true,
        maxSymbols: Int = 8,
    ): List<DecodedBarcode> {
        if (width <= 0 || height <= 0 || rgba.size < width * height * 4) return emptyList()
        if (isNativeLoaded) {
            val raw = runCatching {
                nativeDecodeRgba(
                    rgba = rgba,
                    width = width,
                    height = height,
                    tryHarder = tryHarder,
                    tryRotate = tryRotate,
                    tryInvert = tryInvert,
                    maxSymbols = maxSymbols.coerceIn(1, 32),
                )
            }.getOrNull()
            if (raw != null) {
                return parseNativeRecords(raw)
            }
        }
        return decodeRgbaJavaFallback(
            rgba = rgba,
            width = width,
            height = height,
            tryHarder = tryHarder,
            tryRotate = tryRotate,
            tryInvert = tryInvert,
        )
    }

    internal fun parseNativeRecords(records: Array<ByteArray>): List<DecodedBarcode> {
        if (records.isEmpty()) return emptyList()
        val out = ArrayList<DecodedBarcode>(records.size)
        for (bytes in records) {
            val line = String(bytes, Charsets.UTF_8)
            val p1 = line.indexOf(FIELD_SEP)
            if (p1 < 0) continue
            val p2 = line.indexOf(FIELD_SEP, p1 + 1)
            if (p2 < 0) continue
            val p3 = line.indexOf(FIELD_SEP, p2 + 1)
            if (p3 < 0) continue
            val format = normalizeFormat(line.substring(0, p1))
            val cx = line.substring(p1 + 1, p2).toIntOrNull() ?: -1
            val cy = line.substring(p2 + 1, p3).toIntOrNull() ?: -1
            val text = line.substring(p3 + 1)
            out.add(DecodedBarcode(text = text, format = format, centerX = cx, centerY = cy))
        }
        return out
    }

    /** Unifies zxing-cpp (`EAN-13`, `QRCode`) and ZXing Core (`EAN_13`, `QR_CODE`) format names. */
    internal fun normalizeFormat(raw: String): String {
        val compact = raw.replace("-", "").replace("_", "").lowercase()
        return when (compact) {
            "qrcode" -> "QR_CODE"
            "microqrcode" -> "MICRO_QR_CODE"
            "rmqrcode" -> "RMQR_CODE"
            "ean8" -> "EAN_8"
            "ean13" -> "EAN_13"
            "upca" -> "UPC_A"
            "upce" -> "UPC_E"
            "code128" -> "CODE_128"
            "code39" -> "CODE_39"
            "code93" -> "CODE_93"
            "codabar" -> "CODABAR"
            "itf" -> "ITF"
            "databar" -> "RSS_14"
            "databarexpanded" -> "RSS_EXPANDED"
            "databarlimited" -> "DATA_BAR_LIMITED"
            "dxfilmedge" -> "DX_FILM_EDGE"
            "pdf417" -> "PDF_417"
            "maxicode" -> "MAXICODE"
            "datamatrix" -> "DATA_MATRIX"
            "aztec" -> "AZTEC"
            else -> raw.uppercase().replace('-', '_')
        }
    }

    internal fun decodeRgbaJavaFallback(
        rgba: ByteArray,
        width: Int,
        height: Int,
        tryHarder: Boolean = true,
        tryRotate: Boolean = true,
        tryInvert: Boolean = true,
    ): List<DecodedBarcode> {
        val pixels = IntArray(width * height) { i ->
            val p = i * 4
            val r = rgba[p].toInt() and 0xFF
            val g = rgba[p + 1].toInt() and 0xFF
            val b = rgba[p + 2].toInt() and 0xFF
            val a = rgba[p + 3].toInt() and 0xFF
            (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        val baseSource: LuminanceSource = RGBLuminanceSource(width, height, pixels)
        val hints = HashMap<DecodeHintType, Any>().apply {
            put(DecodeHintType.CHARACTER_SET, "UTF-8")
            if (tryHarder) put(DecodeHintType.TRY_HARDER, java.lang.Boolean.TRUE)
        }
        val reader = MultiFormatReader()

        fun attempt(source: LuminanceSource, rotatedSteps: Int): DecodedBarcode? {
            val result: Result = runCatching {
                reader.decode(BinaryBitmap(HybridBinarizer(source)), hints)
            }.getOrNull() ?: return null
            val pts = result.resultPoints.orEmpty().filterNotNull()
            val (rx, ry) = if (pts.isNotEmpty()) {
                val avgX = pts.map { it.x }.average().roundToInt()
                val avgY = pts.map { it.y }.average().roundToInt()
                unrotatePoint(avgX, avgY, width, height, rotatedSteps)
            } else {
                width / 2 to height / 2
            }
            return DecodedBarcode(
                text = result.text.orEmpty(),
                format = normalizeFormat(result.barcodeFormat?.name ?: "QR_CODE"),
                centerX = rx,
                centerY = ry,
            )
        }

        val candidates = ArrayList<Pair<LuminanceSource, Int>>()
        candidates.add(baseSource to 0)
        if (tryInvert) candidates.add(baseSource.invert() to 0)
        if (tryRotate && baseSource.isRotateSupported) {
            var current = baseSource
            for (step in 1..3) {
                current = current.rotateCounterClockwise()
                candidates.add(current to step)
                if (tryInvert) candidates.add(current.invert() to step)
            }
        }
        for ((src, rot) in candidates) {
            attempt(src, rot)?.let { return listOf(it) }
        }
        return emptyList()
    }

    /** Maps coordinates from a counter-clockwise rotated image back to the original frame. */
    private fun unrotatePoint(x: Int, y: Int, origW: Int, origH: Int, ccwSteps: Int): Pair<Int, Int> =
        when (ccwSteps and 3) {
            1 -> (origW - 1 - y) to x
            2 -> (origW - 1 - x) to (origH - 1 - y)
            3 -> y to (origH - 1 - x)
            else -> x to y
        }

    @JvmStatic
    private external fun nativeDecodeRgba(
        rgba: ByteArray,
        width: Int,
        height: Int,
        tryHarder: Boolean,
        tryRotate: Boolean,
        tryInvert: Boolean,
        maxSymbols: Int,
    ): Array<ByteArray>?
}
