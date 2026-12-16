package com.flowglass.engine.trigger

import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.Clock
import com.flowglass.engine.EnvironmentVariables
import com.flowglass.engine.ExecutionLayer
import com.flowglass.engine.MatchMode
import com.flowglass.engine.MatchSpec
import com.flowglass.engine.OutputCatalog
import com.flowglass.engine.OutputValues
import com.flowglass.engine.VariableType
import com.flowglass.engine.isSupportedForTrigger
import com.flowglass.engine.methodhook.MethodHookVariables
import com.flowglass.engine.unsupportedReason
import com.flowglass.engine.log.NoopTraceSink
import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceRedaction
import com.flowglass.engine.log.TraceSink
import com.flowglass.engine.log.TraceStatus
import com.flowglass.engine.log.newTraceId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Read-only state queried at the moment a trigger fires; nothing here is cached by the rule. */
enum class NetworkType { WIFI, MOBILE, NONE }

interface TriggerEnvironment : com.flowglass.engine.ConditionEnvironment {
    /** Single-argument overload kept for source compatibility with existing host fakes. */
    fun fileExists(path: String): Boolean? = null

    override fun fileExists(path: String, layer: ExecutionLayer?): Boolean? = fileExists(path)

    /**
     * Persisted rule-local and global values keyed by name. Trigger conditions are evaluated outside
     * the rule executor, so the host has to feed them here or `变量判断` treats saved state as unset.
     */
    fun persistedVariables(ruleId: String): Map<String, Any?> = emptyMap()

    /**
     * Monotonic generation of the wall clock. Hosts bump it when they observe a backward jump;
     * replayed events carry the generation current at enqueue, so a pre-rollback event can never
     * join a post-rollback debounce/ALL window. Zero keeps legacy/direct events compatible.
     */
    fun clockEpoch(): Long = 0L
}

interface TriggerExecutor {
    fun isRunning(rule: TriggerRule): Boolean

    /** Number of active runs for the rule; parallel mode uses this to enforce its cap. */
    fun activeCount(rule: TriggerRule): Int = if (isRunning(rule)) 1 else 0

    /** Cancels active runs for RESTART. Hosts that cannot cancel synchronously may keep the default. */
    fun cancel(rule: TriggerRule) {}

    /** Starts the rule and returns false when the repeat policy dropped this trigger. */
    fun execute(
        rule: TriggerRule,
        binding: TriggerBinding,
        reason: String,
        variables: Map<String, Any?>,
        readOnlyNames: Set<String> = emptySet(),
    ): Boolean

    /**
     * Trace-aware entry point. The default delegates to [execute] so existing hosts and tests
     * keep working; TriggerHost overrides it to pass the id into the rule run.
     */
    fun executeTraced(
        rule: TriggerRule,
        binding: TriggerBinding,
        reason: String,
        variables: Map<String, Any?>,
        readOnlyNames: Set<String>,
        traceId: String,
    ): Boolean = execute(rule, binding, reason, variables, readOnlyNames)
}

fun interface TriggerSkipRecorder {
    fun record(rule: TriggerRule, reason: String, detail: String, atEpochMs: Long)
}

data class TriggerExecution(
    val rule: TriggerRule,
    val binding: TriggerBinding,
    val reason: String,
    val variables: Map<String, Any?>,
    val readOnlyNames: Set<String> = emptySet(),
    val traceId: String = "",
)

data class TriggerSkip(
    val rule: TriggerRule,
    val reason: String,
    val detail: String,
)

data class DispatchOutcome(
    val executions: List<TriggerExecution> = emptyList(),
    val skips: List<TriggerSkip> = emptyList(),
    val debounced: Int = 0,
    val dropped: Int = 0,
    val queued: Int = 0,
)

data class TriggerConditionEvaluation(
    val component: TriggerComponent,
    val passed: Boolean,
    val detail: String,
)

data class ConditionOutcome(
    val passed: Boolean,
    val failed: List<String> = emptyList(),
    val evaluations: List<TriggerConditionEvaluation> = emptyList(),
    /** Overrides the default "条件不满足：..." copy for empty/unsupported modes. */
    val reason: String = "",
) {
    val detail: String get() = reason.ifBlank { "条件不满足：${failed.joinToString("、")}" }
}

object TriggerConditions {
    fun evaluate(
        conditions: List<TriggerComponent>,
        environment: TriggerEnvironment,
        nowEpochMs: Long,
        zoneOffsetMinutes: Int,
        variables: Map<String, Any?> = emptyMap(),
        match: MatchSpec = MatchSpec(mode = MatchMode.ALL),
        ruleId: String = "",
    ): ConditionOutcome {
        val mode = match.mode
        val unsupported = match.unsupportedReason(condition = true)
        if (unsupported != null) return ConditionOutcome(false, reason = unsupported)
        val active = conditions.filter { it.enabled }
        if (active.isEmpty()) {
            return when (mode) {
                MatchMode.ANY -> ConditionOutcome(false, reason = "没有可判断的条件")
                MatchMode.NONE -> ConditionOutcome(true)
                else -> ConditionOutcome(true)
            }
        }
        val evaluations = mutableListOf<TriggerConditionEvaluation>()
        val pendingCounters = mutableListOf<com.flowglass.engine.RuleComponent>()
        // Environment values use their own `env.` namespace; explicit persisted/trigger values
        // cannot collide with them and stay authoritative if a caller already supplied one.
        // Only snapshot the environment when an active condition actually references `{env.*}`.
        val usesEnv = active.any { condition ->
            condition.params.values.any { value ->
                (value as? kotlinx.serialization.json.JsonPrimitive)
                    ?.takeIf { it.isString }?.content?.contains("{env.") == true
            }
        }
        val scopedVariables = if (usesEnv) {
            EnvironmentVariables.read(nowEpochMs, environment)
                .mapKeys { (name, _) -> "env.$name" } + variables
        } else variables
        var passed = when (mode) {
            MatchMode.ALL, MatchMode.NONE -> true
            MatchMode.ANY, MatchMode.CUSTOM -> false
        }
        for (condition in active) {
            val component = com.flowglass.engine.RuleComponent(
                type = condition.typeId,
                params = condition.params,
                id = condition.itemId.takeIf { it != 0L },
                invert = condition.invert,
                enabled = condition.enabled,
            )
            val isCounter = condition.typeId == "condition.trigger_count"
            val result = com.flowglass.engine.Conditions.evaluateDetailed(
                component,
                scopedVariables,
                environment,
                nowEpochMs,
                ruleId = ruleId,
                sideEffectFree = isCounter,
                previewNextCounter = isCounter,
            )
            evaluations += TriggerConditionEvaluation(condition, result.passed, result.detail)
            if (isCounter) pendingCounters += component
            when (mode) {
                MatchMode.ALL -> if (!result.passed) {
                    passed = false
                    break
                }
                MatchMode.ANY -> if (result.passed) {
                    passed = true
                    break
                }
                MatchMode.NONE -> if (result.passed) {
                    passed = false
                    break
                }
                MatchMode.CUSTOM -> {
                    passed = false
                    break
                }
            }
        }
        if (passed && pendingCounters.isNotEmpty()) {
            pendingCounters.forEach { counterComp ->
                com.flowglass.engine.Conditions.evaluateDetailed(
                    counterComp,
                    scopedVariables,
                    environment,
                    nowEpochMs,
                    ruleId = ruleId,
                    sideEffectFree = false,
                )
            }
        }
        val failed = when (mode) {
            MatchMode.NONE -> evaluations.filter { it.passed }.map { it.component.name }
            else -> evaluations.filterNot { it.passed }.map { it.component.name }
        }
        return ConditionOutcome(passed, failed, evaluations)
    }
}

/** Public so the editor's policy copy can quote the engine limit instead of duplicating it. */
const val MAX_PARALLEL_RUNS = 3
const val MAX_QUEUED_RUNS = 10

/**
 * Wall-clock steps larger than this are treated as a new occurrence epoch. Small NTP corrections
 * keep the current anchors; a real rollback must not let pre-rollback occurrences satisfy or
 * debounce post-rollback events.
 */
private const val ROLLBACK_TOLERANCE_MS = 1_000L

/**
 * Event -> trigger match -> debounce -> condition -> execute.
 *
 * Matching uses the event occurrence time ([TriggerEvent.atEpochMs]) end to end. Replaying a
 * queued event hours later must not turn two real key presses three seconds apart into one
 * debounced action, and must not merge two events that really were far apart into one ALL
 * window. The dispatch clock only stamps diagnostics; [uptime] only throttles skip logs.
 */
class TriggerDispatcher(
    private val clock: Clock,
    private val environment: TriggerEnvironment,
    private val executor: TriggerExecutor,
    private val skipRecorder: TriggerSkipRecorder,
    private val debounceMs: Long = 2_000,
    private val skipLogIntervalMs: Long = 60_000,
    private val trace: TraceSink = NoopTraceSink,
    private val includeRawEvents: () -> Boolean = { true },
    /**
     * Monotonic/uptime source for skip-log throttling. Debounce and ALL-mode windows deliberately
     * use the event occurrence time instead, so a delayed replay cannot change matching.
     */
    private val uptime: Clock = clock,
) {
    private val lastFired = mutableMapOf<String, Long>()
    private val lastSkipLog = mutableMapOf<String, Long>()
    private val states = TriggerStateStore()
    private val lastEvents = mutableMapOf<String, Long>()
    // ALL mode merges the outputs of every trigger in the conjunction, so the latest event
    // object (not just its timestamp) must survive until the window completes.
    private val lastEventObjects = mutableMapOf<String, TriggerEvent>()
    private val queues = mutableMapOf<String, ArrayDeque<TriggerExecution>>()
    private var lastProcessedAt = 0L
    private var lastUptimeAt = 0L

    private companion object {
        /** IME show/hide can legitimately flip within <1s; keep per-edge debounce short. */
        const val IME_DEBOUNCE_MS = 250L
    }

    fun dispatch(event: TriggerEvent, rules: List<TriggerRule>): DispatchOutcome {
        val processedAt = clock.nowEpochMs()
        // Only the skip-log throttle uses uptime; matching never sees the processing clock.
        val monotonicNow = uptime.nowEpochMs()
        // A wall-clock jump opens a new occurrence epoch: records from before the jump can neither
        // debounce nor complete a conjunction with events after it. Comparing the wall delta with
        // the monotonic delta catches a rollback even when no dispatch happened while the clock was
        // low. Small NTP corrections keep the current anchors.
        if (lastProcessedAt > 0L) {
            val wallDelta = processedAt - lastProcessedAt
            val monotonicDelta = monotonicNow - lastUptimeAt
            val jumpedBack = processedAt + ROLLBACK_TOLERANCE_MS < lastProcessedAt ||
                monotonicNow + ROLLBACK_TOLERANCE_MS < lastUptimeAt
            if (jumpedBack || kotlin.math.abs(wallDelta - monotonicDelta) > ROLLBACK_TOLERANCE_MS) {
                lastFired.clear()
                lastEvents.clear()
                lastEventObjects.clear()
            }
        }
        lastProcessedAt = processedAt
        lastUptimeAt = monotonicNow
        // Occurrence time drives every match/window decision; a zero legacy value means "now".
        val eventAt = event.atEpochMs.takeIf { it > 0L } ?: processedAt
        // Replayed events carry the wall-clock generation they were enqueued in. After a rollback
        // an older generation is incomparable with the new one, so it must not join the new
        // debounce/ALL windows; count it explicitly instead of executing it wrongly.
        val currentEpoch = environment.clockEpoch()
        // -2 = persisted before generations existed; it can never be proven to belong to the
        // current clock and is dropped explicitly. -1 = live/direct event, not queued.
        if (event.clockEpoch == -2L ||
            (event.clockEpoch >= 0L && event.clockEpoch < currentEpoch)
        ) {
            trace.record(
                TraceEvent(
                    traceId = event.traceId.ifBlank { newTraceId() },
                    atEpochMs = processedAt,
                    kind = TraceKind.EVENT,
                    status = TraceStatus.SKIPPED,
                    source = event.source.name,
                    eventKind = event.kind,
                    message = "墙钟回拨前入队的事件已作废",
                    detail = "epoch=${event.clockEpoch} current=$currentEpoch occurred=$eventAt",
                ),
            )
            return DispatchOutcome(dropped = 1)
        }
        val traceId = event.traceId.ifBlank { newTraceId() }
        trace.record(
            TraceEvent(
                traceId = traceId,
                atEpochMs = processedAt,
                kind = TraceKind.EVENT,
                status = TraceStatus.INFO,
                source = event.source.name,
                eventKind = event.kind,
                message = "收到 ${event.kind}",
                detail = buildString {
                    append("occurred=").append(eventAt)
                    if (event.enqueuedAtEpochMs > 0L) {
                        append(" enqueued=").append(event.enqueuedAtEpochMs)
                    }
                    append(" processed=").append(processedAt)
                },
                eventData = TraceRedaction.event(event.data, includeRaw = includeRawEvents()),
            ),
        )
        val offset = environment.zoneOffsetMinutes(eventAt)
        val enabled = rules.filter { it.enabled }
        val maxWindowMs = (enabled.maxOfOrNull { it.triggerMatch.windowSeconds } ?: 0) * 1_000L
        if (maxWindowMs > 0) {
            // Drop the timestamp and the event object together. Keeping a timestamp after its
            // object expired would let a later, larger window satisfy the conjunction with an
            // event whose outputs no longer exist.
            lastEvents.entries.removeAll { (_, at) -> eventAt - at > maxWindowMs }
            lastEventObjects.entries.removeAll { (key, _) -> key !in lastEvents }
        }
        val allBindings = enabled.flatMap { TriggerPlan.bindings(it) }
        val keys = allBindings.map { it.stateKey }.toSet()
        val edgeKeys = allBindings.flatMap { debounceRetentionKeys(it) }.toSet()
        val debounceKeys = keys + edgeKeys + enabled.map { it.conjunctionKey() }
        states.removeMissing(keys)
        lastFired.keys.retainAll(debounceKeys)
        lastSkipLog.keys.retainAll(enabled.map { it.id }.toSet())
        lastEvents.keys.retainAll(keys)
        lastEventObjects.keys.retainAll(keys)
        queues.keys.retainAll(enabled.map { it.id }.toSet())

        val bindings = allBindings.filter { event.source in it.sources }
        val matched = bindings.filter {
            TriggerMatcher.matches(it, event, states, environment.batteryPercent(), monotonicNow)
        }
        matched.forEach {
            // A late event must never overwrite the newest occurrence recorded for the window.
            val previous = lastEvents[it.stateKey]
            if (previous == null || eventAt >= previous) lastEventObjects[it.stateKey] = event
            lastEvents[it.stateKey] = maxOf(previous ?: eventAt, eventAt)
        }

        val executions = mutableListOf<TriggerExecution>()
        val skips = mutableListOf<TriggerSkip>()
        var debounced = 0
        var dropped = 0
        var queued = 0

        for (rule in enabled) {
            if (!rule.triggerMatch.isSupportedForTrigger()) {
                trace.record(
                    TraceEvent(
                        traceId = traceId,
                        atEpochMs = processedAt,
                        kind = TraceKind.MATCH,
                        status = TraceStatus.SKIPPED,
                        level = TraceLevel.WARN,
                        ruleId = rule.id,
                        cmdId = rule.cmdId,
                        ruleName = rule.name,
                        message = "触发器匹配方式未实现",
                        detail = rule.triggerMatch.unsupportedReason(condition = false).orEmpty(),
                    ),
                )
                continue
            }
            val ruleBindings = allBindings.filter { it.rule.id == rule.id }
            val eventBindings = ruleBindings.filter { event.source in it.sources }
            if (eventBindings.isEmpty()) continue // No trigger of this rule listens to this event.
            val currentMatch = matched.firstOrNull { it.rule.id == rule.id }
            // ALL waits for the window, but only a stateful trigger may fire without a binding
            // match: its first event is the baseline, and `allTriggersSatisfied` evaluates the live
            // state instead. Event-type triggers must match, otherwise an unrelated event from a
            // shared source (SystemUI serves qs_tile, keyguard and shade) replays a stale window
            // with the previous event's variables.
            if (rule.triggerMatch.mode == MatchMode.ALL &&
                !allTriggersSatisfied(ruleBindings, rule.triggerMatch.windowSeconds, eventAt)
            ) {
                continue
            }
            val binding = if (rule.triggerMatch.mode == MatchMode.ALL) {
                currentMatch
                    ?: eventBindings.firstOrNull { TriggerMatcher.isStateful(it) }
                    ?: continue
            } else {
                currentMatch ?: continue
            }
            val debounceKey = if (rule.triggerMatch.mode == MatchMode.ALL) {
                rule.conjunctionKey()
            } else {
                debounceKeyFor(binding, event)
            }
            if (!allowsDebounce(debounceKey, eventAt, debounceWindowFor(binding))) {
                // The debounce key contains trigger parameters and is only for in-memory state.
                trace.record(
                    TraceEvent(
                        traceId = traceId,
                        atEpochMs = processedAt,
                        kind = TraceKind.MATCH,
                        status = TraceStatus.DEBOUNCED,
                        level = TraceLevel.DEBUG,
                        ruleId = rule.id,
                        cmdId = rule.cmdId,
                        ruleName = rule.name,
                        componentTypeId = binding.component.typeId,
                        message = "触发被防抖",
                    ),
                )
                debounced += ruleBindings.size
                continue
            }
            val triggerVariables = if (rule.triggerMatch.mode == MatchMode.ALL) {
                variablesForAll(ruleBindings, binding, event, eventAt, offset)
            } else {
                variablesFor(binding, event, eventAt, offset)
            }
            // Conditions run outside the rule executor, so the host feeds persisted locals/globals here;
            // event outputs keep precedence over a same-named saved value.
            val persisted = runCatching { environment.persistedVariables(rule.id) }.getOrDefault(emptyMap())
            val conditionVariables = persisted + triggerVariables.values
            val conditions = TriggerConditions.evaluate(
                rule.conditions, environment, eventAt, offset, conditionVariables, rule.conditionMatch,
                ruleId = rule.id,
            )
            for (evaluation in conditions.evaluations) {
                trace.record(
                    TraceEvent(
                        traceId = traceId,
                        atEpochMs = processedAt,
                        kind = TraceKind.CONDITION,
                        status = if (evaluation.passed) TraceStatus.SUCCESS else TraceStatus.FAILURE,
                        level = if (evaluation.passed) TraceLevel.DEBUG else TraceLevel.INFO,
                        ruleId = rule.id,
                        cmdId = rule.cmdId,
                        ruleName = rule.name,
                        componentTypeId = evaluation.component.typeId,
                        message = evaluation.component.name,
                        detail = evaluation.detail,
                        params = TraceRedaction.params(
                            BuiltInComponents.registry().find(evaluation.component.typeId),
                            evaluation.component.params,
                        ),
                    ),
                )
            }
            if (!conditions.passed) {
                val detail = conditions.detail
                val previous = lastSkipLog[rule.id]
                if (previous == null || monotonicNow < previous || monotonicNow - previous >= skipLogIntervalMs) {
                    lastSkipLog[rule.id] = monotonicNow
                    val skip = TriggerSkip(rule, reasonFor(binding), detail)
                    skips += skip
                    skipRecorder.record(rule, skip.reason, detail, processedAt)
                }
                continue
            }
            val reason = reasonFor(binding)
            val variables = triggerVariables.values
            val readOnlyNames = triggerVariables.readOnlyNames
            val active = executor.activeCount(rule)
            when (rule.runMode) {
                com.flowglass.engine.RunMode.DROP -> if (active > 0) {
                    dropped++
                    trace.record(
                        TraceEvent(
                            traceId = traceId,
                            atEpochMs = processedAt,
                            kind = TraceKind.QUEUE,
                            status = TraceStatus.DROPPED,
                            level = TraceLevel.WARN,
                            ruleId = rule.id,
                            cmdId = rule.cmdId,
                            ruleName = rule.name,
                            message = "已有运行，按丢弃策略跳过",
                        ),
                    )
                    continue
                }
                com.flowglass.engine.RunMode.QUEUE -> if (active > 0) {
                    val queue = queues.getOrPut(rule.id) { ArrayDeque() }
                    if (queue.size >= MAX_QUEUED_RUNS) {
                        dropped++
                        trace.record(
                            TraceEvent(
                                traceId = traceId,
                                atEpochMs = processedAt,
                                kind = TraceKind.QUEUE,
                                status = TraceStatus.DROPPED,
                                level = TraceLevel.WARN,
                                ruleId = rule.id,
                                cmdId = rule.cmdId,
                                ruleName = rule.name,
                                componentTypeId = binding.component.typeId,
                                message = "队列已满，丢弃触发",
                            ),
                        )
                    } else {
                        queue.addLast(TriggerExecution(rule, binding, reason, variables, readOnlyNames, traceId))
                        queued++
                        // A successful enqueue is an accepted trigger: it starts the debounce and
                        // consumes the ALL window exactly like a successful start does.
                        acceptTrigger(debounceKey, rule, eventAt, ruleBindings)
                        trace.record(
                            TraceEvent(
                                traceId = traceId,
                                atEpochMs = processedAt,
                                kind = TraceKind.QUEUE,
                                status = TraceStatus.QUEUED,
                                ruleId = rule.id,
                                cmdId = rule.cmdId,
                                ruleName = rule.name,
                                componentTypeId = binding.component.typeId,
                                message = "已排队",
                            ),
                        )
                    }
                    continue
                }
                com.flowglass.engine.RunMode.RESTART -> if (active > 0) executor.cancel(rule)
                com.flowglass.engine.RunMode.PARALLEL -> if (active >= MAX_PARALLEL_RUNS) {
                    dropped++
                    trace.record(
                        TraceEvent(
                            traceId = traceId,
                            atEpochMs = processedAt,
                            kind = TraceKind.QUEUE,
                            status = TraceStatus.DROPPED,
                            level = TraceLevel.WARN,
                            ruleId = rule.id,
                            cmdId = rule.cmdId,
                            ruleName = rule.name,
                            message = "并行运行数已满",
                        ),
                    )
                    continue
                }
            }
            trace.record(
                TraceEvent(
                    traceId = traceId,
                    atEpochMs = processedAt,
                    kind = TraceKind.MATCH,
                    status = TraceStatus.SUCCESS,
                    ruleId = rule.id,
                    cmdId = rule.cmdId,
                    ruleName = rule.name,
                    componentTypeId = binding.component.typeId,
                    message = "规则匹配",
                    detail = reasonFor(binding),
                ),
            )
            if (executor.executeTraced(rule, binding, reason, variables, readOnlyNames, traceId)) {
                // Only a start the executor accepted consumes the debounce/window. A rejection
                // must leave the next event free to retry.
                acceptTrigger(debounceKey, rule, eventAt, ruleBindings)
                executions += TriggerExecution(rule, binding, reason, variables, readOnlyNames, traceId)
            } else {
                trace.record(
                    TraceEvent(
                        traceId = traceId,
                        atEpochMs = processedAt,
                        kind = TraceKind.RUN,
                        status = TraceStatus.DROPPED,
                        level = TraceLevel.WARN,
                        ruleId = rule.id,
                        cmdId = rule.cmdId,
                        ruleName = rule.name,
                        componentTypeId = binding.component.typeId,
                        message = if (rule.isQuitRule) "退出策略未满足，已跳过" else "执行器拒绝启动",
                    ),
                )
                dropped++
            }
        }
        return DispatchOutcome(executions, skips, debounced, dropped, queued)
    }

    /**
     * Called by the host when a run completes. A queued trigger starts immediately if the rule is
     * idle; the queue is bounded so a burst cannot grow without limit.
     */
    fun onRunFinished(rule: TriggerRule) {
        val queue = queues[rule.id] ?: return
        while (queue.isNotEmpty() && executor.activeCount(rule) == 0) {
            val next = queue.removeFirst()
            if (executor.executeTraced(
                    next.rule,
                    next.binding,
                    next.reason,
                    next.variables,
                    next.readOnlyNames,
                    next.traceId,
                )
            ) return
        }
        if (queue.isEmpty()) queues.remove(rule.id)
    }

    private fun allTriggersSatisfied(
        bindings: List<TriggerBinding>,
        windowSeconds: Int,
        eventAt: Long,
    ): Boolean = bindings.all { binding ->
        if (TriggerMatcher.isStateful(binding)) {
            TriggerMatcher.matchesState(binding, environment)
        } else {
            val at = lastEvents[binding.stateKey] ?: return@all false
            val elapsed = eventAt - at
            // A late event cannot complete a conjunction that is newer than itself; it also must
            // not make an older event look "just now". Replay is occurrence-ascending, so a
            // negative elapsed here is a genuine out-of-order delivery.
            elapsed >= 0 && elapsed <= windowSeconds.coerceAtLeast(0) * 1_000L
        }
    }

    /** Forget debounce/state history when the host re-registers after an explicit stop. */
    fun reset() {
        lastFired.clear()
        lastSkipLog.clear()
        states.clear()
        lastEvents.clear()
        lastEventObjects.clear()
        queues.clear()
    }

    /** Drops state for rules that are no longer listening, so a re-enable starts from a baseline. */
    fun prune(rules: List<TriggerRule>) {
        val bindings = rules.flatMap { TriggerPlan.bindings(it) }
        val keys = bindings.map { it.stateKey }.toSet()
        val edgeKeys = bindings.flatMap { debounceRetentionKeys(it) }.toSet()
        states.removeMissing(keys)
        lastFired.keys.retainAll(keys + edgeKeys + rules.map { it.conjunctionKey() })
        lastSkipLog.keys.retainAll(rules.map { it.id }.toSet())
        lastEvents.keys.retainAll(keys)
        lastEventObjects.keys.retainAll(keys)
        val ruleIds = rules.map { it.id }.toSet()
        queues.keys.retainAll(ruleIds)
    }

    /**
     * Toggle triggers configured for `state=any` (like IME shown/hidden) debounce each transition
     * edge independently, so a quick show -> hide within 2 seconds is not swallowed by the show
     * debounce while repeated identical edges stay debounced.
     */
    private fun debounceKeyFor(binding: TriggerBinding, event: TriggerEvent): String {
        if (binding.component.typeId == TriggerTypes.IME_VISIBILITY &&
            binding.component.params["state"]?.jsonPrimitive?.content == "any"
        ) {
            val edge = event.data["ime.state"].orEmpty()
            if (edge.isNotEmpty()) return "${binding.stateKey}#$edge"
        }
        return binding.stateKey
    }

    private fun debounceRetentionKeys(binding: TriggerBinding): List<String> =
        if (binding.component.typeId == TriggerTypes.IME_VISIBILITY &&
            binding.component.params["state"]?.jsonPrimitive?.content == "any"
        ) {
            listOf("${binding.stateKey}#shown", "${binding.stateKey}#hidden")
        } else {
            emptyList()
        }

    private fun debounceWindowFor(binding: TriggerBinding): Long =
        if (binding.component.typeId == TriggerTypes.IME_VISIBILITY) {
            minOf(debounceMs, IME_DEBOUNCE_MS)
        } else {
            debounceMs
        }

    private fun allowsDebounce(key: String, occurredAt: Long, windowMs: Long = debounceMs): Boolean {
        val previous = lastFired[key] ?: return true
        val elapsed = occurredAt - previous
        // A late/out-of-order event cannot prove it is a repeat of the newer event. It is allowed
        // through, but acceptTrigger keeps the anchor at the newest occurrence.
        if (elapsed < 0) return true
        return elapsed >= windowMs
    }

    /**
     * One accepted trigger: a successful start and a successful enqueue both update the debounce
     * time and consume the ALL window. Drops, a full queue and executor rejections do neither.
     * The anchor never moves backward, so an out-of-order event cannot reopen a debounce window.
     */
    private fun acceptTrigger(
        debounceKey: String,
        rule: TriggerRule,
        occurredAt: Long,
        ruleBindings: List<TriggerBinding>,
    ) {
        val previous = lastFired[debounceKey]
        if (previous == null || occurredAt >= previous) lastFired[debounceKey] = occurredAt
        if (rule.triggerMatch.mode == MatchMode.ALL) {
            // A conjunction is consumed by one execution; require fresh events next time.
            ruleBindings.forEach {
                lastEvents.remove(it.stateKey)
                lastEventObjects.remove(it.stateKey)
            }
        }
    }

    private fun reasonFor(binding: TriggerBinding): String = "触发：${binding.component.name}"

    private data class TriggerVariables(
        val values: Map<String, Any?>,
        val readOnlyNames: Set<String>,
    )

    /**
     * ALL mode: merge every trigger's outputs in trigger order. The event that completed the
     * conjunction is only the receiver; it must not hide the outputs of the other triggers.
     */
    private fun variablesForAll(
        bindings: List<TriggerBinding>,
        receiver: TriggerBinding,
        event: TriggerEvent,
        eventAt: Long,
        offset: Int,
    ): TriggerVariables {
        val values = linkedMapOf<String, Any?>()
        val readOnly = linkedSetOf<String>()
        for (binding in bindings) {
            val at = if (TriggerMatcher.isStateful(binding)) eventAt
            else lastEvents[binding.stateKey] ?: eventAt
            // State triggers describe the current environment; a stale event object must not win
            // over the live SSID/charging/battery value that actually satisfied the conjunction.
            val source = if (TriggerMatcher.isStateful(binding)) {
                syntheticStateEvent(binding, at)
            } else {
                lastEventObjects[binding.stateKey]
                    ?: if (binding.stateKey == receiver.stateKey) event
                    else syntheticStateEvent(binding, at)
            } ?: continue
            val part = variablesFor(binding, source, at, offset)
            values.putAll(part.values)
            readOnly += part.readOnlyNames
        }
        return TriggerVariables(values, readOnly)
    }

    /** Stateful triggers have no event in the ALL window; expose their current outputs anyway. */
    private fun syntheticStateEvent(binding: TriggerBinding, at: Long): TriggerEvent? =
        when (binding.component.typeId) {
            TriggerTypes.WIFI -> TriggerEvent(
                TriggerKinds.WIFI,
                TriggerSource.WIFI,
                at,
                buildMap {
                    environment.wifiSsid()?.let { put("ssid", it) }
                    put("state", if (environment.networkType() == NetworkType.WIFI) "connected" else "disconnected")
                },
            )
            TriggerTypes.BATTERY_LEVEL, TriggerTypes.BATTERY_LOW_LEGACY -> environment.batteryPercent()?.let {
                TriggerEvent(
                    TriggerKinds.BATTERY,
                    TriggerSource.BATTERY,
                    at,
                    mapOf("battery" to it.toString()),
                )
            }
            TriggerTypes.POWER_CONNECTED, TriggerTypes.CHARGING_LEGACY -> TriggerEvent(
                if (binding.component.typeId == TriggerTypes.CHARGING_LEGACY &&
                    binding.component.params["state"]?.stringValue() == "stopped"
                ) TriggerKinds.POWER_DISCONNECTED else TriggerKinds.POWER_CONNECTED,
                TriggerSource.POWER,
                at,
            )
            TriggerTypes.POWER_DISCONNECTED -> TriggerEvent(
                TriggerKinds.POWER_DISCONNECTED,
                TriggerSource.POWER,
                at,
            )
            else -> null
        }

    private fun variablesFor(
        binding: TriggerBinding,
        event: TriggerEvent,
        eventAt: Long,
        offset: Int,
    ): TriggerVariables {
        val localTime = TriggerSchedule.localTime(eventAt, offset)
        val variables = linkedMapOf<String, Any?>("event.time" to localTime)
        event.data["battery"]?.toIntOrNull()?.let { variables["event.battery"] = it }
        for ((key, value) in event.data) {
            if (key == "zone_offset_minutes" || key == "battery") continue
            variables["event.$key"] = value
        }
        val meta = BuiltInComponents.registry().find(binding.component.typeId)
        val readOnlyNames = linkedSetOf<String>()
        if (meta != null) {
            val values = triggerOutputValues(binding, event, localTime)
            for (output in OutputCatalog.effectiveBindings(binding.component.outputs, meta)) {
                if (!output.enabled) continue
                val spec = OutputCatalog.spec(meta, output.key) ?: continue
                val converted = OutputValues.convert(spec, values[output.key]) ?: continue
                variables[output.name] = converted
                readOnlyNames += output.name
            }
        }
        // User-named extraction fields are dynamic outputs, not part of the fixed schema.
        event.methodHookVariables.forEach { (key, value) ->
            variables[key] = value
            readOnlyNames += key
        }
        return TriggerVariables(variables, readOnlyNames)
    }

    private fun triggerOutputValues(
        binding: TriggerBinding,
        event: TriggerEvent,
        localTime: String,
    ): Map<String, Any?> {
        val values = linkedMapOf<String, Any?>()
        BuiltInComponents.registry().find(binding.component.typeId)?.let { meta ->
            OutputCatalog.primaryKey(meta)?.let { values[it] = localTime }
        }
        val data = event.data
        fun putText(key: String, value: String?) {
            // Only a missing field is "unset"; a present empty string is a real value for set/empty.
            if (value != null) values[key] = value
        }
        fun putApp() {
            putText("trigger.app.package", data["app"])
            data["app.user"]?.toIntOrNull()?.let { values["trigger.app.user"] = it }
        }
        fun putKey() {
            data["key.code"]?.toIntOrNull()?.let { values["trigger.key.code"] = it }
            putText("trigger.key.name", data["key.name"])
        }
        when (binding.component.typeId) {
            TriggerTypes.BATTERY_LEVEL, TriggerTypes.BATTERY_LOW_LEGACY ->
                data["battery"]?.toIntOrNull()?.let { values["trigger.battery.level"] = it }
            TriggerTypes.WIFI -> {
                putText("trigger.wifi.ssid", data["ssid"])
                putText("trigger.wifi.state", data["state"])
            }
            TriggerTypes.BLUETOOTH -> {
                putText("trigger.bluetooth.name", data["name"])
                putText("trigger.bluetooth.state", data["state"])
            }
            TriggerTypes.NOTIFICATION, TriggerTypes.NOTIFICATION_REMOVED -> {
                putText("trigger.notification.app", data["notification.app"])
                data["notification.user"]?.toIntOrNull()?.let { values["trigger.notification.user"] = it }
                putText("trigger.notification.title", data["notification.title"])
                putText("trigger.notification.text", data["notification.text"])
                putText("trigger.notification.subtext", data["notification.subtext"])
                putText("trigger.notification.category", data["notification.category"])
                putText("trigger.notification.channel", data["notification.channel"])
                putText("trigger.notification.ongoing", data["notification.ongoing"])
            }
            TriggerTypes.APP_FOREGROUND -> putApp()
            TriggerTypes.APP_FOREGROUND_ANY -> {
                // "离开前台" reports the app that just left, not the new foreground app.
                val state = binding.component.params["state"]?.stringValue() ?: "foreground"
                val target = if (state == "background") data["app.previous"] else data["app"]
                putText("trigger.app.package", target)
                val user = target?.substringAfter('@', "")?.toIntOrNull()
                if (user != null) values["trigger.app.user"] = user
                putText("trigger.app.event", if (state == "background") "background" else "foreground")
            }
            TriggerTypes.ACTIVITY -> {
                putApp()
                putText("trigger.activity.event", data["event"])
                putText("trigger.activity.class", data["activity.class"])
            }
            TriggerTypes.TASK_REMOVED -> putApp()
            TriggerTypes.WINDOW_FOCUS -> {
                putApp()
                putText("trigger.window.title", data["window.title"])
                putText("trigger.window.state", data["window.state"])
            }
            TriggerTypes.AUDIO_FOCUS -> {
                putApp()
                putText("trigger.audio.state", data["audio.state"])
            }
            TriggerTypes.IME_VISIBILITY -> {
                putApp()
                putText("trigger.ime.state", data["ime.state"])
            }
            TriggerTypes.SCREEN_NODE -> {
                putText("trigger.node.text", data["node.text"])
                putText("trigger.node.viewId", data["node.viewId"])
                putText("trigger.node.class", data["node.class"])
                putText("trigger.node.package", data["node.package"])
            }
            TriggerTypes.LOGCAT -> {
                putText("trigger.log.line", data["log.line"])
                putText("trigger.log.tag", data["log.tag"])
                putText("trigger.log.level", data["log.level"])
                data["log.pid"]?.toIntOrNull()?.let { values["trigger.log.pid"] = it }
            }
            TriggerTypes.EDGE_GESTURE, TriggerTypes.SCREEN_GESTURE, TriggerTypes.CORNER_SWIPE -> {
                putText("trigger.gesture.direction", data["gesture.direction"])
                putText("trigger.gesture.edge", data["gesture.edge"])
                putText("trigger.gesture.corner", data["gesture.corner"])
                putText("trigger.gesture.segment", data["gesture.segment"])
                data["gesture.distance"]?.toIntOrNull()
                    ?.let { values["trigger.gesture.distance"] = it }
                data["gesture.duration"]?.toIntOrNull()
                    ?.let { values["trigger.gesture.duration"] = it }
            }
            TriggerTypes.BACK_NAV -> {
                putText("trigger.back.mode", data["back.mode"])
                putText("trigger.back.side", data["back.side"])
            }
            TriggerTypes.BACK_NAV_DONE -> {
                putText("trigger.back.triggered", data["back.triggered"])
                data["back.type"]?.toIntOrNull()?.let { values["trigger.back.type"] = it }
            }
            TriggerTypes.DYNAMIC_SHORTCUT -> {
                putApp()
                putText("trigger.shortcut.id", data["shortcut.id"])
            }
            TriggerTypes.BROWSER_INTERCEPT -> {
                putText("trigger.browser.url", data["browser.url"])
                putText("trigger.browser.host", data["browser.host"])
                putText("trigger.browser.scheme", data["browser.scheme"])
                putText("trigger.browser.source", data["browser.source"])
            }
            TriggerTypes.QS_TILE, TriggerTypes.MENU_ACTION, TriggerTypes.SHORTCUT -> {
                putText("trigger.click.text", data["click.text"])
                putText("trigger.click.viewId", data["click.viewId"])
                putText("trigger.click.class", data["click.class"])
                putText("trigger.click.package", data["click.package"])
            }
            TriggerTypes.BROWSER_URL -> {
                putText("trigger.url.url", data["url.url"])
                putText("trigger.url.package", data["url.package"])
                putText("trigger.url.viewId", data["url.viewId"])
            }
            TriggerTypes.APP_PROCESS, TriggerTypes.FOREGROUND_SERVICE -> putApp()
            TriggerTypes.APP_CRASH, TriggerTypes.MEDIA -> {
                putApp()
                val eventName = when (event.kind) {
                    TriggerKinds.APP_CRASH -> "crash"
                    TriggerKinds.APP_ANR -> "anr"
                    TriggerKinds.MEDIA_PLAYING -> "playing"
                    TriggerKinds.MEDIA_PAUSED -> "paused"
                    TriggerKinds.MEDIA_STOPPED -> "stopped"
                    else -> data["event"]
                }
                putText("trigger.app.event", eventName)
            }
            TriggerTypes.KEYGUARD -> putText("trigger.keyguard.state", data["event"])
            TriggerTypes.SHADE -> putText("trigger.shade.state", data["shade.state"])
            TriggerTypes.HEADSET -> {
                putText("trigger.headset.name", data["name"])
                putText("trigger.headset.kind", data["kind"])
                putText("trigger.headset.state", data["state"])
            }
            TriggerTypes.LOCATION_ENTER, TriggerTypes.LOCATION_EXIT -> {
                putText("trigger.location.lat", data["lat"])
                putText("trigger.location.lng", data["lng"])
            }
            TriggerTypes.APP_METHOD_CALL -> {
                putText("trigger.method.app", event.methodHookVariables[MethodHookVariables.APP] ?: data["app"])
                event.methodHookVariables[MethodHookVariables.USER]?.toIntOrNull()
                    ?.let { values["trigger.method.user"] = it }
                putText("trigger.method.process", event.methodHookVariables[MethodHookVariables.PROCESS])
                putText("trigger.method.method", event.methodHookVariables[MethodHookVariables.METHOD])
                putText("trigger.method.signature", event.methodHookVariables[MethodHookVariables.SIGNATURE])
                putText("trigger.method.hookId", data["hook.id"])
            }
            TriggerTypes.SYSTEM_TIME_CHANGED ->
                putText("trigger.system_time.kind", data["event"])
            TriggerTypes.NEXT_ALARM_CHANGED -> {
                putText("trigger.alarm.time", data["alarm.time"])
                putText("trigger.alarm.package", data["alarm.package"])
            }
            TriggerTypes.STORAGE_MEDIA -> {
                putText("trigger.storage.path", data["storage.path"])
                putText("trigger.storage.event", data["event"])
            }
            TriggerTypes.BATTERY_FULL ->
                data["battery"]?.toIntOrNull()?.let { values["trigger.battery.level"] = it }
            TriggerTypes.BATTERY_OVERHEAT ->
                data["battery.temperature"]?.toIntOrNull()
                    ?.let { values["trigger.battery.temperature"] = it }
            TriggerTypes.STORAGE_LOW ->
                data["storage.freePercent"]?.toIntOrNull()
                    ?.let { values["trigger.storage.freePercent"] = it }
            TriggerTypes.LOCALE_CHANGED -> putText("trigger.locale.tag", data["locale.tag"])
            TriggerTypes.PACKAGE_CHANGE -> {
                putText("trigger.package.name", data["package.name"])
                putText("trigger.package.label", data["package.label"])
                putText("trigger.package.event", data["event"])
            }
            TriggerTypes.SETTING_CHANGED -> {
                putText("trigger.setting.namespace", data["setting.namespace"])
                putText("trigger.setting.key", data["setting.key"])
                putText("trigger.setting.value", data["setting.value"])
            }
            TriggerTypes.TICK ->
                data["tick.interval"]?.toIntOrNull()?.let { values["trigger.tick.interval"] = it }
            TriggerTypes.ACCESSIBILITY_CHANGED -> {
                data["accessibility.count"]?.toIntOrNull()
                    ?.let { values["trigger.accessibility.count"] = it }
                putText("trigger.accessibility.services", data["accessibility.services"])
            }
            TriggerTypes.INTENT_RECEIVED -> {
                putText("trigger.intent.action", data["intent.action"])
                putText("trigger.intent.data", data["intent.data"])
                putText("trigger.intent.extras", data["intent.extras"])
            }
            TriggerTypes.HTTP_REQUEST -> {
                putText("trigger.http.method", data["http.method"])
                putText("trigger.http.path", data["http.path"])
                putText("trigger.http.query", data["http.query"])
                putText("trigger.http.body", data["http.body"])
                putText("trigger.http.remote", data["http.remote"])
            }
            TriggerTypes.SHARE_RECEIVED -> {
                putText("trigger.share.text", data["share.text"])
                putText("trigger.share.uri", data["share.uri"])
                putText("trigger.share.mime", data["share.mime"])
            }
            TriggerTypes.CALL_STATE -> putText("trigger.call.state", data["call.state"])
            TriggerTypes.SMS_RECEIVED -> {
                putText("trigger.sms.sender", data["sms.sender"])
                putText("trigger.sms.body", data["sms.body"])
            }
            TriggerTypes.CLIPBOARD_CHANGED -> {
                putText("trigger.clipboard.text", data["clipboard.text"])
                putText("trigger.clipboard.package", data["clipboard.package"])
                putText("trigger.clipboard.time", data["clipboard.time"])
                putText("trigger.clipboard.mime", data["clipboard.mime"])
            }
            TriggerTypes.KEY_EVENT -> putKey()
            TriggerTypes.KEY_ADVANCED -> {
                putKey()
                putText("trigger.key.gesture", data["key.gesture"])
                data["key.press"]?.toIntOrNull()?.let { values["trigger.key.press_times"] = it }
            }
            TriggerTypes.KEY_COMBINE -> {
                data["key.code1"]?.toIntOrNull()?.let { values["trigger.key.code1"] = it }
                data["key.code2"]?.toIntOrNull()?.let { values["trigger.key.code2"] = it }
            }
            TriggerTypes.MEDIA_TRACK -> {
                putText("trigger.media.title", data["media.title"])
                putText("trigger.media.artist", data["media.artist"])
                putText("trigger.media.album", data["media.album"])
                putText("trigger.media.package", data["media.package"])
            }
        }
        return values
    }
}
