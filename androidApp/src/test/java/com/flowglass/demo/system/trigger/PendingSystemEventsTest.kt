package com.flowglass.demo.system.trigger

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch

/** TRG-003 / FG-EV-04：后台 FGS 启动被拒时事件必须落盘，并按发生时刻补投。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PendingSystemEventsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearQueue() {
        PendingSystemEvents.clear(context)
    }

    @Test
    fun aPersistedNegativeGenerationIsTreatedAsLegacy() {
        val at = System.currentTimeMillis() - 1_000
        PendingSystemEvents.enqueue(
            context,
            Intent().setAction("ev").putExtra("time", at),
            occurredAtEpochMs = at,
            enqueuedAtEpochMs = at,
            clockEpoch = -1L,
        )
        assertEquals(-2L, PendingSystemEvents.drainEvents(context).events.single().clockEpoch)
    }

    @Test
    fun theQueuePreservesTheClockGeneration() {
        val at = System.currentTimeMillis() - 1_000
        val intent = Intent().setAction("ev").putExtra("time", at)
        PendingSystemEvents.enqueue(
            context,
            intent,
            occurredAtEpochMs = at,
            enqueuedAtEpochMs = at,
            clockEpoch = 7L,
        )
        val queued = PendingSystemEvents.drainEvents(context).events.single()
        assertEquals(7L, queued.clockEpoch)
    }

    @Test
    fun aRejectedEventSurvivesUntilTheServiceCanReplayIt() {
        val at = System.currentTimeMillis() - 1_000
        val intent = Intent().setAction("ev").putExtra("event", "app_started")
            .putExtra("package", "com.example").putExtra("user", 10).putExtra("time", at)

        PendingSystemEvents.enqueue(context, intent)
        assertTrue(PendingSystemEvents.isNotEmpty(context))

        val drained = PendingSystemEvents.drain(context)
        assertEquals(1, drained.size)
        assertEquals("ev", drained.single().action)
        assertEquals("app_started", drained.single().getStringExtra("event"))
        assertEquals(10, drained.single().getIntExtra("user", -1))
        assertEquals(at, drained.single().getLongExtra("time", 0L))
        assertFalse(PendingSystemEvents.isNotEmpty(context))
    }

    @Test
    fun aRejectedServiceStartQueuesTheEvent() {
        val at = System.currentTimeMillis() - 1_000
        SystemHookReceiver().startOrQueue(
            context,
            TriggerService.ACTION_SYSTEM_EVENT,
            start = { false },
        ) {
            putExtra("event", "app_started")
            putExtra("package", "com.example")
            putExtra("user", 3)
            putExtra("time", at)
        }
        val drained = PendingSystemEvents.drain(context)
        assertEquals(1, drained.size)
        assertEquals("app_started", drained.single().getStringExtra("event"))
        assertEquals(3, drained.single().getIntExtra("user", -1))
    }

    @Test
    fun theQueueKeepsOnlyTheNewestEvents() {
        repeat(PendingSystemEvents.MAX + 8) { index ->
            PendingSystemEvents.enqueue(context, Intent().putExtra("index", index))
        }
        val drained = PendingSystemEvents.drain(context)
        assertEquals(PendingSystemEvents.MAX, drained.size)
        assertEquals(8, drained.first().getIntExtra("index", -1))
        assertEquals(PendingSystemEvents.MAX + 7, drained.last().getIntExtra("index", -1))
    }

    @Test
    fun replayIsOrderedByOccurrenceTimeNotByArrivalOrder() {
        // 后台拒绝启动后，三条事件可能因为线程/进程调度而乱序落盘。
        val base = System.currentTimeMillis() - 10_000
        listOf(base + 3_000, base + 1_000, base + 2_000).forEach { at ->
            PendingSystemEvents.enqueue(
                context,
                Intent().setAction("ev").putExtra("event", "key").putExtra("time", at),
            )
        }

        val drained = PendingSystemEvents.drain(context)

        assertEquals(
            "补投必须按事件发生时刻升序，而不是落盘/入队顺序",
            listOf(base + 1_000, base + 2_000, base + 3_000),
            drained.map { it.getLongExtra("time", 0L) },
        )
    }

    @Test
    fun occurrenceAndEnqueueTimesAreKeptSeparately() {
        val occurredAt = System.currentTimeMillis() - 3_000
        val beforeEnqueue = System.currentTimeMillis()
        PendingSystemEvents.enqueue(
            context,
            Intent().setAction("ev").putExtra("time", occurredAt),
        )

        val queued = PendingSystemEvents.drainEvents(context).events.single()

        assertEquals(occurredAt, queued.occurredAtEpochMs)
        assertTrue("入队时刻必须独立保留", queued.enqueuedAtEpochMs >= beforeEnqueue)
    }

    @Test
    fun replayExpiresOldOccurrencesAndReportsTheDrop() {
        val now = System.currentTimeMillis()
        val old = now - PendingSystemEvents.MAX_REPLAY_AGE_MS - 1
        val fresh = now - 1_000
        PendingSystemEvents.enqueue(context, Intent().setAction("old").putExtra("time", old))
        PendingSystemEvents.enqueue(context, Intent().setAction("fresh").putExtra("time", fresh))

        val result = PendingSystemEvents.drainEvents(context, nowEpochMs = now)

        assertEquals(listOf("fresh"), result.events.map { it.intent.action })
        assertEquals("过期必须显式计数，不能静默消失", 1, result.expired)
        assertEquals(0, result.invalid)
    }

    @Test
    fun aRecordWithoutAnOccurrenceTimeFallsBackToTheEnqueueTime() {
        val now = System.currentTimeMillis()
        PendingSystemEvents.enqueue(context, Intent().setAction("no-time"))

        val result = PendingSystemEvents.drainEvents(context, nowEpochMs = now)

        assertEquals(listOf("no-time"), result.events.map { it.intent.action })
        assertEquals(0, result.expired)
        assertTrue("缺失发生时刻时必须有一个可用回退值", result.events.single().occurredAtEpochMs > 0L)
    }

    @Test
    fun concurrentWritersDoNotLoseEachOthersEvents() {
        val base = System.currentTimeMillis() - 5_000
        val start = CountDownLatch(1)
        val threads = (0 until 24).map { index ->
            Thread {
                start.await()
                PendingSystemEvents.enqueue(
                    context,
                    Intent().setAction("ev")
                        .putExtra("index", index)
                        .putExtra("time", base + index),
                )
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join() }

        val result = PendingSystemEvents.drainEvents(context)

        assertEquals("并发写入不能互相覆盖", 24, result.events.size)
        assertEquals(
            (0 until 24).toList(),
            result.events.map { it.intent.getIntExtra("index", -1) },
        )
    }

    @Test
    fun theLegacyPreferenceArrayIsMigratedWithoutLosingTheTimeExtra() {
        val at = System.currentTimeMillis() - 2_000
        val extras = JSONObject()
            .put("time", JSONObject().put("t", "l").put("v", at))
            .put("event", JSONObject().put("t", "s").put("v", "legacy"))
        val legacy = JSONArray().put(
            JSONObject().put("action", "ev").put("extras", extras),
        )
        context.getSharedPreferences("pending_system_events", Context.MODE_PRIVATE)
            .edit().putString("queue", legacy.toString()).commit()

        val queued = PendingSystemEvents.drainEvents(context).events.single()

        assertEquals("ev", queued.intent.action)
        assertEquals("legacy", queued.intent.getStringExtra("event"))
        assertEquals(at, queued.occurredAtEpochMs)
    }
}
