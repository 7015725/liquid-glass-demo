package com.flowglass.demo.system.trigger

import android.app.AlarmManager
import android.content.Context
import android.os.Looper
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * FG-EV-02：有界邮箱淘汰 TIME 事件时，只是丢弃旧载荷，不能丢掉一次性闹钟的下一次补挂义务。
 * 补挂必须按绑定精确进行，且不能替换同分钟尚未投递的兄弟闹钟；快速停/启也不能丢义务。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TriggerMailboxIsolationTest {

    private fun rule(id: Long, title: String): Cmd = Cmd(
        id = id, auto = true, ic = Ic.Timer, title = title, desc = "", enabled = true,
        triggers = listOf(CommandItem(id * 10, "定时", "08:00|1,2,3,4,5,6,7", Ic.Timer, "trigger.time")),
        actions = listOf(CommandItem(id * 10 + 1, "提示", "ok", Ic.Message, "action.toast")),
    )

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(message, condition())
    }

    private fun workerTurn() {
        val done = CountDownLatch(1)
        TriggerWorker.scope.launch { done.countDown() }
        assertTrue("worker 未到达预期边界", done.await(5, TimeUnit.SECONDS))
    }

    private fun reset(context: Context) {
        context.getSharedPreferences("trigger_evicted_alarms", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("trigger_alarms", Context.MODE_PRIVATE)
            .edit().clear().commit()
        val manager = context.getSystemService(AlarmManager::class.java)
        val shadow = shadowOf(manager)
        shadow.scheduledAlarms.mapNotNull { it.operation }.forEach { manager.cancel(it) }
    }

    private fun timeEvent(ruleId: String, atEpochMs: Long) = TriggerEvent(
        kind = TriggerKinds.TIME,
        source = TriggerSource.TIME,
        atEpochMs = atEpochMs,
        data = mapOf("time" to "08:00"),
        targetRuleId = ruleId,
        targetTriggerIndex = 0,
    )

    private fun screenEvent(atEpochMs: Long) =
        TriggerEvent(TriggerKinds.SCREEN_ON, TriggerSource.SCREEN, atEpochMs)

    @Test
    fun anEvictedAlarmIsRearmedWithoutReplacingAnUndeliveredSibling() {
        val context = RuntimeEnvironment.getApplication()
        reset(context)
        TriggerStatus.reset()
        val due = Instant.parse("2026-11-30T08:00:00Z")
        val now = AtomicLong(due.minusSeconds(60).toEpochMilli())
        val originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val first = rule(41, "first alarm")
        val sibling = rule(42, "sibling alarm")
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.addAll(listOf(first, sibling))
        }
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val host = TriggerHost(context, state, scope, { _, _ -> }, {}, now::get)
        val manager = context.getSystemService(AlarmManager::class.java)!!
        val alarms = shadowOf(manager)
        fun alarm(id: Long) = alarms.scheduledAlarms.single {
            shadowOf(it.operation).savedIntent.getLongExtra(TriggerAlarmReceiver.EXTRA_CMD_ID, -1) == id
        }
        val gate = CountDownLatch(1)
        try {
            host.start()
            await("两条时间规则应已排程") { alarms.scheduledAlarms.size == 2 }
            workerTurn()
            val fired = alarm(first.id)
            val untouched = alarm(sibling.id)
            assertEquals(due.toEpochMilli(), fired.triggerAtTime)

            // 平台消耗掉 A 的一次性闹钟，随后 A 的 TIME 事件被有界邮箱淘汰。
            now.set(due.plusSeconds(1).toEpochMilli())
            manager.cancel(requireNotNull(fired.operation))
            assertSame(untouched, alarm(sibling.id))
            TriggerWorker.scope.launch { gate.await(10, TimeUnit.SECONDS) }
            host.emit(timeEvent(first.toTriggerRule().id, now.get()))
            repeat(TriggerHost.MAX_QUEUED_EVENTS) { host.emit(screenEvent(now.get())) }
            // Drop accounting is published by the worker; wait for it before asserting so a loaded
            // suite does not observe the mailbox mid-transition.
            await("丢弃计数应已落账") {
                TriggerStatus.droppedBySource == mapOf(TriggerSource.TIME.name to 1)
            }
            assertEquals(mapOf(TriggerSource.TIME.name to 1), TriggerStatus.droppedBySource)
            gate.countDown()

            await("被淘汰的定时绑定必须恢复下一次闹钟") { alarms.scheduledAlarms.size == 2 }
            assertEquals(
                "A 必须从当前时刻重新排到下一次，而不是重放旧事件",
                due.plus(1, ChronoUnit.DAYS).toEpochMilli(),
                alarm(first.id).triggerAtTime,
            )
            assertSame("不得取消并另约未淘汰、尚未投递的同分钟闹钟", untouched, alarm(sibling.id))
        } finally {
            host.stop(cancelAlarms = true)
            gate.countDown()
            workerTurn()
            scope.cancel()
            TimeZone.setDefault(originalZone)
        }
    }

    @Test
    fun aRestartBeforeRecoveryKeepsTheEvictedAlarmObligation() {
        val context = RuntimeEnvironment.getApplication()
        reset(context)
        TriggerStatus.reset()
        val due = Instant.parse("2026-11-30T08:00:00Z")
        val now = AtomicLong(due.minusSeconds(60).toEpochMilli())
        val originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val first = rule(51, "first alarm")
        val sibling = rule(52, "sibling alarm")
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.addAll(listOf(first, sibling))
        }
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val host = TriggerHost(context, state, scope, { _, _ -> }, {}, now::get)
        val manager = context.getSystemService(AlarmManager::class.java)!!
        val alarms = shadowOf(manager)
        fun alarm(id: Long) = alarms.scheduledAlarms.single {
            shadowOf(it.operation).savedIntent.getLongExtra(TriggerAlarmReceiver.EXTRA_CMD_ID, -1) == id
        }
        val gate = CountDownLatch(1)
        try {
            host.start()
            await("两条时间规则应已排程") { alarms.scheduledAlarms.size == 2 }
            workerTurn()
            val fired = alarm(first.id)
            val untouched = alarm(sibling.id)
            now.set(due.plusSeconds(1).toEpochMilli())
            manager.cancel(requireNotNull(fired.operation))
            TriggerWorker.scope.launch { gate.await(10, TimeUnit.SECONDS) }
            host.emit(timeEvent(first.toTriggerRule().id, now.get()))
            repeat(TriggerHost.MAX_QUEUED_EVENTS) { host.emit(screenEvent(now.get())) }
            // Drop accounting is published by the worker; wait for it before asserting so a loaded
            // suite does not observe the mailbox mid-transition.
            await("丢弃计数应已落账") {
                TriggerStatus.droppedBySource == mapOf(TriggerSource.TIME.name to 1)
            }
            assertEquals(mapOf(TriggerSource.TIME.name to 1), TriggerStatus.droppedBySource)

            // 补挂尚未执行时抢先停/启；旧事件载荷应丢弃，但补挂义务必须保留。
            host.stop(cancelAlarms = false)
            host.start()
            gate.countDown()

            await("重启后的会话仍应补挂被淘汰的闹钟") { alarms.scheduledAlarms.size == 2 }
            assertEquals(
                due.plus(1, ChronoUnit.DAYS).toEpochMilli(),
                alarm(first.id).triggerAtTime,
            )
            assertSame("同计划重启不得全量重约未投递的兄弟闹钟", untouched, alarm(sibling.id))
        } finally {
            host.stop(cancelAlarms = true)
            gate.countDown()
            workerTurn()
            scope.cancel()
            TimeZone.setDefault(originalZone)
        }
    }

    @Test
    fun aCancellingStopBeforeRecoveryStillRearmsTheEvictedAlarm() {
        val context = RuntimeEnvironment.getApplication()
        reset(context)
        TriggerStatus.reset()
        val due = Instant.parse("2026-11-30T08:00:00Z")
        val now = AtomicLong(due.minusSeconds(60).toEpochMilli())
        val originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val first = rule(61, "cancelled restart alarm")
        val sibling = rule(62, "cancelled restart sibling")
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.addAll(listOf(first, sibling))
        }
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val host = TriggerHost(context, state, scope, { _, _ -> }, {}, now::get)
        val manager = context.getSystemService(AlarmManager::class.java)!!
        val alarms = shadowOf(manager)
        fun alarm(id: Long) = alarms.scheduledAlarms.single {
            shadowOf(it.operation).savedIntent.getLongExtra(TriggerAlarmReceiver.EXTRA_CMD_ID, -1) == id
        }
        val gate = CountDownLatch(1)
        try {
            host.start()
            await("两条时间规则应已排程") { alarms.scheduledAlarms.size == 2 }
            workerTurn()
            val fired = alarm(first.id)
            now.set(due.plusSeconds(1).toEpochMilli())
            manager.cancel(requireNotNull(fired.operation))
            TriggerWorker.scope.launch { gate.await(10, TimeUnit.SECONDS) }
            host.emit(timeEvent(first.toTriggerRule().id, now.get()))
            repeat(TriggerHost.MAX_QUEUED_EVENTS) { host.emit(screenEvent(now.get())) }
            // Drop accounting is published by the worker; wait for it before asserting so a loaded
            // suite does not observe the mailbox mid-transition.
            await("丢弃计数应已落账") {
                TriggerStatus.droppedBySource == mapOf(TriggerSource.TIME.name to 1)
            }
            assertEquals(mapOf(TriggerSource.TIME.name to 1), TriggerStatus.droppedBySource)

            // stop(true) cancels every alarm; a start can overtake its teardown. The evicted
            // one-shot obligation must survive so the restarted session schedules it again.
            host.stop(cancelAlarms = true)
            host.start()
            gate.countDown()

            await("取消型停启后仍应补挂被淘汰的闹钟") { alarms.scheduledAlarms.size == 2 }
            assertEquals(
                due.plus(1, ChronoUnit.DAYS).toEpochMilli(),
                alarm(first.id).triggerAtTime,
            )
        } finally {
            host.stop(cancelAlarms = true)
            gate.countDown()
            workerTurn()
            scope.cancel()
            TimeZone.setDefault(originalZone)
        }
    }
}
