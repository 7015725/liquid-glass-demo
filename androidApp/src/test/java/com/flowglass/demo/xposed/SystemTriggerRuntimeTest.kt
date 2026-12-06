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

    private class RetryingRunner : SystemActionRunner {
        val ran = mutableListOf<String>()
        private var attempts = 0
        override fun supports(typeId: String): Boolean = true
        override fun run(
            entry: SystemComponentEntry,
            variables: MutableMap<String, Any?>,
        ): SystemStepOutcome {
            ran += entry.typeId
            attempts++
            return if (attempts == 1) SystemStepOutcome(false, "transient") else SystemStepOutcome(true)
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
    fun staleSystemMarkerCannotRunAConditionThatNeedsTheAppNetworkState() {
        val rule = keyRule().copy(conditions = listOf(
            SystemComponentEntry("condition.network_type", "网络", params = mapOf("network" to "\"none\"")),
        ))
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val runtime = SystemTriggerRuntime(
            log = { logs += it }, store = storeWith(rule), actions = runner,
            environment = SystemTriggerEnvironment { null }, clock = Clock { now }, worker = direct,
        )
        runtime.onKey(plain())
        assertTrue("旧快照不得因默认离线状态误跑动作", runner.ran.isEmpty())
    }

    @Test
    fun systemSideNeverEvaluatesPersistedVariableConditions() {
        val rule = keyRule().copy(conditions = listOf(
            SystemComponentEntry(
                "condition.variable", "变量",
                params = mapOf("left" to "{{armed}}", "op" to "unset"),
            ),
        ))
        val runner = RecordingRunner(SystemActionCatalog.supported)
        runtime(storeWith(rule), runner).onKey(plain())
        assertTrue("系统侧没有持久变量，unset 不得被当成已满足", runner.ran.isEmpty())
    }

    @Test
    fun systemSideNeverEvaluatesAppProcessConditions() {
        val rule = keyRule().copy(conditions = listOf(
            SystemComponentEntry(
                "condition.app_process_state", "进程状态",
                params = mapOf("app" to "\"com.example\"", "state" to "\"running\""),
            ),
        ))
        val runner = RecordingRunner(SystemActionCatalog.supported)
        runtime(storeWith(rule), runner).onKey(plain())
        assertTrue("系统侧没有应用进程状态，规则必须留给应用侧", runner.ran.isEmpty())
    }

    @Test
    fun staleSystemMarkerCannotPartiallyRunUnsupportedNavigation() {
        val rule = keyRule(actions = listOf(
            SystemComponentEntry("action.vibrate", "振动"),
            SystemComponentEntry("action.global_action", "系统导航", params = mapOf("action" to "\"lock\"")),
        ))
        val runner = RecordingRunner(SystemActionCatalog.supported)
        runtime(storeWith(rule), runner).onKey(plain())
        assertTrue("后续导航需应用侧时，前序步骤也不能先在系统侧执行", runner.ran.isEmpty())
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
    fun alreadyRecognizedGesturesAreNotThrottledByShape() {
        var elapsed = 1_000L
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val runtime = SystemTriggerRuntime(
            log = { logs += it }, store = storeWith(keyRule()), actions = runner,
            environment = environment, clock = Clock { now }, report = { reports += it },
            worker = direct, elapsedMs = { elapsed },
        )

        runtime.onKey(plain())
        elapsed += 500
        runtime.onKey(plain())

        assertEquals(
            listOf("action.delay", "action.vibrate", "action.delay", "action.vibrate"),
            runner.ran,
        )
    }

    @Test
    fun wallClockRollbackDoesNotSilenceTheSameKey() {
        var elapsed = 10_000L
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val runtime = SystemTriggerRuntime(
            log = { logs += it },
            store = storeWith(keyRule(actions = listOf(SystemComponentEntry("action.vibrate", "提示")))),
            actions = runner, environment = environment, clock = Clock { now },
            report = { reports += it }, worker = direct, elapsedMs = { elapsed },
        )

        runtime.onKey(plain())
        assertEquals(1, reports.size)

        // 墙钟回拨不影响实体事件去重：每次新的物理按压都必须执行，不能被形状窗口静默。
        now -= 3_600_000
        elapsed += 500
        runtime.onKey(plain())
        assertEquals("回拨后独立按键不能被静默", 2, reports.size)

        elapsed += 500
        runtime.onKey(plain())
        assertEquals(3, reports.size)
    }

    @Test
    fun differentKeyCodesAreNotMerged() {
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val runtime = runtime(storeWith(keyRule()), runner)
        runtime.onKey(plain(24))
        runtime.onKey(plain(25)) // matches no rule, but must not be merged with key 24
        assertEquals(2, runner.ran.size)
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
    fun continueRunsLaterActionsButStillReportsFailure() {
        val runner = FailingRunner()
        val actions = listOf(
            SystemComponentEntry(
                "action.delay", "延时",
                params = mapOf("duration" to "10"), onError = com.flowglass.engine.OnError.CONTINUE,
            ),
            SystemComponentEntry(
                "action.vibrate", "振动",
                params = mapOf("duration" to "50"), onError = com.flowglass.engine.OnError.CONTINUE,
            ),
        )

        runtime(storeWith(keyRule(actions = actions)), runner).onKey(plain())

        assertEquals(listOf("action.delay", "action.vibrate"), runner.ran)
        val report = reports.single()
        assertEquals(SystemRunReport.STATUS_FAILED, report.status)
        assertEquals(2, report.steps)
        assertTrue("detail=${report.detail}", report.detail.contains("action.delay"))
    }

    @Test
    fun retryRunsTheActionTwiceBeforeContinuing() {
        val runner = RetryingRunner()
        val actions = listOf(
            SystemComponentEntry(
                "action.delay", "延时",
                params = mapOf("duration" to "10"), onError = com.flowglass.engine.OnError.RETRY,
            ),
            SystemComponentEntry("action.vibrate", "振动", params = mapOf("duration" to "50")),
        )

        runtime(storeWith(keyRule(actions = actions)), runner).onKey(plain())

        assertEquals(listOf("action.delay", "action.delay", "action.vibrate"), runner.ran)
        assertEquals(SystemRunReport.STATUS_SUCCESS, reports.single().status)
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
    @Test
    fun aDelayThatCannotFitDoesNotBlockTheNextKeyRule() {
        val a = keyRule(actions = listOf(SystemComponentEntry("action.delay", "等候", params = mapOf("duration" to "20000"))))
        val b = keyRule(id = "r2", keyCode = 25, actions = listOf(SystemComponentEntry("action.vibrate", "提示")))
        val runner = RecordingRunner(SystemActionCatalog.supported)
        val runtime = runtime(storeWith(a, b), runner)
        runtime.onKey(plain(24))
        runtime.onKey(plain(25))
        assertEquals(listOf("action.vibrate"), runner.ran)
        assertEquals(listOf(SystemRunReport.STATUS_FAILED, SystemRunReport.STATUS_SUCCESS), reports.map { it.status })
        assertEquals(0, reports.first().steps)
    }

    @Test
    fun lateFinalStepIsNotASuccessEvenWhenTheWallClockMovesBackwards() {
        var elapsed = 240L
        val runner = object : SystemActionRunner {
            override fun supports(typeId: String) = true
            override fun run(entry: SystemComponentEntry, variables: MutableMap<String, Any?>): SystemStepOutcome {
                elapsed += 16_000
                now -= 100
                return SystemStepOutcome(true)
            }
        }
        val runtime = SystemTriggerRuntime(log = { logs += it }, store = storeWith(keyRule(actions = listOf(
            SystemComponentEntry("action.vibrate", "提示"),
        ))), actions = runner, environment = environment, clock = Clock { now },
            report = { reports += it }, worker = direct, elapsedMs = { elapsed })
        runtime.onKey(plain())
        val report = reports.single()
        assertEquals(SystemRunReport.STATUS_FAILED, report.status)
        assertEquals(16_000L, report.durationMs)
        assertEquals(now, report.atEpochMs)
    }

    @Test
    fun delayMustFitTheRemainingBudgetNotTheOriginalBudget() {
        var elapsed = 0L
        val ran = mutableListOf<String>()
        val runner = object : SystemActionRunner {
            override fun supports(typeId: String) = true
            override fun run(entry: SystemComponentEntry, variables: MutableMap<String, Any?>): SystemStepOutcome {
                ran += entry.typeId
                elapsed += 12_000
                return SystemStepOutcome(true)
            }
        }
        val runtime = SystemTriggerRuntime(log = { logs += it }, store = storeWith(keyRule(actions = listOf(
            SystemComponentEntry("action.vibrate", "提示"),
            SystemComponentEntry("action.delay", "等候", params = mapOf("duration" to "4000")),
        ))), actions = runner, environment = environment, clock = Clock { now },
            report = { reports += it }, worker = direct, elapsedMs = { elapsed })
        runtime.onKey(plain())
        assertEquals(listOf("action.vibrate"), ran)
        assertEquals(SystemRunReport.STATUS_FAILED, reports.single().status)
        assertEquals(1, reports.single().steps)
    }

}
