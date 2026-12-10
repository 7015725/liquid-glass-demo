package com.flowglass.demo.system.log

import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogExportTest {
    private val events = listOf(
        TraceEvent(
            traceId = "trace-a", atEpochMs = 1_700_000_000_000L,
            kind = TraceKind.EVENT, status = TraceStatus.FAILURE,
            level = TraceLevel.ERROR, message = "trigger failed",
            detail = "rule=测试",
        ),
        TraceEvent(
            traceId = "trace-b", atEpochMs = 1_700_000_001_000L,
            kind = TraceKind.ACTION, status = TraceStatus.SUCCESS,
            level = TraceLevel.INFO, message = "action ok",
        ),
    )

    private fun entries(bytes: ByteArray): Map<String, String> = buildMap {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                put(entry.name, zip.readBytes().toString(Charsets.UTF_8))
            }
        }
    }

    @Test
    fun zipContainsReadableTextAndJson() {
        val bytes = LogExport.buildZip(
            events = events,
            filter = LogFilter(statuses = setOf(TraceStatus.FAILURE)),
            exportedAt = 1_700_000_002_000L,
        )
        val files = entries(bytes)
        assertEquals(setOf("logs.txt", "logs.json"), files.keys)
        assertTrue(files.getValue("logs.txt").contains("trigger failed"))
        assertTrue(files.getValue("logs.txt").contains("ERROR"))
        assertTrue(files.getValue("logs.json").contains("\"message\""))
        assertTrue(files.getValue("logs.json").contains("trigger failed"))
    }
}
