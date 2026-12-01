package com.flowglass.engine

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
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * FG-EV-05：只授予近似定位时 SSID 读不到。事件里缺少名称不等于“名称为空字符串”，
 * 任意 Wi-Fi 规则必须仍能按连接态触发；按名称过滤的规则才需要名称可读。
 */
class WifiUnknownNetworkTest {
    private class FakeClock(var now: Long = 0) : Clock {
        override fun nowEpochMs(): Long = now
    }

    private class FakeEnvironment : TriggerEnvironment {
        override fun zoneOffsetMinutes(atEpochMs: Long): Int = 0
        override fun batteryPercent(): Int? = null
        override fun isCharging(): Boolean = false
        override fun isScreenOn(): Boolean = true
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

    private val clock = FakeClock(0)
    private val executor = RecordingExecutor()
    private val dispatcher = TriggerDispatcher(
        clock,
        FakeEnvironment(),
        executor,
        TriggerSkipRecorder { _, _, _, _ -> },
    )

    private fun wifiRule(id: String, state: String, ssid: String) = TriggerRule(
        id = id,
        cmdId = id.hashCode().toLong(),
        name = id,
        enabled = true,
        triggers = listOf(
            TriggerComponent(
                typeId = "trigger.wifi",
                name = "wifi",
                params = mapOf(
                    "state" to JsonPrimitive(state),
                    "ssid" to JsonPrimitive(ssid),
                ),
            ),
        ),
    )

    /** [ssid] = null models a connected network whose name cannot be read (coarse location only). */
    private fun wifiEvent(state: String, ssid: String?): TriggerEvent {
        val data = linkedMapOf("state" to state)
        if (ssid != null) data["ssid"] = ssid
        return TriggerEvent(TriggerKinds.WIFI, TriggerSource.WIFI, clock.now, data)
    }

    private fun dispatch(rule: TriggerRule, state: String, ssid: String?): Int =
        dispatcher.dispatch(wifiEvent(state, ssid), listOf(rule)).executions.size

    @Test
    fun anAnyNetworkRuleFiresOnConnectEvenWhenTheNameIsUnknown() {
        val rule = wifiRule("any-wifi", state = "connected", ssid = "")
        assertEquals(0, dispatch(rule, "disconnected", null))

        clock.now = 3_000
        assertEquals(
            1,
            dispatch(rule, "connected", null),
            "名称为未知时，“任意 Wi-Fi / 已连接”仍必须按连接边沿触发",
        )
    }

    @Test
    fun anAnyNetworkRuleFiresOnDisconnectAfterAnUnknownConnection() {
        val rule = wifiRule("left-any", state = "disconnected", ssid = "")
        assertEquals(0, dispatch(rule, "connected", null))

        clock.now = 3_000
        assertEquals(
            1,
            dispatch(rule, "disconnected", null),
            "名称为未知时，从已连接变为断开也必须触发“任意 Wi-Fi / 已断开”",
        )
    }

    @Test
    fun anAnyNetworkRuleDoesNotRefireWhenOnlyTheNameChanges() {
        val rule = wifiRule("any-roam", state = "connected", ssid = "")
        assertEquals(0, dispatch(rule, "connected", "Home"))

        clock.now = 3_000
        assertEquals(
            0,
            dispatch(rule, "connected", "Cafe"),
            "连接态没有变化时，“任意 Wi-Fi”不应把 A→B 漫游多报成一次新的连接",
        )
    }

    @Test
    fun aNamedRuleStillIgnoresAnUnknownName() {
        val rule = wifiRule("home", state = "connected", ssid = "Home")
        assertEquals(
            0,
            dispatch(rule, "connected", null),
            "读不到名称时不能假称匹配指定网络",
        )

        clock.now = 3_000
        assertEquals(1, dispatch(rule, "connected", "Home"))
    }

    @Test
    fun roamingOntoTheNamedNetworkStillFires() {
        val rule = wifiRule("cafe", state = "connected", ssid = "Cafe")
        assertEquals(0, dispatch(rule, "connected", "Home"))

        clock.now = 3_000
        assertEquals(
            1,
            dispatch(rule, "connected", "Cafe"),
            "已连接 A 直接漫游到 B 时，指定 B 的规则必须收到新边沿",
        )
    }
}
