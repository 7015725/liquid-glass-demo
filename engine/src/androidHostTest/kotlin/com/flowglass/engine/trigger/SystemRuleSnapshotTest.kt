package com.flowglass.engine.trigger

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SystemRuleSnapshotTest {

    private fun keyRule(
        id: String = "rule-1",
        enabled: Boolean = true,
        typeId: String = TriggerTypes.KEY_EVENT,
    ) = SystemRuleEntry(
        id = id,
        cmdId = 7,
        name = "音量键",
        enabled = enabled,
        triggers = listOf(
            SystemComponentEntry(
                typeId = typeId,
                name = "按键",
                itemId = 11,
                params = mapOf(
                    "keyCode" to "24",
                    "intercept" to "\"off\"",
                ),
            ),
        ),
    )

    @Test
    fun encodeDecodeRoundTripsParameterTypes() {
        val snapshot = SystemRuleSnapshot(
            version = 3,
            generatedAtEpochMs = 1_000,
            rules = listOf(keyRule()),
        )
        val raw = SystemRuleSnapshotCodec.encode(snapshot)
        val decoded = assertNotNull(SystemRuleSnapshotCodec.decode(raw))

        assertEquals(3, decoded.version)
        assertEquals(1, decoded.rules.size)
        val params = decoded.rules[0].triggers[0].params
        assertEquals("24", params["keyCode"])
        assertEquals("\"off\"", params["intercept"])

        val component = decoded.rules[0].triggers[0].toTriggerComponent()
        assertEquals(24, component.params.getValue("keyCode").jsonPrimitive.int)
        assertEquals("off", component.params.getValue("intercept").jsonPrimitive.content)
    }

    @Test
    fun booleanAndIntegerLiteralsSurviveTheTrip() {
        val entry = SystemComponentEntry(
            typeId = "trigger.wifi",
            name = "Wi-Fi",
            params = mapOf("connected" to "true", "delay" to "500"),
        )
        val back = entry.toTriggerComponent().toEntry()
        assertEquals("true", back.params["connected"])
        assertEquals("500", back.params["delay"])
        val component = back.toTriggerComponent()
        assertTrue(component.params.getValue("connected").jsonPrimitive.boolean)
        assertEquals(500, component.params.getValue("delay").jsonPrimitive.int)
    }

    @Test
    fun malformedParameterLiteralIsDroppedInsteadOfFailingTheRule() {
        val entry = SystemComponentEntry(
            typeId = TriggerTypes.KEY_EVENT,
            name = "按键",
            params = mapOf("keyCode" to "24", "broken" to "{"),
        )
        val component = entry.toTriggerComponent()
        assertEquals(24, component.params.getValue("keyCode").jsonPrimitive.int)
        assertNull(component.params["broken"])
    }

    @Test
    fun decodeRejectsCorruptAndOversizedPayloads() {
        assertNull(SystemRuleSnapshotCodec.decode(""))
        assertNull(SystemRuleSnapshotCodec.decode("{not json"))
        assertNull(SystemRuleSnapshotCodec.decode("{\"version\":1}"))
        assertNull(SystemRuleSnapshotCodec.decode("x".repeat(SystemRuleSnapshotCodec.MAX_CHARS + 1)))
    }

    @Test
    fun unknownFieldsAreIgnoredSoAnOlderSystemSideStillParses() {
        val raw = """
            {"version":9,"generatedAtEpochMs":5,"futureField":{"a":1},
             "rules":[{"id":"r","cmdId":1,"name":"n","enabled":true,
               "triggers":[{"typeId":"trigger.key_event","name":"按键","params":{"keyCode":"24"}}],
               "futureAction":42}]}
        """.trimIndent()
        val decoded = assertNotNull(SystemRuleSnapshotCodec.decode(raw))
        assertEquals(1, decoded.rules.size)
        assertEquals("r", decoded.rules[0].id)
    }

    @Test
    fun hashTracksContentButNotObjectIdentity() {
        val a = SystemRuleSnapshotCodec.encode(
            SystemRuleSnapshot(version = 1, generatedAtEpochMs = 1, rules = listOf(keyRule())),
        )
        val b = SystemRuleSnapshotCodec.encode(
            SystemRuleSnapshot(version = 2, generatedAtEpochMs = 2, rules = listOf(keyRule())),
        )
        assertEquals(SystemRuleSnapshotCodec.hash(a), SystemRuleSnapshotCodec.hash(a))
        assertTrue(SystemRuleSnapshotCodec.hash(a) != SystemRuleSnapshotCodec.hash(b))
        assertEquals(16, SystemRuleSnapshotCodec.hash(a).length)
    }

    @Test
    fun triggerRulesDropDisabledEntriesAndUnknownTriggerTypes() {
        val snapshot = SystemRuleSnapshot(
            version = 1,
            generatedAtEpochMs = 0,
            rules = listOf(
                keyRule(id = "enabled"),
                keyRule(id = "disabled", enabled = false),
                keyRule(id = "unknown", typeId = "trigger.not_a_thing"),
            ),
        )
        val rules = snapshot.triggerRules()
        assertEquals(1, rules.size)
        assertEquals("enabled", rules[0].id)
        assertEquals(24, rules[0].triggers[0].params.getValue("keyCode").jsonPrimitive.int)
    }

    @Test
    fun conditionMatchSurvivesTheSnapshotAndRuntimeMapping() {
        val entry = keyRule().copy(
            conditionMatch = com.flowglass.engine.MatchSpec(
                mode = com.flowglass.engine.MatchMode.NONE,
                windowSeconds = 17,
            ),
        )
        val decoded = assertNotNull(
            SystemRuleSnapshotCodec.decode(
                SystemRuleSnapshotCodec.encode(SystemRuleSnapshot(1, 0, listOf(entry))),
            ),
        )
        val rule = decoded.rules.single().toTriggerRule()

        assertEquals(com.flowglass.engine.MatchMode.NONE, rule.conditionMatch.mode)
        assertEquals(17, rule.conditionMatch.windowSeconds)
    }

    @Test
    fun encodedSnapshotCarriesConditionsAndActionsForLaterPhases() {
        val entry = keyRule().copy(
            conditions = listOf(
                SystemComponentEntry(
                    typeId = "cond.battery",
                    name = "电量",
                    params = mapOf("min" to "20"),
                ),
            ),
            actions = listOf(
                SystemComponentEntry(
                    typeId = "action.toast",
                    name = "Toast",
                    params = mapOf("text" to "\"hi\""),
                    onError = com.flowglass.engine.OnError.CONTINUE,
                ),
            ),
        )
        val decoded = assertNotNull(
            SystemRuleSnapshotCodec.decode(
                SystemRuleSnapshotCodec.encode(
                    SystemRuleSnapshot(1, 0, listOf(entry)),
                ),
            ),
        )
        assertEquals(1, decoded.rules[0].conditions.size)
        assertEquals(1, decoded.rules[0].actions.size)
        assertEquals("action.toast", decoded.rules[0].actions[0].typeId)
        assertEquals("\"hi\"", decoded.rules[0].actions[0].params["text"])
        assertEquals(com.flowglass.engine.OnError.CONTINUE, decoded.rules[0].actions[0].onError)
    }

    private fun runReport() = SystemRunReport(
        ruleId = "r-1",
        ruleName = "音量上",
        status = SystemRunReport.STATUS_SUCCESS,
        durationMs = 42,
        steps = 2,
        detail = "",
        atEpochMs = 1_700_000_000_000,
    )

    @Test
    fun runReportRoundTripKeepsEveryField() {
        val report = runReport()
        assertEquals(report, SystemRunReportCodec.decode(SystemRunReportCodec.encode(report)))
    }

    @Test
    fun runReportUnknownFieldsAreIgnoredSoOlderAppsStillLog() {
        val raw = """{"ruleId":"r","ruleName":"n","status":"success","durationMs":1,"future":true}"""
        val decoded = SystemRunReportCodec.decode(raw)
        assertEquals("r", decoded?.ruleId)
        assertEquals(0, decoded?.steps)
    }

    @Test
    fun runReportGarbageIsRejectedInsteadOfThrowing() {
        assertNull(SystemRunReportCodec.decode("{"))
        assertNull(SystemRunReportCodec.decode(""))
        assertNull(SystemRunReportCodec.decode(null))
        assertNull(SystemRunReportCodec.decode("x".repeat(9 * 1024)))
    }

    @Test
    fun runReportFailureAndAppOnlyStatusesSurviveTheWire() {
        val report = runReport()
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
