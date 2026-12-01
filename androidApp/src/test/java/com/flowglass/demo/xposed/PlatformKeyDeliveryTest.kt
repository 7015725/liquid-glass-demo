package com.flowglass.demo.xposed

import android.app.Application
import android.view.KeyEvent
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class PlatformKeyDeliveryTest {
    private class Fixture {
        private val code = KeyEvent.KEYCODE_VOLUME_UP
        private var time = 0L
        val gestures = mutableListOf<KeyGestureTracker.Kind>()
        val actions = mutableListOf<String>()
        private val store = RuleSnapshotStore().also { store ->
            val rule = SystemRuleEntry(
                id = "rule", cmdId = 1, name = "fixture", enabled = true,
                triggers = listOf(SystemComponentEntry(TriggerTypes.KEY_EVENT, "按键", params = mapOf("keyCode" to "$code"))),
                actions = listOf(SystemComponentEntry("action.vibrate", "fixture")),
                executionSide = SystemActionWhitelist.EXECUTION_SYSTEM,
            )
            val raw = SystemRuleSnapshotCodec.encode(SystemRuleSnapshot(1, 100, listOf(rule)))
            assertTrue(store.refresh(mapOf(SystemRuleSnapshotCodec.KEY_JSON to raw)) {})
        }
        private val runtime = SystemTriggerRuntime(
            log = {}, store = store, clock = Clock { time }, worker = Executor { it.run() },
            environment = object : TriggerEnvironment {
                override fun zoneOffsetMinutes(atEpochMs: Long) = 0
                override fun batteryPercent(): Int? = null
                override fun isCharging() = false
                override fun isScreenOn() = true
            },
            actions = object : SystemActionRunner {
                override fun supports(typeId: String) = SystemActionCatalog.supports(typeId)
                override fun run(entry: SystemComponentEntry, variables: MutableMap<String, Any?>): SystemStepOutcome {
                    actions += entry.typeId
                    return SystemStepOutcome(true)
                }
            },
        )
        private val tracker = KeyGestureTracker(
            uptime = { time }, wallClock = { time },
            subscriptions = { mapOf(code to KeySubscriptionSpec.PLAIN) },
            emit = { gestures += it.kind; runtime.onKey(it) },
        )
        private val access = KeyEventAccess { event, getter -> KeyEvent::class.java.getMethod(getter).invoke(event) }

        private fun deliver(action: Int, down: Long, at: Long, arrival: Long, device: Int) {
            time = arrival
            val event = KeyEvent(down, at, action, code, 0, 0, device, 0)
            tracker.onDelivery(checkNotNull(KeyEventExtractor.observation(event, access) { it == code }))
        }

        fun cycle(down: Long, deliveryAt: Long = down, device: Int = 1) {
            deliver(KeyEvent.ACTION_DOWN, down, down, deliveryAt, device)
            deliver(KeyEvent.ACTION_UP, down, down + 30, deliveryAt + 30, device)
        }
    }

    @Test
    fun twoCompleteDownUpCyclesWithinOneSecondBothRun() {
        val fixture = Fixture()
        fixture.cycle(1_000)
        fixture.cycle(1_400)
        assertEquals(listOf(KeyGestureTracker.Kind.PLAIN, KeyGestureTracker.Kind.PLAIN), fixture.gestures)
        assertEquals("两个独立 DOWN/UP 周期都须进入调度", listOf("action.vibrate", "action.vibrate"), fixture.actions)
    }

    @Test
    fun delayedDuplicateDownAndUpWithSameIdentityRunOnlyOnce() {
        val fixture = Fixture()
        fixture.cycle(1_000)
        fixture.cycle(1_000, deliveryAt = 1_500)
        assertEquals("完整周期的重复投递不应再次产生手势", listOf(KeyGestureTracker.Kind.PLAIN), fixture.gestures)
        assertEquals(listOf("action.vibrate"), fixture.actions)
    }

    @Test
    fun differentDeviceWithSameEventTimesIsNotTheSameDelivery() {
        val fixture = Fixture()
        fixture.cycle(1_000)
        fixture.cycle(1_000, deliveryAt = 1_100, device = 2)
        assertEquals(listOf(KeyGestureTracker.Kind.PLAIN, KeyGestureTracker.Kind.PLAIN), fixture.gestures)
        assertEquals("设备 ID 不同的独立周期不能合并", listOf("action.vibrate", "action.vibrate"), fixture.actions)
    }
}
