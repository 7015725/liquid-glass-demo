package com.flowglass.engine

import com.flowglass.engine.trigger.TriggerBinding
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerDispatcher
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerExecutor
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.NetworkType
import com.flowglass.engine.trigger.TriggerPlan
import com.flowglass.engine.trigger.TriggerMatcher
import com.flowglass.engine.trigger.TriggerStateStore
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSchedule
import com.flowglass.engine.trigger.TriggerSkipRecorder
import com.flowglass.engine.trigger.TriggerSource
import com.flowglass.engine.trigger.TriggerSourceRegistry
import com.flowglass.engine.trigger.TriggerTypes
import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceSink
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TriggerEngineTest {
    private class FakeClock(var now: Long = 0) : Clock {
        override fun nowEpochMs(): Long = now
    }

    private class FakeEnvironment(
        var battery: Int? = null,
        var charging: Boolean = false,
        var screenOn: Boolean = true,
        var offsetMinutes: Int = 0,
        var dnd: Boolean? = false,
        var network: NetworkType = NetworkType.NONE,
        var processRunning: Boolean? = null,
        var ssid: String? = null,
        var wifiEnabled: Boolean? = null,
        var bluetoothEnabled: Boolean? = null,
        var mobileDataEnabled: Boolean? = null,
        var locationEnabled: Boolean? = null,
        var darkModeEnabled: Boolean? = null,
        var powerSaveEnabled: Boolean? = null,
        var vpnConnected: Boolean? = null,
    ) : TriggerEnvironment {
        override fun zoneOffsetMinutes(atEpochMs: Long): Int = offsetMinutes
        override fun batteryPercent(): Int? = battery
        override fun isCharging(): Boolean = charging
        override fun isScreenOn(): Boolean = screenOn
        override fun isDndOn(): Boolean? = dnd
        override fun networkType(): NetworkType = network
        override fun wifiSsid(): String? = ssid
        override fun wifiEnabled(): Boolean? = wifiEnabled
        override fun bluetoothEnabled(): Boolean? = bluetoothEnabled
        override fun mobileDataEnabled(): Boolean? = mobileDataEnabled
        override fun locationEnabled(): Boolean? = locationEnabled
        override fun darkModeEnabled(): Boolean? = darkModeEnabled
        override fun powerSaveEnabled(): Boolean? = powerSaveEnabled
        override fun vpnConnected(): Boolean? = vpnConnected
        override fun appProcessRunning(packageName: String, userId: Int): Boolean? = processRunning
    }

    private class RecordingExecutor : TriggerExecutor {
        var running = false
        val calls = mutableListOf<Pair<TriggerRule, TriggerBinding>>()
        val reasons = mutableListOf<String>()
        val variables = mutableListOf<Map<String, Any?>>()

        override fun isRunning(rule: TriggerRule): Boolean = running

        override fun execute(
            rule: TriggerRule,
            binding: TriggerBinding,
            reason: String,
            variables: Map<String, Any?>,
            readOnlyNames: Set<String>,
        ): Boolean {
            if (running) return false
            calls += rule to binding
            reasons += reason
            this.variables += variables
            return true
        }
    }

    private class RecordingTraceSink : TraceSink {
        val events = mutableListOf<TraceEvent>()
        override fun record(event: TraceEvent) { events += event }
    }

    private class Skips {
        val records = mutableListOf<String>()
        val recorder = TriggerSkipRecorder { _, _, detail, _ -> records += detail }
    }

    private fun dispatcher(
        clock: FakeClock,
        env: FakeEnvironment,
        executor: RecordingExecutor,
        skips: Skips = Skips(),
    ) = TriggerDispatcher(clock, env, executor, skips.recorder)

    private fun trigger(typeId: String, vararg params: Pair<String, String>) = TriggerComponent(
        typeId = typeId,
        name = typeId.substringAfter('.'),
        params = params.associate { (key, value) -> key to JsonPrimitive(value) },
    )

    private fun rule(
        id: String,
        triggers: List<TriggerComponent>,
        conditions: List<TriggerComponent> = emptyList(),
        enabled: Boolean = true,
        mode: com.flowglass.engine.MatchMode = com.flowglass.engine.MatchMode.ANY,
        conditionMode: com.flowglass.engine.MatchMode = com.flowglass.engine.MatchMode.ALL,
        windowSeconds: Int = 60,
    ) = TriggerRule(id = id, cmdId = id.hashCode().toLong(), name = id, enabled = enabled,
        triggers = triggers, conditions = conditions,
        triggerMatch = com.flowglass.engine.MatchSpec(mode = mode, windowSeconds = windowSeconds),
        conditionMatch = com.flowglass.engine.MatchSpec(mode = conditionMode))

    private fun screenEvent(kind: String = TriggerKinds.SCREEN_ON, at: Long = 0) =
        TriggerEvent(kind, TriggerSource.SCREEN, at)

    private fun batteryEvent(level: Int, at: Long = 0) =
        TriggerEvent(TriggerKinds.BATTERY, TriggerSource.BATTERY, at, mapOf("battery" to level.toString()))

    @Test
    fun triggerParametersMatchOnlyTheirOwnEvent() {
        val clock = FakeClock(0)
        val env = FakeEnvironment()
        val executor = RecordingExecutor()
        val d = dispatcher(clock, env, executor)
        val screenRule = rule("screen", listOf(trigger("trigger.screen_on")))

        val on = d.dispatch(screenEvent(TriggerKinds.SCREEN_ON), listOf(screenRule))
        assertEquals(1, on.executions.size)
        assertEquals("触发：screen_on", on.executions.single().reason)
        assertTrue(on.executions.single().variables["event.time"] is String)
        assertEquals(0, d.dispatch(screenEvent(TriggerKinds.SCREEN_OFF), listOf(screenRule)).executions.size)
        assertEquals(0, d.dispatch(screenEvent(TriggerKinds.USER_PRESENT), listOf(screenRule)).executions.size)
    }

    @Test
    fun dispatchEmitsEventAndMatchTrace() {
        val sink = RecordingTraceSink()
        val d = TriggerDispatcher(
            FakeClock(0),
            FakeEnvironment(),
            RecordingExecutor(),
            TriggerSkipRecorder { _, _, _, _ -> },
            trace = sink,
        )
        val r = rule("screen", listOf(trigger("trigger.screen_on")))

        d.dispatch(screenEvent(), listOf(r))

        assertTrue(sink.events.any { it.kind == TraceKind.EVENT })
        assertTrue(sink.events.any { it.kind == TraceKind.MATCH })
    }

    @Test
    fun timeAlarmMatchesOnlyItsTargetBinding() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val first = rule("first", listOf(trigger("trigger.time", "time" to "08:00", "days" to "1,2,3,4,5,6,7")))
        val second = rule("second", listOf(trigger("trigger.time", "time" to "08:00", "days" to "1,2,3,4,5,6,7")))
        val event = TriggerEvent(
            TriggerKinds.TIME, TriggerSource.TIME, 0,
            mapOf("time" to "08:00", "zone_offset_minutes" to "0"),
            targetRuleId = "second", targetTriggerIndex = 0,
        )

        val outcome = d.dispatch(event, listOf(first, second))

        assertEquals(listOf("second"), outcome.executions.map { it.rule.id })
    }

    @Test
    fun debounceCountsOneHitPerTriggerInsideTwoSeconds() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule("r", listOf(trigger("trigger.screen_on")))

        assertEquals(1, d.dispatch(screenEvent(at = 0), listOf(r)).executions.size)
        clock.now = 1_500
        val second = d.dispatch(screenEvent(at = 1_500), listOf(r))
        assertEquals(0, second.executions.size)
        assertEquals(1, second.debounced)
        clock.now = 2_000
        assertEquals(1, d.dispatch(screenEvent(at = 2_000), listOf(r)).executions.size)
        assertEquals(2, executor.calls.size)
    }

    @Test
    fun appMethodCallMatchesTargetClassMethodAndTypes() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule(
            "hook",
            listOf(
                trigger(
                    TriggerTypes.APP_METHOD_CALL,
                    "package" to "com.example.target",
                    "className" to "com.example.Target",
                    "methodName" to "submit",
                    "paramTypes" to "java.lang.String",
                ),
            ),
        )

        // 方法钩子事件必须带上签发它的 hook id；这条规则的 cmdId 由 id 推导，组件 id 为 0。
        val hookId = com.flowglass.engine.methodhook.AppMethodCall.hookId(r.cmdId, 0)
        val miss = d.dispatch(
            TriggerEvent(TriggerKinds.METHOD_CALL, TriggerSource.METHOD_HOOK, 0,
                data = mapOf(
                    "app" to "com.example.target",
                    "method.class" to "com.example.Target",
                    "method.name" to "submit",
                    "method.parameterTypes" to "int",
                    "hook.id" to hookId,
                ), methodHookVariables = mapOf("订单号" to "B")),
            listOf(r),
        )
        assertEquals(0, miss.executions.size)

        clock.now = 3_000
        val hit = d.dispatch(
            TriggerEvent(TriggerKinds.METHOD_CALL, TriggerSource.METHOD_HOOK, 3_000,
                data = mapOf(
                    "app" to "com.example.target",
                    "method.class" to "com.example.Target",
                    "method.name" to "submit",
                    "method.parameterTypes" to "java.lang.String",
                    "hook.id" to hookId,
                ), methodHookVariables = mapOf("订单号" to "A-1")),
            listOf(r),
        )
        assertEquals(1, hit.executions.size)
        assertEquals("A-1", hit.executions.single().variables["订单号"])
        assertTrue(hit.executions.single().variables["event.time"] is String)
    }

    @Test
    fun batteryTriggerFiresOnlyOnFalseToTrueCrossing() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule("battery", listOf(TriggerComponent(
            "trigger.battery_level", "battery_level",
            mapOf("direction" to JsonPrimitive("below"), "threshold" to JsonPrimitive(20)),
        )))
        val event = { level: Int -> batteryEvent(level, clock.now) }

        // First sample is the baseline, not a trigger.
        assertEquals(0, d.dispatch(event(25), listOf(r)).executions.size)
        clock.now = 3_000
        assertEquals(1, d.dispatch(event(15), listOf(r)).executions.size)
        clock.now = 6_000
        assertEquals(0, d.dispatch(event(10), listOf(r)).executions.size)
        clock.now = 9_000
        assertEquals(0, d.dispatch(event(25), listOf(r)).executions.size)
        clock.now = 12_000
        assertEquals(1, d.dispatch(event(15), listOf(r)).executions.size)
        assertEquals(2, executor.calls.size)
    }

    @Test
    fun allConditionsMustPassAndFailureRecordsWhy() {
        val base = 12 * 3_600_000L
        val clock = FakeClock(base)
        val env = FakeEnvironment(charging = false)
        val executor = RecordingExecutor()
        val skips = Skips()
        val d = dispatcher(clock, env, executor, skips)
        val r = rule(
            "guarded",
            listOf(trigger("trigger.screen_on")),
            conditions = listOf(
                TriggerComponent(
                    "condition.time_range", "time_range",
                    mapOf("range" to buildJsonObject {
                        put("from", JsonPrimitive("08:00")); put("to", JsonPrimitive("22:00"))
                    }),
                ),
                trigger("condition.charging", "state" to "charging"),
            ),
        )

        val first = d.dispatch(screenEvent(at = clock.now), listOf(r))
        assertEquals(0, first.executions.size)
        assertEquals(1, first.skips.size)
        assertEquals("条件不满足：charging", first.skips.single().detail)
        assertEquals(1, skips.records.size)

        // Same failure 30s later is debounced by the 2s window? No: it is a fresh hit but the
        // one-minute log window drops it. 90s later the log entry is allowed again.
        clock.now = base + 30_000
        assertEquals(0, d.dispatch(screenEvent(at = clock.now), listOf(r)).executions.size)
        assertEquals(1, skips.records.size)
        clock.now = base + 90_000
        assertEquals(0, d.dispatch(screenEvent(at = clock.now), listOf(r)).executions.size)
        assertEquals(2, skips.records.size)

        env.charging = true
        clock.now = base + 120_000
        assertEquals(1, d.dispatch(screenEvent(at = clock.now), listOf(r)).executions.size)
    }

    @Test
    fun conditionAnyRunsWhenASingleConditionMatches() {
        val clock = FakeClock(12 * 3_600_000L)
        val env = FakeEnvironment(charging = false, screenOn = true)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, env, executor)
        val r = rule(
            "any",
            listOf(trigger("trigger.screen_on")),
            conditions = listOf(
                trigger("condition.charging", "state" to "charging"),
                trigger("condition.screen_state", "state" to "on"),
            ),
            conditionMode = com.flowglass.engine.MatchMode.ANY,
        )

        assertEquals(1, d.dispatch(screenEvent(at = clock.now), listOf(r)).executions.size)
    }

    @Test
    fun conditionNoneRunsOnlyWhenEveryConditionFails() {
        val clock = FakeClock(12 * 3_600_000L)
        val env = FakeEnvironment(charging = true, screenOn = true)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, env, executor)
        val r = rule(
            "none",
            listOf(trigger("trigger.screen_on")),
            conditions = listOf(
                trigger("condition.charging", "state" to "charging"),
                trigger("condition.screen_state", "state" to "on"),
            ),
            conditionMode = com.flowglass.engine.MatchMode.NONE,
        )

        assertEquals(0, d.dispatch(screenEvent(at = clock.now), listOf(r)).executions.size)
        env.charging = false
        env.screenOn = false
        assertEquals(1, d.dispatch(screenEvent(at = clock.now + 10_000), listOf(r)).executions.size)
    }

    @Test
    fun emptyConditionListDependsOnTheConditionMode() {
        val clock = FakeClock(12 * 3_600_000L)
        val executor = RecordingExecutor()
        val any = rule(
            "empty-any",
            listOf(trigger("trigger.screen_on")),
            conditionMode = com.flowglass.engine.MatchMode.ANY,
        )
        val none = rule(
            "empty-none",
            listOf(trigger("trigger.screen_on")),
            conditionMode = com.flowglass.engine.MatchMode.NONE,
        )
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val first = d.dispatch(screenEvent(at = clock.now), listOf(any, none))

        assertEquals(1, first.executions.size)
        assertEquals("empty-none", first.executions.single().rule.id)
        assertEquals("没有可判断的条件", first.skips.single().detail)
    }

    @Test
    fun statusTriggersMatchTheirEnabledState() {
        val clock = FakeClock(12 * 3_600_000L)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(wifiEnabled = true), executor)
        val on = rule("on", listOf(trigger("trigger.wifi_status", "state" to "on")))
        val off = rule("off", listOf(trigger("trigger.wifi_status", "state" to "off")))
        val event = TriggerEvent(
            TriggerKinds.WIFI_STATUS, TriggerSource.WIFI, clock.now,
            mapOf("enabled" to "true", "state" to "on"),
        )

        val outcome = d.dispatch(event, listOf(on, off))

        assertEquals(listOf("on"), outcome.executions.map { it.rule.id })
    }

    @Test
    fun statefulStatusUsesLiveEnvironmentForAllRules() {
        val binding = TriggerPlan.bindings(
            rule("wifi", listOf(trigger("trigger.wifi_status", "state" to "on"))),
        ).single()

        assertTrue(TriggerMatcher.matchesState(binding, FakeEnvironment(wifiEnabled = true)))
        assertFalse(TriggerMatcher.matchesState(binding, FakeEnvironment(wifiEnabled = false)))
        assertFalse(TriggerMatcher.matchesState(binding, FakeEnvironment(wifiEnabled = null)))
    }

    @Test
    fun wifiSignalRespectsMinimumLevel() {
        val clock = FakeClock(12 * 3_600_000L)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val strong = rule("strong", listOf(trigger("trigger.wifi_signal", "minLevel" to "level_three")))
        val weak = TriggerEvent(
            TriggerKinds.WIFI_SIGNAL, TriggerSource.WIFI, clock.now,
            mapOf("level" to "2", "rssi" to "-80", "ssid" to "home"),
        )
        val strongEvent = weak.copy(data = weak.data + ("level" to "4"))

        assertEquals(0, d.dispatch(weak, listOf(strong)).executions.size)
        assertEquals(1, d.dispatch(strongEvent, listOf(strong)).executions.size)
    }

    @Test
    fun usbAndRotationFiltersAreApplied() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val usb = rule("usb", listOf(trigger("trigger.usb_device", "event" to "attached")))
        val rotation = rule("rotation", listOf(trigger("trigger.screen_rotation", "rotation" to "rotation_ninety")))
        val usbEvent = TriggerEvent(
            TriggerKinds.USB_DEVICE, TriggerSource.BROADCAST, clock.now,
            mapOf("usb.action" to "attached"),
        )
        val rotationEvent = TriggerEvent(
            TriggerKinds.SCREEN_ROTATION, TriggerSource.BROADCAST, clock.now,
            mapOf("rotation.degree" to "90"),
        )

        assertEquals(listOf("usb"), d.dispatch(usbEvent, listOf(usb, rotation)).executions.map { it.rule.id })
        assertEquals(
            listOf("rotation"),
            d.dispatch(rotationEvent, listOf(usb, rotation)).executions.map { it.rule.id },
        )
    }

    @Test
    fun notificationUpdatedRequiresTheUpdatedKind() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val updated = rule("updated", listOf(trigger("trigger.notification_updated")))
        val original = rule("original", listOf(trigger("trigger.notification")))
        val posted = TriggerEvent(
            TriggerKinds.NOTIFICATION, TriggerSource.NOTIFICATION, clock.now,
            mapOf("notification.updated" to "false"),
        )
        val event = TriggerEvent(
            TriggerKinds.NOTIFICATION_UPDATED, TriggerSource.NOTIFICATION, clock.now,
            mapOf("notification.updated" to "true"),
        )

        assertEquals(0, d.dispatch(posted, listOf(updated)).executions.size)
        assertEquals(
            setOf("updated", "original"),
            d.dispatch(event, listOf(updated, original)).executions.map { it.rule.id }.toSet(),
        )
    }

    @Test
    fun batteryTemperatureSupportsAnyChangeAndThresholds() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val any = rule(
            "temp-any",
            listOf(trigger("trigger.battery_temperature", "direction" to "any")),
        )
        val above = rule(
            "temp-above",
            listOf(
                TriggerComponent(
                    "trigger.battery_temperature",
                    "temp",
                    mapOf("direction" to JsonPrimitive("above"), "temperature" to JsonPrimitive(40)),
                ),
            ),
        )
        fun event(temp: Int) = TriggerEvent(
            TriggerKinds.BATTERY_TEMPERATURE, TriggerSource.BATTERY, clock.now,
            mapOf("battery.temperature" to temp.toString()),
        )

        assertEquals(1, d.dispatch(event(35), listOf(any)).executions.size)
        assertEquals(0, d.dispatch(event(35), listOf(any)).executions.size)
        clock.now += 3_000
        assertEquals(1, d.dispatch(event(36), listOf(any)).executions.size)
        assertEquals(0, d.dispatch(event(35), listOf(above)).executions.size)
        clock.now += 3_000
        assertEquals(1, d.dispatch(event(45), listOf(above)).executions.size)
    }

    @Test
    fun firstUnlockOnlyMatchesItsOwnKind() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule("first", listOf(trigger("trigger.first_unlock")))

        assertEquals(
            0,
            d.dispatch(TriggerEvent(TriggerKinds.USER_PRESENT, TriggerSource.SCREEN, clock.now), listOf(r)).executions.size,
        )
        assertEquals(
            1,
            d.dispatch(TriggerEvent(TriggerKinds.FIRST_UNLOCK, TriggerSource.SCREEN, clock.now), listOf(r)).executions.size,
        )
    }

    @Test
    fun vpnStatusMatchesEnabledState() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(vpnConnected = true), executor)
        val r = rule("vpn", listOf(trigger("trigger.vpn_status", "state" to "on")))
        val event = TriggerEvent(
            TriggerKinds.VPN_STATUS, TriggerSource.BROADCAST, clock.now,
            mapOf("enabled" to "true", "state" to "on"),
        )

        assertEquals(1, d.dispatch(event, listOf(r)).executions.size)
        assertFalse(
            TriggerMatcher.matchesState(
                TriggerPlan.bindings(r).single(),
                FakeEnvironment(vpnConnected = false),
            ),
        )
    }

    @Test
    fun userBroadcastMatchesActionAndDataScheme() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule(
            "broadcast",
            listOf(
                trigger(
                    "trigger.broadcast",
                    "actions" to "com.example.ONE\ncom.example.TWO",
                    "dataScheme" to "https",
                ),
            ),
        )
        fun event(action: String, scheme: String) = TriggerEvent(
            TriggerKinds.USER_BROADCAST, TriggerSource.BROADCAST, clock.now,
            mapOf("broadcast.action" to action, "broadcast.scheme" to scheme),
        )

        assertEquals(1, d.dispatch(event("com.example.ONE", "https"), listOf(r)).executions.size)
        assertEquals(0, d.dispatch(event("com.example.ONE", "file"), listOf(r)).executions.size)
        assertEquals(0, d.dispatch(event("com.example.THREE", "https"), listOf(r)).executions.size)
    }

    @Test
    fun randomAndFixedTimeTriggersUseTheTargetedBinding() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val random = rule(
            "random",
            listOf(trigger("trigger.time_random", "start" to "08:00", "end" to "22:00")),
        )
        val fixed = rule(
            "fixed",
            listOf(trigger("trigger.time_fixed", "start" to "08:00", "end" to "22:00", "time" to "12:00")),
        )
        val event = TriggerEvent(
            TriggerKinds.TIME, TriggerSource.TIME, clock.now,
            mapOf("time" to "12:00"),
            targetRuleId = random.id,
            targetTriggerIndex = 0,
        )

        assertEquals(listOf("random"), d.dispatch(event, listOf(random, fixed)).executions.map { it.rule.id })
    }

    @Test
    fun newStatusTriggersUseExpectedSources() {
        assertEquals(TriggerSource.WIFI, TriggerTypes.sourceOf(TriggerTypes.WIFI_STATUS))
        assertEquals(TriggerSource.WIFI, TriggerTypes.sourceOf(TriggerTypes.WIFI_SIGNAL))
        assertEquals(TriggerSource.BLUETOOTH, TriggerTypes.sourceOf(TriggerTypes.BLUETOOTH_STATUS))
        assertEquals(TriggerSource.BROADCAST, TriggerTypes.sourceOf(TriggerTypes.USB_DEVICE))
        assertEquals(TriggerSource.NOTIFICATION, TriggerTypes.sourceOf(TriggerTypes.NOTIFICATION_UPDATED))
        assertEquals(TriggerSource.SYSTEM, TriggerTypes.sourceOf(TriggerTypes.ACTIVITY))
        assertEquals(TriggerSource.SYSTEM, TriggerTypes.sourceOf(TriggerTypes.TASK_REMOVED))
        assertEquals(TriggerSource.APP, TriggerTypes.sourceOf(TriggerTypes.APP_FOREGROUND_ANY))
        assertEquals(TriggerSource.A11Y, TriggerTypes.sourceOf(TriggerTypes.WINDOW_FOCUS))
        assertEquals(TriggerSource.A11Y, TriggerTypes.sourceOf(TriggerTypes.SCREEN_NODE))
        assertEquals(TriggerSource.SYSTEM, TriggerTypes.sourceOf(TriggerTypes.AUDIO_FOCUS))
        assertEquals(TriggerSource.SYSTEM, TriggerTypes.sourceOf(TriggerTypes.IME_VISIBILITY))
        assertEquals(TriggerSource.LOGCAT, TriggerTypes.sourceOf(TriggerTypes.LOGCAT))
        assertEquals(TriggerSource.ROOT_INPUT, TriggerTypes.sourceOf(TriggerTypes.EDGE_GESTURE))
        assertEquals(TriggerSource.ROOT_INPUT, TriggerTypes.sourceOf(TriggerTypes.SCREEN_GESTURE))
        assertEquals(TriggerSource.ROOT_INPUT, TriggerTypes.sourceOf(TriggerTypes.CORNER_SWIPE))
        assertEquals(TriggerSource.ROOT_INPUT, TriggerTypes.sourceOf(TriggerTypes.BACK_NAV))
        assertEquals(TriggerSource.A11Y, TriggerTypes.sourceOf(TriggerTypes.QS_TILE))
        assertEquals(TriggerSource.A11Y, TriggerTypes.sourceOf(TriggerTypes.MENU_ACTION))
        assertEquals(TriggerSource.A11Y, TriggerTypes.sourceOf(TriggerTypes.BROWSER_URL))
        assertEquals(TriggerSource.A11Y, TriggerTypes.sourceOf(TriggerTypes.SHORTCUT))
        assertEquals(TriggerSource.SYSTEM, TriggerTypes.sourceOf(TriggerTypes.BACK_NAV_START))
        assertEquals(TriggerSource.SYSTEM, TriggerTypes.sourceOf(TriggerTypes.BACK_NAV_DONE))
        assertEquals(TriggerSource.SHORTCUT, TriggerTypes.sourceOf(TriggerTypes.DYNAMIC_SHORTCUT))
        assertEquals(TriggerSource.BROWSER, TriggerTypes.sourceOf(TriggerTypes.BROWSER_INTERCEPT))
    }

    @Test
    fun activityLifecycleMatchesEventPackageAndClass() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val r = rule(
            "activity",
            listOf(
                TriggerComponent(
                    "trigger.activity",
                    "activity",
                    mapOf(
                        "event" to JsonPrimitive("started"),
                        "package" to JsonPrimitive("com.example.app"),
                        "className" to JsonPrimitive("com.example.app.MainActivity"),
                    ),
                ),
            ),
        )
        fun event(name: String, app: String, className: String) = TriggerEvent(
            TriggerKinds.ACTIVITY, TriggerSource.SYSTEM, clock.now,
            mapOf("app" to app, "event" to name, "activity.class" to className),
        )

        assertEquals(
            1,
            d.dispatch(event("started", "com.example.app", "com.example.app.MainActivity"), listOf(r)).executions.size,
        )
        assertEquals(
            0,
            d.dispatch(event("stopped", "com.example.app", "com.example.app.MainActivity"), listOf(r)).executions.size,
        )
        assertEquals(
            0,
            d.dispatch(event("started", "com.example.other", "com.example.app.MainActivity"), listOf(r)).executions.size,
        )
        assertEquals(
            0,
            d.dispatch(event("started", "com.example.app", "com.example.app.SecondActivity"), listOf(r)).executions.size,
        )
    }

    @Test
    fun taskRemovalMatchesAnyOrAFilteredPackage() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val any = rule("task-any", listOf(trigger("trigger.task_removed")))
        val filtered = rule(
            "task-filtered",
            listOf(TriggerComponent("trigger.task_removed", "task", mapOf("package" to JsonPrimitive("com.example.app")))),
        )
        fun event(app: String) = TriggerEvent(
            TriggerKinds.TASK_REMOVED, TriggerSource.SYSTEM, clock.now, mapOf("app" to app),
        )

        assertEquals(1, d.dispatch(event("com.example.app"), listOf(any)).executions.size)
        assertEquals(1, d.dispatch(event("com.example.app"), listOf(filtered)).executions.size)
        assertEquals(0, d.dispatch(event("com.example.other"), listOf(filtered)).executions.size)
    }

    @Test
    fun anyForegroundReportsTheAppThatLeftOnBackground() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val foreground = rule(
            "foreground-any",
            listOf(trigger("trigger.app_foreground_any", "state" to "foreground")),
        )
        val background = rule(
            "background-any",
            listOf(trigger("trigger.app_foreground_any", "state" to "background")),
        )
        val filteredBackground = rule(
            "background-filtered",
            listOf(
                TriggerComponent(
                    "trigger.app_foreground_any",
                    "background",
                    mapOf("state" to JsonPrimitive("background"), "package" to JsonPrimitive("com.example.old")),
                ),
            ),
        )
        val switched = TriggerEvent(
            TriggerKinds.APP, TriggerSource.APP, clock.now,
            mapOf("app" to "com.example.new", "app.previous" to "com.example.old"),
        )
        val first = TriggerEvent(
            TriggerKinds.APP, TriggerSource.APP, clock.now, mapOf("app" to "com.example.new"),
        )

        assertEquals(
            setOf("foreground-any", "background-any"),
            d.dispatch(switched, listOf(foreground, background)).executions.map { it.rule.id }.toSet(),
        )
        assertEquals(0, d.dispatch(first, listOf(background)).executions.size)
        assertEquals(1, d.dispatch(switched, listOf(filteredBackground)).executions.size)
    }

    @Test
    fun windowFocusMatchesStatePackageAndTitle() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val gained = rule(
            "window-gained",
            listOf(
                TriggerComponent(
                    "trigger.window_focus",
                    "window",
                    mapOf(
                        "state" to JsonPrimitive("gained"),
                        "package" to JsonPrimitive("com.example.app"),
                        "titleContains" to JsonPrimitive("设置"),
                    ),
                ),
            ),
        )
        fun event(state: String, app: String, title: String) = TriggerEvent(
            TriggerKinds.WINDOW_FOCUS, TriggerSource.A11Y, clock.now,
            mapOf("app" to app, "window.title" to title, "window.state" to state),
        )

        assertEquals(1, d.dispatch(event("gained", "com.example.app", "系统设置"), listOf(gained)).executions.size)
        assertEquals(0, d.dispatch(event("lost", "com.example.app", "系统设置"), listOf(gained)).executions.size)
        assertEquals(0, d.dispatch(event("gained", "com.example.other", "系统设置"), listOf(gained)).executions.size)
        assertEquals(0, d.dispatch(event("gained", "com.example.app", "主界面"), listOf(gained)).executions.size)
    }

    @Test
    fun audioFocusAndImeVisibilityMatchTheirStateKeys() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val audio = rule(
            "audio",
            listOf(
                TriggerComponent(
                    "trigger.audio_focus",
                    "audio",
                    mapOf("state" to JsonPrimitive("gained"), "package" to JsonPrimitive("com.example.player")),
                ),
            ),
        )
        val ime = rule(
            "ime",
            listOf(TriggerComponent("trigger.ime_visibility", "ime", mapOf("state" to JsonPrimitive("shown")))),
        )
        fun audioEvent(state: String, app: String) = TriggerEvent(
            TriggerKinds.AUDIO_FOCUS, TriggerSource.SYSTEM, clock.now,
            mapOf("app" to app, "audio.state" to state),
        )
        fun imeEvent(state: String, app: String) = TriggerEvent(
            TriggerKinds.IME_VISIBILITY, TriggerSource.SYSTEM, clock.now,
            mapOf("app" to app, "ime.state" to state),
        )

        assertEquals(1, d.dispatch(audioEvent("gained", "com.example.player"), listOf(audio)).executions.size)
        assertEquals(0, d.dispatch(audioEvent("lost", "com.example.player"), listOf(audio)).executions.size)
        assertEquals(0, d.dispatch(audioEvent("gained", "com.example.other"), listOf(audio)).executions.size)
        assertEquals(1, d.dispatch(imeEvent("shown", "com.example.ime"), listOf(ime)).executions.size)
        assertEquals(0, d.dispatch(imeEvent("hidden", "com.example.ime"), listOf(ime)).executions.size)
    }

    @Test
    fun screenNodeMatchesTextViewIdAndPackage() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val r = rule(
            "node",
            listOf(
                TriggerComponent(
                    "trigger.screen_node",
                    "node",
                    mapOf(
                        "text" to JsonPrimitive("确定"),
                        "viewId" to JsonPrimitive("button_ok"),
                        "package" to JsonPrimitive("com.example.app"),
                        "matchMode" to JsonPrimitive("contains"),
                    ),
                ),
            ),
        )
        fun event(app: String, text: String, viewId: String) = TriggerEvent(
            TriggerKinds.SCREEN_NODE, TriggerSource.A11Y, clock.now,
            mapOf("node.text" to text, "node.viewId" to viewId, "node.package" to app),
        )

        assertEquals(1, d.dispatch(event("com.example.app", "确定", "com.example.app:id/button_ok"), listOf(r)).executions.size)
        assertEquals(0, d.dispatch(event("com.example.other", "确定", "com.example.app:id/button_ok"), listOf(r)).executions.size)
        assertEquals(0, d.dispatch(event("com.example.app", "取消", "com.example.app:id/button_ok"), listOf(r)).executions.size)
        assertEquals(0, d.dispatch(event("com.example.app", "确定", "com.example.app:id/button_cancel"), listOf(r)).executions.size)
    }

    @Test
    fun logcatMatchesPatternTagAndLevel() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val r = rule(
            "logcat",
            listOf(
                TriggerComponent(
                    "trigger.logcat",
                    "log",
                    mapOf(
                        "pattern" to JsonPrimitive("Login.*success"),
                        "tag" to JsonPrimitive("Auth"),
                        "level" to JsonPrimitive("i"),
                    ),
                ),
            ),
        )
        fun event(level: String, tag: String, line: String) = TriggerEvent(
            TriggerKinds.LOGCAT, TriggerSource.LOGCAT, clock.now,
            mapOf("log.level" to level, "log.tag" to tag, "log.line" to line),
        )

        assertEquals(1, d.dispatch(event("I", "Auth", "Login token success"), listOf(r)).executions.size)
        assertEquals(0, d.dispatch(event("E", "Auth", "Login token success"), listOf(r)).executions.size)
        assertEquals(0, d.dispatch(event("I", "Other", "Login token success"), listOf(r)).executions.size)
        assertEquals(0, d.dispatch(event("I", "Auth", "Network timeout"), listOf(r)).executions.size)
    }

    @Test
    fun gestureTriggersMatchEdgeDirectionAndDistance() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val edge = rule(
            "edge",
            listOf(
                TriggerComponent(
                    "trigger.edge_gesture",
                    "edge",
                    mapOf(
                        "edge" to JsonPrimitive("left"),
                        "direction" to JsonPrimitive("right"),
                        "minDistance" to JsonPrimitive(10),
                    ),
                ),
            ),
        )
        val screen = rule(
            "screen",
            listOf(
                TriggerComponent(
                    "trigger.screen_gesture",
                    "screen",
                    mapOf("direction" to JsonPrimitive("up"), "minDistance" to JsonPrimitive(10)),
                ),
            ),
        )
        val segment = rule(
            "edge-segment",
            listOf(
                TriggerComponent(
                    "trigger.edge_gesture",
                    "edge",
                    mapOf(
                        "edge" to JsonPrimitive("left"),
                        "segment" to JsonPrimitive("start"),
                        "direction" to JsonPrimitive("right"),
                        "minDistance" to JsonPrimitive(10),
                    ),
                ),
            ),
        )
        val corner = rule(
            "corner",
            listOf(
                TriggerComponent(
                    "trigger.corner_swipe",
                    "corner",
                    mapOf("corner" to JsonPrimitive("bottom_right"), "minDistance" to JsonPrimitive(5)),
                ),
            ),
        )
        fun gesture(
            kind: String,
            direction: String,
            edgeValue: String,
            cornerValue: String,
            distance: Int,
            segmentValue: String = "middle",
        ) = TriggerEvent(
            kind, TriggerSource.ROOT_INPUT, clock.now,
            mapOf(
                "gesture.direction" to direction,
                "gesture.edge" to edgeValue,
                "gesture.corner" to cornerValue,
                "gesture.segment" to segmentValue,
                "gesture.distance" to distance.toString(),
                "gesture.duration" to "300",
            ),
        )

        assertEquals(
            1,
            d.dispatch(gesture(TriggerKinds.EDGE_GESTURE, "right", "left", "", 20), listOf(edge)).executions.size,
        )
        assertEquals(
            0,
            d.dispatch(gesture(TriggerKinds.EDGE_GESTURE, "right", "right", "", 20), listOf(edge)).executions.size,
        )
        assertEquals(
            0,
            d.dispatch(gesture(TriggerKinds.EDGE_GESTURE, "right", "left", "", 5), listOf(edge)).executions.size,
        )
        assertEquals(
            1,
            d.dispatch(gesture(TriggerKinds.SCREEN_GESTURE, "up", "", "", 15), listOf(screen)).executions.size,
        )
        assertEquals(
            0,
            d.dispatch(gesture(TriggerKinds.SCREEN_GESTURE, "down", "", "", 15), listOf(screen)).executions.size,
        )
        assertEquals(
            1,
            d.dispatch(gesture(TriggerKinds.CORNER_SWIPE, "left", "", "bottom_right", 8), listOf(corner)).executions.size,
        )
        assertEquals(
            0,
            d.dispatch(gesture(TriggerKinds.CORNER_SWIPE, "left", "", "top_left", 8), listOf(corner)).executions.size,
        )
        assertEquals(
            1,
            d.dispatch(
                gesture(TriggerKinds.EDGE_GESTURE, "right", "left", "", 20, segmentValue = "start"),
                listOf(segment),
            ).executions.size,
        )
        assertEquals(
            0,
            d.dispatch(
                gesture(TriggerKinds.EDGE_GESTURE, "right", "left", "", 20, segmentValue = "middle"),
                listOf(segment),
            ).executions.size,
        )
        assertEquals(
            1,
            d.dispatch(
                gesture(TriggerKinds.EDGE_GESTURE, "right", "left", "", 20, segmentValue = "start"),
                listOf(edge),
            ).executions.size,
        )
    }

    @Test
    fun backNavigationMatchesModeAndSide() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val gesture = rule(
            "back-gesture",
            listOf(
                TriggerComponent(
                    "trigger.back_nav",
                    "back",
                    mapOf("mode" to JsonPrimitive("gesture"), "side" to JsonPrimitive("right")),
                ),
            ),
        )
        val button = rule(
            "back-button",
            listOf(TriggerComponent("trigger.back_nav", "back", mapOf("mode" to JsonPrimitive("button")))),
        )
        fun event(mode: String, side: String) = TriggerEvent(
            TriggerKinds.BACK_NAV, TriggerSource.ROOT_INPUT, clock.now,
            mapOf("back.mode" to mode, "back.side" to side),
        )

        assertEquals(1, d.dispatch(event("gesture", "right"), listOf(gesture)).executions.size)
        assertEquals(0, d.dispatch(event("gesture", "left"), listOf(gesture)).executions.size)
        assertEquals(1, d.dispatch(event("button", ""), listOf(button)).executions.size)
        assertEquals(0, d.dispatch(event("gesture", "left"), listOf(button)).executions.size)
    }

    @Test
    fun uiClickAndBrowserTriggersMatchTheirScopeAndLabels() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val qs = rule(
            "qs",
            listOf(TriggerComponent("trigger.qs_tile", "qs", mapOf("label" to JsonPrimitive("WLAN")))),
        )
        val menu = rule(
            "menu",
            listOf(
                TriggerComponent(
                    "trigger.menu_action",
                    "menu",
                    mapOf("text" to JsonPrimitive("设置"), "package" to JsonPrimitive("com.example.app")),
                ),
            ),
        )
        val shortcut = rule(
            "shortcut",
            listOf(TriggerComponent("trigger.shortcut", "shortcut", mapOf("label" to JsonPrimitive("扫码")))),
        )
        val browser = rule(
            "browser",
            listOf(
                TriggerComponent(
                    "trigger.browser_url",
                    "browser",
                    mapOf(
                        "package" to JsonPrimitive("com.android.chrome"),
                        "contains" to JsonPrimitive("example.com"),
                        "scheme" to JsonPrimitive("https"),
                    ),
                ),
            ),
        )
        fun click(kind: String, scope: String, text: String, app: String) = TriggerEvent(
            kind, TriggerSource.A11Y, clock.now,
            mapOf("click.scope" to scope, "click.text" to text, "click.package" to app),
        )
        fun url(value: String) = TriggerEvent(
            TriggerKinds.BROWSER_URL, TriggerSource.A11Y, clock.now,
            mapOf("url.url" to value, "url.package" to "com.android.chrome"),
        )

        assertEquals(1, d.dispatch(click(TriggerKinds.QS_TILE, "systemui", "WLAN", "com.android.systemui"), listOf(qs)).executions.size)
        assertEquals(0, d.dispatch(click(TriggerKinds.MENU_ACTION, "app", "WLAN", "com.example.app"), listOf(qs)).executions.size)
        assertEquals(1, d.dispatch(click(TriggerKinds.MENU_ACTION, "app", "设置", "com.example.app"), listOf(menu)).executions.size)
        assertEquals(0, d.dispatch(click(TriggerKinds.MENU_ACTION, "app", "设置", "com.example.other"), listOf(menu)).executions.size)
        assertEquals(1, d.dispatch(click(TriggerKinds.SHORTCUT, "launcher", "扫码", "com.android.launcher"), listOf(shortcut)).executions.size)
        assertEquals(1, d.dispatch(url("https://example.com/path"), listOf(browser)).executions.size)
        assertEquals(0, d.dispatch(url("http://example.com/path"), listOf(browser)).executions.size)
        assertEquals(0, d.dispatch(url("https://other.com/path"), listOf(browser)).executions.size)
    }

    @Test
    fun qsTileMatchesBothTheA11yTextWithStateAndTheBareHookLabel() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val exact = rule(
            "qs",
            listOf(
                TriggerComponent(
                    "trigger.qs_tile",
                    "qs",
                    mapOf(
                        "label" to JsonPrimitive("WLAN"),
                        "matchMode" to JsonPrimitive("exact"),
                    ),
                ),
            ),
        )
        fun click(text: String, source: TriggerSource = TriggerSource.A11Y) = TriggerEvent(
            TriggerKinds.QS_TILE, source, clock.now,
            mapOf(
                "click.scope" to "systemui",
                "click.text" to text,
                "click.package" to "com.android.systemui",
            ),
        )

        // Accessibility reports "WLAN,已开启"; the SystemUI hook reports only "WLAN". One exact
        // rule has to match both, otherwise the same rule behaves differently by event source.
        assertEquals(1, d.dispatch(click("WLAN"), listOf(exact)).executions.size)
        clock.now = 5_000
        assertEquals(1, d.dispatch(click("WLAN,已开启"), listOf(exact)).executions.size)
        clock.now = 10_000
        assertEquals(1, d.dispatch(click("WLAN，已开启"), listOf(exact)).executions.size)
        clock.now = 15_000
        assertEquals(1, d.dispatch(click("WLAN", TriggerSource.SYSTEM_UI), listOf(exact)).executions.size)
        clock.now = 20_000
        assertEquals(0, d.dispatch(click("蓝牙,已关闭"), listOf(exact)).executions.size)
    }

    @Test
    fun qsTileMatchingCutsAtTheFirstCommaForEveryMode() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        fun qsRule(id: String, label: String, mode: String) = rule(
            id,
            listOf(
                TriggerComponent(
                    "trigger.qs_tile",
                    "qs",
                    mapOf(
                        "label" to JsonPrimitive(label),
                        "matchMode" to JsonPrimitive(mode),
                    ),
                ),
            ),
        )
        fun click(text: String) = TriggerEvent(
            TriggerKinds.QS_TILE, TriggerSource.A11Y, clock.now,
            mapOf(
                "click.scope" to "systemui",
                "click.text" to text,
                "click.package" to "com.android.systemui",
            ),
        )

        // The cut is at the first comma for every mode, so a tile whose own name contains a comma
        // is matched by its short form only.
        assertEquals(1, d.dispatch(click("WLAN，5G"), listOf(qsRule("a", "WLAN", "exact"))).executions.size)
        clock.now = 5_000
        assertEquals(0, d.dispatch(click("WLAN，5G"), listOf(qsRule("b", "WLAN，5G", "exact"))).executions.size)
        clock.now = 10_000
        assertEquals(1, d.dispatch(click("WLAN,已开启"), listOf(qsRule("c", "^WLAN$", "regex"))).executions.size)
        clock.now = 15_000
        assertEquals(0, d.dispatch(click("WLAN,已开启"), listOf(qsRule("d", "已开启$", "regex"))).executions.size)
    }

    /**
     * SystemUI serves qs_tile, keyguard and shade. An unrelated SYSTEM_UI event must not close an
     * ALL window that a debounce-blocked tile click left open: the old `eventBindings.first()`
     * fallback replayed that window with the previous tile's variables.
     */
    @Test
    fun allModeDoesNotReplayAQsWindowForAnUnrelatedSystemUiEvent() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val qs = rule(
            "qs",
            listOf(TriggerComponent("trigger.qs_tile", "qs", mapOf("label" to JsonPrimitive("WLAN")))),
            mode = com.flowglass.engine.MatchMode.ALL,
            windowSeconds = 5,
        )
        fun shine(at: Long) = TriggerEvent(
            TriggerKinds.QS_TILE, TriggerSource.A11Y, at,
            mapOf("click.scope" to "systemui", "click.text" to "WLAN", "click.package" to "com.android.systemui"),
        )
        fun keyguard(at: Long) = TriggerEvent(
            TriggerKinds.KEYGUARD, TriggerSource.SYSTEM_UI, at, mapOf("event" to "locked"),
        )

        assertEquals(1, d.dispatch(shine(0), listOf(qs)).executions.size)
        clock.now = 1_000
        // Matching but debounced: it refreshes lastEvents without consuming the window.
        assertEquals(0, d.dispatch(shine(1_000), listOf(qs)).executions.size)
        clock.now = 3_000
        assertEquals(0, d.dispatch(keyguard(3_000), listOf(qs)).executions.size)
    }

    @Test
    fun allModeDoesNotReplayAQsWindowForAShadeEvent() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val qs = rule(
            "qs",
            listOf(TriggerComponent("trigger.qs_tile", "qs", mapOf("label" to JsonPrimitive("WLAN")))),
            mode = com.flowglass.engine.MatchMode.ALL,
            windowSeconds = 5,
        )
        fun shine(at: Long) = TriggerEvent(
            TriggerKinds.QS_TILE, TriggerSource.A11Y, at,
            mapOf("click.scope" to "systemui", "click.text" to "WLAN", "click.package" to "com.android.systemui"),
        )
        fun shade(at: Long) = TriggerEvent(
            TriggerKinds.SHADE, TriggerSource.SYSTEM_UI, at, mapOf("shade.state" to "expanded"),
        )

        assertEquals(1, d.dispatch(shine(0), listOf(qs)).executions.size)
        clock.now = 1_000
        assertEquals(0, d.dispatch(shine(1_000), listOf(qs)).executions.size)
        clock.now = 3_000
        assertEquals(0, d.dispatch(shade(3_000), listOf(qs)).executions.size)
    }

    @Test
    fun allModeDoesNotReplayAKeyguardWindowForATileEvent() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val keyguard = rule(
            "keyguard",
            listOf(TriggerComponent("trigger.keyguard", "keyguard", mapOf("state" to JsonPrimitive("locked")))),
            mode = com.flowglass.engine.MatchMode.ALL,
            windowSeconds = 5,
        )
        fun locked(at: Long) = TriggerEvent(
            TriggerKinds.KEYGUARD, TriggerSource.SYSTEM, at, mapOf("event" to "locked"),
        )
        fun tile(at: Long) = TriggerEvent(
            TriggerKinds.QS_TILE, TriggerSource.SYSTEM_UI, at,
            mapOf("click.scope" to "systemui", "click.text" to "WLAN", "click.package" to "com.android.systemui"),
        )

        assertEquals(1, d.dispatch(locked(0), listOf(keyguard)).executions.size)
        clock.now = 1_000
        assertEquals(0, d.dispatch(locked(1_000), listOf(keyguard)).executions.size)
        clock.now = 3_000
        assertEquals(0, d.dispatch(tile(3_000), listOf(keyguard)).executions.size)
    }

    @Test
    fun anyModeStillIgnoresAnUnrelatedSharedSourceEvent() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val qs = rule(
            "qs",
            listOf(TriggerComponent("trigger.qs_tile", "qs", mapOf("label" to JsonPrimitive("WLAN")))),
        )
        fun shine(at: Long) = TriggerEvent(
            TriggerKinds.QS_TILE, TriggerSource.A11Y, at,
            mapOf("click.scope" to "systemui", "click.text" to "WLAN", "click.package" to "com.android.systemui"),
        )
        fun keyguard(at: Long) = TriggerEvent(
            TriggerKinds.KEYGUARD, TriggerSource.SYSTEM_UI, at, mapOf("event" to "locked"),
        )

        assertEquals(1, d.dispatch(shine(0), listOf(qs)).executions.size)
        clock.now = 1_000
        assertEquals(0, d.dispatch(shine(1_000), listOf(qs)).executions.size)
        clock.now = 3_000
        assertEquals(0, d.dispatch(keyguard(3_000), listOf(qs)).executions.size)
    }

    @Test
    fun backDoneShortcutAndBrowserInterceptMatchTheirFilters() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val backDone = rule(
            "back-done",
            listOf(TriggerComponent("trigger.back_nav_done", "back", mapOf("triggerBack" to JsonPrimitive("yes")))),
        )
        val shortcut = rule(
            "shortcut",
            listOf(
                TriggerComponent(
                    "trigger.dynamic_shortcut",
                    "shortcut",
                    mapOf("package" to JsonPrimitive("com.example.app"), "shortcutId" to JsonPrimitive("scan")),
                ),
            ),
        )
        val browser = rule(
            "browser",
            listOf(
                TriggerComponent(
                    "trigger.browser_intercept",
                    "browser",
                    mapOf("contains" to JsonPrimitive("example.com"), "scheme" to JsonPrimitive("https")),
                ),
            ),
        )
        fun back(triggered: Boolean) = TriggerEvent(
            TriggerKinds.BACK_NAV_DONE, TriggerSource.SYSTEM, clock.now,
            mapOf("back.triggered" to triggered.toString()),
        )
        fun shortcutEvent(app: String, id: String) = TriggerEvent(
            TriggerKinds.DYNAMIC_SHORTCUT, TriggerSource.SHORTCUT, clock.now,
            mapOf("app" to app, "shortcut.id" to id),
        )
        fun browserEvent(url: String, host: String, scheme: String) = TriggerEvent(
            TriggerKinds.BROWSER_INTERCEPT, TriggerSource.BROWSER, clock.now,
            mapOf("browser.url" to url, "browser.host" to host, "browser.scheme" to scheme),
        )

        assertEquals(1, d.dispatch(back(true), listOf(backDone)).executions.size)
        assertEquals(0, d.dispatch(back(false), listOf(backDone)).executions.size)
        assertEquals(1, d.dispatch(shortcutEvent("com.example.app", "com.example.app/scan"), listOf(shortcut)).executions.size)
        assertEquals(0, d.dispatch(shortcutEvent("com.example.other", "scan"), listOf(shortcut)).executions.size)
        assertEquals(0, d.dispatch(shortcutEvent("com.example.app", "share"), listOf(shortcut)).executions.size)
        assertEquals(1, d.dispatch(browserEvent("https://example.com/a", "example.com", "https"), listOf(browser)).executions.size)
        assertEquals(0, d.dispatch(browserEvent("http://example.com/a", "example.com", "http"), listOf(browser)).executions.size)
        assertEquals(0, d.dispatch(browserEvent("https://other.com/a", "other.com", "https"), listOf(browser)).executions.size)
    }

    @Test
    fun unsupportedConditionModeFailsClosedWithAReason() {
        val clock = FakeClock(12 * 3_600_000L)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule(
            "custom",
            listOf(trigger("trigger.screen_on")),
            conditions = listOf(trigger("condition.screen_state", "state" to "on")),
            conditionMode = com.flowglass.engine.MatchMode.CUSTOM,
        )

        val outcome = d.dispatch(screenEvent(at = clock.now), listOf(r))

        assertEquals(0, outcome.executions.size)
        assertEquals("自定义匹配尚未实现", outcome.skips.single().detail)
    }

    @Test
    fun skipRecordIsRateLimitedToOncePerMinutePerRule() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val skips = Skips()
        val d = dispatcher(clock, FakeEnvironment(charging = false), executor, skips)
        val r = rule("slow", listOf(trigger("trigger.screen_on")),
            conditions = listOf(trigger("condition.charging", "state" to "charging")))

        d.dispatch(screenEvent(at = 0), listOf(r))
        clock.now = 30_000
        d.dispatch(screenEvent(at = 30_000), listOf(r))
        assertEquals(1, skips.records.size)
        clock.now = 60_000
        d.dispatch(screenEvent(at = 60_000), listOf(r))
        assertEquals(2, skips.records.size)
    }

    @Test
    fun newTriggerIsDroppedWhileSameRuleIsRunning() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor().apply { running = true }
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule("busy", listOf(trigger("trigger.screen_on")))

        val outcome = d.dispatch(screenEvent(), listOf(r))

        assertEquals(0, outcome.executions.size)
        assertEquals(1, outcome.dropped)
        assertEquals(0, executor.calls.size)
    }

    @Test
    fun legacyBatteryLowAndChargingRulesStillMapToNewSources() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val low = rule("low", listOf(TriggerComponent(
            "trigger.battery_low", "battery_low", mapOf("threshold" to JsonPrimitive(20)),
        )))
        val charging = rule("charging", listOf(TriggerComponent(
            "trigger.charging", "charging", mapOf("state" to JsonPrimitive("charging")),
        )))
        val stopped = rule("stopped", listOf(TriggerComponent(
            "trigger.charging", "charging", mapOf("state" to JsonPrimitive("stopped")),
        )))

        assertEquals(0, d.dispatch(batteryEvent(25), listOf(low)).executions.size)
        clock.now = 3_000
        assertEquals(1, d.dispatch(batteryEvent(15), listOf(low)).executions.size)
        assertEquals(1, d.dispatch(
            TriggerEvent(TriggerKinds.POWER_CONNECTED, TriggerSource.POWER, 4_000),
            listOf(charging, stopped),
        ).executions.size)
        clock.now = 6_000
        assertEquals(
            listOf("stopped"),
            d.dispatch(TriggerEvent(TriggerKinds.POWER_DISCONNECTED, TriggerSource.POWER, 6_000),
                listOf(charging, stopped)).executions.map { it.rule.id },
        )
    }

    @Test
    fun sourceRegistryRegistersOneListenerAndKeepsItUntilLastRuleIsDisabled() {
        var installs = 0
        var uninstalls = 0
        val registry = TriggerSourceRegistry(
            install = { installs++ },
            uninstall = { uninstalls++ },
        )
        val screenA = rule("a", listOf(trigger("trigger.screen_on")))
        val screenB = rule("b", listOf(trigger("trigger.screen_off")))

        registry.update(TriggerPlan.requiredSources(listOf(screenA, screenB)))
        assertEquals(setOf(TriggerSource.SCREEN), registry.registered)
        assertEquals(1, installs)

        registry.update(TriggerPlan.requiredSources(listOf(screenA, screenB.copy(enabled = false))))
        assertEquals(setOf(TriggerSource.SCREEN), registry.registered)
        assertEquals(1, installs)
        assertEquals(0, uninstalls)

        registry.update(TriggerPlan.requiredSources(listOf(screenA.copy(enabled = false), screenB.copy(enabled = false))))
        assertTrue(registry.registered.isEmpty())
        assertEquals(1, uninstalls)
    }

    @Test
    fun unsupportedTriggersNeverRequestASource() {
        val unsupported = rule("wifi", listOf(trigger("trigger.wifi_changed", "ssid" to "home")))
        val supported = rule("screen", listOf(trigger("trigger.screen_on")))
        assertEquals(emptySet(), TriggerPlan.requiredSources(listOf(unsupported)))
        assertEquals(setOf(TriggerSource.SCREEN), TriggerPlan.requiredSources(listOf(supported, unsupported)))
    }

    @Test
    fun timeReminderChoosesTodayOrNextMatchingWeekday() {
        val noon = 12 * 3_600_000L // 1970-01-01 12:00 UTC, a Thursday (ISO 4)
        assertEquals(
            noon + 3_600_000L,
            TriggerSchedule.nextOccurrence(noon, 0, "13:00", "1,2,3,4,5,6,7"),
        )
        assertEquals(
            noon + 23 * 3_600_000L,
            TriggerSchedule.nextOccurrence(noon, 0, "11:00", "1,2,3,4,5,6,7"),
        )
        // Thursday noon + Friday 08:00.
        assertEquals(
            noon + 20 * 3_600_000L,
            TriggerSchedule.nextOccurrence(noon, 0, "08:00", "5"),
        )
        // Exactly at the target minute means the next occurrence, not an immediate loop.
        assertEquals(
            noon + 7 * 24 * 3_600_000L,
            TriggerSchedule.nextOccurrence(noon, 0, "12:00", "4"),
        )
        assertNull(TriggerSchedule.nextOccurrence(noon, 0, "25:00", "1,2,3,4,5,6,7"))
    }

    @Test
    fun weekdayAndMultiParameterCodecNormaliseStoredValues() {
        val meta = BuiltInComponents.registry().find("trigger.time")!!
        val text = ParameterCodec.formatComponent(meta, mapOf(
            "time" to JsonPrimitive("07:30"),
            "days" to ParameterCodec.parse(meta.params.single { it.key == "days" }, "周一、周三、周五"),
        ))
        assertEquals("07:30|周一、周三、周五", text)
        val parsed = ParameterCodec.parseComponent(meta, text)
        assertEquals("07:30", parsed.getValue("time").toString().trim('"'))
        assertEquals("1,3,5", parsed.getValue("days").toString().trim('"'))

        assertEquals("1,2,3,4,5", ParameterCodec.weekdays("工作日"))
        assertEquals("6,7", ParameterCodec.weekdays("周末"))
        assertEquals("1,2,3,4,5,6,7", ParameterCodec.weekdays("每天"))
        assertEquals("周一、周三", ParameterCodec.weekdayLabel("1,3"))
        assertFailsWith<IllegalArgumentException> { ParameterCodec.weekdays("周八") }
    }

    @Test
    fun wifiTriggerMatchesStateAndSsidOnlyAfterTheBaseline() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule("wifi", listOf(TriggerComponent(
            "trigger.wifi", "wifi",
            mapOf("state" to JsonPrimitive("connected"), "ssid" to JsonPrimitive("Home")),
        )))
        fun event(state: String, ssid: String) = TriggerEvent(
            TriggerKinds.WIFI, TriggerSource.WIFI, clock.now,
            mapOf("state" to state, "ssid" to ssid),
        )

        assertEquals(0, d.dispatch(event("connected", "Home"), listOf(r)).executions.size)
        clock.now = 3_000
        assertEquals(0, d.dispatch(event("disconnected", "Home"), listOf(r)).executions.size)
        clock.now = 6_000
        assertEquals(1, d.dispatch(event("connected", "Home"), listOf(r)).executions.size)
        clock.now = 9_000
        assertEquals(0, d.dispatch(event("disconnected", "Home"), listOf(r)).executions.size)
        clock.now = 12_000
        // A different SSID is not the configured network.
        assertEquals(0, d.dispatch(event("connected", "Cafe"), listOf(r)).executions.size)
        clock.now = 15_000
        assertEquals(0, d.dispatch(event("disconnected", "Cafe"), listOf(r)).executions.size)
        clock.now = 18_000
        assertEquals(1, d.dispatch(event("connected", "Home"), listOf(r)).executions.size)
    }

    @Test
    fun bluetoothNameRuleIgnoresOtherDevicesAndFiresOnMatch() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule("headphones", listOf(TriggerComponent(
            "trigger.bluetooth", "bluetooth",
            mapOf("state" to JsonPrimitive("connected"), "name" to JsonPrimitive("Sony")),
        )))
        fun event(state: String, name: String) = TriggerEvent(
            TriggerKinds.BLUETOOTH, TriggerSource.BLUETOOTH, clock.now,
            mapOf("state" to state, "name" to name),
        )

        // Baseline: the configured device is not connected.
        assertEquals(0, d.dispatch(event("disconnected", "Sony"), listOf(r)).executions.size)
        clock.now = 3_000
        assertEquals(0, d.dispatch(event("connected", "AirPods"), listOf(r)).executions.size)
        clock.now = 6_000
        assertEquals(1, d.dispatch(event("connected", "Sony WH-1000XM5"), listOf(r)).executions.size)
        clock.now = 9_000
        assertEquals(0, d.dispatch(event("connected", "Sony WH-1000XM5"), listOf(r)).executions.size)
    }

    @Test
    fun wifiDisconnectRuleMatchesTheSsidItWasConnectedTo() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule("leave-home", listOf(TriggerComponent(
            "trigger.wifi", "wifi",
            mapOf("state" to JsonPrimitive("disconnected"), "ssid" to JsonPrimitive("Home")),
        )))
        fun event(state: String, ssid: String) = TriggerEvent(
            TriggerKinds.WIFI, TriggerSource.WIFI, clock.now,
            mapOf("state" to state, "ssid" to ssid),
        )

        assertEquals(0, d.dispatch(event("connected", "Cafe"), listOf(r)).executions.size)
        clock.now = 3_000
        assertEquals(0, d.dispatch(event("disconnected", "Cafe"), listOf(r)).executions.size)
        clock.now = 6_000
        assertEquals(0, d.dispatch(event("connected", "Home"), listOf(r)).executions.size)
        clock.now = 9_000
        assertEquals(1, d.dispatch(event("disconnected", "Home"), listOf(r)).executions.size)
    }

    @Test
    fun notificationTriggerMatchesAppAndKeywordsAndPublishesVariables() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule("notification", listOf(TriggerComponent(
            "trigger.notification", "notification",
            mapOf(
                "app" to JsonPrimitive("com.example.chat"),
                "title" to JsonPrimitive("验证码"),
                "text" to JsonPrimitive("123456"),
            ),
        )))
        fun event(app: String, title: String, text: String) = TriggerEvent(
            TriggerKinds.NOTIFICATION, TriggerSource.NOTIFICATION, clock.now,
            mapOf("notification.app" to app, "notification.title" to title, "notification.text" to text),
        )

        assertEquals(0, d.dispatch(event("com.example.chat", "普通消息", "123456"), listOf(r)).executions.size)
        assertEquals(0, d.dispatch(event("com.other", "验证码", "123456"), listOf(r)).executions.size)
        val hit = d.dispatch(event("com.example.chat", "【验证码】", "您的验证码是 123456"), listOf(r))
        assertEquals(1, hit.executions.size)
        assertEquals("com.example.chat", hit.executions.single().variables["event.notification.app"])
        assertEquals("【验证码】", hit.executions.single().variables["event.notification.title"])
    }

    @Test
    fun notificationRegexModeIsOptInAndLiteralModeStaysLiteral() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val regex = rule("regex", listOf(trigger(
            "trigger.notification", "title" to "验证码\\d+", "matchMode" to "regex",
        )))
        val literal = rule("literal", listOf(trigger(
            "trigger.notification", "title" to "验证码\\d+",
        )))
        fun event(title: String) = TriggerEvent(
            TriggerKinds.NOTIFICATION, TriggerSource.NOTIFICATION, clock.now,
            mapOf("notification.app" to "com.example", "notification.title" to title),
        )

        assertEquals(1, d.dispatch(event("您的验证码123"), listOf(regex)).executions.size)
        assertEquals(0, d.dispatch(event("您的验证码123"), listOf(literal)).executions.size)
        clock.now = 3_000
        assertEquals(0, d.dispatch(event("普通消息"), listOf(regex)).executions.size)
    }

    @Test
    fun notificationExactModeMatchesWholeFieldOnly() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val exact = rule("exact", listOf(trigger(
            "trigger.notification", "title" to "验证码", "matchMode" to "exact",
        )))
        fun event(title: String) = TriggerEvent(
            TriggerKinds.NOTIFICATION, TriggerSource.NOTIFICATION, clock.now,
            mapOf("notification.app" to "com.example", "notification.title" to title),
        )

        assertEquals(0, d.dispatch(event("您的验证码"), listOf(exact)).executions.size)
        assertEquals(1, d.dispatch(event("验证码"), listOf(exact)).executions.size)
    }

    @Test
    fun invalidRegexFailsClosedInsteadOfCrashingTheDispatcher() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val bad = rule("bad-regex", listOf(trigger(
            "trigger.notification", "title" to "(", "matchMode" to "regex",
        )))
        val event = TriggerEvent(
            TriggerKinds.NOTIFICATION, TriggerSource.NOTIFICATION, clock.now,
            mapOf("notification.app" to "com.example", "notification.title" to "anything"),
        )
        assertEquals(0, d.dispatch(event, listOf(bad)).executions.size)
    }

    @Test
    fun notificationTriggerKeepsCloneIdentitySeparateFromTheMainApp() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val r = rule("notification-clone", listOf(TriggerComponent(
            "trigger.notification", "notification",
            mapOf("app" to JsonPrimitive("com.example.chat@10")),
        )))
        fun event(app: String) = TriggerEvent(
            TriggerKinds.NOTIFICATION, TriggerSource.NOTIFICATION, clock.now,
            mapOf("notification.app" to app, "notification.title" to "", "notification.text" to ""),
        )

        assertEquals(0, d.dispatch(event("com.example.chat"), listOf(r)).executions.size)
        val hit = d.dispatch(event("com.example.chat@10"), listOf(r))
        assertEquals(1, hit.executions.size)
        assertEquals("com.example.chat@10", hit.executions.single().variables["event.notification.app"])
    }

    @Test
    fun appForegroundTriggerFiresOnEnterAndLeave() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        fun appRule(id: String, state: String) = rule(id, listOf(TriggerComponent(
            "trigger.app_foreground", "app_foreground",
            mapOf("state" to JsonPrimitive(state), "package" to JsonPrimitive("com.target")),
        )))
        val enter = appRule("enter", "foreground")
        val leave = appRule("leave", "background")
        fun event(app: String) = TriggerEvent(
            TriggerKinds.APP, TriggerSource.APP, clock.now, mapOf("app" to app),
        )

        // First observation is the baseline for each binding.
        assertEquals(0, d.dispatch(event("com.other"), listOf(enter, leave)).executions.size)
        clock.now = 3_000
        assertEquals(listOf("enter"), d.dispatch(event("com.target"), listOf(enter, leave)).executions.map { it.rule.id })
        clock.now = 6_000
        assertEquals(listOf("leave"), d.dispatch(event("com.other"), listOf(enter, leave)).executions.map { it.rule.id })
    }

    @Test
    fun keyguardTriggerMatchesOnlyTheConfiguredEdge() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val locked = rule("locked", listOf(TriggerComponent(
            "trigger.keyguard", "keyguard", mapOf("state" to JsonPrimitive("locked")),
        )))
        val unlocked = rule("unlocked", listOf(TriggerComponent(
            "trigger.keyguard", "keyguard", mapOf("state" to JsonPrimitive("unlocked")),
        )))
        val rules = listOf(locked, unlocked)
        fun event(state: String, source: TriggerSource = TriggerSource.SYSTEM) = TriggerEvent(
            TriggerKinds.KEYGUARD, source, clock.now, mapOf("event" to state),
        )

        assertEquals(listOf("locked"), d.dispatch(event("locked"), rules).executions.map { it.rule.id })
        clock.now = 3_000
        assertEquals(listOf("unlocked"), d.dispatch(event("unlocked"), rules).executions.map { it.rule.id })
        clock.now = 6_000
        // The SystemUI provider is a second source for the same trigger; it must not be filtered out
        // just because system_server is the primary one.
        assertEquals(listOf("locked"), d.dispatch(event("locked", TriggerSource.SYSTEM_UI), rules)
            .executions.map { it.rule.id })
        assertEquals(0, d.dispatch(event("unknown"), rules).executions.size)
    }

    @Test
    fun shadeTriggerMatchesOnlyTheConfiguredEdge() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val expanded = rule("expanded", listOf(TriggerComponent(
            "trigger.shade", "shade", mapOf("state" to JsonPrimitive("expanded")),
        )))
        val collapsed = rule("collapsed", listOf(TriggerComponent(
            "trigger.shade", "shade", mapOf("state" to JsonPrimitive("collapsed")),
        )))
        val rules = listOf(expanded, collapsed)
        fun event(state: String) = TriggerEvent(
            TriggerKinds.SHADE, TriggerSource.SYSTEM_UI, clock.now, mapOf("shade.state" to state),
        )

        assertEquals(listOf("expanded"), d.dispatch(event("expanded"), rules).executions.map { it.rule.id })
        clock.now = 3_000
        assertEquals(listOf("collapsed"), d.dispatch(event("collapsed"), rules).executions.map { it.rule.id })
        assertEquals(0, d.dispatch(event("unknown"), rules).executions.size)
    }

    @Test
    fun mediaTriggerMatchesPackageAndPlaybackState() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val playing = rule("playing", listOf(TriggerComponent(
            "trigger.media", "media",
            mapOf("state" to JsonPrimitive("playing"), "package" to JsonPrimitive("com.music.app")),
        )))
        val rules = listOf(playing)
        fun event(kind: String, app: String) = TriggerEvent(
            kind, TriggerSource.SYSTEM, clock.now, mapOf("app" to app, "event" to "media"),
        )

        assertEquals(listOf("playing"), d.dispatch(event(TriggerKinds.MEDIA_PLAYING, "com.music.app@0"), rules)
            .executions.map { it.rule.id })
        assertEquals(0, d.dispatch(event(TriggerKinds.MEDIA_PAUSED, "com.music.app"), rules).executions.size)
        assertEquals(0, d.dispatch(event(TriggerKinds.MEDIA_PLAYING, "com.other.app"), rules).executions.size)
    }

    @Test
    fun foregroundServiceTriggerMatchesPackageAndEnterExit() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val started = rule("started", listOf(TriggerComponent(
            "trigger.foreground_service", "fgs",
            mapOf("state" to JsonPrimitive("started"), "package" to JsonPrimitive("com.example.app")),
        )))
        val rules = listOf(started)
        fun event(kind: String) = TriggerEvent(
            kind, TriggerSource.SYSTEM, clock.now, mapOf("app" to "com.example.app@0", "event" to "fgs"),
        )

        assertEquals(listOf("started"), d.dispatch(event(TriggerKinds.FOREGROUND_SERVICE_STARTED), rules)
            .executions.map { it.rule.id })
        assertEquals(0, d.dispatch(event(TriggerKinds.FOREGROUND_SERVICE_STOPPED), rules).executions.size)
    }

    @Test
    fun appProcessConditionUsesCachedStateAndFailsClosedWhenUnknown() {
        val env = FakeEnvironment(processRunning = null)
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, env, executor)
        val condition = TriggerComponent(
            "condition.app_process_state", "app_process_state",
            mapOf("package" to JsonPrimitive("com.target@10"), "state" to JsonPrimitive("running")),
        )
        val r = rule("condition", listOf(trigger("trigger.screen_on")), conditions = listOf(condition))
        val event = screenEvent(at = 1_000)

        assertEquals(0, d.dispatch(event, listOf(r)).executions.size)
        env.processRunning = true
        assertEquals(1, d.dispatch(event, listOf(r)).executions.size)
        env.processRunning = false
        assertEquals(0, d.dispatch(screenEvent(at = 2_000), listOf(r)).executions.size)
    }

    @Test
    fun processAndCrashTriggersMatchKindAndPackageWithoutBaseline() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val started = rule("started", listOf(TriggerComponent(
            "trigger.app_process", "app_process",
            mapOf("event" to JsonPrimitive("started"), "package" to JsonPrimitive("com.target@10")),
        )))
        val ended = rule("ended", listOf(TriggerComponent(
            "trigger.app_process", "app_process",
            mapOf("event" to JsonPrimitive("ended"), "package" to JsonPrimitive("com.target@10")),
        )))
        val crash = rule("crash", listOf(TriggerComponent(
            "trigger.app_crash", "app_crash",
            mapOf("event" to JsonPrimitive("crash"), "package" to JsonPrimitive("com.target@10")),
        )))
        val anr = rule("anr", listOf(TriggerComponent(
            "trigger.app_crash", "app_crash",
            mapOf("event" to JsonPrimitive("anr"), "package" to JsonPrimitive("com.target@10")),
        )))
        val rules = listOf(started, ended, crash, anr)
        fun event(kind: String, app: String) = TriggerEvent(
            kind, TriggerSource.SYSTEM, clock.now, mapOf("app" to app, "event" to kind),
        )

        assertEquals(listOf("started"), d.dispatch(event(TriggerKinds.APP_PROCESS_STARTED, "com.target@10"), rules).executions.map { it.rule.id })
        clock.now = 3_000
        assertEquals(listOf("ended"), d.dispatch(event(TriggerKinds.APP_PROCESS_ENDED, "com.target@10"), rules).executions.map { it.rule.id })
        clock.now = 6_000
        assertEquals(listOf("crash"), d.dispatch(event(TriggerKinds.APP_CRASH, "com.target@10"), rules).executions.map { it.rule.id })
        clock.now = 9_000
        assertEquals(listOf("anr"), d.dispatch(event(TriggerKinds.APP_ANR, "com.target@10"), rules).executions.map { it.rule.id })
        assertEquals(0, d.dispatch(event(TriggerKinds.APP_PROCESS_STARTED, "com.other"), rules).executions.size)
        assertEquals(0, d.dispatch(event(TriggerKinds.APP_PROCESS_STARTED, "com.target"), rules).executions.size)
    }

    @Test
    fun bluetoothAndHeadsetTriggersUseBidirectionalTransitions() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val bt = rule("bt", listOf(TriggerComponent(
            "trigger.bluetooth", "bluetooth",
            mapOf("state" to JsonPrimitive("connected"), "name" to JsonPrimitive("Buds")),
        )))
        val headset = rule("headset", listOf(TriggerComponent(
            "trigger.headset", "headset",
            mapOf("state" to JsonPrimitive("plugged"), "kind" to JsonPrimitive("any")),
        )))
        fun btEvent(state: String, name: String) = TriggerEvent(
            TriggerKinds.BLUETOOTH, TriggerSource.BLUETOOTH, clock.now,
            mapOf("state" to state, "name" to name),
        )
        fun headsetEvent(state: String, kind: String) = TriggerEvent(
            TriggerKinds.HEADSET, TriggerSource.HEADSET, clock.now,
            mapOf("state" to state, "kind" to kind),
        )

        assertEquals(0, d.dispatch(btEvent("disconnected", "Buds"), listOf(bt)).executions.size)
        clock.now = 3_000
        assertEquals(1, d.dispatch(btEvent("connected", "Galaxy Buds"), listOf(bt)).executions.size)
        clock.now = 6_000
        assertEquals(0, d.dispatch(btEvent("disconnected", "Galaxy Buds"), listOf(bt)).executions.size)

        assertEquals(0, d.dispatch(headsetEvent("unplugged", "wired"), listOf(headset)).executions.size)
        clock.now = 9_000
        assertEquals(1, d.dispatch(headsetEvent("plugged", "bluetooth"), listOf(headset)).executions.size)
        clock.now = 12_000
        assertEquals(0, d.dispatch(headsetEvent("unplugged", "wired"), listOf(headset)).executions.size)
    }

    @Test
    fun wifiAndBluetoothMatchModesAreAppliedToTheConfiguredPattern() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val wifi = rule("wifi-contains", listOf(trigger(
            "trigger.wifi", "state" to "connected", "ssid" to "Home", "matchMode" to "contains",
        )))
        val bluetooth = rule("bt-regex", listOf(trigger(
            "trigger.bluetooth", "state" to "connected", "name" to "Buds|Headphones", "matchMode" to "regex",
        )))
        fun wifiEvent(state: String, ssid: String) = TriggerEvent(
            TriggerKinds.WIFI, TriggerSource.WIFI, clock.now,
            mapOf("state" to state, "ssid" to ssid),
        )
        fun btEvent(state: String, name: String) = TriggerEvent(
            TriggerKinds.BLUETOOTH, TriggerSource.BLUETOOTH, clock.now,
            mapOf("state" to state, "name" to name),
        )
        assertEquals(0, d.dispatch(wifiEvent("connected", "Office"), listOf(wifi)).executions.size)
        clock.now = 3_000
        assertEquals(1, d.dispatch(wifiEvent("connected", "Home 5G"), listOf(wifi)).executions.size)
        clock.now = 6_000
        assertEquals(0, d.dispatch(btEvent("disconnected", "Galaxy Buds"), listOf(bluetooth)).executions.size)
        clock.now = 9_000
        assertEquals(0, d.dispatch(btEvent("connected", "AirPods"), listOf(bluetooth)).executions.size)
        clock.now = 12_000
        assertEquals(1, d.dispatch(btEvent("connected", "Galaxy Buds"), listOf(bluetooth)).executions.size)
    }

    @Test
    fun newTriggerFamiliesRequestOneListenerEach() {
        val rules = listOf(
            rule("wifi", listOf(trigger("trigger.wifi", "state" to "connected"))),
            rule("bt", listOf(trigger("trigger.bluetooth", "state" to "connected"))),
            rule("notification", listOf(trigger("trigger.notification", "text" to "验证码"))),
            rule("app", listOf(trigger("trigger.app_foreground", "state" to "foreground", "package" to "com.x"))),
            rule("headset", listOf(trigger("trigger.headset", "state" to "plugged"))),
            rule("location", listOf(trigger("trigger.location_enter", "location" to "31.0,121.0", "radius" to "500"))),
        )
        assertEquals(
            setOf(
                TriggerSource.WIFI, TriggerSource.BLUETOOTH, TriggerSource.NOTIFICATION,
                TriggerSource.APP, TriggerSource.HEADSET, TriggerSource.LOCATION,
            ),
            TriggerPlan.requiredSources(rules),
        )
        // Disabling a rule drops its family; a shared family stays registered.
        assertEquals(
            setOf(TriggerSource.WIFI, TriggerSource.BLUETOOTH, TriggerSource.NOTIFICATION, TriggerSource.HEADSET, TriggerSource.LOCATION),
            TriggerPlan.requiredSources(rules.map { if (it.id == "app") it.copy(enabled = false) else it }),
        )
    }

    @Test
    fun locationEnterAndExitUseBaselineAndRadius() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        fun locationRule(id: String, type: String) = rule(id, listOf(TriggerComponent(
            type, type.substringAfter('.'), mapOf(
                "location" to JsonPrimitive("31.0000,121.0000"),
                "radius" to JsonPrimitive(500),
            ),
        )))
        val enter = locationRule("enter", "trigger.location_enter")
        val exit = locationRule("exit", "trigger.location_exit")
        fun event(lat: Double, lng: Double) = TriggerEvent(
            TriggerKinds.LOCATION, TriggerSource.LOCATION, clock.now,
            mapOf("lat" to lat.toString(), "lng" to lng.toString()),
        )

        // First sample only establishes the baseline.
        assertEquals(0, d.dispatch(event(31.0200, 121.0000), listOf(enter, exit)).executions.size)
        clock.now = 3_000
        assertEquals(listOf("enter"), d.dispatch(event(31.0030, 121.0000), listOf(enter, exit)).executions.map { it.rule.id })
        clock.now = 6_000
        assertEquals(listOf("exit"), d.dispatch(event(31.0200, 121.0000), listOf(enter, exit)).executions.map { it.rule.id })
        clock.now = 9_000
        assertEquals(listOf("enter"), d.dispatch(event(31.0030, 121.0000), listOf(enter, exit)).executions.map { it.rule.id })
        // Outside the configured 500 m radius is a leave, even though it is still near the point.
        clock.now = 12_000
        assertEquals(listOf("exit"), d.dispatch(event(31.0200, 121.0000), listOf(enter, exit)).executions.map { it.rule.id })
    }

    @Test
    fun dndAndNetworkConditionsReadLiveEnvironment() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val env = FakeEnvironment(dnd = true, network = NetworkType.WIFI)
        val d = dispatcher(clock, env, executor)
        val r = rule(
            "guarded",
            listOf(trigger("trigger.screen_on")),
            conditions = listOf(
                TriggerComponent("condition.dnd_state", "勿扰状态", mapOf("state" to JsonPrimitive("on"))),
                TriggerComponent("condition.network_type", "网络类型", mapOf("network" to JsonPrimitive("wifi"))),
            ),
        )
        assertEquals(1, d.dispatch(screenEvent(), listOf(r)).executions.size)

        env.dnd = false
        env.network = NetworkType.MOBILE
        clock.now = 3_000
        val skipped = d.dispatch(screenEvent(at = 3_000), listOf(r))
        assertEquals(0, skipped.executions.size)
        assertEquals("条件不满足：勿扰状态、网络类型", skipped.skips.single().detail)
    }

    @Test
    fun allModeWifiUsesTheConfiguredSsid() {
        val clock = FakeClock(0)
        val env = FakeEnvironment(network = NetworkType.WIFI, ssid = "Cafe")
        val executor = RecordingExecutor()
        val d = dispatcher(clock, env, executor)
        val home = rule(
            "home",
            listOf(
                trigger(TriggerTypes.WIFI, "state" to "connected", "ssid" to "Home"),
                trigger(TriggerTypes.SCREEN_ON),
            ),
            mode = com.flowglass.engine.MatchMode.ALL,
        )

        assertEquals(0, d.dispatch(screenEvent(), listOf(home)).executions.size)
        env.ssid = "Home"
        val outcome = d.dispatch(screenEvent(at = 3_000), listOf(home))
        assertEquals(1, outcome.executions.size)
        assertTrue(
            outcome.executions.single().variables.values.contains("Home"),
            "有状态 WIFI 触发器没有事件时也必须贡献当前 SSID 输出；实际=${outcome.executions.single().variables}",
        )
    }

    @Test
    fun allModeWithOnlyAStateTriggerUsesTheLiveEnvironmentOutput() {
        val clock = FakeClock(0)
        val env = FakeEnvironment(network = NetworkType.WIFI, ssid = "Home")
        val d = dispatcher(clock, env, RecordingExecutor())
        val wifiOnly = TriggerRule(
            id = "wifi-only",
            cmdId = 9L,
            name = "wifi-only",
            enabled = true,
            triggers = listOf(trigger(TriggerTypes.WIFI, "state" to "connected")),
            triggerMatch = com.flowglass.engine.MatchSpec(
                mode = com.flowglass.engine.MatchMode.ALL,
                windowSeconds = 10,
            ),
        )
        val outcome = d.dispatch(
            TriggerEvent(
                TriggerKinds.WIFI,
                TriggerSource.WIFI,
                0,
                mapOf("ssid" to "Home", "state" to "connected"),
            ),
            listOf(wifiOnly),
        )
        assertEquals(1, outcome.executions.size)
        val variables = outcome.executions.single().variables
        assertEquals("Home", variables["WiFi名称"])
        assertTrue("WiFi名称" in outcome.executions.single().readOnlyNames, "状态输出必须是只读变量")
    }

    @Test
    fun allModeStateOutputFollowsTheLiveValueNotAStaleEvent() {
        val clock = FakeClock(0)
        val env = FakeEnvironment(network = NetworkType.WIFI, ssid = "Home")
        val d = dispatcher(clock, env, RecordingExecutor())
        val rule = TriggerRule(
            id = "wifi-screen",
            cmdId = 10L,
            name = "wifi-screen",
            enabled = true,
            triggers = listOf(
                trigger(TriggerTypes.WIFI, "state" to "connected"),
                trigger(TriggerTypes.SCREEN_ON),
            ),
            triggerMatch = com.flowglass.engine.MatchSpec(
                mode = com.flowglass.engine.MatchMode.ALL,
                windowSeconds = 10,
            ),
        )
        // Prime the WIFI baseline, then deliver a matching edge so the old event object is
        // actually cached; without both dispatches this test would pass on the v2 fallback.
        assertEquals(0, d.dispatch(
            TriggerEvent(TriggerKinds.WIFI, TriggerSource.WIFI, 0, mapOf("state" to "disconnected")),
            listOf(rule),
        ).executions.size)
        assertEquals(0, d.dispatch(
            TriggerEvent(TriggerKinds.WIFI, TriggerSource.WIFI, 500, mapOf("ssid" to "Home", "state" to "connected")),
            listOf(rule),
        ).executions.size)
        env.ssid = "Cafe"
        val outcome = d.dispatch(screenEvent(at = 1_000), listOf(rule))
        assertEquals(1, outcome.executions.size)
        assertEquals(
            "Cafe",
            outcome.executions.single().variables["WiFi名称"],
            "窗口里旧的 WIFI 事件不能覆盖当前 SSID",
        )
    }

    @Test
    fun expiredAllWindowCannotReopenWithALargerWindow() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        fun rule(id: String, window: Int) = TriggerRule(
            id = id,
            cmdId = id.hashCode().toLong(),
            name = id,
            enabled = true,
            triggers = listOf(
                trigger(TriggerTypes.SMS_RECEIVED),
                TriggerComponent(TriggerTypes.KEY_EVENT, "key_event", mapOf("keyCode" to JsonPrimitive(24))),
            ),
            triggerMatch = com.flowglass.engine.MatchSpec(
                mode = com.flowglass.engine.MatchMode.ALL,
                windowSeconds = window,
            ),
        )
        assertEquals(0, d.dispatch(
            TriggerEvent(TriggerKinds.SMS_RECEIVED, TriggerSource.SMS, 0, mapOf("sms.body" to "旧短信")),
            listOf(rule("same", 5)),
        ).executions.size)
        assertEquals(0, d.dispatch(
            TriggerEvent(TriggerKinds.KEY_DOWN, TriggerSource.SYSTEM, 10_000, mapOf("key.code" to "24")),
            listOf(rule("same", 5)),
        ).executions.size)
        // The old timestamp must have expired with its event object; a larger window on a new
        // rule revision cannot revive the conjunction with missing outputs.
        assertEquals(0, d.dispatch(
            TriggerEvent(TriggerKinds.KEY_DOWN, TriggerSource.SYSTEM, 11_000, mapOf("key.code" to "24")),
            listOf(rule("same", 30)),
        ).executions.size)
    }

    @Test
    fun allModePowerStateTriggersContributeTheirNamedOutputs() {
        data class Case(val type: String, val charging: Boolean, val output: String)
        val cases = listOf(
            Case(TriggerTypes.POWER_CONNECTED, true, "插入充电器触发时间"),
            Case(TriggerTypes.POWER_DISCONNECTED, false, "拔出充电器触发时间"),
            Case(TriggerTypes.CHARGING_LEGACY, true, "充电状态触发时间"),
        )
        for (case in cases) {
            val clock = FakeClock(0)
            val env = FakeEnvironment(charging = case.charging)
            val d = dispatcher(clock, env, RecordingExecutor())
            val power = if (case.type == TriggerTypes.CHARGING_LEGACY) {
                trigger(case.type, "state" to "charging")
            } else {
                trigger(case.type)
            }
            val rule = TriggerRule(
                id = "power-${case.type}",
                cmdId = case.type.hashCode().toLong(),
                name = "power-${case.type}",
                enabled = true,
                triggers = listOf(power, trigger(TriggerTypes.SCREEN_ON)),
                triggerMatch = com.flowglass.engine.MatchSpec(
                    mode = com.flowglass.engine.MatchMode.ALL,
                    windowSeconds = 10,
                ),
            )
            val outcome = d.dispatch(screenEvent(at = 1_000), listOf(rule))
            assertEquals(1, outcome.executions.size)
            assertTrue(
                outcome.executions.single().variables.containsKey(case.output),
                "电源状态触发器必须贡献 ${case.output}；实际=${outcome.executions.single().variables}",
            )
        }
    }

    @Test
    fun allModeWithOneTriggerStillExposesItsOutputs() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val single = TriggerRule(
            id = "single-all",
            cmdId = 8L,
            name = "single-all",
            enabled = true,
            triggers = listOf(trigger(TriggerTypes.SMS_RECEIVED)),
            triggerMatch = com.flowglass.engine.MatchSpec(
                mode = com.flowglass.engine.MatchMode.ALL,
                windowSeconds = 10,
            ),
        )
        val outcome = d.dispatch(
            TriggerEvent(
                TriggerKinds.SMS_RECEIVED,
                TriggerSource.SMS,
                0,
                mapOf("sms.sender" to "10086", "sms.body" to "验证码 5678"),
            ),
            listOf(single),
        )
        assertEquals(1, outcome.executions.size)
        assertTrue(
            outcome.executions.single().variables.values.contains("验证码 5678"),
            "单触发器 ALL 不能用空变量执行；实际=${outcome.executions.single().variables}",
        )
    }

    @Test
    fun allModeMergesEveryTriggerOutputInsteadOfOnlyTheLastEvent() {
        val clock = FakeClock(0)
        val d = dispatcher(clock, FakeEnvironment(), RecordingExecutor())
        val merged = TriggerRule(
            id = "merged",
            cmdId = 7L,
            name = "merged",
            enabled = true,
            triggers = listOf(
                trigger(TriggerTypes.SMS_RECEIVED),
                TriggerComponent(
                    TriggerTypes.KEY_EVENT,
                    "key_event",
                    mapOf("keyCode" to JsonPrimitive(24)),
                ),
            ),
            triggerMatch = com.flowglass.engine.MatchSpec(
                mode = com.flowglass.engine.MatchMode.ALL,
                windowSeconds = 10,
            ),
        )

        val first = d.dispatch(
            TriggerEvent(
                TriggerKinds.SMS_RECEIVED,
                TriggerSource.SMS,
                0,
                mapOf("sms.sender" to "10086", "sms.body" to "验证码 1234"),
            ),
            listOf(merged),
        )
        assertEquals(0, first.executions.size)

        val second = d.dispatch(
            TriggerEvent(
                TriggerKinds.KEY_DOWN,
                TriggerSource.SYSTEM,
                1_000,
                mapOf("key.code" to "24", "key.name" to "VOLUME_UP"),
            ),
            listOf(merged),
        )
        assertEquals(1, second.executions.size)
        val values = second.executions.single().variables.values
        assertTrue(values.contains("验证码 1234"), "短信触发器的输出不能被子序列按键事件覆盖；实际=$values")
        assertTrue(values.contains("VOLUME_UP"), "按键触发器的输出也必须合并；实际=$values")
    }

    @Test
    fun allModeWifiDisconnectedMeansThatSsidIsNotTheCurrentOne() {
        val clock = FakeClock(0)
        val env = FakeEnvironment(network = NetworkType.WIFI, ssid = "Cafe")
        val d = dispatcher(clock, env, RecordingExecutor())
        val leftHome = rule(
            "left-home",
            listOf(
                trigger(TriggerTypes.WIFI, "state" to "disconnected", "ssid" to "Home"),
                trigger(TriggerTypes.SCREEN_ON),
            ),
            mode = com.flowglass.engine.MatchMode.ALL,
        )

        assertEquals(1, d.dispatch(screenEvent(), listOf(leftHome)).executions.size)
        env.ssid = "Home"
        assertEquals(0, d.dispatch(screenEvent(at = 3_000), listOf(leftHome)).executions.size)
    }

    @Test
    fun allModeWifiWithoutAReadableSsidMatchesNeitherDirection() {
        val clock = FakeClock(0)
        val env = FakeEnvironment(network = NetworkType.WIFI, ssid = null)
        val d = dispatcher(clock, env, RecordingExecutor())
        val connected = rule(
            "connected",
            listOf(
                trigger(TriggerTypes.WIFI, "state" to "connected", "ssid" to "Home"),
                trigger(TriggerTypes.SCREEN_ON),
            ),
            mode = com.flowglass.engine.MatchMode.ALL,
        )
        val disconnected = rule(
            "disconnected",
            listOf(
                trigger(TriggerTypes.WIFI, "state" to "disconnected", "ssid" to "Home"),
                trigger(TriggerTypes.SCREEN_ON),
            ),
            mode = com.flowglass.engine.MatchMode.ALL,
        )

        assertEquals(0, d.dispatch(screenEvent(), listOf(connected, disconnected)).executions.size)
    }

    @Test
    fun allModeWifiDisconnectedWithoutSsidFallsBackToNetworkType() {
        val clock = FakeClock(0)
        val env = FakeEnvironment(network = NetworkType.NONE)
        val d = dispatcher(clock, env, RecordingExecutor())
        val offWifi = rule(
            "off-wifi",
            listOf(
                trigger(TriggerTypes.WIFI, "state" to "disconnected", "ssid" to ""),
                trigger(TriggerTypes.SCREEN_ON),
            ),
            mode = com.flowglass.engine.MatchMode.ALL,
        )

        assertEquals(1, d.dispatch(screenEvent(), listOf(offWifi)).executions.size)
        env.network = NetworkType.WIFI
        env.ssid = "Cafe"
        assertEquals(0, d.dispatch(screenEvent(at = 3_000), listOf(offWifi)).executions.size)
    }

    @Test
    fun keyTriggersMatchCodeGestureAndCombination() {
        val clock = FakeClock(0)
        val executor = RecordingExecutor()
        val d = dispatcher(clock, FakeEnvironment(), executor)
        val plain = rule("plain", listOf(TriggerComponent(
            "trigger.key_event", "key_event", mapOf("keyCode" to JsonPrimitive(24)))))
        val long = rule("long", listOf(TriggerComponent(
            "trigger.key_advanced", "key_advanced",
            mapOf("keyCode" to JsonPrimitive(24), "gesture" to JsonPrimitive("long")))))
        val combo = rule("combo", listOf(TriggerComponent(
            "trigger.key_combine", "key_combine",
            mapOf("keyCode1" to JsonPrimitive(24), "keyCode2" to JsonPrimitive(25)))))
        val rules = listOf(plain, long, combo)
        fun down(code: Int) = TriggerEvent(
            TriggerKinds.KEY_DOWN, TriggerSource.SYSTEM, clock.now,
            mapOf("key.code" to code.toString(), "key.name" to "音量上"))
        fun gesture(code: Int, name: String) = TriggerEvent(
            TriggerKinds.KEY_GESTURE, TriggerSource.SYSTEM, clock.now,
            mapOf("key.code" to code.toString(), "key.name" to "音量上",
                "key.gesture" to name, "key.press" to "1"))
        fun chord(first: Int, second: Int) = TriggerEvent(
            TriggerKinds.KEY_COMBINE, TriggerSource.SYSTEM, clock.now,
            mapOf("key.code1" to first.toString(), "key.code2" to second.toString()))

        assertEquals(listOf("plain"), d.dispatch(down(24), rules).executions.map { it.rule.id })
        clock.now += 3_000
        assertEquals(0, d.dispatch(down(25), rules).executions.size)
        clock.now += 3_000
        val hit = d.dispatch(gesture(24, "long"), rules)
        assertEquals(listOf("long"), hit.executions.map { it.rule.id })
        assertEquals(24L, hit.executions.single().variables["按键码"])
        assertEquals("音量上", hit.executions.single().variables["按键名称"])
        assertEquals("long", hit.executions.single().variables["手势"])
        assertEquals(1L, hit.executions.single().variables["按压次数"])
        clock.now += 3_000
        assertEquals(0, d.dispatch(gesture(24, "double"), rules).executions.size)
        clock.now += 3_000
        assertEquals(listOf("combo"),
            d.dispatch(chord(25, 24), rules).executions.map { it.rule.id })
        clock.now += 3_000
        assertEquals(0, d.dispatch(chord(24, 26), rules).executions.size)
    }
}
