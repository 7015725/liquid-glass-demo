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
import com.flowglass.engine.trigger.TriggerTypes
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * FG-EV-04：事件发生时刻（occurredAt）是防抖和 ALL 窗口的唯一时间基准。
 *
 * 这些用例故意让“处理时刻”与“发生时刻”分离：同一批补投可以在几毫秒内处理完，
 * 但两个事件实际相隔 3 秒时不能被当成重复；反过来，实际只隔 1 秒的事件即使延迟
 * 10 秒才处理，也必须仍然防抖。
 */
class TriggerEventTimeTest {
    private class MutableClock(var now: Long = 0) : Clock {
        override fun nowEpochMs(): Long = now
    }

    private class Env(var epoch: Long = 0) : TriggerEnvironment {
        override fun zoneOffsetMinutes(atEpochMs: Long): Int = 0
        override fun batteryPercent(): Int? = null
        override fun isCharging(): Boolean = false
        override fun isScreenOn(): Boolean = true
        override fun networkType(): NetworkType = NetworkType.NONE
        override fun clockEpoch(): Long = epoch
    }

    private class RecordingExecutor : TriggerExecutor {
        val calls = mutableListOf<Long>()

        override fun isRunning(rule: TriggerRule): Boolean = false

        override fun execute(
            rule: TriggerRule,
            binding: TriggerBinding,
            reason: String,
            variables: Map<String, Any?>,
            readOnlyNames: Set<String>,
        ): Boolean {
            calls += rule.cmdId
            return true
        }
    }

    private fun dispatcher(
        clock: MutableClock,
        executor: RecordingExecutor,
        uptime: Clock = clock,
        epoch: Long = 0,
    ) = TriggerDispatcher(
        clock = clock,
        environment = Env(epoch),
        executor = executor,
        skipRecorder = TriggerSkipRecorder { _, _, _, _ -> },
        uptime = uptime,
    )

    private fun component(typeId: String) = TriggerComponent(typeId, typeId.substringAfter('.'), emptyMap())

    private fun rule(
        id: String,
        triggers: List<TriggerComponent>,
        mode: MatchMode = MatchMode.ANY,
        windowSeconds: Int = 5,
    ) = TriggerRule(
        id = id,
        cmdId = id.hashCode().toLong(),
        name = id,
        enabled = true,
        triggers = triggers,
        triggerMatch = MatchSpec(mode = mode, windowSeconds = windowSeconds),
    )

    private fun screenOn(at: Long) = TriggerEvent(TriggerKinds.SCREEN_ON, TriggerSource.SCREEN, at)

    private fun screenOff(at: Long) = TriggerEvent(TriggerKinds.SCREEN_OFF, TriggerSource.SCREEN, at)

    @Test
    fun eventsThreeSecondsApartButDispatchedTogetherAreNotDebounced() {
        val clock = MutableClock(1_000_000)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, executor)
        val r = rule("burst", listOf(component(TriggerTypes.SCREEN_ON)))

        assertEquals(1, d.dispatch(screenOn(1_000_000), listOf(r)).executions.size)
        // 补投：第二条在 1ms 后就被处理，但它实际发生在 3 秒后。
        clock.now += 1
        val second = d.dispatch(screenOn(1_003_000), listOf(r))

        assertEquals(1, second.executions.size, "发生时刻相差 3 秒的两次按键不能按处理时刻防抖")
        assertEquals(0, second.debounced)
        assertEquals(2, executor.calls.size)
    }

    @Test
    fun eventsOneSecondApartButDispatchedTenSecondsApartAreStillDebounced() {
        val clock = MutableClock(2_000_000)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, executor)
        val r = rule("delayed", listOf(component(TriggerTypes.SCREEN_ON)))

        assertEquals(1, d.dispatch(screenOn(2_000_000), listOf(r)).executions.size)
        // 处理晚了 10 秒，但事件实际只相隔 1 秒，仍应算重复。
        clock.now += 10_000
        val second = d.dispatch(screenOn(2_001_000), listOf(r))

        assertEquals(0, second.executions.size, "处理延迟不能把 1 秒内的重复事件变成新事件")
        assertEquals(1, second.debounced)
        assertEquals(1, executor.calls.size)
    }

    @Test
    fun allWindowGroupsByOccurrenceTimeNotProcessingTime() {
        val firstClock = MutableClock(3_000_000)
        val first = dispatcher(firstClock, RecordingExecutor())
        val farApart = rule(
            "far-apart",
            listOf(component(TriggerTypes.SCREEN_ON), component(TriggerTypes.SCREEN_OFF)),
            mode = MatchMode.ALL,
            windowSeconds = 5,
        )
        assertEquals(0, first.dispatch(screenOn(3_000_000), listOf(farApart)).executions.size)
        // 两条实际相隔 30 秒，但补投时只差 1ms 处理；不能拼成一次 ALL。
        firstClock.now += 1
        assertEquals(
            0,
            first.dispatch(screenOff(3_030_000), listOf(farApart)).executions.size,
            "实际相隔 30 秒的事件不能因为集中处理而落入同一个 ALL 窗口",
        )

        val secondClock = MutableClock(4_000_000)
        val second = dispatcher(secondClock, RecordingExecutor())
        val nearInTime = rule(
            "near-in-time",
            listOf(component(TriggerTypes.SCREEN_ON), component(TriggerTypes.SCREEN_OFF)),
            mode = MatchMode.ALL,
            windowSeconds = 5,
        )
        assertEquals(0, second.dispatch(screenOn(4_000_000), listOf(nearInTime)).executions.size)
        // 实际只差 3 秒，但处理晚了 10 秒；仍应落在同一个 ALL 窗口。
        secondClock.now += 10_000
        assertEquals(
            1,
            second.dispatch(screenOff(4_003_000), listOf(nearInTime)).executions.size,
            "实际处于同一窗口的事件不能因为处理延迟而被漏掉",
        )
    }

    @Test
    fun aLateEventIsNotTreatedAsARepeatAndDoesNotMoveTheAnchorBackward() {
        val clock = MutableClock(5_000_000)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, executor)
        val r = rule("late", listOf(component(TriggerTypes.SCREEN_ON)))

        assertEquals(1, d.dispatch(screenOn(5_000_000), listOf(r)).executions.size)
        // 乱序：一条发生更早的事件后到。它不能被当成“刚刚”的重复。
        clock.now += 100
        val late = d.dispatch(screenOn(4_999_000), listOf(r))
        assertEquals(1, late.executions.size, "发生时刻更早的迟到事件不能按处理时刻被防抖")
        assertEquals(0, late.debounced)

        // 防抖锚点仍是较新的 5_000_000，而不是被迟到事件拉回 4_999_000。
        clock.now += 100
        val next = d.dispatch(screenOn(5_000_500), listOf(r))
        assertEquals(0, next.executions.size, "迟到事件不能把防抖锚点回拨")
        assertEquals(1, next.debounced)
    }

    @Test
    fun aLateEventCannotCompleteANewerAllConjunction() {
        val clock = MutableClock(7_000_000)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, executor)
        val r = rule(
            "late-all",
            listOf(component(TriggerTypes.SCREEN_ON), component(TriggerTypes.SCREEN_OFF)),
            mode = MatchMode.ALL,
            windowSeconds = 5,
        )

        assertEquals(0, d.dispatch(screenOn(7_000_000), listOf(r)).executions.size)
        // B 比 A 晚 6 秒，超出窗口，不能因为处理只差 1ms 就拼成一次 ALL。
        clock.now += 1
        assertEquals(0, d.dispatch(screenOff(7_006_000), listOf(r)).executions.size)
        // 更早的 A 迟到：不能回溯完成 B，也不能把 A 的窗口记录覆盖回更早。
        clock.now += 1
        assertEquals(0, d.dispatch(screenOn(7_001_000), listOf(r)).executions.size)
        // 新的 A 与 B 相差 2 秒，才允许组合。
        clock.now += 1
        assertEquals(1, d.dispatch(screenOn(7_008_000), listOf(r)).executions.size)
    }

    @Test
    fun lateEventsCannotEvictTheNewestDebounceAnchor() {
        val clock = MutableClock(200_000)
        val d = dispatcher(clock, RecordingExecutor())
        val r = rule("keys", listOf(component(TriggerTypes.SCREEN_ON)))

        assertEquals(1, d.dispatch(screenOn(100_000), listOf(r)).executions.size)
        // 容量外的迟到记录不能按到达顺序顶掉 100 秒的锚点。
        for (late in listOf(90_000L, 92_000L, 94_000L, 96_000L)) {
            clock.now += 1
            assertEquals(
                1,
                d.dispatch(screenOn(late), listOf(r)).executions.size,
                "迟到事件 $late 是独立发生，仍应执行",
            )
        }
        clock.now += 1
        val nearDuplicate = d.dispatch(screenOn(100_500), listOf(r))
        assertEquals(1, nearDuplicate.debounced, "距最近发生仅 0.5 秒，必须继续防抖")
        assertEquals(0, nearDuplicate.executions.size)
    }

    @Test
    fun aWallClockRollbackStartsANewWindowEpoch() {
        val clock = MutableClock(10_000_000)
        val d = dispatcher(clock, RecordingExecutor())
        val r = rule(
            "rollback-all",
            listOf(component(TriggerTypes.SCREEN_ON), component(TriggerTypes.SCREEN_OFF)),
            mode = MatchMode.ALL,
            windowSeconds = 5,
        )

        assertEquals(0, d.dispatch(screenOn(10_000_000), listOf(r)).executions.size)
        // 墙钟回拨后，回拨前的 A 不能和回拨后的 B 组成一次 ALL。
        clock.now = 5_000_000
        assertEquals(0, d.dispatch(screenOff(5_000_000), listOf(r)).executions.size)
        clock.now = 5_000_100
        assertEquals(
            1,
            d.dispatch(screenOn(5_000_100), listOf(r)).executions.size,
            "回拨后的 A/B 只差 0.1 秒，必须能组合",
        )
    }

    @Test
    fun aClockJumpBetweenDispatchesStartsANewDebounceEpoch() {
        val wall = MutableClock(10_000_000)
        val uptime = MutableClock(1_000_000)
        val d = dispatcher(wall, RecordingExecutor(), uptime)
        val r = rule("clock-jump", listOf(component(TriggerTypes.SCREEN_ON)))

        assertEquals(1, d.dispatch(screenOn(10_000_000), listOf(r)).executions.size)
        // 实际过去 10 秒，但墙钟只前进 0.5 秒：回拨期间没有派发，只有单调时钟能发现时基跳变。
        uptime.now += 10_000
        wall.now += 500
        assertEquals(
            1,
            d.dispatch(screenOn(10_000_500), listOf(r)).executions.size,
            "墙钟跳变后的独立事件不能被旧锚点防抖",
        )
    }

    @Test
    fun anEventEnqueuedBeforeARollbackDoesNotJoinTheNewEpoch() {
        val clock = MutableClock(10_000_000)
        val d = dispatcher(clock, RecordingExecutor(), epoch = 1)
        val r = rule(
            "rollback-replay",
            listOf(component(TriggerTypes.SCREEN_ON), component(TriggerTypes.SCREEN_OFF)),
            mode = MatchMode.ALL,
            windowSeconds = 60,
        )

        clock.now = 9_980_000
        assertEquals(
            0,
            d.dispatch(
                screenOff(9_980_000).copy(enqueuedAtEpochMs = 9_980_000, clockEpoch = 1),
                listOf(r),
            ).executions.size,
        )
        // A 在回拨前落盘（epoch 0）；回拨后 B（epoch 1）先派发，随后 A 补投。
        // 若只看 occurredAt，20 秒跨度会误入 60 秒窗口；世代不同必须拒绝组合。
        val late = d.dispatch(
            screenOn(10_000_000).copy(enqueuedAtEpochMs = 10_000_000, clockEpoch = 0),
            listOf(r),
        )
        assertEquals(0, late.executions.size, "回拨前入队的事件不能和回拨后的 B 组成一次 ALL")
        assertEquals(1, late.dropped)
    }

    @Test
    fun aLegacyQueuedEventWithoutGenerationIsDropped() {
        val clock = MutableClock(9_980_000)
        val d = dispatcher(clock, RecordingExecutor(), epoch = 0)
        val r = rule(
            "legacy-queue",
            listOf(component(TriggerTypes.SCREEN_ON)),
            mode = MatchMode.ANY,
        )
        val legacy = d.dispatch(screenOn(10_000_000).copy(clockEpoch = -2L), listOf(r))
        assertEquals(0, legacy.executions.size, "升级前的旧队列记录不能被当成当前世代执行")
        assertEquals(1, legacy.dropped)
    }

    @Test
    fun aRedeliveredEventAtTheSameOccurrenceTimeIsDebounced() {
        val clock = MutableClock(6_000_000)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, executor)
        val r = rule("redelivery", listOf(component(TriggerTypes.SCREEN_ON)))

        assertEquals(1, d.dispatch(screenOn(6_000_000), listOf(r)).executions.size)
        clock.now += 50
        val duplicate = d.dispatch(screenOn(6_000_000), listOf(r))
        assertEquals(0, duplicate.executions.size)
        assertEquals(1, duplicate.debounced)
    }
}
