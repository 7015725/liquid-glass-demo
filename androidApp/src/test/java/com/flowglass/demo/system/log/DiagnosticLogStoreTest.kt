package com.flowglass.demo.system.log

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class DiagnosticLogStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun disabledChannelSkipsWriteAndEnabledChannelPersistsRedactedContent() {
        val context = RuntimeEnvironment.getApplication()
        val settings = LogSettings(context).apply {
            debugFileLogEnabled = false
            httpLogEnabled = false
            httpLogIncludeBodyAndHeaders = false
            scriptLogEnabled = true
        }
        val store = DiagnosticLogStore(
            rootDir = temp.newFolder("logs"),
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
        try {
            FlowLog.install(store)
            FlowLog.http(
                HttpLogEntry(
                    direction = HttpDirection.OUTBOUND,
                    method = "GET",
                    url = "https://example.com/?token=secret123",
                    statusCode = 200,
                    durationMs = 10L,
                ),
            )
            store.flushAll(2_000L)
            assertTrue(store.readChannelTail(DiagnosticChannel.HTTP).lines.isEmpty())

            settings.httpLogEnabled = true
            FlowLog.http(
                HttpLogEntry(
                    direction = HttpDirection.OUTBOUND,
                    method = "POST",
                    url = "https://user:pass@example.com/api?token=secret123",
                    statusCode = 201,
                    durationMs = 22L,
                    requestHeaders = mapOf("Authorization" to "Bearer abc", "Accept" to "application/json"),
                    requestBody = "secret body",
                ),
            )
            FlowLog.script(DiagnosticLevel.INFO, "JS", "Authorization: Bearer tok_999")
            store.flushAll(2_000L)

            val httpTail = store.readChannelTail(DiagnosticChannel.HTTP)
            assertTrue(httpTail.lines.any { it.text.contains("https://***@example.com/api?token=***") })
            assertFalse("默认未开启二级开关时不应记录 HTTP body", httpTail.lines.any { it.text.contains("secret body") })
            assertFalse("URL 凭据必须脱敏", httpTail.lines.any { it.text.contains("secret123") })

            val scriptTail = store.readChannelTail(DiagnosticChannel.SCRIPT)
            assertTrue(scriptTail.lines.any { it.text.contains("Authorization: ***") })
            assertFalse(scriptTail.lines.any { it.text.contains("tok_999") })

            val exported = store.exportFiles()
            assertTrue(exported.any { it.zipPath.startsWith("channels/http/") })
            assertTrue(exported.any { it.zipPath.startsWith("channels/script/") })

            store.clearChannel(DiagnosticChannel.SCRIPT)
            val afterClear = store.readChannelTail(DiagnosticChannel.SCRIPT)
            assertTrue(afterClear.lines.any { it.text.contains("===== cleared ") })
            assertFalse(afterClear.lines.any { it.text.contains("Authorization:") })
        } finally {
            FlowLog.resetForTest()
            store.close()
        }
    }

    @Test
    fun httpSecondarySwitchIncludesRedactedHeadersAndBodies() {
        val context = RuntimeEnvironment.getApplication()
        val settings = LogSettings(context).apply {
            httpLogEnabled = true
            httpLogIncludeBodyAndHeaders = true
        }
        val store = DiagnosticLogStore(
            rootDir = temp.newFolder("logs-http"),
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
        try {
            store.logHttp(
                HttpLogEntry(
                    direction = HttpDirection.OUTBOUND,
                    method = "POST",
                    url = "https://example.com/submit",
                    statusCode = 200,
                    durationMs = 30L,
                    requestHeaders = mapOf("Authorization" to "Bearer real_secret", "Content-Type" to "application/json"),
                    requestBody = "{\"password\":\"p@ss\",\"ok\":true}",
                    responseBody = "{\"result\":\"done\"}",
                ),
            )
            store.flushAll(2_000L)
            val parsed = store.readChannelTail(DiagnosticChannel.HTTP).lines.mapNotNull { it.httpEntry }.single()
            assertEquals("***", parsed.requestHeaders["Authorization"])
            assertEquals("application/json", parsed.requestHeaders["Content-Type"])
            assertTrue(parsed.responseBody?.contains("done") == true)
            assertFalse(parsed.requestHeaders.values.any { it.contains("real_secret") })
        } finally {
            store.close()
        }
    }

    @Test
    fun logSettingsDefaultsClampAndMasterSwitch() {
        val settings = LogSettings(RuntimeEnvironment.getApplication())
        assertEquals(true, settings.enabled)
        assertEquals(com.flowglass.engine.log.TraceLevel.INFO, settings.level)
        assertEquals(7, settings.retentionDays)
        assertEquals(50_000, settings.maxRows)
        assertEquals(true, settings.includeRawEvents)
        assertTrue(settings.debugFileLogEnabled)
        assertTrue(settings.httpLogEnabled)
        assertFalse(settings.httpLogIncludeBodyAndHeaders)
        assertTrue(settings.scriptLogEnabled)
        assertTrue(settings.hookLogEnabled)
        assertTrue(settings.crashLogEnabled)
        DiagnosticChannel.entries.forEach { assertTrue(settings.isChannelEnabled(it)) }

        assertEquals(DiagnosticLevel.INFO, settings.diagnosticLevel)

        settings.retentionDays = 0
        settings.maxRows = 1
        assertEquals(1, settings.retentionDays)
        assertEquals(1_000, settings.maxRows)
        settings.level = com.flowglass.engine.log.TraceLevel.ERROR
        assertTrue(settings.accepts(com.flowglass.engine.log.TraceLevel.ERROR))
        assertFalse(settings.accepts(com.flowglass.engine.log.TraceLevel.INFO))

        settings.setAllLoggingEnabled(false)
        assertFalse(settings.enabled)
        assertFalse(settings.accepts(com.flowglass.engine.log.TraceLevel.ERROR))
        DiagnosticChannel.entries.forEach { assertFalse(settings.isChannelEnabled(it)) }

        settings.setAllLoggingEnabled(true)
        assertTrue(settings.enabled)
        DiagnosticChannel.entries.forEach { assertTrue(settings.isChannelEnabled(it)) }
        assertFalse(settings.httpLogIncludeBodyAndHeaders)

        settings.setChannelRetentionDays(DiagnosticChannel.HTTP, 0)
        assertEquals(1, settings.channelRetentionDays(DiagnosticChannel.HTTP))
    }

    @Test
    fun diagnosticCoreLevelsChannelsFormatterAndHttpParsing() {
        assertEquals(android.util.Log.VERBOSE, DiagnosticLevel.VERBOSE.androidPriority)
        assertEquals(android.util.Log.DEBUG, DiagnosticLevel.DEBUG.androidPriority)
        assertEquals(android.util.Log.INFO, DiagnosticLevel.INFO.androidPriority)
        assertEquals(android.util.Log.WARN, DiagnosticLevel.WARN.androidPriority)
        assertEquals(android.util.Log.ERROR, DiagnosticLevel.ERROR.androidPriority)
        assertTrue(DiagnosticLevel.ERROR.value > DiagnosticLevel.WARN.value)
        assertTrue(DiagnosticLevel.WARN.value > DiagnosticLevel.INFO.value)
        assertTrue(DiagnosticLevel.INFO.value > DiagnosticLevel.DEBUG.value)
        assertTrue(DiagnosticLevel.DEBUG.value > DiagnosticLevel.VERBOSE.value)

        val dirs = DiagnosticChannel.entries.map { it.dirName }
        assertEquals(dirs.size, dirs.toSet().size)
        DiagnosticChannel.entries.forEach { assertTrue(it.defaultEnabled) }

        val line = DiagnosticLogFormatter.format(
            record = DiagnosticRecord(
                atEpochMs = 1_700_000_000_000L,
                level = DiagnosticLevel.ERROR,
                tag = "TriggerHost",
                message = "source failed",
                throwableStack = "java.lang.IllegalStateException: boom\n\tat Foo.bar(Foo.kt:1)",
            ),
            zone = TimeZone.getTimeZone("UTC"),
        )
        assertTrue(line.startsWith("2023-11-14 22:13:20.000 E/TriggerHost: source failed"))
        assertTrue(line.contains("IllegalStateException: boom"))

        val entry = HttpLogEntry(
            direction = HttpDirection.OUTBOUND, method = "POST",
            url = "https://api.example.com/hook?token=***", statusCode = 200,
            durationMs = 48L, requestBody = "{\"ok\":true}", responseBody = "accepted",
        )
        val parsed = HttpLogEntry.tryParseLine("2026-12-13 09:00:00.000 I/HTTP: ${HttpLogEntry.formatMessage(entry)}")
        org.junit.Assert.assertNotNull(parsed)
        assertEquals(HttpDirection.OUTBOUND, parsed?.direction)
        assertEquals("POST", parsed?.method)
        assertEquals(200, parsed?.statusCode)
        assertEquals("accepted", parsed?.responseBody)
        org.junit.Assert.assertNull(HttpLogEntry.tryParseLine("2026-12-13 09:00:00.000 I/App: plain text"))
    }

    @Test
    fun crashLogHandlerWritesSynchronouslyAndRedactsExternalTraces() {
        val crashDir = temp.newFolder("crash")
        val delegated = java.util.concurrent.atomic.AtomicInteger(0)
        val handler = CrashLogHandler(
            crashDir = crashDir,
            enabledProvider = { true },
            previous = Thread.UncaughtExceptionHandler { _, _ -> delegated.incrementAndGet() },
            appVersion = "0.8.0-test",
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
        )
        handler.uncaughtException(Thread.currentThread(), IllegalStateException("fatal boom"))
        assertEquals(1, delegated.get())
        val file = java.io.File(crashDir, "2023-11-14.log")
        assertTrue(file.isFile)
        val content = file.readText()
        assertTrue(content.contains("CRASH") && content.contains("fatal boom") && content.contains("0.8.0-test"))

        val crashDir2 = temp.newFolder("crash2")
        val handler2 = CrashLogHandler(
            crashDir = crashDir2, enabledProvider = { true }, previous = null,
            appVersion = "0.8.0-test", clock = { 1_700_000_000_000L }, zone = TimeZone.getTimeZone("UTC"),
        )
        handler2.recordCrashEvent(
            source = "JavaCodeCrashMarker",
            summary = "上次 Java 脚本运行期间进程异常退出",
            extraTrace = "at com.flowglass.demo.Test.run(Test.kt:12)\nAuthorization: Bearer top-secret-token",
        )
        val content2 = java.io.File(crashDir2, "2023-11-14.log").readText()
        assertTrue(content2.contains("JavaCodeCrashMarker") && content2.contains("Test.kt:12"))
        assertTrue("扩展堆栈中的凭据必须脱敏", !content2.contains("top-secret-token"))
    }

    @Test
    fun tailLogReaderHandlesMissingEmptyUtf8AndHttpLines() {
        val r1 = TailLogReader.readTail(java.io.File(temp.root, "missing.log"), maxLines = 100)
        assertTrue(r1.lines.isEmpty() && !r1.truncated && r1.fileBytes == 0L)
        val r2 = TailLogReader.readTail(temp.newFile("empty.log"), maxLines = 100)
        assertTrue(r2.lines.isEmpty() && !r2.truncated)

        val utf8File = temp.newFile("utf8.log")
        utf8File.writeText(
            buildString { repeat(600) { i -> append("2026-12-13 09:00:00.000 I/App: 中文测试行-$i-流光自动化日志内容\n") } },
            Charsets.UTF_8,
        )
        val utf8 = TailLogReader.readTail(utf8File, maxLines = 50, maxBytes = 8_192)
        assertEquals(50, utf8.lines.size)
        assertTrue(utf8.truncated)
        assertTrue(utf8.lines.last().text.contains("中文测试行-599-"))
        assertTrue(utf8.lines.first().text.contains("中文测试行-550-"))
        assertFalse("UTF-8 边界裁切不得产生替换字符", utf8.lines.any { '\uFFFD' in it.text })

        val httpFile = temp.newFile("http.log")
        val entry = HttpLogEntry(HttpDirection.OUTBOUND, "GET", "https://example.com/ping", 200, 15L)
        httpFile.writeText(
            "===== session 2026-12-13 09:00:00 =====\n2026-12-13 09:00:01.000 E/HTTP: ${HttpLogEntry.formatMessage(entry)}\n",
            Charsets.UTF_8,
        )
        val parsed = TailLogReader.readTail(httpFile, maxLines = 20)
        assertEquals(2, parsed.lines.size)
        assertEquals(null, parsed.lines[0].level)
        assertEquals(DiagnosticLevel.ERROR, parsed.lines[1].level)
        assertEquals(200, parsed.lines[1].httpEntry?.statusCode)
    }
}
