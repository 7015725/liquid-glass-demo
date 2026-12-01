package com.flowglass.demo.ui

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.flowglass.demo.system.clipboard.ClipboardCaptureSource
import com.flowglass.demo.system.clipboard.ClipboardEntry
import com.flowglass.demo.system.clipboard.ClipboardHistoryStore
import com.flowglass.demo.system.clipboard.ClipboardQuery
import com.flowglass.demo.system.clipboard.ClipboardSettings
import kotlinx.coroutines.CoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ClipboardRetentionUiTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val settings get() = ClipboardSettings(context)

    @Test
    fun currentRetentionAndAllTargetsAreVisible() {
        seedRetention(90)
        EditorFollowupUiHarness { ClipboardSettingsPage() }.use { ui ->
            assertTrue("保留天数行必须实际显示 90 天", ui.hasLabel("90 天"))
            ui.click("保留天数")
            for (days in listOf(7, 14, 30, 90)) {
                assertTrue("选项须显示 $days 天", ui.hasLabel("$days 天", dialog = true))
            }
        }
    }

    @Test
    fun cancellingShorterRetentionDoesNotWritePreferencesOrHistory() {
        seedRetention(90)
        val before = seed(30, 1)
        val prefs = context.getSharedPreferences(ClipboardSettings.PREFS, Context.MODE_PRIVATE)
        val beforePrefs = prefs.all.toMap()
        val changed = mutableListOf<String?>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> changed.add(key) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            EditorFollowupUiHarness { ClipboardSettingsPage() }.use { ui ->
                selectSevenOnCurrentOrLegacyUi(ui)
                assertEquals("缩短确认前不得更改偏好", 90, settings.retentionDays)
                assertEquals(before, rows())
                assertWarning(ui)

                ui.click("取消更改保留天数", dialog = true)
                assertFalse(ui.hasTextContaining("立即清理", dialog = true))
                assertTrue(ui.hasLabel("90 天"))
                assertTrue(ui.waitFor { ui.hasLabel("2 / 5000") })
                assertEquals("取消也不能做写入后回滚", emptyList<String>(), changed)
                assertEquals(beforePrefs, prefs.all)
                assertEquals("原始记录逐字段不变", before, rows())
            }
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    @Test
    fun explicitConfirmationShortensAndTrimsOnlyExpiredFixtureRows() {
        seedRetention(90)
        val before = seed(30, 1)
        EditorFollowupUiHarness { ClipboardSettingsPage() }.use { ui ->
            selectSevenOnCurrentOrLegacyUi(ui)
            assertEquals("缩短确认前不得更改偏好", 90, settings.retentionDays)
            assertEquals(before, rows())
            assertWarning(ui)
            ui.click("确认缩短保留天数", dialog = true)

            assertEquals(7, settings.retentionDays)
            assertTrue(ui.hasLabel("7 天"))
            assertTrue("确认后应立即更新记录条数", ui.waitFor { ui.hasLabel("1 / 5000") })
            assertEquals("保留期限内的记录逐字段不变", listOf(before.first()), rows())
        }
    }

    @Test
    fun lengtheningDoesNotAskForConfirmationOrCleanHistory() {
        seedRetention(7)
        // An inactive recorder may still have a row past the old 7-day cutoff. Reading the
        // settings page must not delete it before the user can extend the window to 14 days.
        val before = seed(12, 5)
        EditorFollowupUiHarness { ClipboardSettingsPage() }.use { ui ->
            assertTrue("打开设置时应显示当前条数", ui.waitFor { ui.hasLabel("2 / 5000") || ui.hasLabel("1 / 5000") })
            assertEquals("仅打开设置不得执行清理", before, rows())
            assertTrue(ui.hasLabel("7 天"))
            ui.click("保留天数")
            ui.click("14 天", dialog = true)
            assertFalse(ui.hasTextContaining("立即清理", dialog = true))
            assertEquals(14, settings.retentionDays)
            assertTrue(ui.hasLabel("14 天"))
            assertTrue(ui.waitFor { ui.hasLabel("2 / 5000") })
            assertEquals(before, rows())
        }
    }

    @Test
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun delayedShorteningCannotDeleteRowsAfterRebuildAndAcceptedExtension() {
        seedRetention(90)
        settings.enabled = false
        val clock = AtomicLong(System.currentTimeMillis())
        val capturedAt = clock.get()
        val edge = capturedAt - Duration.ofDays(7).toMillis() + Duration.ofMinutes(5).toMillis()
        withStore { store ->
            insertFixture(store, edge, "seven-day-edge")
            insertFixture(store, capturedAt - Duration.ofDays(15).toMillis(), "extension-is-not-a-cleanup")
        }
        val before = rows()
        assertEquals(2, before.size)
        val delayed = PausedRetentionDispatcher()
        val oldActivity = EditorFollowupUiHarness { ClipboardSettingsPage(delayed, clock::get) }.use { ui ->
            ui.click("保留天数")
            ui.click("7 天", dialog = true)
            assertWarning(ui)
            ui.click("确认缩短保留天数", dialog = true)
            assertEquals("旧页面必须已经接受短期限", 7, settings.retentionDays)
            assertEquals("必须有一项真实清理被暂停", 1, delayed.pending.size)
            assertEquals(before, rows())
            ui.activity
        }

        try {
            EditorFollowupUiHarness { ClipboardSettingsPage(delayed, clock::get) }.use { ui ->
                assertTrue(oldActivity.isDestroyed)
                assertNotSame(oldActivity, ui.activity)
                assertSame(oldActivity.application, ui.activity.application)
                assertTrue(ui.hasLabel("7 天"))
                ui.click("保留天数")
                ui.click("14 天", dialog = true)
                assertEquals("放行旧任务前，新期限必须已接受", 14, settings.retentionDays)
                assertTrue(ui.hasLabel("14 天"))
                assertTrue(edge >= clock.get() - Duration.ofDays(7).toMillis())
                assertEquals(before, rows())

                val releasedAt = clock.addAndGet(Duration.ofMinutes(10).toMillis())
                assertTrue("边界行必须在旧期限下过期", edge < releasedAt - Duration.ofDays(7).toMillis())
                assertTrue("边界行在现期限下仍有效", edge >= releasedAt - Duration.ofDays(14).toMillis())
                delayed.release()
                ui.pump()
                assertEquals("旧清理已放行，不能按旧期限删除，也不能把延长变成清理", before, rows())
                assertEquals(14, settings.retentionDays)
            }
        } finally {
            if (delayed.pending.isNotEmpty()) delayed.release()
        }
    }

    private class PausedRetentionDispatcher : CoroutineDispatcher() {
        val pending = LinkedBlockingQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            pending.add(block)
        }

        fun release() {
            val queued = checkNotNull(pending.poll()) { "没有待执行的清理" }
            val worker = java.util.concurrent.FutureTask<Unit> { queued.run() }
            Thread(worker, "synthetic-clipboard-retention").apply { isDaemon = true; start() }
            worker.get(5, TimeUnit.SECONDS)
            assertTrue(pending.isEmpty())
        }
    }

    private fun insertFixture(store: ClipboardHistoryStore, at: Long, content: String) {
        assertNotNull(store.record(ClipboardEntry(
            changedAt = at,
            changedAtText = "fixture-$content",
            packageName = "com.example.synthetic",
            userId = 0,
            mimeType = "text/plain",
            label = "test-only",
            content = content,
            contentLength = content.length,
            source = ClipboardCaptureSource.UNKNOWN,
            truncated = false,
        )))
    }

    private fun selectSevenOnCurrentOrLegacyUi(ui: EditorFollowupUiHarness) {
        if (ui.hasLabel("切换")) {
            // Baseline: this is the production control that implicitly selects 7 after 90.
            ui.click("切换")
        } else {
            ui.click("保留天数")
            ui.click("7 天", dialog = true)
        }
    }

    private fun assertWarning(ui: EditorFollowupUiHarness) {
        assertTrue(ui.hasTextContaining("立即清理", dialog = true))
        assertTrue(ui.hasTextContaining("90 天", dialog = true))
        assertTrue(ui.hasTextContaining("7 天", dialog = true))
        assertTrue(ui.hasTextContaining("不可恢复", dialog = true))
        assertTrue("未确认时当前值应留在原行", ui.hasLabel("90 天"))
    }

    private fun seedRetention(days: Int) {
        context.getSharedPreferences(ClipboardSettings.PREFS, Context.MODE_PRIVATE)
            .edit().putInt("retention_days", days).apply()
    }

    private fun seed(vararg daysAgo: Int): List<ClipboardEntry> {
        settings.enabled = false
        val now = System.currentTimeMillis()
        withStore { store ->
            daysAgo.forEach { days ->
                val content = "synthetic-$days"
                assertNotNull(store.record(ClipboardEntry(
                    changedAt = now - days * 86_400_000L,
                    changedAtText = "fixture-$days",
                    packageName = "com.example.synthetic",
                    userId = 0,
                    mimeType = "text/plain",
                    label = "test-only",
                    content = content,
                    contentLength = content.length,
                    source = ClipboardCaptureSource.UNKNOWN,
                    truncated = false,
                )))
            }
        }
        return rows().also { assertEquals(daysAgo.size, it.size) }
    }

    private fun rows(): List<ClipboardEntry> = withStore { store -> store.query(ClipboardQuery()).rows }

    private fun <T> withStore(block: (ClipboardHistoryStore) -> T): T {
        val store = ClipboardHistoryStore(context)
        return try {
            block(store)
        } finally {
            store.close()
        }
    }
}
