package com.flowglass.demo.system.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TailLogReaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun missingOrEmptyFileReturnsEmptyWithoutThrowing() {
        val missing = File(temp.root, "missing.log")
        val r1 = TailLogReader.readTail(missing, maxLines = 100)
        assertTrue(r1.lines.isEmpty())
        assertFalse(r1.truncated)
        assertEquals(0L, r1.fileBytes)

        val empty = temp.newFile("empty.log")
        val r2 = TailLogReader.readTail(empty, maxLines = 100)
        assertTrue(r2.lines.isEmpty())
        assertFalse(r2.truncated)
    }

    @Test
    fun readsLastNLinesFromLargeUtf8FileWithoutCorruptingMultiByteCharacters() {
        val file = temp.newFile("utf8.log")
        val builder = StringBuilder()
        repeat(600) { i ->
            builder.append("2026-12-13 09:00:00.000 I/App: 中文测试行-$i-流光自动化日志内容\n")
        }
        file.writeText(builder.toString(), Charsets.UTF_8)

        val result = TailLogReader.readTail(file, maxLines = 50, maxBytes = 8_192)
        assertEquals(50, result.lines.size)
        assertTrue(result.truncated)
        assertTrue(result.lines.last().text.contains("中文测试行-599-"))
        assertTrue(result.lines.first().text.contains("中文测试行-550-"))
        assertFalse("UTF-8 边界裁切不得产生替换字符", result.lines.any { '\uFFFD' in it.text })
    }

    @Test
    fun detectsLevelAndOptionalHttpPayloadOnParsedLines() {
        val file = temp.newFile("http.log")
        val entry = HttpLogEntry(
            direction = HttpDirection.OUTBOUND,
            method = "GET",
            url = "https://example.com/ping",
            statusCode = 200,
            durationMs = 15L,
        )
        file.writeText(
            "===== session 2026-12-13 09:00:00 =====\n" +
                "2026-12-13 09:00:01.000 E/HTTP: ${HttpLogEntry.formatMessage(entry)}\n",
            Charsets.UTF_8,
        )
        val result = TailLogReader.readTail(file, maxLines = 20)
        assertEquals(2, result.lines.size)
        assertEquals(null, result.lines[0].level)
        assertEquals(DiagnosticLevel.ERROR, result.lines[1].level)
        assertEquals(200, result.lines[1].httpEntry?.statusCode)
    }
}
