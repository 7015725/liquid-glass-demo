package com.flowglass.demo.xposed

import com.flowglass.engine.Clock
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.SystemComponentEntry
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.SystemRuleSnapshot
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerTypes
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformQueuedSnapshotTest {
    @Test
    fun queuedKeysMatchAndExecuteAgainstTheirOwnPublication() {
        val store = RuleSnapshotStore()
        val pending = ArrayDeque<Runnable>()
        val ran = mutableListOf<String>()
        val runtime = SystemTriggerRuntime(
            log = {}, store = store,
            actions = object : SystemActionRunner {
                override fun supports(typeId: String) = SystemActionCatalog.supports(typeId)
                override fun run(entry: SystemComponentEntry, variables: MutableMap<String, Any?>): SystemStepOutcome {
                    ran += entry.typeId
                    return SystemStepOutcome(true)
                }
            },
            environment = object : TriggerEnvironment {
                override fun zoneOffsetMinutes(atEpochMs: Long) = 0
                override fun batteryPercent(): Int? = null
                override fun isCharging() = false
                override fun isScreenOn() = true
            },
            clock = Clock { 1_500L },
            worker = Executor { pending.addLast(it) },
        )
        fun publish(version: Long, keyCode: Int, action: String) {
            val rule = SystemRuleEntry(
                id = "same-rule", cmdId = 1, name = "fixture", enabled = true,
                triggers = listOf(SystemComponentEntry(TriggerTypes.KEY_EVENT, "按键", params = mapOf("keyCode" to "$keyCode"))),
                actions = listOf(SystemComponentEntry(action, "fixture")),
                executionSide = SystemActionWhitelist.EXECUTION_SYSTEM,
            )
            val raw = SystemRuleSnapshotCodec.encode(SystemRuleSnapshot(version, 1_000L + version, listOf(rule)))
            assertTrue(store.refresh(mapOf(SystemRuleSnapshotCodec.KEY_JSON to raw)) {})
            assertEquals(version, store.version)
        }
        fun key(code: Int) = KeyGestureTracker.KeyGesture(code, KeyGestureTracker.Kind.PLAIN, atEpochMs = 1_500L)

        publish(1L, 24, "action.vibrate")
        runtime.onKey(key(24))
        publish(2L, 25, "action.set_volume")
        runtime.onKey(key(25))
        assertEquals(2, pending.size)
        assertEquals(emptyList<String>(), ran)
        pending.removeFirst().run()
        assertEquals("旧键匹配同一条规则的旧版动作", listOf("action.vibrate"), ran)
        pending.removeFirst().run()
        assertEquals("新键使用新版动作，不泄漏前一任务的快照", listOf("action.vibrate", "action.set_volume"), ran)
    }
}
