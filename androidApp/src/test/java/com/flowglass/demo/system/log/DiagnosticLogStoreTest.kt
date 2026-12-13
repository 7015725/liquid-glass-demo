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
}
