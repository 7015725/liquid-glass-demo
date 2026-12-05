package com.flowglass.demo.xposed

import com.flowglass.engine.Clock
import com.flowglass.engine.MatchMode
import com.flowglass.engine.MatchSpec
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.SystemComponentEntry
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.SystemRuleSnapshot
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.engine.trigger.SystemRunReport
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerTypes
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemTriggerAllAcceptanceAuditTest {
    @Test
    fun failedAllRunRequiresBothKeysAgain() {
        val fixture = Fixture { action ->
            if (action.typeId == SECOND_STEP) SystemStepOutcome(false, "recorded failure")
            else SystemStepOutcome(true)
        }
        fixture.press(A)
        assertTrue("A alone must not start the first run", fixture.reports.isEmpty())
        fixture.press(B)
        assertEquals(listOf(FIRST_STEP, SECOND_STEP), fixture.steps)
        fixture.reports.single().let {
            assertEquals(SystemRunReport.STATUS_FAILED, it.status)
            assertEquals(2, it.steps)
            assertEquals("$SECOND_STEP: recorded failure", it.detail)
        }
        assertTrue(fixture.logs.any { "stopped two-key rule" in it && "recorded failure" in it })

        // Past the physical-key dedupe interval, but well inside the ALL matching window.
        fixture.press(A, afterMs = 1_100L)
        assertEquals("A alone must not replay the completed prefix using the previous B",
            listOf(FIRST_STEP, SECOND_STEP), fixture.steps)
        assertEquals(1, fixture.reports.size)
        fixture.press(B)
        assertEquals(listOf(FIRST_STEP, SECOND_STEP, FIRST_STEP, SECOND_STEP), fixture.steps)
        assertEquals(listOf(SystemRunReport.STATUS_FAILED, SystemRunReport.STATUS_FAILED),
            fixture.reports.map { it.status })
    }

    @Test
    fun rejectedAllRunLeavesTheWindowAvailable() {
        val fixture = Fixture { SystemStepOutcome(true) }
        fixture.canRunSecondStep = false
        fixture.press(A)
        fixture.press(B)
        assertTrue("a genuine rejection must not execute the prefix", fixture.steps.isEmpty())
        assertEquals(SystemRunReport.STATUS_APP_ONLY, fixture.reports.single().status)

        fixture.canRunSecondStep = true
        fixture.press(A, afterMs = 1_100L)
        assertEquals("after refusal the previous B is still available", listOf(FIRST_STEP, SECOND_STEP), fixture.steps)
        assertEquals(listOf(SystemRunReport.STATUS_APP_ONLY, SystemRunReport.STATUS_SUCCESS),
            fixture.reports.map { it.status })
    }

    private class Fixture(outcome: (SystemComponentEntry) -> SystemStepOutcome) {
        private var now = 1_000L
        val steps = mutableListOf<String>()
        val reports = mutableListOf<SystemRunReport>()
        val logs = mutableListOf<String>()
        var canRunSecondStep = true

        private val runtime = SystemTriggerRuntime(
            log = { logs += it },
            store = RuleSnapshotStore().also { store ->
                val rule = SystemRuleEntry(
                    id = "all-keys",
                    cmdId = 1,
                    name = "two-key rule",
                    triggers = listOf(A, B).map { code ->
                        SystemComponentEntry(TriggerTypes.KEY_EVENT, "key $code", params = mapOf("keyCode" to "$code"))
                    },
                    actions = listOf(
                        SystemComponentEntry(FIRST_STEP, "record prefix"),
                        SystemComponentEntry(SECOND_STEP, "record outcome"),
                    ),
                    triggerMatch = MatchSpec(MatchMode.ALL, windowSeconds = 5),
                    executionSide = SystemActionWhitelist.EXECUTION_SYSTEM,
                )
                val raw = SystemRuleSnapshotCodec.encode(SystemRuleSnapshot(1, now, listOf(rule)))
                store.refresh(mapOf(
                    SystemRuleSnapshotCodec.KEY_JSON to raw,
                    SystemRuleSnapshotCodec.KEY_HASH to SystemRuleSnapshotCodec.hash(raw),
                )) { logs += it }
            },
            actions = object : SystemActionRunner {
                override fun supports(typeId: String): Boolean = typeId != SECOND_STEP || canRunSecondStep

                override fun run(entry: SystemComponentEntry, variables: MutableMap<String, Any?>): SystemStepOutcome {
                    steps += entry.typeId
                    return outcome(entry)
                }
            },
            environment = object : TriggerEnvironment {
                override fun zoneOffsetMinutes(atEpochMs: Long): Int = 0
                override fun batteryPercent(): Int? = null
                override fun isCharging(): Boolean = false
                override fun isScreenOn(): Boolean = true
            },
            clock = Clock { now },
            elapsedMs = { now },
            report = { reports += it },
            worker = Executor { it.run() },
        )

        fun press(code: Int, afterMs: Long = 100L) {
            now += afterMs
            runtime.onKey(KeyGestureTracker.KeyGesture(code, KeyGestureTracker.Kind.PLAIN, atEpochMs = now))
        }
    }

    private companion object {
        const val A = 24
        const val B = 25
        const val FIRST_STEP = "action.set_volume"
        const val SECOND_STEP = "action.vibrate"
    }
}
