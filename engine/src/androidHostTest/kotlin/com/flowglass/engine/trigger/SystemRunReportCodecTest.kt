package com.flowglass.engine.trigger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SystemRunReportCodecTest {

    private val report = SystemRunReport(
        ruleId = "r-1",
        ruleName = "音量上",
        status = SystemRunReport.STATUS_SUCCESS,
        durationMs = 42,
        steps = 2,
        detail = "",
        atEpochMs = 1_700_000_000_000,
    )

    @Test
    fun roundTripKeepsEveryField() {
        val decoded = SystemRunReportCodec.decode(SystemRunReportCodec.encode(report))
        assertEquals(report, decoded)
    }

    @Test
    fun unknownFieldsAreIgnoredSoOlderAppsStillLog() {
        val raw = """{"ruleId":"r","ruleName":"n","status":"success","durationMs":1,"future":true}"""
        val decoded = SystemRunReportCodec.decode(raw)
        assertEquals("r", decoded?.ruleId)
        assertEquals(0, decoded?.steps)
    }

    @Test
    fun garbageIsRejectedInsteadOfThrowing() {
        assertNull(SystemRunReportCodec.decode("{"))
        assertNull(SystemRunReportCodec.decode(""))
        assertNull(SystemRunReportCodec.decode(null))
        assertNull(SystemRunReportCodec.decode("x".repeat(9 * 1024)))
    }

    @Test
    fun failureAndAppOnlyStatusesSurviveTheWire() {
        val failed = report.copy(status = SystemRunReport.STATUS_FAILED, detail = "action.launch_app: 无启动页")
        val decoded = SystemRunReportCodec.decode(SystemRunReportCodec.encode(failed))
        assertEquals(SystemRunReport.STATUS_FAILED, decoded?.status)
        assertEquals("action.launch_app: 无启动页", decoded?.detail)

        val appOnly = report.copy(status = SystemRunReport.STATUS_APP_ONLY, steps = 0)
        assertEquals(
            SystemRunReport.STATUS_APP_ONLY,
            SystemRunReportCodec.decode(SystemRunReportCodec.encode(appOnly))?.status,
        )
    }
}
