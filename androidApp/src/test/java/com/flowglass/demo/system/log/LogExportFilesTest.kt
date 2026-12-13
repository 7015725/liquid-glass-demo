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
}
