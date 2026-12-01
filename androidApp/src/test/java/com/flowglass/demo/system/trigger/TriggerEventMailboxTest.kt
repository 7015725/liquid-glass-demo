package com.flowglass.demo.system.trigger

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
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
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * FG-EV-02：普通事件必须先进入生产者入口的有界邮箱，而不是先 launch 到无界执行器任务队列。
 * 积压上限、淘汰计数和冷启动上限都必须能直接断言；规则变更等控制命令优先于普通事件。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TriggerEventMailboxTest {

    private fun rule(id: Long = 1L, title: String = "定时检查"): Cmd = Cmd(
        id = id, auto = true, ic = Ic.Timer, title = title, desc = "",
        triggers = listOf(CommandItem(id * 10, "定时", "08:00|1,2,3,4,5,6,7", Ic.Timer, "trigger.time")),
        actions = listOf(CommandItem(id * 10 + 1, "提示", "ok", Ic.Message, "action.toast")),
        enabled = true,
    )

    private fun host(
        onStatus: () -> Unit = {},
        state: AppState = AppState().apply { setEngineRunning(true); autoCmds.add(rule()) },
    ): TriggerHost = TriggerHost(
        context = RuntimeEnvironment.getApplication(),
        state = state,
        scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob()),
        onStatus = { _, _ -> onStatus() },
        onShouldStop = {},
    )

    private fun event(index: Int) = TriggerEvent(
        kind = TriggerKinds.SCREEN_ON,
        source = TriggerSource.SCREEN,
        atEpochMs = 1_000L + index,
        data = mapOf("index" to index.toString()),
    )

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(message, condition())
    }

    private fun awaitWorkerTurn() {
        val done = CountDownLatch(1)
        TriggerWorker.scope.launch { done.countDown() }
        assertTrue("串行 worker 未完成已排队的命令", done.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun aProducerBurstIsBoundedAtTheEntryWhileTheWorkerIsBusy() {
        TriggerStatus.reset()
        val statuses = AtomicInteger()
        val host = host(onStatus = { statuses.incrementAndGet() })
        try {
            host.start()
            await("规则快照应已同步") { statuses.get() > 0 }
            awaitWorkerTurn()
            val gate = CountDownLatch(1)
            val entered = CountDownLatch(1)
            TriggerWorker.scope.launch {
                entered.countDown()
                gate.await(10, TimeUnit.SECONDS)
            }
            assertTrue("worker 未先进入阻塞点", entered.await(5, TimeUnit.SECONDS))
            try {
                repeat(TriggerHost.MAX_QUEUED_EVENTS + 2) { host.emit(event(it)) }

                assertEquals(
                    "生产入口必须立即淘汰超额事件，而不是先排入无界执行器",
                    2,
                    TriggerStatus.droppedEvents,
                )
                assertEquals(TriggerHost.MAX_QUEUED_EVENTS, host.queuedEventCount())
                assertEquals(
                    mapOf(TriggerSource.SCREEN.name to 2),
                    TriggerStatus.droppedBySource,
                )
            } finally {
                gate.countDown()
            }
            await("worker 恢复后应排空邮箱") { host.queuedEventCount() == 0 }
        } finally {
            host.stop(cancelAlarms = true)
            awaitWorkerTurn()
        }
    }

    @Test
    fun theColdStartQueueIsBoundedAndCountsItsEvictions() {
        TriggerStatus.reset()
        val host = host()
        try {
            host.prime((0 until TriggerHost.MAX_COLD_EVENTS + 2).map { event(it) })

            assertEquals(
                "冷启动补投必须收敛到 ${TriggerHost.MAX_COLD_EVENTS} 条",
                TriggerHost.MAX_COLD_EVENTS,
                host.queuedEventCount(),
            )
            assertEquals("被挤掉的冷启动事件必须计入淘汰", 2, TriggerStatus.droppedEvents)
            assertEquals(
                mapOf(TriggerSource.SCREEN.name to 2),
                TriggerStatus.droppedBySource,
            )
        } finally {
            host.stop(cancelAlarms = false)
            awaitWorkerTurn()
        }
    }

    @Test
    fun eventsArrivingBeforeStartShareTheColdQueueLimit() {
        TriggerStatus.reset()
        val host = host()
        try {
            host.prime((0 until TriggerHost.MAX_COLD_EVENTS + 4).map { event(it) })
            host.emit(event(TriggerHost.MAX_COLD_EVENTS + 4))

            assertEquals(
                "启动前的补投与实时事件共用同一上限",
                TriggerHost.MAX_COLD_EVENTS,
                host.queuedEventCount(),
            )
            assertEquals(5, TriggerStatus.droppedEvents)
        } finally {
            host.stop(cancelAlarms = false)
            awaitWorkerTurn()
        }
    }

    @Test
    fun aRuleChangeRunsBeforeABacklogIsDrained() {
        TriggerStatus.reset()
        val armed = java.util.concurrent.atomic.AtomicBoolean(false)
        val controlsAfterArm = AtomicInteger()
        val remainingAtControl = AtomicInteger(-1)
        lateinit var host: TriggerHost
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.add(rule())
        }
        host = TriggerHost(
            context = RuntimeEnvironment.getApplication(),
            state = state,
            scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob()),
            onStatus = { _, _ ->
                if (armed.get() && controlsAfterArm.incrementAndGet() == 1) {
                    remainingAtControl.set(host.queuedEventCount())
                }
            },
            onShouldStop = {},
        )
        try {
            host.start()
            await("初始规则快照应已同步") { host.isRunning && TriggerStatus.listeningRules > 0 }
            awaitWorkerTurn()
            val gate = CountDownLatch(1)
            TriggerWorker.scope.launch { gate.await(10, TimeUnit.SECONDS) }
            try {
                repeat(TriggerHost.MAX_QUEUED_EVENTS) { host.emit(event(it)) }
                assertEquals(TriggerHost.MAX_QUEUED_EVENTS, host.queuedEventCount())
                armed.set(true)
                state.autoCmds.add(rule(2L, "第二条"))
                Snapshot.sendApplyNotifications()
            } finally {
                gate.countDown()
            }
            await("规则变更控制命令应已执行") { controlsAfterArm.get() >= 1 }
            assertTrue(
                "控制命令必须在普通事件排空前执行，实际剩余=${remainingAtControl.get()}",
                remainingAtControl.get() > 0,
            )
            await("控制命令之后仍应继续派发已接收事件") { host.queuedEventCount() == 0 }
        } finally {
            host.stop(cancelAlarms = true)
            awaitWorkerTurn()
        }
    }

    @Test
    fun aRestartKeepsOnlyTheNewSessionsPendingEvents() {
        TriggerStatus.reset()
        val host = host()
        val gate = CountDownLatch(1)
        TriggerWorker.scope.launch { gate.await(10, TimeUnit.SECONDS) }
        try {
            host.prime(listOf(event(0), event(1), event(2)))
            host.start()
            assertEquals("启动前补投的事件应保留给新会话", 3, host.queuedEventCount())

            host.stop(cancelAlarms = false)
            assertEquals("停止时必须立即丢弃旧会话的积压", 0, host.queuedEventCount())

            host.prime(listOf(event(3)))
            assertEquals("重启只应保留新会话的 pending", 1, host.queuedEventCount())
            host.start()
            assertEquals(1, host.queuedEventCount())
        } finally {
            gate.countDown()
            await("会话应排空") { host.queuedEventCount() == 0 }
            host.stop(cancelAlarms = true)
            awaitWorkerTurn()
        }
    }
}
