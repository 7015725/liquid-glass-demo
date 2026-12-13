package com.flowglass.demo.system.log

import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogExportTest {
    @get:Rule
    val temp = TemporaryFolder()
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

    @Test
    fun fullStreamingZipIncludesChannelFilesAndMetaWithSha256() {
        val sampleFile = temp.newFile("2026-12-13.log").apply {
            writeText("2026-12-13 09:00:00.000 I/HTTP: OUT GET https://example.com -> 200\n")
        }
        val out = ByteArrayOutputStream()
        LogExport.writeFullZip(
            output = out,
            events = events,
            filter = LogFilter(),
            exportedAt = 1_700_000_002_000L,
            metadata = LogExportMetadata(
                exportedAtEpochMs = 1_700_000_002_000L,
                appVersion = "0.8.0-test",
                androidSdkInt = 35,
                deviceModel = "TestDevice",
                auditEnabled = true,
                auditLevel = "INFO",
                retentionDays = 7,
                includeRawEvents = true,
                channelSwitches = mapOf("http" to true),
                sqliteDroppedCount = 2L,
                channelDroppedCounts = mapOf("http" to 1L),
            ),
            channelFiles = listOf(ExportChannelFile("channels/http/2026-12-13.log", sampleFile)),
        )
        val files = entries(out.toByteArray())
        assertTrue(files.keys.containsAll(setOf("logs.txt", "logs.json", "meta.json", "channels/http/2026-12-13.log")))
        val meta = files.getValue("meta.json")
        assertTrue(meta.contains("\"appVersion\":\"0.8.0-test\""))
        assertTrue(meta.contains("\"sqliteDroppedCount\":2"))
        assertTrue(meta.contains("\"sha256\""))
        assertTrue(meta.contains("channels/http/2026-12-13.log"))
    }
}
