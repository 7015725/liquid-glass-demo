package com.flowglass.demo.system.exec

import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ParameterCodec
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TaskParametersTest {
    @Test fun parsesDelayUnitsAndCapsTenMinutes() {
        assertEquals(500L, TaskParameters.delayMillis("500 毫秒"))
        assertEquals(1_500L, TaskParameters.delayMillis("1.5秒"))
        assertEquals(120_000L, TaskParameters.delayMillis("2 分钟"))
        assertEquals(600_000L, TaskParameters.delayMillis("11 分钟"))
    }

    @Test fun rejectsEmptyOrMalformedDelay() {
        for (value in listOf("", "-1 秒", "1 小时")) {
            assertInvalid { TaskParameters.delayMillis(value) }
        }
    }

    @Test fun parsesPercentAndTriStateValues() {
        assertEquals(37.5, TaskParameters.percent("37.5％"), 0.0)
        assertEquals(SwitchMode.ON, TaskParameters.mode(" on "))
        assertEquals(SwitchMode.OFF, TaskParameters.mode("关闭"))
        assertEquals(SwitchMode.TOGGLE, TaskParameters.mode("切换"))
    }

    @Test fun parsesHttpRequestsAndPreservesAnEmptyPostBody() {
        val get = TaskParameters.http("GET https://example.test/path?q=1")
        assertEquals("GET", get.method)
        assertEquals("https://example.test/path?q=1", get.url.toExternalForm())
        assertNull(get.body)
        val post = TaskParameters.http("POST https://example.test/submit ")
        assertEquals("POST", post.method)
        assertEquals("", post.body)
        assertInvalid { TaskParameters.http("") }
    }

    private val httpMeta = BuiltInComponents.all.single { it.typeId == "action.http_request" }

    private fun httpText(
        method: String = "POST",
        url: String = "https://example.test/hook",
        headers: String = "",
        body: String = "",
        timeout: Int = 30,
    ): String = ParameterCodec.formatComponent(
        httpMeta,
        mapOf(
            "method" to JsonPrimitive(method.lowercase()),
            "url" to JsonPrimitive(url),
            "headers" to JsonPrimitive(headers),
            "body" to JsonPrimitive(body),
            "timeout" to JsonPrimitive(timeout),
        ),
    )

    @Test fun parsesStructuredHttpFieldsIncludingHeadersAndTimeout() {
        val spec = TaskParameters.http(httpText(
            method = "POST",
            url = "https://example.test/hook",
            headers = "Content-Type: application/json\nAuthorization: Bearer t0k",
            body = "{\"ok\":true}",
            timeout = 45,
        ))
        assertEquals("POST", spec.method)
        assertEquals("https://example.test/hook", spec.url.toExternalForm())
        assertEquals(listOf("Content-Type" to "application/json", "Authorization" to "Bearer t0k"), spec.headers)
        assertEquals("{\"ok\":true}", spec.body)
        assertEquals(45_000L, spec.timeoutMs)
        assertEquals(65_536, spec.responseLimitChars)
    }

    @Test fun legacyHttpTextUsesThirtySecondDefaultTimeout() {
        val spec = TaskParameters.http("GET https://example.test/path?q=1")
        assertEquals("GET", spec.method)
        assertNull(spec.body)
        assertTrue(spec.headers.isEmpty())
        assertEquals(30_000L, spec.timeoutMs)
        assertEquals(65_536, spec.responseLimitChars)
    }

    @Test fun rejectsUnsafeOrMalformedStructuredHttpText() {
        assertInvalid { TaskParameters.http("GET|https://example.test/hook||payload|30") }
        assertInvalid { TaskParameters.http("POST|https://example.test/hook|NoColon||30") }
        assertInvalid { TaskParameters.http("POST|https://example.test/hook|Content-Length: 2||30") }
        assertInvalid { TaskParameters.http("POST|https://example.test/hook|Host: evil.test||30") }
        assertInvalid { TaskParameters.http("POST|https://example.test/hook|||0") }
        assertInvalid { TaskParameters.http("POST|ftp://example.test/hook|||30") }
        assertInvalid { TaskParameters.http("POST|https://example.test/hook|Bad Name: x||30") }
        assertInvalid { TaskParameters.http("POST||||30") }
    }

    private fun assertInvalid(block: () -> Unit) {
        try {
            block()
            fail("Expected invalid parameter to be rejected")
        } catch (expected: IllegalArgumentException) {
            // The production parser reports malformed input with a stable user-facing exception.
        }
    }
}