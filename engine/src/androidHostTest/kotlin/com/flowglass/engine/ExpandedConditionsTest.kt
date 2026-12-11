package com.flowglass.engine

import com.flowglass.engine.trigger.NetworkType
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.SystemComponentEntry
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerConditions
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerTypes
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExpandedConditionsTest {
    private class FakeEnv : TriggerEnvironment {
        var battery: Int? = 80
        var charging: Boolean = false
        var screenOn: Boolean = true
        var dnd: Boolean? = false
        var network: NetworkType = NetworkType.WIFI
        var ssid: String? = "OfficeWifi"
        var mobileData: Boolean? = true
        var vpn: Boolean? = false
        var keyguardLocked: Boolean? = false
        var rotation: Int? = 0
        var portrait: Boolean? = true
        var ringer: String? = "normal"
        var airplane: Boolean? = false
        var call: String? = "idle"
        var headsetWired: Boolean? = false
        var headsetBt: Boolean? = false
        var plug: String? = "ac"
        var availMemMb: Long? = 2048L
        var flashlight: Boolean? = false
        var wifiLevel: Int? = 3
        var btDevices: Set<String>? = setOf("Pixel Buds Pro")
        var ruleStates: MutableMap<String, Boolean> = mutableMapOf("夜间模式" to true, "休眠" to false)
        var jsResult: ConditionEvaluation? = ConditionEvaluation(true)
        val counters: MutableMap<String, Pair<String, Long>> = mutableMapOf()
        var foreground: Pair<String, Int>? = "com.example.app" to 0
        var activity: Pair<String, String>? = "com.example.app" to "com.example.app.MainActivity"
        var notifications: List<ActiveNotificationInfo>? = listOf(
            ActiveNotificationInfo("com.chat.app", "新消息", "验证码 123456"),
        )
        var focusedWin: Pair<String, String>? = "com.example.app" to "首页"
        var audioFocus: Set<String>? = setOf("com.music.app")
        var ime: Boolean? = true
        var shade: Boolean? = true
        var tiles: MutableMap<String, String> = mutableMapOf("wifi" to "active", "bt" to "inactive")
        var nodeFound: Boolean? = true
        var nodeTexts: List<String>? = listOf("提交订单", "合计 ¥99")
        var screenOnMins: Long? = 95L
        var colorMatched: Boolean? = true

        override fun zoneOffsetMinutes(atEpochMs: Long): Int = 480
        override fun batteryPercent(): Int? = battery
        override fun isCharging(): Boolean = charging
        override fun isScreenOn(): Boolean = screenOn
        override fun isDndOn(): Boolean? = dnd
        override fun networkType(): NetworkType = network
        override fun wifiSsid(): String? = ssid
        override fun mobileDataEnabled(): Boolean? = mobileData
        override fun vpnConnected(): Boolean? = vpn
        override fun isKeyguardLocked(): Boolean? = keyguardLocked
        override fun screenRotationDegrees(): Int? = rotation
        override fun isPortrait(): Boolean? = portrait
        override fun ringerMode(): String? = ringer
        override fun isAirplaneModeOn(): Boolean? = airplane
        override fun callState(): String? = call
        override fun isHeadsetConnected(kind: String): Boolean? = when (kind) {
            "wired" -> headsetWired
            "bluetooth" -> headsetBt
            else -> if (headsetWired == null && headsetBt == null) null else (headsetWired == true || headsetBt == true)
        }
        override fun chargePlugType(): String? = plug
        override fun availableMemoryMb(): Long? = availMemMb
        override fun isFlashlightOn(): Boolean? = flashlight
        override fun wifiSignalLevel(): Int? = wifiLevel
        override fun connectedBluetoothDevices(): Set<String>? = btDevices
        override fun isRuleEnabled(ruleNameOrId: String): Boolean? = ruleStates[ruleNameOrId]
        override fun evaluateJsCondition(
            script: String,
            timeoutSeconds: Int,
            variables: Map<String, Any?>,
        ): ConditionEvaluation? = jsResult
        override fun incrementAndReadCounter(counterKey: String, periodKey: String): Long {
            val prev = counters[counterKey]
            val next = if (prev != null && prev.first == periodKey) prev.second + 1L else 1L
            counters[counterKey] = periodKey to next
            return next
        }
        override fun foregroundApp(layer: ExecutionLayer?): Pair<String, Int>? = foreground
        override fun currentActivity(layer: ExecutionLayer?): Pair<String, String>? = activity
        override fun activeNotifications(): List<ActiveNotificationInfo>? = notifications
        override fun focusedWindow(): Pair<String, String>? = focusedWin
        override fun audioFocusPackages(): Set<String>? = audioFocus
        override fun isImeVisible(layer: ExecutionLayer?): Boolean? = ime
        override fun isNotificationPanelExpanded(): Boolean? = shade
        override fun qsTileState(tileSpec: String): String? = tiles[tileSpec]
        override fun screenNodeExists(packageName: String, text: String, viewId: String, matchMode: String): Boolean? = nodeFound
        override fun screenNodeTexts(viewId: String): List<String>? = nodeTexts
        override fun screenOnDurationMinutesToday(atEpochMs: Long): Long? = screenOnMins
        override fun screenPixelsMatch(
            points: List<ColorPointSpec>,
            tolerance: Int,
            matchAll: Boolean,
            layer: ExecutionLayer?,
        ): Boolean? = colorMatched
    }

    private fun cond(
        type: String,
        vararg params: Pair<String, JsonElement>,
        invert: Boolean = false,
        enabled: Boolean = true,
        id: Long? = 1L,
    ) = RuleComponent(type = type, params = params.toMap(), id = id, invert = invert, enabled = enabled)

    // 2026-06-15 10:00 UTC+8 (Monday = ISO 1)
    private val mondayEpochMs = 1_781_488_800_000L

    @Test
    fun invertFlipsNormalResultsButFailsClosedWhenUnavailable() {
        val env = FakeEnv()
        env.keyguardLocked = false
        val locked = cond("condition.keyguard_locked", "state" to JsonPrimitive("locked"), invert = true)
        assertTrue(Conditions.evaluate(locked, emptyMap(), env, mondayEpochMs))

        env.keyguardLocked = true
        val failed = Conditions.evaluateDetailed(locked, emptyMap(), env, mondayEpochMs)
        assertFalse(failed.passed)
        assertTrue(failed.detail.contains("已取反"))

        // Missing host data must still fail closed even when inverted.
        env.keyguardLocked = null
        assertFalse(Conditions.evaluate(locked, emptyMap(), env, mondayEpochMs))
    }

    @Test
    fun disabledConditionsAreSkippedInTriggerAndBlockEvaluation() {
        val env = FakeEnv()
        env.charging = false
        val disabledFail = TriggerComponent(
            typeId = "condition.charging",
            name = "充电状态",
            params = mapOf("state" to JsonPrimitive("charging")),
            enabled = false,
        )
        val enabledPass = TriggerComponent(
            typeId = "condition.screen_state",
            name = "屏幕状态",
            params = mapOf("state" to JsonPrimitive("on")),
            enabled = true,
        )
        val outcome = TriggerConditions.evaluate(
            listOf(disabledFail, enabledPass),
            env,
            mondayEpochMs,
            480,
            match = MatchSpec(mode = MatchMode.ALL),
        )
        assertTrue(outcome.passed)
        assertEquals(1, outcome.evaluations.size)

        // Block IF skips disabled failing condition too.
        val registry = BuiltInComponents.registry()
        var ran = false
        val executor = RuleExecutor(
            registry = registry,
            actions = mapOf("action.toast" to Action { _, _ -> ran = true; ActionOutcome(StepStatus.SUCCESS, "ok") }),
            cancellationCheckpoint = CancellationCheckpoint { },
            environment = env,
        )
        val rule = Rule(
            id = "r1",
            name = "测试",
            type = RuleType.MANUAL,
            enabled = true,
            actions = listOf(
                RuleComponent(
                    type = "block.if",
                    conditions = listOf(
                        cond("condition.charging", "state" to JsonPrimitive("charging"), enabled = false),
                        cond("condition.screen_state", "state" to JsonPrimitive("on"), enabled = true),
                    ),
                    children = listOf(RuleComponent("action.toast", mapOf("text" to JsonPrimitive("hi")))),
                ),
            ),
        )
        runSuspend { executor.run(rule, "测试") }
        assertTrue(ran)
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(value: Result<T>) { result = value }
        })
        return checkNotNull(result) { "测试协程发生了非同步挂起" }.getOrThrow()
    }

    @Test
    fun systemActionWhitelistKeepsInvertedOrDisabledConditionsOnAppSide() {
        val base = SystemRuleEntry(
            id = "r1",
            cmdId = 1L,
            name = "音量键",
            enabled = true,
            triggers = listOf(SystemComponentEntry(TriggerTypes.KEY_EVENT, "按键", params = mapOf("keyCode" to "24"))),
            conditions = listOf(
                SystemComponentEntry("condition.screen_state", "屏幕", params = mapOf("state" to "\"on\"")),
            ),
            actions = listOf(SystemComponentEntry("action.vibrate", "振动")),
        )
        assertTrue(SystemActionWhitelist.canRunOnSystem(base))
        assertFalse(
            SystemActionWhitelist.canRunOnSystem(
                base.copy(conditions = listOf(base.conditions.single().copy(invert = true))),
            ),
        )
        assertFalse(
            SystemActionWhitelist.canRunOnSystem(
                base.copy(conditions = listOf(base.conditions.single().copy(enabled = false))),
            ),
        )
    }

    @Test
    fun weekdaySupportsCustomDaysAndLegacyTokens() {
        val env = FakeEnv()
        // mondayEpochMs is Monday (1).
        assertTrue(Conditions.evaluate(cond("condition.weekday", "days" to JsonPrimitive("workday")), emptyMap(), env, mondayEpochMs))
        assertFalse(Conditions.evaluate(cond("condition.weekday", "days" to JsonPrimitive("weekend")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.weekday", "days" to JsonPrimitive("1,3,5")), emptyMap(), env, mondayEpochMs))
        assertFalse(Conditions.evaluate(cond("condition.weekday", "days" to JsonPrimitive("2,4,6")), emptyMap(), env, mondayEpochMs))
    }

    @Test
    fun variableConditionSupportsDecimalsPrefixSuffixAndRegex() {
        val env = FakeEnv()
        val vars = mapOf("temp" to "36.8", "msg" to "验证码：482910 已发送")
        assertTrue(
            Conditions.evaluate(
                cond("condition.variable", "left" to JsonPrimitive("{temp}"), "op" to JsonPrimitive("gt"), "right" to JsonPrimitive("36.5")),
                vars, env, mondayEpochMs,
            ),
        )
        assertTrue(
            Conditions.evaluate(
                cond("condition.variable", "left" to JsonPrimitive("{msg}"), "op" to JsonPrimitive("starts_with"), "right" to JsonPrimitive("验证码")),
                vars, env, mondayEpochMs,
            ),
        )
        assertTrue(
            Conditions.evaluate(
                cond("condition.variable", "left" to JsonPrimitive("{msg}"), "op" to JsonPrimitive("ends_with"), "right" to JsonPrimitive("已发送")),
                vars, env, mondayEpochMs,
            ),
        )
        assertTrue(
            Conditions.evaluate(
                cond("condition.variable", "left" to JsonPrimitive("{msg}"), "op" to JsonPrimitive("regex"), "right" to JsonPrimitive("\\d{6}")),
                vars, env, mondayEpochMs,
            ),
        )
        assertFalse(
            Conditions.evaluate(
                cond("condition.variable", "left" to JsonPrimitive("{msg}"), "op" to JsonPrimitive("not_regex"), "right" to JsonPrimitive("\\d{6}")),
                vars, env, mondayEpochMs,
            ),
        )
        // Invalid regex fails closed even when inverted.
        assertFalse(
            Conditions.evaluate(
                cond("condition.variable", "left" to JsonPrimitive("{msg}"), "op" to JsonPrimitive("regex"), "right" to JsonPrimitive("[invalid"), invert = true),
                vars, env, mondayEpochMs,
            ),
        )
    }

    @Test
    fun phase1DeviceNetworkAndLogicConditionsEvaluateAccurately() {
        val env = FakeEnv()
        assertTrue(Conditions.evaluate(cond("condition.charge_type", "plug" to JsonPrimitive("ac")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.screen_orientation", "orientation" to JsonPrimitive("portrait")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.screen_orientation", "orientation" to JsonPrimitive("rot_zero")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.ringer_mode", "mode" to JsonPrimitive("normal")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.airplane_mode", "state" to JsonPrimitive("off")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.call_state", "state" to JsonPrimitive("idle")), emptyMap(), env, mondayEpochMs))
        env.headsetBt = true
        assertTrue(Conditions.evaluate(cond("condition.headset_connected", "kind" to JsonPrimitive("bluetooth"), "state" to JsonPrimitive("connected")), emptyMap(), env, mondayEpochMs))
        assertFalse(Conditions.evaluate(cond("condition.headset_connected", "kind" to JsonPrimitive("wired"), "state" to JsonPrimitive("connected")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.available_memory", "op" to JsonPrimitive("ge"), "thresholdMb" to JsonPrimitive(1024)), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.flashlight_state", "state" to JsonPrimitive("off")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.wifi_connected", "state" to JsonPrimitive("connected"), "ssid" to JsonPrimitive("Office"), "matchMode" to JsonPrimitive("contains")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.wifi_signal", "op" to JsonPrimitive("ge"), "level" to JsonPrimitive(3)), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.bluetooth_connected", "state" to JsonPrimitive("connected"), "device" to JsonPrimitive("Pixel Buds"), "matchMode" to JsonPrimitive("contains")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.mobile_data", "state" to JsonPrimitive("on")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.vpn_connected", "state" to JsonPrimitive("disconnected")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.rule_enabled", "rule" to JsonPrimitive("夜间模式"), "state" to JsonPrimitive("enabled")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.rule_enabled", "rule" to JsonPrimitive("休眠"), "state" to JsonPrimitive("disabled")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.js_expression", "script" to JsonPrimitive("1 + 1 === 2"), "timeout" to JsonPrimitive(3)), emptyMap(), env, mondayEpochMs))

        val counter = cond("condition.trigger_count", "period" to JsonPrimitive("day"), "op" to JsonPrimitive("le"), "count" to JsonPrimitive(2), id = 99L)
        assertTrue(Conditions.evaluate(counter, emptyMap(), env, mondayEpochMs, ruleId = "r1")) // 1 <= 2
        assertTrue(Conditions.evaluate(counter, emptyMap(), env, mondayEpochMs, ruleId = "r1")) // 2 <= 2
        assertFalse(Conditions.evaluate(counter, emptyMap(), env, mondayEpochMs, ruleId = "r1")) // 3 <= 2
    }

    @Test
    fun phase2And3AppSystemUiAndScreenConditionsEvaluateAccurately() {
        val env = FakeEnv()
        assertTrue(Conditions.evaluate(cond("condition.foreground_app", "package" to JsonPrimitive("com.example.app"), "state" to JsonPrimitive("in_foreground")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.current_activity", "package" to JsonPrimitive("com.example.app"), "activity" to JsonPrimitive("MainActivity"), "matchMode" to JsonPrimitive("contains")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.app_has_notification", "package" to JsonPrimitive("com.chat.app"), "text" to JsonPrimitive("\\d{6}"), "matchMode" to JsonPrimitive("regex")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.app_window_focus", "package" to JsonPrimitive("com.example.app"), "title" to JsonPrimitive("首页")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.app_audio_focus", "package" to JsonPrimitive("com.music.app"), "state" to JsonPrimitive("playing")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.ime_visible", "state" to JsonPrimitive("visible")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.notification_panel", "state" to JsonPrimitive("expanded")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.qs_tile_state", "tile" to JsonPrimitive("wifi"), "state" to JsonPrimitive("active")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.screen_node_exists", "text" to JsonPrimitive("确定"), "matchMode" to JsonPrimitive("contains")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.screen_node_text", "viewId" to JsonPrimitive("com.app:id/btn"), "op" to JsonPrimitive("contains"), "value" to JsonPrimitive("提交")), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.screen_on_duration", "op" to JsonPrimitive("ge"), "minutes" to JsonPrimitive(60)), emptyMap(), env, mondayEpochMs))
        assertTrue(Conditions.evaluate(cond("condition.screen_color_match", "points" to JsonPrimitive("100,200:#FF8800; 300,400:#00FF00"), "tolerance" to JsonPrimitive(16), "matchMode" to JsonPrimitive("all")), emptyMap(), env, mondayEpochMs))

        val parsed = ColorPointSpec.parseAll("10,20:#AABBCC; 30,40:112233")
        assertNotNull(parsed)
        assertEquals(2, parsed.size)
        assertEquals(0xAABBCC, parsed[0].rgb)
        assertTrue(ColorPointSpec.colorMatches(0xACBDCE, 0xAABBCC, 4))
        assertFalse(ColorPointSpec.colorMatches(0xFFFFFF, 0x000000, 16))
        assertNull(ColorPointSpec.parseAll("invalid"))
    }
}
