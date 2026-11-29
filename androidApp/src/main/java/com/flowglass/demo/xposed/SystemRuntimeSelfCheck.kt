package com.flowglass.demo.xposed

import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.Clock
import com.flowglass.engine.trigger.TriggerBinding
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerDispatcher
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerExecutor
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSource
import kotlinx.serialization.json.JsonPrimitive

/**
 * Debug-only proof that the rule engine loads and runs inside `system_server`.
 *
 * Phase P0 of the system-side execution plan. The hook process is not the app process, so the
 * engine has to be exercised on its own class loader, clock and executor before any rule
 * snapshot work starts. This check never reads user rules and never executes an action: it builds
 * one rule in memory, dispatches one synthetic key event and reports the outcome to the LSPosed
 * log. It runs once per system_server install, costs well under a millisecond and is kept in
 * release builds so a field device can prove the engine loaded on this ROM.
 */
internal object SystemRuntimeSelfCheck {

    private const val TRIGGER_ID = "trigger.key_event"
    private const val KEY_CODE = 24

    fun run(log: (String) -> Unit, sink: (String) -> Unit = {}) {
        // Both the API 101 entry and the legacy entry can fire on the same framework; run once.
        if (!started.compareAndSet(false, true)) return
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val result = runCatching { dispatchOnce() }
        val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
        result
            .onSuccess { executions ->
                report("system-runtime selfcheck ok in ${elapsed}ms: matched=$executions", log, sink)
            }
            .onFailure { error ->
                report(
                    "system-runtime selfcheck failed in ${elapsed}ms: " +
                        "${error.javaClass.name}: ${error.message}",
                    log,
                    sink,
                )
            }
    }

    /**
     * LSPosed's own module log drops INFO lines from the system process on some frameworks
     * (Vector 2.2 among them), so the same message goes to logcat under a dedicated tag that
     * `adb logcat -s FlowGlass/SelfCheck` can read on any device.
     */
    private fun report(message: String, log: (String) -> Unit, sink: (String) -> Unit) {
        log(message)
        runCatching { android.util.Log.i(TAG, message) }
        runCatching { sink(message) }
    }

    private const val TAG = "FlowGlass/SelfCheck"
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun dispatchOnce(): Int {
        check(BuiltInComponents.all.any { it.typeId == TRIGGER_ID }) { "engine is missing $TRIGGER_ID" }
        val rule = TriggerRule(
            id = "system-selfcheck",
            cmdId = -1L,
            name = "system runtime selfcheck",
            enabled = true,
            triggers = listOf(
                TriggerComponent(
                    typeId = TRIGGER_ID,
                    name = "按键",
                    params = mapOf(
                        "keyCode" to JsonPrimitive(KEY_CODE),
                        "intercept" to JsonPrimitive("off"),
                    ),
                ),
            ),
        )
        var executions = 0
        val dispatcher = TriggerDispatcher(
            clock = Clock { System.currentTimeMillis() },
            environment = SelfCheckEnvironment,
            executor = object : TriggerExecutor {
                override fun isRunning(rule: TriggerRule): Boolean = false

                override fun execute(
                    rule: TriggerRule,
                    binding: TriggerBinding,
                    reason: String,
                    variables: Map<String, Any?>,
                    readOnlyNames: Set<String>,
                ): Boolean {
                    executions += 1
                    return true
                }
            },
            skipRecorder = { _, _, _, _ -> },
        )
        val outcome = dispatcher.dispatch(
            TriggerEvent(
                kind = TriggerKinds.KEY_DOWN,
                source = TriggerSource.SYSTEM,
                atEpochMs = System.currentTimeMillis(),
                data = mapOf("key.code" to KEY_CODE.toString()),
            ),
            listOf(rule),
        )
        check(outcome.executions.size == 1) {
            "dispatch matched ${outcome.executions.size} rules, expected 1"
        }
        check(executions == 1) { "executor ran $executions times, expected 1" }
        return executions
    }

    private object SelfCheckEnvironment : TriggerEnvironment {
        override fun zoneOffsetMinutes(atEpochMs: Long): Int = 480
        override fun batteryPercent(): Int = 50
        override fun isCharging(): Boolean = true
        override fun isScreenOn(): Boolean = true
    }
}
