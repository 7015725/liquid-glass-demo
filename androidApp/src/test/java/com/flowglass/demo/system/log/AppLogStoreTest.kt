package com.flowglass.demo.system.log

import android.app.Application
import android.content.Context
import org.robolectric.RuntimeEnvironment
import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class AppLogStoreTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun recordsQueriesAndClearsTraceEvents() = runBlocking {
        val settings = LogSettings(context).apply {
            enabled = true
            level = TraceLevel.TRACE
        }
        val store = AppLogStore(context, settings)
        store.clear()
        val event = TraceEvent(
            traceId = "trace-test",
            atEpochMs = System.currentTimeMillis(),
            kind = TraceKind.ACTION,
            status = TraceStatus.SUCCESS,
            level = TraceLevel.INFO,
            message = "测试动作",
            ruleId = "rule-1",
        )

        store.record(event)
        val found = withTimeoutOrNull(2_000) {
            while (true) {
                val rows = store.query(LogFilter(limit = 10))
                if (rows.isNotEmpty()) return@withTimeoutOrNull rows
                delay(20)
            }
            @Suppress("UNREACHABLE_CODE")
            emptyList<TraceEvent>()
        }

        assertEquals(1, found?.size ?: 0)
        assertEquals("测试动作", found?.firstOrNull()?.message)
        store.clear()
        assertEquals(0, store.query(LogFilter(limit = 10)).size)
        store.close()
    }

    @Test
    fun searchesPaginatesAndFiltersByTraceId() = runBlocking {
        val settings = LogSettings(context).apply {
            enabled = true
            level = TraceLevel.TRACE
        }
        val store = AppLogStore(context, settings)
        store.clear()
        val now = System.currentTimeMillis()
        store.record(
            TraceEvent(
                traceId = "trace-a", atEpochMs = now - 2_000, kind = TraceKind.ACTION,
                status = TraceStatus.SUCCESS, level = TraceLevel.INFO,
                message = "alpha 50% done", ruleId = "rule-a",
            ),
        )
        store.record(
            TraceEvent(
                traceId = "trace-b", atEpochMs = now - 1_000, kind = TraceKind.ACTION,
                status = TraceStatus.SUCCESS, level = TraceLevel.INFO,
                message = "beta event", ruleId = "rule-b",
            ),
        )
        store.record(
            TraceEvent(
                traceId = "trace-c", atEpochMs = now, kind = TraceKind.SYSTEM,
                status = TraceStatus.INFO, level = TraceLevel.INFO,
                message = "gamma system", source = "TRIGGER_SERVICE",
            ),
        )
        waitForRows(store, LogFilter(limit = 10), 3)

        val firstPage = store.query(LogFilter(limit = 1))
        val secondPage = store.query(LogFilter(limit = 1, offset = 1))
        assertEquals(3, store.count(LogFilter(limit = 1)))
        assertEquals("gamma system", firstPage.single().message)
        assertEquals("beta event", secondPage.single().message)
        assertEquals(1, store.query(LogFilter(search = "beta", limit = 10)).size)
        assertEquals(1, store.query(LogFilter(search = "50%", limit = 10)).size)
        assertEquals(1, store.query(LogFilter(traceId = "trace-a", limit = 10)).size)
        store.clear()
        store.close()
    }

    @Test
    fun periodicCleanupRemovesRowsOlderThanRetention() = runBlocking {
        val settings = LogSettings(context).apply {
            enabled = true
            level = TraceLevel.TRACE
            retentionDays = 7
        }
        val store = AppLogStore(context, settings, cleanupIntervalMs = 100)
        store.clear()
        store.record(
            TraceEvent(
                traceId = "trace-old",
                atEpochMs = System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000,
                kind = TraceKind.ACTION,
                status = TraceStatus.SUCCESS,
                level = TraceLevel.INFO,
                message = "expired",
            ),
        )
        waitForRows(store, LogFilter(limit = 10), 1)
        val removed = withTimeoutOrNull(3_000) {
            while (true) {
                if (store.count(LogFilter(limit = 10)) == 0) return@withTimeoutOrNull true
                delay(50)
            }
            @Suppress("UNREACHABLE_CODE")
            false
        }
        assertEquals(true, removed)
        store.close()
    }

    @Test
    fun clearingDropsDequeuedAndBufferedEventsButKeepsTheNextRecord() = runBlocking {
        val settings = LogSettings(context).apply {
            enabled = true
            level = TraceLevel.TRACE
        }
        val store = AppLogStore(context, settings)
        val dequeued = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val filter = LogFilter(limit = 10)
        fun event(id: String) = TraceEvent(
            traceId = id, atEpochMs = System.currentTimeMillis(), kind = TraceKind.ACTION,
            status = TraceStatus.SUCCESS, message = id,
        )

        try {
            store.clear()
            store.record(event("persisted-before-clear"))
            waitForRows(store, filter, 1)
            store.beforeWrite = { trace ->
                if (trace.traceId == "dequeued-before-clear") {
                    dequeued.countDown()
                    check(resume.await(10, TimeUnit.SECONDS)) { "fixture did not resume the writer" }
                }
            }
            store.record(event("dequeued-before-clear"))
            assertTrue("writer must stop after taking the first old record", dequeued.await(5, TimeUnit.SECONDS))
            store.record(event("buffered-before-clear"))

            store.clear()
            assertEquals(emptyList<TraceEvent>(), store.query(filter))
            store.record(event("recorded-after-clear"))
            resume.countDown()

            // Wait for the new row specifically: the writer has then also handled both old entries.
            waitForRows(store, filter.copy(traceId = "recorded-after-clear"), 1)
            assertEquals(listOf("recorded-after-clear"), store.query(filter).map { it.traceId })
        } finally {
            resume.countDown()
            store.close()
        }
    }

    @Test
    fun filtersByStatusAndKeepsCountConsistent() = runBlocking {
        val settings = LogSettings(context).apply {
            enabled = true
            level = TraceLevel.TRACE
        }
        val store = AppLogStore(context, settings)
        store.clear()
        val now = System.currentTimeMillis()
        store.record(TraceEvent(
            traceId = "trace-ok", atEpochMs = now - 2_000, kind = TraceKind.EVENT,
            status = TraceStatus.SUCCESS, level = TraceLevel.INFO, message = "ok",
        ))
        store.record(TraceEvent(
            traceId = "trace-fail", atEpochMs = now - 1_000, kind = TraceKind.EVENT,
            status = TraceStatus.FAILURE, level = TraceLevel.ERROR, message = "failed",
        ))

        val filter = LogFilter(statuses = setOf(TraceStatus.FAILURE), limit = 10)
        waitForRows(store, LogFilter(limit = 10), 2)
        assertEquals(listOf("failed"), store.query(filter).map { it.message })
        assertEquals(1, store.count(filter))
        store.clear()
        store.close()
    }

    @Test
    fun reportsAccurateDroppedCountWhenQueueOverflowsAndSupportsFlush() = runBlocking {
        val settings = LogSettings(context).apply {
            enabled = true
            level = TraceLevel.TRACE
        }
        val store = AppLogStore(context, settings, queueCapacity = 4)
        val hold = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            store.clear()
            store.beforeWrite = { trace ->
                if (trace.traceId == "hold-0") {
                    hold.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            }
            store.record(
                TraceEvent(
                    traceId = "hold-0", atEpochMs = System.currentTimeMillis(),
                    kind = TraceKind.ACTION, status = TraceStatus.SUCCESS, message = "hold",
                ),
            )
            assertTrue(hold.await(3, TimeUnit.SECONDS))
            repeat(10) { i ->
                store.record(
                    TraceEvent(
                        traceId = "burst-$i", atEpochMs = System.currentTimeMillis() + i,
                        kind = TraceKind.ACTION, status = TraceStatus.SUCCESS, message = "m-$i",
                    ),
                )
            }
            assertTrue("溢出后 droppedCount 必须大于 0", store.droppedCount() >= 6L)
            release.countDown()
            assertTrue(store.flush(3_000L))
            val persisted = store.query(LogFilter(limit = 20))
            assertTrue(persisted.any { it.traceId == "burst-9" })
        } finally {
            release.countDown()
            store.clear()
            store.close()
        }
    }

    @Test
    fun trimNowAppliesShortenedRetentionImmediately() = runBlocking {
        val settings = LogSettings(context).apply {
            enabled = true
            level = TraceLevel.TRACE
            retentionDays = 30
        }
        val store = AppLogStore(context, settings)
        try {
            store.clear()
            val now = System.currentTimeMillis()
            store.record(
                TraceEvent(
                    traceId = "old-10d", atEpochMs = now - 10L * 24 * 60 * 60 * 1000,
                    kind = TraceKind.ACTION, status = TraceStatus.SUCCESS, message = "old",
                ),
            )
            store.record(
                TraceEvent(
                    traceId = "fresh-now", atEpochMs = now,
                    kind = TraceKind.ACTION, status = TraceStatus.SUCCESS, message = "fresh",
                ),
            )
            assertTrue(store.flush(3_000L))
            assertEquals(2, store.count(LogFilter(limit = 10)))

            settings.retentionDays = 3
            store.trimNow()
            assertEquals(listOf("fresh-now"), store.query(LogFilter(limit = 10)).map { it.traceId })
        } finally {
            store.clear()
            store.close()
        }
    }

    private suspend fun waitForRows(store: AppLogStore, filter: LogFilter, expected: Int) {
        withTimeoutOrNull(2_000) {
            while (store.count(filter) != expected) delay(20)
        }
        assertEquals(expected, store.count(filter))
    }
}
