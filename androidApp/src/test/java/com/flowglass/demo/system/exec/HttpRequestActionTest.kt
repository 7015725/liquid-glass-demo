package com.flowglass.demo.system.exec

import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ParameterCodec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HttpRequestActionTest {
    private val meta = BuiltInComponents.all.single { it.typeId == "action.http_request" }

    private fun httpText(
        method: String = "POST",
        url: String = "https://api.example.test/hook",
        headers: String = "",
        body: String = "",
        timeout: Int = 30,
    ): String = ParameterCodec.formatComponent(meta, mapOf(
        "method" to JsonPrimitive(method.lowercase()),
        "url" to JsonPrimitive(url),
        "headers" to JsonPrimitive(headers),
        "body" to JsonPrimitive(body),
        "timeout" to JsonPrimitive(timeout),
    ))

    private class RecordingConnection(
        url: URL,
        private val code: Int,
        private val body: String,
        private val location: String? = null,
    ) : HttpURLConnection(url) {
        val properties = linkedMapOf<String, String>()
        val written = ByteArrayOutputStream()
        var connectTimeoutSeen = -1
        override fun setRequestProperty(key: String, value: String) { properties[key] = value }
        override fun getHeaderField(name: String): String? =
            if (name.equals("Location", true)) location else null
        override fun getResponseCode(): Int {
            connectTimeoutSeen = connectTimeout
            return code
        }
        override fun getInputStream(): InputStream =
            ByteArrayInputStream(body.toByteArray(StandardCharsets.UTF_8))
        override fun getErrorStream(): InputStream = getInputStream()
        override fun getOutputStream(): OutputStream = written
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun connect() {}
    }

    @Test fun structuredPostSendsHeadersBodyTimeoutAndKeepsFullOutput() = runBlocking {
        val response = "x".repeat(1_000)
        val connection = RecordingConnection(URL("https://api.example.test/hook"), 200, response)
        val outcome = HttpTask.run(
            TaskParameters.http(httpText(
                method = "POST",
                headers = "Content-Type: application/json\nX-Trace: abc",
                body = "{\"ok\":true}",
                timeout = 45,
            )),
            connectionFactory = { connection },
        )
        assertEquals(StepStatus.SUCCESS, outcome.status)
        assertEquals("application/json", connection.properties["Content-Type"])
        assertEquals("abc", connection.properties["X-Trace"])
        assertEquals("identity", connection.properties["Accept-Encoding"])
        assertEquals("{\"ok\":true}", connection.written.toString("UTF-8"))
        assertTrue("超时应接近 45 秒，实际 ${connection.connectTimeoutSeen}",
            connection.connectTimeoutSeen in 44_000..45_000)
        assertEquals(response, outcome.outputs["http.body"])
        assertEquals(200, outcome.outputs["http.status"])
        assertEquals("HTTP 200\n" + response.take(200), outcome.detail)
    }

    @Test fun defaultContentTypeIsAppliedOnlyToBodyRequests() = runBlocking {
        val post = RecordingConnection(URL("https://api.example.test/a"), 200, "ok")
        HttpTask.run(
            TaskParameters.http(httpText(method = "POST", body = "hi")),
            connectionFactory = { post },
        )
        assertEquals("text/plain; charset=UTF-8", post.properties["Content-Type"])
        val get = RecordingConnection(URL("https://api.example.test/b"), 200, "ok")
        HttpTask.run(
            TaskParameters.http(httpText(method = "GET", body = "")),
            connectionFactory = { get },
        )
        assertNull(get.properties["Content-Type"])
        assertEquals(0, get.written.size())
    }

    @Test fun redirectStripsAuthorizationAcrossHostsAndDropsBodyOn303() = runBlocking {
        val first = RecordingConnection(
            URL("https://api.example.test/start"), 303, "",
            location = "https://other.example.test/next",
        )
        val second = RecordingConnection(URL("https://other.example.test/next"), 200, "done")
        val outcome = HttpTask.run(
            TaskParameters.http(httpText(
                method = "POST",
                headers = "Authorization: Bearer t0k\nX-Trace: abc",
                body = "payload",
            )),
            connectionFactory = { url -> if (url.host == "api.example.test") first else second },
        )
        assertEquals(StepStatus.SUCCESS, outcome.status)
        assertEquals("Bearer t0k", first.properties["Authorization"])
        assertNull(second.properties["Authorization"])
        assertEquals("abc", second.properties["X-Trace"])
        assertEquals("GET", second.requestMethod)
        assertEquals(0, second.written.size())
    }

    @Test fun directSpecKeepsLegacy200CharResponseLimitForScripts() = runBlocking {
        val body = "y".repeat(500)
        val outcome = HttpTask.run(
            HttpRequestSpec("GET", URL("https://api.example.test/x"), null),
            connectionFactory = { RecordingConnection(it, 200, body) },
        )
        assertEquals(200, (outcome.outputs["http.body"] as String).length)
    }
}
