package com.flowglass.demo.system.log

import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceStatus
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogExportFilesTest {
    private val event = TraceEvent(
        traceId = "trace-a", atEpochMs = 1_700_000_000_000L,
        kind = TraceKind.EVENT, status = TraceStatus.FAILURE, message = "trigger failed",
    )

    @Test
    fun fileProviderUriResolvesToZip() {
        val context = RuntimeEnvironment.getApplication()
        val uri = LogExportFiles.write(
            context,
            listOf(event),
            LogFilter(statuses = setOf(TraceStatus.FAILURE)),
            1_700_000_002_000L,
        )
        assertEquals("com.flowglass.demo.logfiles", uri.authority)
        val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val names = buildSet {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    add(entry.name)
                    zip.readBytes()
                }
            }
        }
        assertTrue(names.containsAll(setOf("logs.txt", "logs.json")))
        assertTrue(names.contains("meta.json"))
        val exportDir = java.io.File(context.cacheDir, "log-exports")
        val leftovers = exportDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("导出后不得残留 .tmp 文件", leftovers.isEmpty())
    }

    private fun readZipEntries(bytes: ByteArray): Map<String, String> = buildMap {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                put(entry.name, zip.readBytes().toString(Charsets.UTF_8))
            }
        }
    }

    @Test
    fun zipContainsReadableTextJsonAndFullStreamingMetaWithSha256() {
        val events = listOf(
            TraceEvent(
                traceId = "trace-a", atEpochMs = 1_700_000_000_000L,
                kind = TraceKind.EVENT, status = TraceStatus.FAILURE,
                level = com.flowglass.engine.log.TraceLevel.ERROR, message = "trigger failed",
                detail = "rule=测试",
            ),
            TraceEvent(
                traceId = "trace-b", atEpochMs = 1_700_000_001_000L,
                kind = TraceKind.ACTION, status = TraceStatus.SUCCESS,
                level = com.flowglass.engine.log.TraceLevel.INFO, message = "action ok",
            ),
        )
        val basicFiles = readZipEntries(
            LogExport.buildZip(
                events = events,
                filter = LogFilter(statuses = setOf(TraceStatus.FAILURE)),
                exportedAt = 1_700_000_002_000L,
            ),
        )
        assertEquals(setOf("logs.txt", "logs.json"), basicFiles.keys)
        assertTrue(basicFiles.getValue("logs.txt").contains("trigger failed"))
        assertTrue(basicFiles.getValue("logs.txt").contains("ERROR"))
        assertTrue(basicFiles.getValue("logs.json").contains("\"message\""))
        assertTrue(basicFiles.getValue("logs.json").contains("trigger failed"))

        val sampleFile = java.io.File.createTempFile("http-channel-", ".log").apply {
            writeText("2026-12-13 09:00:00.000 I/HTTP: OUT GET https://example.com -> 200\n")
            deleteOnExit()
        }
        val out = java.io.ByteArrayOutputStream()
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
        val fullFiles = readZipEntries(out.toByteArray())
        assertTrue(fullFiles.keys.containsAll(setOf("logs.txt", "logs.json", "meta.json", "channels/http/2026-12-13.log")))
        val meta = fullFiles.getValue("meta.json")
        assertTrue(meta.contains("\"appVersion\":\"0.8.0-test\""))
        assertTrue(meta.contains("\"sqliteDroppedCount\":2"))
        assertTrue(meta.contains("\"sha256\""))
        assertTrue(meta.contains("channels/http/2026-12-13.log"))
    }

    @Test
    fun backupAndDataExtractionRulesKeepAllLogsLocalOnly() {
        fun locateRepoFile(relativePath: String): java.io.File {
            var dir = java.io.File(System.getProperty("user.dir") ?: ".").absoluteFile
            repeat(4) {
                val candidate = java.io.File(dir, relativePath)
                if (candidate.isFile) return candidate
                dir = dir.parentFile ?: return@repeat
            }
            error("Could not locate $relativePath from ${System.getProperty("user.dir")}")
        }
        val backupRules = locateRepoFile("androidApp/src/main/res/xml/backup_rules.xml").readText()
        val extractionRules = locateRepoFile("androidApp/src/main/res/xml/data_extraction_rules.xml").readText()
        val requiredEntries = listOf(
            """<exclude domain="file" path="logs" />""",
            """<exclude domain="database" path="flowglass-logs.db" />""",
            """<exclude domain="database" path="flowglass-logs.db-wal" />""",
            """<exclude domain="database" path="flowglass-logs.db-shm" />""",
        )
        for (entry in requiredEntries) {
            assertTrue("backup_rules.xml 必须排除 $entry", backupRules.contains(entry))
            assertTrue(
                "data_extraction_rules.xml 的 cloud-backup 与 device-transfer 必须各排除一次 $entry",
                extractionRules.split(entry).size - 1 >= 2,
            )
        }
    }
}
