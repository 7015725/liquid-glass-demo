package com.flowglass.demo.xposed

import com.flowglass.engine.Clock
import com.flowglass.engine.trigger.NetworkType
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.SystemComponentEntry
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.SystemRuleSnapshot
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.engine.trigger.SystemRunReport
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerTypes
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemTriggerRuntimeTest {

    private val logs = mutableListOf<String>()
    private var now = 1_000L

    private val direct = Executor { it.run() }

    private val environment = object : TriggerEnvironment {
        override fun zoneOffsetMinutes(atEpochMs: Long): Int = 480
        override fun batteryPercent(): Int = 80
        override fun isCharging(): Boolean = false
        override fun isScreenOn(): Boolean = true
        override fun networkType(): NetworkType = NetworkType.WIFI
    }

    private val reports = mutableListOf<SystemRunReport>()

    private class FailingRunner : SystemActionRunner {
        val ran = mutableListOf<String>()
        override fun supports(typeId: String): Boolean = true
        override fun run(
            entry: SystemComponentEntry,
            variables: MutableMap<String, Any?>,
        ): SystemStepOutcome {
            ran += entry.typeId
            return SystemStepOutcome(false, "boom")
        }
    }

    private class RecordingRunner(private val supported: Set<String>) : SystemActionRunner {
        val ran = mutableListOf<String>()
        override fun supports(typeId: String): Boolean = typeId in supported
        override fun run(
            entry: SystemComponentEntry,
            variables: MutableMap<String, Any?>,
        ): SystemStepOutcome {
            ran += entry.typeId
            return SystemStepOutcome(true)
        }
    }

    private fun keyRule(
        id: String = "r1",
        keyCode: Int = 24,
        actions: List<SystemComponentEntry> = listOf(
            SystemComponentEntry("action.delay", "延时", params = mapOf("duration" to "10")),
            SystemComponentEntry("action.vibrate", "振动", params = mapOf("duration" to "50")),
        ),
    ) = SystemRuleEntry(
        id = id,
        cmdId = 1,
        name = "音量键规则",
        enabled = true,
        triggers = listOf(
            SystemComponentEntry(
                typeId = TriggerTypes.KEY_EVENT,
                name = "按键",
                params = mapOf("keyCode" to keyCode.toString(), "intercept" to "\"off\""),
            ),
        ),
        actions = actions,
        executionSide = SystemActionWhitelist.EXECUTION_SYSTEM,
    )

    private fun storeWith(vararg rules: SystemRuleEntry): RuleSnapshotStore {
        val store = RuleSnapshotStore()
        val raw = SystemRuleSnapshotCodec.encode(SystemRuleSnapshot(1, now, rules.toList()))
        store.refresh(
            mapOf(
                SystemRuleSnapshotCodec.KEY_JSON to raw,
                SystemRuleSnapshotCodec.KEY_HASH to SystemRuleSnapshotCodec.hash(raw),
            ),
        ) { logs += it }
        return store
    }

    private fun runtime(
        store: RuleSnapshotStore,
        runner: SystemActionRunner,
    ) = SystemTriggerRuntime(
        log = { logs += it },
        store = store,
        actions = runner,
        environment = environment,
        clock = Clock { now },
        report = { reports += it },
        worker = direct,
    )

    private fun plain(code: Int = 24) = KeyGestureTracker.KeyGesture(
        keyCode = code,
        kind = KeyGestureTracker.Kind.PLAIN,
        atEpochMs = now,
    )

    @Test
    fun supportedRuleExecutesEveryActionInOrder() {
        val runner = RecordingRunner(SystemActionCatalog.supported)
        runtime(storeWith(keyRule()), runner).onKey(plain())

        assertEquals(listOf("action.delay", "action.vibrate"), runner.ran)
        assertTrue(logs.any { it.contains("finished") })
    }

    @Test
    fun oneUnsupportedActionLeavesTheWholeRuleToTheApp() {
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val rule = keyRule(
            actions = listOf(
                SystemComponentEntry("action.delay", "延时", params = mapOf("duration" to "10")),
                SystemComponentEntry("action.post_notification", "通知", params = mapOf("title" to "\"hi\"")),
            ),
        )
        runtime(storeWith(rule), runner).onKey(plain())

        assertTrue(runner.ran.isEmpty())
        assertTrue(logs.any { it.contains("leaves") && it.contains("action.post_notification") })
    }

    @Test
    fun sameGestureIsOnlyClaimedOnce() {
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val runtime = runtime(storeWith(keyRule()), runner)

        runtime.onKey(plain())
        runtime.onKey(plain())

        assertEquals(listOf("action.delay", "action.vibrate"), runner.ran)
        assertFalse(runtime.claim("PLAIN", 24, null, 1, nowEpochMs = now + 500))
        assertTrue(runtime.claim("PLAIN", 25, null, 1, nowEpochMs = now + 500))
    }

    @Test
    fun aDifferentKeyCodeIsNotDeduped() {
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val runtime = runtime(storeWith(keyRule()), runner)
        runtime.onKey(plain(24))
        runtime.onKey(plain(25)) // matches no rule, but must not be deduped against key 24
        assertEquals(2, runner.ran.size)
        assertTrue(runtime.claim("PLAIN", 26, null, 1, nowEpochMs = now + 100))
    }

    @Test
    fun noRulesMeansNoWorkAtAll() {
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val runtime = runtime(storeWith(), runner)
        runtime.onKey(plain())
        assertTrue(runner.ran.isEmpty())
    }

    @Test
    fun gestureAndCombinationEventsUseTheSameShapeAsTheApp() {
        val runtime = runtime(storeWith(), RecordingRunner(emptySet()))
        val double = KeyGestureTracker.KeyGesture(
            keyCode = 24,
            kind = KeyGestureTracker.Kind.DOUBLE,
            pressTimes = 2,
            atEpochMs = now,
        )
        val gestureEvent = runtime.keyEvent(double)
        assertEquals(TriggerKinds.KEY_GESTURE, gestureEvent.kind)
        assertEquals("double", gestureEvent.data["key.gesture"])
        assertEquals("2", gestureEvent.data["key.press"])

        val combine = KeyGestureTracker.KeyGesture(
            keyCode = 24,
            kind = KeyGestureTracker.Kind.COMBINE,
            secondKeyCode = 25,
            atEpochMs = now,
        )
        val combineEvent = runtime.keyEvent(combine)
        assertEquals(TriggerKinds.KEY_COMBINE, combineEvent.kind)
        assertEquals("24", combineEvent.data["key.code1"])
        assertEquals("25", combineEvent.data["key.code2"])

        val plainEvent = runtime.keyEvent(plain())
        assertEquals(TriggerKinds.KEY_DOWN, plainEvent.kind)
        assertEquals("24", plainEvent.data["key.code"])
    }

    @Test
    fun aSuccessfulRunReportsItsStepCountAndDuration() {
        val runner = RecordingRunner(SystemActionCatalog.supported)
        runtime(storeWith(keyRule()), runner).onKey(plain())

        val report = reports.single()
        assertEquals(SystemRunReport.STATUS_SUCCESS, report.status)
        assertEquals(2, report.steps)
        assertEquals("r1", report.ruleId)
        assertEquals("音量键规则", report.ruleName)
        assertTrue(report.durationMs >= 0)
    }

    @Test
    fun aFailedStepReportsTheActionThatBroke() {
        val runner = FailingRunner()
        runtime(storeWith(keyRule()), runner).onKey(plain())

        val report = reports.single()
        assertEquals(SystemRunReport.STATUS_FAILED, report.status)
        assertTrue(report.detail.contains("action.delay"))
        assertTrue(report.detail.contains("boom"))
        assertEquals(1, report.steps)
    }

    @Test
    fun aRuleLeftToTheAppStillReportsWhy() {
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val rule = keyRule(
            actions = listOf(SystemComponentEntry("action.post_notification", "通知")),
        )
        runtime(storeWith(rule), runner).onKey(plain())

        val report = reports.single()
        assertEquals(SystemRunReport.STATUS_APP_ONLY, report.status)
        assertTrue(report.detail.contains("action.post_notification"))
    }

    @Test
    fun appSideRulesDoNotReportAtAll() {
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val rule = keyRule().copy(executionSide = SystemActionWhitelist.EXECUTION_APP)
        runtime(storeWith(rule), runner).onKey(plain())
        assertTrue(reports.isEmpty())
    }
}
