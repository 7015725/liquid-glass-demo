package com.flowglass.demo.system.log

import android.app.Application
import com.flowglass.demo.system.exec.HttpRequestSpec
import com.flowglass.demo.system.exec.HttpTask
import com.flowglass.demo.system.exec.LifeAndNetworkActions
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.trigger.HttpTriggerServer
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerTypes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class HttpChannelLoggingTest {
    @get:Rule
    val temp = TemporaryFolder()

    @After
    fun tearDown() {
        FlowLog.resetForTest()
    }

    private fun newStore(
        httpEnabled: Boolean,
        includeDetails: Boolean,
    ): DiagnosticLogStore {
        val context = RuntimeEnvironment.getApplication()
        val settings = LogSettings(context).apply {
            httpLogEnabled = httpEnabled
            httpLogIncludeBodyAndHeaders = includeDetails
        }
        return DiagnosticLogStore(
            rootDir = temp.newFolder("http-logs-${System.nanoTime()}"),
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
    }

    @Test
    fun httpTaskLogsRedactedSummaryWithoutHeadersOrBodyByDefault() = runBlocking {
        val store = newStore(httpEnabled = true, includeDetails = false)
        FlowLog.install(store)
        try {
            val url = URL("https://user:pass123@example.com/hook?token=secret_tok_1&mode=1")
            val outcome = HttpTask.run(
                spec = HttpRequestSpec("POST", url, "secret-request-body"),
                connectionFactory = {
                    FakeConnection(
                        url = it,
                        code = 200,
                        body = "ok-response-body",
                        headers = mapOf(
                            "Content-Type" to listOf("text/plain"),
                            "Set-Cookie" to listOf("sid=cookie_secret"),
                        ),
                    )
                },
            )
            assertEquals(StepStatus.SUCCESS, outcome.status)
            store.flushAll(2_000L)

            val tail = store.readChannelTail(DiagnosticChannel.HTTP)
            val entries = tail.lines.mapNotNull { it.httpEntry }
            assertEquals("应写入 1 条 HTTP 出站日志", 1, entries.size)
            val entry = entries.single()
            assertEquals(HttpDirection.OUTBOUND, entry.direction)
            assertEquals("POST", entry.method)
            assertEquals("https://***@example.com/hook?token=***&mode=1", entry.url)
            assertEquals(200, entry.statusCode)
            assertTrue(entry.requestHeaders.isEmpty())
            assertTrue(entry.responseHeaders.isEmpty())
            assertNull(entry.requestBody)
            assertNull(entry.responseBody)

            val rawText = tail.lines.joinToString("\n") { it.text }
            assertFalse(rawText.contains("pass123"))
            assertFalse(rawText.contains("secret_tok_1"))
            assertFalse(rawText.contains("secret-request-body"))
            assertFalse(rawText.contains("ok-response-body"))
            assertFalse(rawText.contains("cookie_secret"))
        } finally {
            store.close()
        }
    }

    @Test
    fun httpTaskIncludesRedactedHeadersAndBodiesWhenSecondarySwitchEnabled() = runBlocking {
        val store = newStore(httpEnabled = true, includeDetails = true)
        FlowLog.install(store)
        try {
            val url = URL("https://example.com/submit?api_key=k_secret_99")
            val outcome = HttpTask.run(
                spec = HttpRequestSpec("POST", url, "Authorization: Bearer super_secret_bearer\nhello"),
                connectionFactory = {
                    FakeConnection(
                        url = it,
                        code = 201,
                        body = "token=resp_secret_88 done",
                        headers = mapOf(
                            null to listOf("HTTP/1.1 201 Created"),
                            "Content-Type" to listOf("application/json"),
                            "Set-Cookie" to listOf("session=raw_cookie_77"),
                        ),
                    )
                },
            )
            assertEquals(StepStatus.SUCCESS, outcome.status)
            store.flushAll(2_000L)

            val tail = store.readChannelTail(DiagnosticChannel.HTTP)
            val entry = tail.lines.mapNotNull { it.httpEntry }.single()
            assertEquals(HttpDirection.OUTBOUND, entry.direction)
            assertEquals(201, entry.statusCode)
            assertEquals("https://example.com/submit?api_key=***", entry.url)
            assertEquals("application/json", entry.responseHeaders["Content-Type"])
            assertEquals("***", entry.responseHeaders["Set-Cookie"])
            assertTrue(entry.requestHeaders["Content-Type"]?.contains("text/plain") == true)
            assertTrue(entry.requestBody?.contains("Authorization: ***") == true)
            assertTrue(entry.responseBody?.contains("token=***") == true)

            val rawText = tail.lines.joinToString("\n") { it.text }
            assertFalse(rawText.contains("k_secret_99"))
            assertFalse(rawText.contains("super_secret_bearer"))
            assertFalse(rawText.contains("resp_secret_88"))
            assertFalse(rawText.contains("raw_cookie_77"))
        } finally {
            store.close()
        }
    }

    @Test
    fun httpTaskSkipsHttpChannelWhenDisabled() = runBlocking {
        val store = newStore(httpEnabled = false, includeDetails = true)
        FlowLog.install(store)
        try {
            val outcome = HttpTask.run(
                spec = HttpRequestSpec("GET", URL("https://example.com/ping"), null),
                connectionFactory = { FakeConnection(it, 200, "pong") },
            )
            assertEquals(StepStatus.SUCCESS, outcome.status)
            store.flushAll(2_000L)
            assertTrue(store.readChannelTail(DiagnosticChannel.HTTP).lines.isEmpty())
        } finally {
            store.close()
        }
    }

    @Test
    fun httpTriggerServerLogsInboundRequestWithRedaction() {
        val store = newStore(httpEnabled = true, includeDetails = true)
        FlowLog.install(store)
        val port = ServerSocket(0).use { it.localPort }
        val events = CopyOnWriteArrayList<TriggerEvent>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rule = TriggerRule(
            id = "http-log-rule",
            cmdId = 1L,
            name = "HTTP Log",
            enabled = true,
            triggers = listOf(
                TriggerComponent(
                    typeId = TriggerTypes.HTTP_REQUEST,
                    name = "http",
                    params = mapOf(
                        "port" to JsonPrimitive(port),
                        "method" to JsonPrimitive("any"),
                        "path" to JsonPrimitive("/hook"),
                        "bind" to JsonPrimitive("loopback"),
                    ),
                ),
            ),
        )
        val server = HttpTriggerServer(
            context = RuntimeEnvironment.getApplication(),
            scope = scope,
            emit = { events += it },
            rules = { listOf(rule) },
        )
        try {
            server.sync()
            val body = "password=inbound_body_secret hello"
            val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
            val response = Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 2_000
                val raw = "POST /hook?token=inbound_query_secret&mode=2 HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer inbound_hdr_secret\r\n" +
                    "X-Custom: visible\r\n" +
                    "Content-Length: ${bodyBytes.size}\r\n" +
                    "Connection: close\r\n\r\n$body"
                socket.getOutputStream().write(raw.toByteArray(StandardCharsets.UTF_8))
                socket.getOutputStream().flush()
                socket.getInputStream().readBytes().toString(StandardCharsets.UTF_8)
            }
            assertTrue("应返回 202：$response", response.startsWith("HTTP/1.1 202"))

            val deadline = System.currentTimeMillis() + 2_000L
            var entries: List<HttpLogEntry> = emptyList()
            while (entries.isEmpty() && System.currentTimeMillis() < deadline) {
                store.flushAll(500L)
                entries = store.readChannelTail(DiagnosticChannel.HTTP).lines.mapNotNull { it.httpEntry }
                if (entries.isEmpty()) Thread.sleep(20)
            }
            assertEquals("入站 HTTP 请求应写入 1 条 HTTP 诊断日志", 1, entries.size)
            val entry = entries.single()
            assertEquals(HttpDirection.INBOUND, entry.direction)
            assertEquals("POST", entry.method)
            assertEquals(202, entry.statusCode)
            assertTrue("入站 URL 应脱敏 query：${entry.url}", entry.url.contains("/hook?token=***&mode=2"))
            assertEquals("***", entry.requestHeaders["authorization"])
            assertEquals("visible", entry.requestHeaders["x-custom"])
            assertTrue(entry.requestBody?.contains("password=***") == true)

            val rawText = store.readChannelTail(DiagnosticChannel.HTTP).lines.joinToString("\n") { it.text }
            assertFalse(rawText.contains("inbound_query_secret"))
            assertFalse(rawText.contains("inbound_hdr_secret"))
            assertFalse(rawText.contains("inbound_body_secret"))
        } finally {
            server.stop()
            scope.cancel()
            store.close()
        }
    }

    @Test
    fun downloadFileLogsRedactedOutboundHttpEntryOverLoopback() = runBlocking {
        val store = newStore(httpEnabled = true, includeDetails = true)
        FlowLog.install(store)
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val serverThread = Thread {
            try {
                server.accept().use { client ->
                    client.soTimeout = 2_000
                    val reader = client.getInputStream().bufferedReader(StandardCharsets.UTF_8)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val payload = "hello-download".toByteArray(StandardCharsets.UTF_8)
                    val response = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/plain\r\n" +
                        "X-Api-Key: dl_hdr_secret\r\n" +
                        "Content-Length: ${payload.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    client.getOutputStream().write(response.toByteArray(StandardCharsets.US_ASCII))
                    client.getOutputStream().write(payload)
                    client.getOutputStream().flush()
                }
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            val raw = buildJsonObject {
                put("url", JsonPrimitive("http://127.0.0.1:$port/file.txt?api_key=dl_query_secret&v=1"))
                put("fileName", JsonPrimitive("sample.txt"))
            }.toString()
            val outcome = LifeAndNetworkActions.downloadFile(RuntimeEnvironment.getApplication(), raw)
            assertEquals(outcome.detail, StepStatus.SUCCESS, outcome.status)
            store.flushAll(2_000L)

            val tail = store.readChannelTail(DiagnosticChannel.HTTP)
            val entries = tail.lines.mapNotNull { it.httpEntry }
            assertEquals("downloadFile 应写入 1 条 HTTP 诊断日志", 1, entries.size)
            val entry = entries.single()
            assertEquals(HttpDirection.OUTBOUND, entry.direction)
            assertEquals("GET", entry.method)
            assertEquals(200, entry.statusCode)
            assertTrue("下载 URL 应脱敏：${entry.url}", entry.url.contains("/file.txt?api_key=***&v=1"))
            assertEquals("***", entry.responseHeaders["X-Api-Key"])

            val rawText = tail.lines.joinToString("\n") { it.text }
            assertFalse(rawText.contains("dl_query_secret"))
            assertFalse(rawText.contains("dl_hdr_secret"))
        } finally {
            try {
                server.close()
            } catch (_: Throwable) {
            }
            serverThread.join(1_000L)
            store.close()
        }
    }

    private class FakeConnection(
        url: URL,
        private val code: Int,
        private val body: String,
        private val headers: Map<String?, List<String>> = emptyMap(),
    ) : HttpURLConnection(url) {
        private val out = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getOutputStream(): OutputStream = out
        override fun getResponseCode(): Int = code
        override fun getHeaderFields(): Map<String?, List<String>> = headers
        override fun getInputStream(): InputStream = ByteArrayInputStream(body.toByteArray(StandardCharsets.UTF_8))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
    }
}
