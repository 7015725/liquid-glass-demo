package com.flowglass.demo.xposed

import com.flowglass.demo.system.KeyCodeNames
import com.flowglass.engine.Clock
import com.flowglass.engine.OnError
import com.flowglass.engine.trigger.NetworkType
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.SystemRunReport
import com.flowglass.engine.trigger.TriggerBinding
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerDispatcher
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerExecutor
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSource
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * System-side execution of key rules.
 *
 * The runtime owns a single worker thread: key callbacks must never block the input path, and
 * actions such as `delay` are allowed to sleep. Dispatch uses the same [TriggerDispatcher] the app
 * uses, so matching semantics cannot drift between the two sides.
 *
 * A rule either runs completely here or not at all: if any action is outside
 * [SystemActionCatalog.supported], the whole rule is left to the app.
 */
internal class SystemTriggerRuntime(
    private val log: (String) -> Unit,
    private val store: RuleSnapshotStore,
    private val actions: SystemActionRunner,
    private val environment: TriggerEnvironment,
    private val clock: Clock = Clock { System.currentTimeMillis() },
    private val report: ((SystemRunReport) -> Unit)? = null,
    private val worker: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "flowglass-system-runtime").apply { isDaemon = true }
    },
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val dispatcher = TriggerDispatcher(
        clock = clock,
        environment = environment,
        executor = SystemRuleExecutor(),
        skipRecorder = { rule, reason, detail, _ ->
            log("system runtime skip ${rule.name}: $reason${if (detail.isBlank()) "" else " $detail"}")
        },
        // Key gestures are already debounced by the gesture tracker; a second window would eat
        // legitimate repeats such as a double press.
        debounceMs = 0,
        // Windows/debounce must not follow a wall clock that the user or NTP can move backwards.
        uptime = Clock { elapsedMs() },
    )

    private val dispatchSnapshot = ThreadLocal<RuleSetSnapshot>()

    fun onKey(gesture: KeyGestureTracker.KeyGesture) {
        val snapshot = store.snapshot
        if (snapshot.rules.isEmpty()) return
        val event = keyEvent(gesture)
        worker.execute {
            HookFailureGuard.run("system runtime key", log) {
                dispatchSnapshot.set(snapshot)
                try {
                    val outcome = dispatcher.dispatch(event, snapshot.rules)
                    if (outcome.executions.isNotEmpty()) {
                        log("system runtime ran ${outcome.executions.size} rule(s) for ${event.data["key.name"]} snapshot=v${snapshot.version}")
                    }
                } finally {
                    dispatchSnapshot.remove()
                }
            }
        }
    }

    /** Pure: translates one gesture into the same event shape the app-side pipeline builds. */
    internal fun keyEvent(gesture: KeyGestureTracker.KeyGesture): TriggerEvent {
        val data = mutableMapOf(
            "key.code" to gesture.keyCode.toString(),
            "key.name" to KeyCodeNames.label(gesture.keyCode),
        )
        return when (gesture.kind) {
            KeyGestureTracker.Kind.COMBINE -> {
                val second = gesture.secondKeyCode ?: 0
                data["key.code1"] = gesture.keyCode.toString()
                data["key.code2"] = second.toString()
                data["key.name2"] = KeyCodeNames.label(second)
                TriggerEvent(
                    kind = TriggerKinds.KEY_COMBINE,
                    source = TriggerSource.SYSTEM,
                    atEpochMs = gesture.atEpochMs,
                    data = data,
                )
            }
            KeyGestureTracker.Kind.SINGLE,
            KeyGestureTracker.Kind.DOUBLE,
            KeyGestureTracker.Kind.TRIPLE,
            KeyGestureTracker.Kind.LONG,
            -> {
                data["key.gesture"] = when (gesture.kind) {
                    KeyGestureTracker.Kind.DOUBLE -> "double"
                    KeyGestureTracker.Kind.TRIPLE -> "triple"
                    KeyGestureTracker.Kind.LONG -> "long"
                    else -> "press"
                }
                data["key.press"] = gesture.pressTimes.coerceIn(1, 3).toString()
                TriggerEvent(
                    kind = TriggerKinds.KEY_GESTURE,
                    source = TriggerSource.SYSTEM,
                    atEpochMs = gesture.atEpochMs,
                    data = data,
                )
            }
            KeyGestureTracker.Kind.PLAIN -> TriggerEvent(
                kind = TriggerKinds.KEY_DOWN,
                source = TriggerSource.SYSTEM,
                atEpochMs = gesture.atEpochMs,
                data = data,
            )
        }
    }

    /** Runs the rule's action chain when every step is supported here. */
    private inner class SystemRuleExecutor : TriggerExecutor {
        override fun isRunning(rule: TriggerRule): Boolean = false

        override fun execute(
            rule: TriggerRule,
            binding: TriggerBinding,
            reason: String,
            variables: Map<String, Any?>,
            readOnlyNames: Set<String>,
        ): Boolean {
            val startedAt = elapsedMs()
            fun durationMs() = (elapsedMs() - startedAt).coerceAtLeast(0L)
            fun finish(ok: Boolean, steps: Int, detail: String) {
                val at = clock.nowEpochMs()
                val duration = durationMs()
                log(
                    "system runtime ${if (ok) "finished" else "stopped"} ${rule.name} " +
                        "after $steps action(s) in ${duration}ms${if (detail.isBlank()) "" else ": $detail"}",
                )
                report?.invoke(
                    SystemRunReport(
                        ruleId = rule.id,
                        ruleName = rule.name,
                        status = if (ok) SystemRunReport.STATUS_SUCCESS else SystemRunReport.STATUS_FAILED,
                        durationMs = duration,
                        steps = steps,
                        detail = detail,
                        atEpochMs = at,
                    ),
                )
            }

            val entry = dispatchSnapshot.get()?.entries?.get(rule.id) ?: run {
                log("system runtime missing snapshot entry for ${rule.name}")
                return false
            }
            if (entry.executionSide != SystemActionWhitelist.EXECUTION_SYSTEM) return false
            val activeActions = entry.actions.filter { it.enabled }
            val unsupported = activeActions.firstOrNull { !actions.supports(it.typeId) }
            if (unsupported != null) {
                val reason = "${unsupported.typeId} (${SystemActionCatalog.appOnlyReason(unsupported.typeId)})"
                log("system runtime leaves ${rule.name} to the app: $reason")
                report?.invoke(
                    SystemRunReport(
                        ruleId = rule.id,
                        ruleName = rule.name,
                        status = SystemRunReport.STATUS_APP_ONLY,
                        durationMs = durationMs(),
                        detail = reason,
                        atEpochMs = clock.nowEpochMs(),
                    ),
                )
                return false
            }
            // A stored ownership marker can outlive the eligibility policy that produced it.
            // Recheck the complete entry before executing even the first step.
            if (!SystemActionWhitelist.canRunOnSystem(entry)) return false
            fun runActions() {
                val values = variables.toMutableMap()
                var firstFailure: String? = null
                var executed = 0
                for ((index, action) in activeActions.withIndex()) {
                    val remaining = MAX_RULE_MS - durationMs()
                    if (remaining <= 0L ||
                        (action.typeId == "action.delay" && SystemActionCatalog.delayDurationMs(action) > remaining)
                    ) {
                        return finish(false, index, "执行超过 ${MAX_RULE_MS}ms 上限")
                    }
                    var outcome = actions.run(action, values)
                    if (!outcome.ok && action.onError == OnError.RETRY) {
                        outcome = actions.run(action, values)
                    }
                    executed = index + 1
                    // Synchronous platform calls can return late; never report a late success.
                    if (durationMs() >= MAX_RULE_MS) return finish(false, executed, "执行超过 ${MAX_RULE_MS}ms 上限")
                    if (!outcome.ok) {
                        val detail = "${action.typeId}: ${outcome.detail}"
                        if (firstFailure == null) firstFailure = detail
                        if (action.onError != OnError.CONTINUE) {
                            return finish(false, executed, detail)
                        }
                    }
                }
                // CONTINUE is not success: the summary stays failed while later actions still run.
                finish(firstFailure == null, executed, firstFailure.orEmpty())
            }

            runActions()
            // The dispatcher consumes the ALL window on acceptance, even when the run failed.
            return true
        }
    }

    private companion object {
        const val MAX_RULE_MS = 15_000L
    }
}

/** Battery/screen/DND state read from the system context; unknown values stay null. */
internal class SystemTriggerEnvironment(
    private val contextProvider: () -> android.content.Context?,
) : TriggerEnvironment {
    override fun zoneOffsetMinutes(atEpochMs: Long): Int =
        java.util.TimeZone.getDefault().getOffset(atEpochMs) / 60_000

    override fun batteryPercent(): Int? = runCatching {
        val context = contextProvider() ?: return null
        val manager = context.getSystemService(android.content.Context.BATTERY_SERVICE)
            as? android.os.BatteryManager ?: return null
        manager.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }.getOrNull()

    override fun isCharging(): Boolean = runCatching {
        val context = contextProvider() ?: return false
        val manager = context.getSystemService(android.content.Context.BATTERY_SERVICE)
            as? android.os.BatteryManager ?: return false
        manager.isCharging
    }.getOrDefault(false)

    override fun isScreenOn(): Boolean = runCatching {
        val context = contextProvider() ?: return false
        val power = context.getSystemService(android.content.Context.POWER_SERVICE)
            as? android.os.PowerManager ?: return false
        power.isInteractive
    }.getOrDefault(false)

    override fun isDndOn(): Boolean? = runCatching {
        val context = contextProvider() ?: return null
        val notification = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE)
            as? android.app.NotificationManager ?: return null
        val filter = notification.currentInterruptionFilter
        if (filter == android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN) null
        else filter != android.app.NotificationManager.INTERRUPTION_FILTER_ALL
    }.getOrNull()

    override fun networkType(): NetworkType = NetworkType.NONE
}
