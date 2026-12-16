package com.flowglass.engine

import kotlinx.serialization.json.*
import kotlin.test.*

class HttpActionCodecTest {
    private val meta = BuiltInComponents.all.single { it.typeId == "action.http_request" }

    @Test fun metadataExposesStructuredFields() {
        assertEquals(listOf("method", "url", "headers", "body", "timeout"), meta.params.map { it.key })
        assertEquals(ParamType.ENUM, meta.params[0].type)
        assertEquals(ParamExpansion.URL_ENCODED, meta.params[1].expansion)
        val timeout = meta.params[4]
        assertEquals(JsonPrimitive(30), timeout.defaultValue)
        assertEquals(1L, timeout.minValue)
        assertEquals(120L, timeout.maxValue)
        assertEquals("秒", timeout.suffix)
        assertEquals(listOf("local_network"), meta.permissions)
        assertEquals(listOf("http.body", "http.status"), meta.outputs.map { it.key })
    }

    @Test fun legacyRequestTextParsesIntoStructuredFieldsAndCompactsBack() {
        val parsed = ParameterCodec.parseComponent(meta, "GET https://example.test/status")
        assertEquals(JsonPrimitive("get"), parsed["method"])
        assertEquals(JsonPrimitive("https://example.test/status"), parsed["url"])
        assertEquals(JsonPrimitive(""), parsed["headers"])
        assertEquals(JsonPrimitive(""), parsed["body"])
        assertEquals(JsonPrimitive(30), parsed["timeout"])
        assertEquals("GET https://example.test/status", ParameterCodec.formatComponent(meta, parsed))
    }

    @Test fun pipeFormRoundTripsWithoutNewlines() {
        val full = mapOf(
            "method" to JsonPrimitive("post"),
            "url" to JsonPrimitive("https://example.test/submit"),
            "headers" to JsonPrimitive("Content-Type: application/json"),
            "body" to JsonPrimitive("{\"a\":1}"),
            "timeout" to JsonPrimitive(45),
        )
        val formatted = ParameterCodec.formatComponent(meta, full)
        assertEquals("POST|https://example.test/submit|Content-Type: application/json|{\"a\":1}|45", formatted)
        assertEquals(full, ParameterCodec.parseComponent(meta, formatted))
    }

    @Test fun multilineValuesUseJsonEnvelope() {
        val full = mapOf(
            "method" to JsonPrimitive("post"),
            "url" to JsonPrimitive("https://example.test/submit"),
            "headers" to JsonPrimitive("Content-Type: application/json\nX-Trace: abc"),
            "body" to JsonPrimitive("{\n\"a\": 1\n}"),
            "timeout" to JsonPrimitive(60),
        )
        val formatted = ParameterCodec.formatComponent(meta, full)
        assertTrue(formatted.startsWith("{"))
        assertEquals(full, ParameterCodec.parseComponent(meta, formatted))
    }

    @Test fun blankAndInvalidLegacyTextAreRejected() {
        assertFailsWith<IllegalArgumentException> { ParameterCodec.parseComponent(meta, "") }
        assertFailsWith<IllegalArgumentException> { ParameterCodec.parseComponent(meta, "GET") }
        assertFailsWith<IllegalArgumentException> { ParameterCodec.parseComponent(meta, "TRACE https://example.test") }
        assertFailsWith<IllegalArgumentException> { ParameterCodec.parseComponent(meta, "GET https://example.test body") }
    }
}
