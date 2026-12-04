package com.flowglass.engine

import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceJson
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceSink
import com.flowglass.engine.log.TraceStatus
import com.flowglass.engine.trigger.DispatchOutcome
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
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 7740 审计引擎条件项的回归入口：全部通过（ALL）模式下的 WiFi 匹配方式、时钟回拨后的防抖，
 * 以及同一规则替换触发器/过滤条件后旧命中记录的失效。全部经由 TriggerDispatcher 这个真实入口。
 */
class TriggerConditionAuditTest {
    private class MutableClock(var now: Long = 0) : Clock {
        override fun nowEpochMs(): Long = now
    }

    private class Env(
        var network: NetworkType = NetworkType.NONE,
        var ssid: String? = null,
    ) : TriggerEnvironment {
        override fun zoneOffsetMinutes(atEpochMs: Long): Int = 0
        override fun batteryPercent(): Int? = null
        override fun isCharging(): Boolean = false
        override fun isScreenOn(): Boolean = true
        override fun networkType(): NetworkType = network
        override fun wifiSsid(): String? = ssid
    }

    private class RecordingExecutor : TriggerExecutor {
        val calls = mutableListOf<String>()

        override fun isRunning(rule: TriggerRule): Boolean = false

        override fun execute(
            rule: TriggerRule,
            binding: TriggerBinding,
            reason: String,
            variables: Map<String, Any?>,
            readOnlyNames: Set<String>,
        ): Boolean {
            calls += rule.id
            return true
        }
    }

    private fun dispatcher(
        clock: Clock,
        environment: TriggerEnvironment,
        executor: TriggerExecutor,
    ): TriggerDispatcher = TriggerDispatcher(
        clock = clock,
        environment = environment,
        executor = executor,
        skipRecorder = TriggerSkipRecorder { _, _, _, _ -> },
    )

    private fun component(type: String, vararg params: Pair<String, String>): TriggerComponent =
        TriggerComponent(
            typeId = type,
            name = type.substringAfter('.'),
            params = params.associate { (key, value) -> key to JsonPrimitive(value) },
        )

    private fun wifi(state: String, ssid: String, mode: String): TriggerComponent =
        TriggerComponent(
            typeId = TriggerTypes.WIFI,
            name = "WiFi",
            params = mapOf(
                "state" to JsonPrimitive(state),
                "ssid" to JsonPrimitive(ssid),
                "matchMode" to JsonPrimitive(mode),
            ),
        )

    private fun rule(
        id: String,
        triggers: List<TriggerComponent>,
        mode: MatchMode = MatchMode.ANY,
        windowSeconds: Int = 60,
    ): TriggerRule = TriggerRule(
        id = id,
        cmdId = id.hashCode().toLong(),
        name = id,
        enabled = true,
        triggers = triggers,
        triggerMatch = MatchSpec(mode = mode, windowSeconds = windowSeconds),
    )

    private fun screenOn(at: Long) = TriggerEvent(TriggerKinds.SCREEN_ON, TriggerSource.SCREEN, at)

    private fun screenOff(at: Long) = TriggerEvent(TriggerKinds.SCREEN_OFF, TriggerSource.SCREEN, at)

    private fun notification(at: Long) = TriggerEvent(
        TriggerKinds.NOTIFICATION,
        TriggerSource.NOTIFICATION,
        at,
        mapOf("notification.app" to "com.example", "notification.title" to "hello"),
    )

    private fun wifiEvent(state: String, ssid: String, at: Long) = TriggerEvent(
        TriggerKinds.WIFI,
        TriggerSource.WIFI,
        at,
        mapOf("state" to state, "ssid" to ssid),
    )

    // FG-ENG-01: ALL 模式的状态型 WiFi 触发器必须沿用配置的“包含/正则”，不能退化为精确相等。

    @Test
    fun allModeWifiContainsMatchesTheCurrentSsid() {
        val clock = MutableClock(0)
        val executor = RecordingExecutor()
        val env = Env(network = NetworkType.WIFI, ssid = "Home-5G")
        val d = dispatcher(clock, env, executor)
        val r = rule(
            "wifi-contains",
            listOf(wifi("connected", "Home", "contains"), component(TriggerTypes.SCREEN_ON)),
            mode = MatchMode.ALL,
        )

        val outcome = d.dispatch(screenOn(0), listOf(r))

        assertEquals(1, outcome.executions.size, "包含模式应把 Home-5G 视为 Home")
    }

    @Test
    fun allModeWifiRegexMatchesTheCurrentSsid() {
        val clock = MutableClock(0)
        val executor = RecordingExecutor()
        val env = Env(network = NetworkType.WIFI, ssid = "Home-5G")
        val d = dispatcher(clock, env, executor)
        val r = rule(
            "wifi-regex",
            listOf(wifi("connected", "^Home(-5G)?$", "regex"), component(TriggerTypes.SCREEN_ON)),
            mode = MatchMode.ALL,
        )

        val outcome = d.dispatch(screenOn(0), listOf(r))

        assertEquals(1, outcome.executions.size, "正则模式应命中 Home-5G")
    }

    @Test
    fun allModeWifiDisconnectedDoesNotFireWhileStillOnTheMatchingNetwork() {
        val clock = MutableClock(0)
        val executor = RecordingExecutor()
        val env = Env(network = NetworkType.WIFI, ssid = "Home-5G")
        val d = dispatcher(clock, env, executor)
        val r = rule(
            "wifi-disconnected-contains",
            listOf(wifi("disconnected", "Home", "contains"), component(TriggerTypes.SCREEN_ON)),
            mode = MatchMode.ALL,
        )

        val outcome = d.dispatch(screenOn(0), listOf(r))

        assertEquals(0, outcome.executions.size, "仍连接在 Home-5G 时不能按“已断开 Home”触发")
    }

    @Test
    fun allModeWifiKeepsUnknownSsidUnmatchedInBothDirections() {
        val clock = MutableClock(0)
        val executor = RecordingExecutor()
        val env = Env(network = NetworkType.WIFI, ssid = null)
        val d = dispatcher(clock, env, executor)
        val connected = rule(
            "wifi-unknown-connected",
            listOf(wifi("connected", "Home", "exact"), component(TriggerTypes.SCREEN_ON)),
            mode = MatchMode.ALL,
        )
        val disconnected = rule(
            "wifi-unknown-disconnected",
            listOf(wifi("disconnected", "Home", "exact"), component(TriggerTypes.SCREEN_ON)),
            mode = MatchMode.ALL,
        )

        assertEquals(0, d.dispatch(screenOn(0), listOf(connected)).executions.size, "SSID 未知时不能当成已连接")
        assertEquals(0, d.dispatch(screenOn(0), listOf(disconnected)).executions.size, "SSID 未知时不能当成已断开")
    }

    @Test
    fun allModeWifiExactStillRejectsAPartialSsid() {
        val clock = MutableClock(0)
        val executor = RecordingExecutor()
        val env = Env(network = NetworkType.WIFI, ssid = "Home-5G")
        val d = dispatcher(clock, env, executor)
        val r = rule(
            "wifi-exact",
            listOf(wifi("connected", "Home", "exact"), component(TriggerTypes.SCREEN_ON)),
            mode = MatchMode.ALL,
        )

        assertEquals(0, d.dispatch(screenOn(0), listOf(r)).executions.size, "精确模式不应命中 Home-5G")
    }

    // FG-ENG-10: 防抖不能依赖可被回拨的墙钟。

    @Test
    fun wallClockRollbackDoesNotKeepTheRuleDebounced() {
        val clock = MutableClock(1_000_000)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, Env(), executor)
        val r = rule("rollback", listOf(component(TriggerTypes.SCREEN_ON)))

        assertEquals(1, d.dispatch(screenOn(clock.now), listOf(r)).executions.size)
        // 真实只过了 1 秒，但手机时间被拨早一小时。
        clock.now -= 3_600_000
        val outcome = d.dispatch(screenOn(clock.now), listOf(r))

        assertEquals(1, outcome.executions.size, "时钟回拨后新事件不能被当成两秒内的重复")
        assertEquals(0, outcome.debounced)
    }

    // FG-EV-04: 防抖按事件发生时刻，而不是补投/处理时刻。

    @Test
    fun debounceFollowsEventOccurrenceTimeNotDispatchTime() {
        val wall = MutableClock(2_000_000)
        val uptime = MutableClock(10_000)
        val executor = RecordingExecutor()
        val d = TriggerDispatcher(
            clock = wall,
            environment = Env(),
            executor = executor,
            skipRecorder = TriggerSkipRecorder { _, _, _, _ -> },
            uptime = uptime,
        )
        val r = rule("event-time", listOf(component(TriggerTypes.SCREEN_ON)))

        assertEquals(1, d.dispatch(screenOn(wall.now), listOf(r)).executions.size)
        // 处理晚了 10 秒，但第二条事件实际只比第一条晚 1 秒，仍应防抖。
        wall.now += 10_000
        uptime.now += 10_000
        assertEquals(
            0,
            d.dispatch(screenOn(2_001_000), listOf(r)).executions.size,
            "发生时刻只差 1 秒时必须防抖，即使处理延迟了 10 秒",
        )
        // 实际晚了 3 秒，应立即执行。
        assertEquals(
            1,
            d.dispatch(screenOn(2_003_000), listOf(r)).executions.size,
            "发生时刻超过 2 秒后应恢复触发",
        )
    }

    // FG-ENG-11: 替换/重排触发器或改变过滤条件后，旧窗口与状态基线必须失效。

    @Test
    fun replacingATriggerAtTheSameIndexDropsItsWindowHistory() {
        val clock = MutableClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, Env(), executor)
        val original = rule(
            "replace-trigger",
            listOf(component(TriggerTypes.SCREEN_ON), component(TriggerTypes.NOTIFICATION)),
            mode = MatchMode.ALL,
        )
        assertEquals(0, d.dispatch(screenOn(0), listOf(original)).executions.size)

        val replaced = original.copy(
            triggers = listOf(component(TriggerTypes.SCREEN_OFF), component(TriggerTypes.NOTIFICATION)),
        )
        d.prune(listOf(replaced))
        clock.now = 1_000
        val outcome = d.dispatch(notification(clock.now), listOf(replaced))

        assertEquals(0, outcome.executions.size, "熄屏从未发生，不能用旧亮屏的时间戳满足全部条件")
    }

    @Test
    fun reorderingTriggersDoesNotReuseTheOldWindowEntries() {
        val clock = MutableClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, Env(), executor)
        val original = rule(
            "reorder-trigger",
            listOf(component(TriggerTypes.SCREEN_ON), component(TriggerTypes.SCREEN_OFF)),
            mode = MatchMode.ALL,
        )
        assertEquals(0, d.dispatch(screenOn(0), listOf(original)).executions.size)

        val reordered = original.copy(
            triggers = listOf(component(TriggerTypes.SCREEN_OFF), component(TriggerTypes.SCREEN_ON)),
        )
        d.prune(listOf(reordered))
        clock.now = 1_000
        val outcome = d.dispatch(screenOff(clock.now), listOf(reordered))

        assertEquals(0, outcome.executions.size, "重排后熄屏的命中记录不能取自旧亮屏")
    }

    @Test
    fun changingTheWifiFilterDropsTheOldBaseline() {
        val clock = MutableClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, Env(), executor)
        val home = rule("baseline", listOf(wifi("connected", "Home", "exact")))
        assertEquals(0, d.dispatch(wifiEvent("connected", "Home-5G", 0), listOf(home)).executions.size)

        val office = home.copy(triggers = listOf(wifi("connected", "Office", "exact")))
        d.prune(listOf(office))
        clock.now = 3_000
        val outcome = d.dispatch(wifiEvent("connected", "Office", clock.now), listOf(office))

        assertEquals(0, outcome.executions.size, "新过滤条件的第一条事件只能建立基线，不能沿用旧 SSID")
    }

    @Test
    fun changingOneRulesTriggerKeepsAnotherRulesBaseline() {
        val clock = MutableClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, Env(), executor)
        val watched = rule("watched", listOf(wifi("connected", "Home", "contains")))
        val edited = rule("edited", listOf(component(TriggerTypes.SCREEN_ON)))

        assertEquals(0, d.dispatch(wifiEvent("connected", "Office", 0), listOf(watched, edited)).executions.size)
        clock.now = 3_000
        assertEquals(1, d.dispatch(wifiEvent("connected", "Home-5G", clock.now), listOf(watched, edited)).executions.size)

        val editedAgain = edited.copy(triggers = listOf(component(TriggerTypes.SCREEN_OFF)))
        d.prune(listOf(watched, editedAgain))
        clock.now = 9_000
        val outcome = d.dispatch(wifiEvent("connected", "Home", clock.now), listOf(watched, editedAgain))

        assertEquals(1, outcome.executions.size, "只改动另一条规则时，watched 的基线必须保留")
    }

    @Test
    fun anyModeDebounceTraceOmitsTriggerParameters() {
        assertDebounceTraceOmitsTriggerParameters(MatchMode.ANY)
    }

    @Test
    fun allModeDebounceTraceOmitsTriggerParameters() {
        assertDebounceTraceOmitsTriggerParameters(MatchMode.ALL)
    }

    private fun assertDebounceTraceOmitsTriggerParameters(mode: MatchMode) {
        // 合成旧配置字段；不参与匹配，也绝不放入事件正文。
        val fakeToken = "FAKE_TEST_ONLY_NOT_A_REAL_TOKEN_FG_ENG_11"
        val action = "example.fixture.DIAGNOSTIC_TEST"
        val intent = component(TriggerTypes.INTENT_RECEIVED, "token" to fakeToken, "action" to action)
        val triggers = if (mode == MatchMode.ALL) listOf(component(TriggerTypes.SCREEN_ON), intent) else listOf(intent)
        val r = rule("debounce-trace-fixture", triggers, mode)
        val clock = MutableClock(0)
        val traces = mutableListOf<TraceEvent>()
        val d = TriggerDispatcher(
            clock = clock,
            environment = Env(),
            executor = RecordingExecutor(),
            skipRecorder = TriggerSkipRecorder { _, _, _, _ -> },
            trace = TraceSink { traces += it },
            includeRawEvents = { false },
        )

        fun dispatchMatchingTriggers(): DispatchOutcome {
            if (mode == MatchMode.ALL) {
                assertEquals(0, d.dispatch(screenOn(clock.now), listOf(r)).executions.size)
            }
            val event = TriggerEvent(
                TriggerKinds.INTENT_RECEIVED, TriggerSource.INTENT, clock.now,
                mapOf("intent.action" to action),
            )
            return d.dispatch(event, listOf(r))
        }

        assertEquals(1, dispatchMatchingTriggers().executions.size, "$mode 首次命中必须执行")
        clock.now += 1_000
        val repeated = dispatchMatchingTriggers()
        assertEquals(0, repeated.executions.size, "$mode 窗口内重复不能执行")
        assertTrue(repeated.debounced > 0, "$mode 重复命中必须真正进入防抖")

        val debounced = traces.single { it.status == TraceStatus.DEBOUNCED }
        assertEquals(TraceKind.MATCH, debounced.kind)
        assertEquals(TraceLevel.DEBUG, debounced.level)
        assertEquals(r.id, debounced.ruleId)
        assertEquals(TriggerTypes.INTENT_RECEIVED, debounced.componentTypeId)
        val json = TraceJson.format.encodeToString(traces)
        val leaked = listOfNotNull(
            "detail".takeIf { fakeToken in debounced.detail },
            "trace".takeIf { traces.any { event -> fakeToken in event.toString() } },
            "JSON".takeIf { fakeToken in json },
        )
        assertTrue(leaked.isEmpty(), "$mode DEBOUNCED 不得携带合成配置令牌；发现于 $leaked")
        assertEquals("", debounced.detail, "防抖只保留结构化诊断字段，不应输出状态键")
        assertEquals(debounced, TraceJson.format.decodeFromString<List<TraceEvent>>(json).single {
            it.status == TraceStatus.DEBOUNCED
        })
    }
}
