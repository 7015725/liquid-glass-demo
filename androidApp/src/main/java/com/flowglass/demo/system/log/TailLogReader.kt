package com.flowglass.demo.system.log

import java.io.File
import java.io.RandomAccessFile

internal data class LogLineItem(
    val text: String,
    val level: DiagnosticLevel? = null,
    val httpEntry: HttpLogEntry? = null,
)

internal data class TailReadResult(
    val lines: List<LogLineItem>,
    val fileBytes: Long,
    val truncated: Boolean,
)

internal object TailLogReader {
    const val DEFAULT_MAX_LINES = 500
    const val DEFAULT_MAX_BYTES = 512 * 1024 // 512 KiB
    private val lineLevelRegex = Regex("^\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3}\\s+([VDIWE])/")

    fun readTail(
        file: File,
        maxLines: Int = DEFAULT_MAX_LINES,
        maxBytes: Int = DEFAULT_MAX_BYTES,
    ): TailReadResult {
        if (!file.isFile) {
            return TailReadResult(emptyList(), fileBytes = 0L, truncated = false)
        }
        val length = file.length()
        if (length <= 0L) {
            return TailReadResult(emptyList(), fileBytes = 0L, truncated = false)
        }
        val safeMaxLines = maxLines.coerceAtLeast(1)
        val safeMaxBytes = maxBytes.coerceAtLeast(1_024)
        val bytesToRead = minOf(length, safeMaxBytes.toLong()).toInt()
        val startOffset = length - bytesToRead
        val raw = ByteArray(bytesToRead)

        RandomAccessFile(file, "r").use { raf ->
            raf.seek(startOffset)
            var readTotal = 0
            while (readTotal < bytesToRead) {
                val n = raf.read(raw, readTotal, bytesToRead - readTotal)
                if (n <= 0) break
                readTotal += n
            }
        }

        // If we started in the middle of the file, drop everything up to the first '\n'
        // so we never decode a partial UTF-8 lead/continuation byte or truncated first line.
        val sliceStart = if (startOffset > 0L) {
            val firstNl = raw.indexOf('\n'.code.toByte())
            if (firstNl >= 0 && firstNl + 1 < raw.size) firstNl + 1 else 0
        } else {
            0
        }
        val text = String(raw, sliceStart, raw.size - sliceStart, Charsets.UTF_8)
        val allLines = text.lineSequence()
            .filter { it.isNotEmpty() }
            .toList()
        val kept = if (allLines.size > safeMaxLines) {
            allLines.takeLast(safeMaxLines)
        } else {
            allLines
        }
        val truncated = startOffset > 0L || allLines.size > safeMaxLines
        val parsed = kept.map { line ->
            val level = parseLevel(line)
            val http = if (HttpLogEntry.MARKER in line) HttpLogEntry.tryParseLine(line) else null
            LogLineItem(text = line, level = level, httpEntry = http)
        }
        return TailReadResult(
            lines = parsed,
            fileBytes = length,
            truncated = truncated,
        )
    }

    private fun parseLevel(line: String): DiagnosticLevel? {
        val match = lineLevelRegex.find(line) ?: return null
        val ch = match.groupValues[1].firstOrNull() ?: return null
        return DiagnosticLevel.fromShortCode(ch)
    }
}
