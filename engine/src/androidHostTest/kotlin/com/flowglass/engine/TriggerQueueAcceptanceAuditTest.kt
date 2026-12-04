package com.flowglass.engine

import com.flowglass.engine.trigger.NetworkType
import com.flowglass.engine.trigger.TriggerBinding
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerDispatcher
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerExecutor
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSkipRecorder
import com.flowglass.engine.trigger.TriggerSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** FG-ENG-08: a successful enqueue is an accepted trigger, exactly like a successful start. */
class TriggerQueueAcceptanceAuditTest {
    private class Clock(var now: Long = 0) : com.flowglass.engine.Clock {
        override fun nowEpochMs(): Long = now
    }

    private class Env : TriggerEnvironment {
        override fun zoneOffsetMinutes(atEpochMs: Long) = 0
        override fun batteryPercent() = 80
        override fun isCharging() = false
        override fun isScreenOn() = true
        override fun networkType() = NetworkType.NONE
    }

    private class Executor(var accept: Boolean = true) : TriggerExecutor {
        var active = 0
        val calls = mutableListOf<String>()
        override fun isRunning(rule: TriggerRule): Boolean = active > 0
        override fun activeCount(rule: TriggerRule): Int = active
        override fun execute(
            rule: TriggerRule,
            binding: TriggerBinding,
            reason: String,
            variables: Map<String, Any?>,
            readOnlyNames: Set<String>,
        ): Boolean {
            calls += rule.id
            return accept
        }
    }

    private fun trigger(type: String) = TriggerComponent(
        typeId = type,
        name = type.substringAfter('.'),
        params = emptyMap<String, kotlinx.serialization.json.JsonElement>(),
    )

    private fun rule(
        id: String,
        triggers: List<TriggerComponent>,
        match: MatchSpec,
        run: RunMode,
    ) = TriggerRule(
        id = id,
        cmdId = id.hashCode().toLong(),
        name = id,
        enabled = true,
        triggers = triggers,
        triggerMatch = match,
        runMode = run,
    )

    private fun dispatcher(clock: Clock, executor: Executor) =
        TriggerDispatcher(clock, Env(), executor, TriggerSkipRecorder { _, _, _, _ -> })

    private fun screen(on: Boolean, at: Long) = TriggerEvent(
        if (on) TriggerKinds.SCREEN_ON else TriggerKinds.SCREEN_OFF,
        TriggerSource.SCREEN,
        at,
    )

    @Test
    fun queuedAllTriggerConsumesTheMatchedWindow() {
        val clock = Clock(0)
        val executor = Executor().apply { active = 1 }
        val d = dispatcher(clock, executor)
        val r = rule(
            "queue-all",
            listOf(trigger("trigger.screen_on"), trigger("trigger.screen_off")),
            MatchSpec(mode = MatchMode.ALL, windowSeconds = 60),
            RunMode.QUEUE,
        )

        assertEquals(0, d.dispatch(screen(true, 0), listOf(r)).queued)
        clock.now = 1_000
        assertEquals(1, d.dispatch(screen(false, 1_000), listOf(r)).queued)
        clock.now = 3_000
        val third = d.dispatch(screen(true, 3_000), listOf(r))

        assertEquals(0, third.queued)
        assertEquals(0, third.executions.size)
    }

    @Test
    fun aRejectedStartDoesNotConsumeTheMatchWindow() {
        val clock = Clock(0)
        val executor = Executor(accept = false)
        val d = dispatcher(clock, executor)
        val r = rule(
            "reject-all",
            listOf(trigger("trigger.screen_on"), trigger("trigger.screen_off")),
            MatchSpec(mode = MatchMode.ALL, windowSeconds = 60),
            RunMode.DROP,
        )

        assertEquals(0, d.dispatch(screen(true, 0), listOf(r)).executions.size)
        clock.now = 1_000
        assertEquals(0, d.dispatch(screen(false, 1_000), listOf(r)).executions.size)
        clock.now = 3_000
        assertEquals(0, d.dispatch(screen(true, 3_000), listOf(r)).executions.size)
        assertEquals(2, executor.calls.size)
    }

    @Test
    fun aRejectedStartDoesNotBurnTheDebounceInterval() {
        val clock = Clock(0)
        val executor = Executor(accept = false)
        val d = dispatcher(clock, executor)
        val r = rule(
            "reject-any",
            listOf(trigger("trigger.screen_on")),
            MatchSpec(mode = MatchMode.ANY),
            RunMode.DROP,
        )

        assertEquals(0, d.dispatch(screen(true, 0), listOf(r)).executions.size)
        clock.now = 1_000
        d.dispatch(screen(false, 1_000), listOf(r))
        clock.now = 1_500
        val retry = d.dispatch(screen(true, 1_500), listOf(r))

        assertEquals(2, executor.calls.size)
        assertTrue(retry.debounced == 0)
    }
}
